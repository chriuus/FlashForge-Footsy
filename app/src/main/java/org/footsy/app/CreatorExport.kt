package org.footsy.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.google.gson.JsonParser
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Retain the URI and a fingerprint only. Never trust a changed provider stream. */
internal class CreatorExport private constructor(
    private val uri: Uri, private val digest: ByteArray, val slots: List<ColorRow>, val message: String
) {
    val tools = IntArray(slots.size) { it+1 }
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
                        val hash = sha.digest()
                        try {
                            val plan = ZipFile(file).use { CreatorArchive.prepare(it,p).first }
                            val families = plan.physical.map { it.material }.toSet()
                            val note = when (families.singleOrNull()) {
                                "PLA" -> "Generic PLA"
                                "PETG" -> "Flashforge HS PETG"
                                else -> null
                            }
                            if (note == null) CreatorExport(uri,hash,emptyList(),
                                "Conversion supports one material family per project, PLA or PETG.")
                            else CreatorExport(uri,hash,plan.physical,note)
                        } catch (_: Exception) {
                            CreatorExport(uri,hash,emptyList(),
                                "Check plate bounds, filament assignments and the four-tool limit.")
                        }
                    }
                    p to export
                }
            }
        }
    }

    data class Saved(val location: Uri, val summary: String)

    fun save(context: Context, project: Project, routes: Map<Int,Int>): Saved {
        if (Build.VERSION.SDK_INT < 29) error("Saving requires Android 10 or later")
        val sha = MessageDigest.getInstance("SHA-256")
        val resolver = context.contentResolver
        val result = requireNotNull(resolver.openInputStream(uri)).use { stream ->
            ProjectReader.withSnapshot(DigestInputStream(stream, sha), context.cacheDir) { input ->
                require(sha.digest().contentEquals(digest))
                val target = context.assets.open(ASSET).bufferedReader().use { JsonParser.parseReader(it).asJsonObject }
                CreatorArchive.rebuild(input,project,target,context.cacheDir,routes)
            }
        }
        try {
            val name = "Creator5-" + System.currentTimeMillis() + ".3mf"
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
