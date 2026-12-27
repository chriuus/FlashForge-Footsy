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
    class Option(val plate: Int?, val slots: List<ColorRow>, val message: String, val mixes: Int = 0) {
        val tools = IntArray(slots.size) { it+1 }
        val label = (plate?.let { "Plate $it" } ?: "All plates") +
            if (slots.isEmpty()) " · unavailable" else " · ${slots.size}/4 tools"
    }
    var selected = options.first()
    val slots get() = selected.slots
    val tools get() = selected.tools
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
                        fun option(number: Int?): Option = try {
                            val plan = requireNotNull(index).plan(number)
                            val note = when (plan.physical.map { it.material }.toSet().singleOrNull()) {
                                "PLA" -> "Generic PLA"
                                "PETG" -> "Flashforge HS PETG"
                                else -> null
                            }
                            if (note == null) Option(number,emptyList(),"Use one material family per copy, PLA or PETG.")
                            else Option(number,plan.physical,note,plan.mixes.size)
                        } catch (e: ToolLimit) {
                            Option(number,emptyList(),"Needs ${e.count} physical tools. Creator 5 has four.")
                        } catch (_: Exception) {
                            Option(number,emptyList(),"Check the plate bounds and filament assignments.")
                        }
                        val all = option(null)
                        val options = buildList {
                            if (p.plates.size == 1 || all.slots.isNotEmpty()) add(all)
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
    internal fun convert(context: Context, project: Project, routes: Map<Int,Int>, plate: Int?,
                         directory: File): CreatorArchive.Result {
        val sha = MessageDigest.getInstance("SHA-256")
        return requireNotNull(context.contentResolver.openInputStream(uri)).use { stream ->
            ProjectReader.withSnapshot(DigestInputStream(stream, sha), directory) { input ->
                require(sha.digest().contentEquals(digest)) { "The original file changed. Open it again." }
                val target = context.assets.open(ASSET).bufferedReader().use { JsonParser.parseReader(it).asJsonObject }
                CreatorArchive.rebuild(input,project,target,directory,routes,plate)
            }
        }
    }

    fun save(context: Context, project: Project, routes: Map<Int,Int>, plate: Int? = selected.plate): Saved {
        if (Build.VERSION.SDK_INT < 29) error("Saving requires Android 10 or later")
        val resolver = context.contentResolver
        val result = convert(context, project, routes, plate, context.cacheDir)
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
