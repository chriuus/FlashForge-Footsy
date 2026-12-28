package org.footsy.app

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile
import kotlin.math.abs

data class Gradient(val range: List<Double>, val curve: String, val perPart: Boolean)
data class Recipe(val ids: List<Int>, val ratios: List<Double>, val gradient: Gradient?)
data class ColorRow(val id: Int, val hex: String, val material: String, val recipe: Recipe?)
data class Project(val rows: List<ColorRow>, val sublayers: Boolean, val layout: Layout = Layout(),
                   val plates: List<Plate> = emptyList(), val previewError: Boolean = false, val previewIssue: String? = null) {
    val physical = rows.filter { it.recipe == null }
    val mixes = rows.filter { it.recipe != null }
    val gradients = mixes.count { it.recipe?.gradient != null }
    internal fun frozen() = copy(plates = plates.map { it.frozen() })
}

/** Reads definitions only. Actual tool demand requires mesh and assignment inspection. */
object ProjectReader {
    private const val SETTINGS = "Metadata/project_settings.config"
    private const val MAX_ARCHIVE = 128 * 1024 * 1024
    private const val MAX_JSON = 2 * 1024 * 1024
    private val fields = setOf("filament_colour", "filament_type", "filament_is_mixed",
        "filament_mixed_components", "filament_mixed_sublayer_ratios", "filament_mixed_gradient",
        "filament_mixed_gradient_range", "filament_mixed_gradient_curve", "filament_mixed_gradient_per_part")

    private var cleaned = false
    /** Removes working copies that a killed process left behind. Only the first call can, because nothing is open yet. */
    @Synchronized internal fun clean(cache: File) {
        if (cleaned) return
        cleaned = true
        cache.listFiles { file -> file.name.startsWith("footsy-") && file.name.endsWith(".tmp") }?.forEach { it.delete() }
    }

    internal fun <T> withSnapshot(input: InputStream, cache: File, block: (File) -> T): T {
        val copy = File.createTempFile("footsy-", ".tmp", cache)
        try {
            copy.outputStream().use { out ->
                val buffer = ByteArray(65536)
                var total = 0
                while (true) {
                    val n = input.read(buffer)
                    if (n == -1) break
                    total += n
                    require(n > 0 && total <= MAX_ARCHIVE)
                    out.write(buffer, 0, n)
                }
            }
            return block(copy)
        } finally {
            check(copy.delete() || !copy.exists())
        }
    }

    fun inspect(input: InputStream, cache: File): Project = withSnapshot(input, cache, ::inspectFile)

    internal fun inspectFile(copy: File): Project = ZipFile(copy).use { zip ->
        require(zip.size() in 1..4096)
        val entry = zip.entries().asSequence().single { it.name.equals(SETTINGS, true) }
        require(entry.name == SETTINGS && entry.size in 1L..MAX_JSON.toLong())
        val bytes = ByteArray(entry.size.toInt())
        zip.getInputStream(entry).use { stream ->
            java.io.DataInputStream(stream).readFully(bytes)
            require(stream.read() == -1)
        }
        require(java.util.zip.CRC32().apply { update(bytes) }.value == entry.crc)
        val text = bytes.decodeToString(throwOnInvalidSequence = true)
        val project = parse(text)
        if (zip.getEntry("3D/3dmodel.model") == null) project
        else try {
            project.mixes.forEach { it.recipe?.gradient?.weights() }
            val layout = Layout.read(text)
            BedFit.fit(project.copy(layout = layout, plates = ModelArchive(zip, layout, project.rows.size,
                MeshStorage(copy.parentFile)).load()), layout)
        } catch (e: PreviewLimit) {
            project.copy(previewError = true, previewIssue = e.message)
        } catch (_: Exception) {
            project.copy(previewError = true)
        }
    }

    private fun JsonReader.scalar(): String = when (peek()) {
        JsonToken.STRING, JsonToken.NUMBER -> nextString().trim().also { require(it.length <= 8192) }
        JsonToken.BOOLEAN -> if (nextBoolean()) "1" else "0"
        else -> error("Invalid scalar")
    }

    private fun flag(value: String): Boolean {
        require(value == "0" || value == "1")
        return value == "1"
    }

    private fun fractions(value: String) = value.split(',').map {
        it.trim().toDouble().also { x -> require(x in 0.0..1.0) }
    }

    private fun parse(json: String): Project {
        val lists = mutableMapOf<String, List<String>>()
        var sublayers: Boolean? = null
        JsonReader(json.reader()).use { reader ->
            reader.strictness = Strictness.STRICT
            reader.beginObject()
            while (reader.hasNext()) {
                val key = reader.nextName()
                when (key) {
                    "enable_mixed_color_sublayer" -> {
                        require(sublayers == null)
                        sublayers = flag(reader.scalar())
                    }
                    in fields -> {
                        require(key !in lists)
                        reader.beginArray()
                        lists[key] = buildList {
                            while (reader.hasNext()) {
                                require(size < 272)
                                add(reader.scalar())
                            }
                        }
                        reader.endArray()
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            require(reader.peek() == JsonToken.END_DOCUMENT)
        }
        val colors = lists.getValue("filament_colour")
        // Newer Bambu Studio writes a setting that is the same for every filament once. Orca reads it for all of them too.
        for ((key, list) in lists) if (list.size == 1 && key != "filament_colour") lists[key] = List(colors.size) { list[0] }
        require(colors.isNotEmpty() && lists.values.all { it.size == colors.size })
        val mixed = lists["filament_is_mixed"]?.map(::flag) ?: List(colors.size) { false }
        val rows = colors.mapIndexed { i, hex ->
            require(hex.matches(Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?")))
            fun get(key: String) = lists["filament_mixed_" + key]?.get(i).orEmpty()
            val gradient = flag(get("gradient").ifEmpty { "0" })
            val perPart = flag(get("gradient_per_part").ifEmpty { "0" })
            val recipe = if (!mixed[i]) {
                require(!gradient && get("components").isEmpty() && get("sublayer_ratios").isEmpty())
                null
            } else {
                val ids = get("components").split(',').map { it.trim().toInt() }
                val ratios = fractions(get("sublayer_ratios"))
                require(ids.size in 2..3 && ids.distinct().size == ids.size)
                require(ids.all { it in 1..colors.size && !mixed[it - 1] })
                require(ratios.size == ids.size && abs(ratios.sum() - 1) <= 0.011)
                val ramp = if (gradient) {
                    val range = fractions(get("gradient_range"))
                    require(ids.size == 2 && range.size == 2)
                    Gradient(range, get("gradient_curve"), perPart)
                } else null
                Recipe(ids, ratios, ramp)
            }
            val material = lists["filament_type"]?.get(i)?.takeIf {
                it.matches(Regex("[A-Za-z0-9+_. /-]{1,32}"))
            } ?: "Unknown"
            ColorRow(i + 1, hex, material, recipe)
        }
        return Project(rows, sublayers == true)
    }
}
