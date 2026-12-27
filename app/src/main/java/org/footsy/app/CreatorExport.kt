package org.footsy.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.google.gson.JsonParser
import java.io.File
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Retain the URI and a fingerprint only. Never trust a changed provider stream. */
internal class CreatorExport private constructor(
    private val uri: Uri, private val digest: ByteArray, val options: List<Option>
) {
    /** [slots] are the source colors this selection needs. [choice] is null when it cannot be prepared. */
    class Option(val plate: Int?, val slots: List<ColorRow>, val message: String, val mixes: Int = 0,
                 var choice: ToolChoice? = null, val areas: Map<Int, Area> = emptyMap(),
                 /** Layer height of the file, and the colors that a gradient needs unmixed. */
                 val height: Double = .2, val plain: Set<Int> = emptySet()) {
        /** Footsy's own suggestion, before any change by hand. */
        var suggested = choice
            private set
        /** Follow the spools on the printer instead of the order of the file. */
        fun arrange(loaded: Map<Int, String>) {
            suggested = suggested?.arrange(loaded)
            choice = suggested
        }
        /** The four of these spools that recreate the selection best. */
        fun best(pool: List<String>, layer: Double?) =
            ToolChoice.suggest(slots, areas, layer ?: height, plain, pool = pool).copy(height = layer)
        /** Match every color again, after a change to the spools or the layer height. */
        fun fit(spools: Map<Int, String>, layer: Double?, mix: Boolean = true) =
            ToolChoice.fit(slots, spools, areas, layer ?: height, plain, mix).copy(height = layer)
        fun ranked(row: ColorRow, choice: ToolChoice) =
            ToolChoice.ranked(row.hex, choice.spools, areas[row.id], choice.height ?: height, row.id !in plain)
        val label = (plate?.let { "Plate $it" } ?: "All plates") + when {
            slots.isEmpty() -> " · unavailable"
            slots.size > 4 -> " · ${slots.size} colors on 4 tools"
            else -> " · ${slots.size}/4 tools"
        }
    }
    var selected = options.first()
    val slots get() = selected.slots
    val choice get() = selected.choice
    /** The selection that covers a plate in the 3D view, if it can be prepared. */
    fun covering(plate: Int) = options.firstOrNull { it.plate == plate && it.choice != null }
        ?: options.firstOrNull { it.plate == null && it.choice != null }
    val message get() = selected.message
    companion object {
        private const val ASSET = "creator-target.json"
        fun available(context: Context) = Build.VERSION.SDK_INT >= 29 &&
            context.assets.list("")?.contains(ASSET) == true

        fun inspect(context: Context, uri: Uri): Pair<Project, CreatorExport?> {
            val sha = MessageDigest.getInstance("SHA-256")
            return requireNotNull(context.contentResolver.openInputStream(uri)).use { stream ->
                ProjectReader.withSnapshot(DigestInputStream(stream, sha), context.cacheDir) { file ->
                    val p = ProjectReader.inspectFile(file)
                    val export = if (!available(context) || p.plates.isEmpty()) null else {
                        val index = runCatching { ZipFile(file).use { CreatorArchive.index(it,p) } }.getOrNull()
                        val height = runCatching { index!!.source["layer_height"].asString.toDouble() }.getOrNull()
                            ?.takeIf { it in .05..0.32 } ?: .2
                        val plain = p.mixes.filter { it.recipe!!.gradient != null }.flatMap { it.recipe!!.ids }.toSet()
                        fun option(number: Int?): Option = try {
                            var areas = emptyMap<Int, Area>()
                            val plan = try { requireNotNull(index).plan(number) } catch (e: ToolLimit) {
                                if (e.colors.map { it.material }.toSet().size > 1 || e.colors.size > ToolChoice.MOST) throw e
                                val plates = p.plates.filter { number == null || it.number == number }
                                areas = ToolChoice.surface(p, plates)
                                index!!.plan(number, ToolChoice.suggest(e.colors, areas, height, plain))
                            }
                            val note = when (plan.colors.map { it.material }.toSet().singleOrNull()) {
                                "PLA" -> "Generic PLA"
                                "PETG" -> "Flashforge HS PETG"
                                else -> null
                            }
                            if (note == null) Option(number,emptyList(),"Use one material family per copy, PLA or PETG.")
                            else Option(number,plan.colors,note,p.mixes.count { plan.maps(it.id) },plan.choice,areas,height,plain)
                        } catch (e: ToolLimit) {
                            Option(number,emptyList(),if (e.colors.size > ToolChoice.MOST)
                                "Uses ${e.colors.size} colors, too many to combine for the Creator 5’s four tools."
                                else "Uses ${e.colors.size} colors in different materials. Only colors of one material can be combined.")
                        } catch (_: Exception) {
                            Option(number,emptyList(),"Check the plate bounds and filament assignments.")
                        }
                        val all = option(null)
                        val options = buildList {
                            if (p.plates.size == 1 || all.slots.size in 1..4) add(all)
                            if (p.plates.size > 1) p.plates.forEach { add(option(it.number)) }
                        }
                        // A source-wide tower flag can otherwise add a phantom tower
                        // on a single-tool plate when the job is split for export.
                        for (option in options) {
                            if (option.slots.size == 1 && (option.plate != null || p.plates.size == 1))
                                p.plates.single { option.plate == null || it.number == option.plate }.tower = null
                        }
                        CreatorExport(uri,sha.digest(),options)
                    }
                    p to export
                }
            }
        }
    }

    data class Saved(val location: Uri, val summary: String)

    /** Build a sanitized copy in private storage. Saving and slicing share this one path. */
    internal fun convert(context: Context, project: Project, choice: ToolChoice, plate: Int?,
                         directory: File): CreatorArchive.Result {
        val sha = MessageDigest.getInstance("SHA-256")
        return requireNotNull(context.contentResolver.openInputStream(uri)).use { stream ->
            ProjectReader.withSnapshot(DigestInputStream(stream, sha), directory) { input ->
                require(sha.digest().contentEquals(digest)) { "The original file changed. Open it again." }
                val target = context.assets.open(ASSET).bufferedReader().use { JsonParser.parseReader(it).asJsonObject }
                CreatorArchive.rebuild(input,project,target,directory,choice,plate)
            }
        }
    }

    fun save(context: Context, project: Project, choice: ToolChoice, plate: Int? = selected.plate): Saved {
        if (Build.VERSION.SDK_INT < 29) error("Saving requires Android 10 or later")
        val resolver = context.contentResolver
        val result = convert(context, project, choice, plate, context.cacheDir)
        try {
            val name = "Creator5-" + (plate?.let { "Plate-$it-" } ?: "") + System.currentTimeMillis() + ".3mf"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "model/3mf")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Footsy")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val output = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
            try {
                requireNotNull(resolver.openOutputStream(output)).use { out ->
                    result.file.inputStream().use { check(it.copyTo(out) == result.file.length()) }
                }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                check(resolver.update(output, values, null, null) == 1)
            } catch (e: Exception) {
                resolver.delete(output, null, null)
                throw e
            }
            return Saved(output, (listOf("Saved in Downloads/Footsy\n$name") + result.notes).joinToString("\n"))
        } finally {
            result.file.delete()
        }
    }
}
