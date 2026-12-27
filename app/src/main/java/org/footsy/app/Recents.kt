package org.footsy.app

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest

/** Private copies of the last opened models, so they open again even after the download is gone. */
internal class Recents(context: Context) {
    private val root = File(context.filesDir, "models")

    class Item(private val folder: File) {
        val id: String get() = folder.name
        val file = File(folder, "model.3mf")
        val picture = File(folder, "picture.png")
        val name: String get() = runCatching { File(folder, "name.txt").readText() }.getOrDefault("Model")
        val opened get() = folder.lastModified()
        val uri: Uri get() = Uri.fromFile(file)
        internal fun touch(name: String?) {
            name?.let { File(folder, "name.txt").writeText(it) }
            folder.setLastModified(System.currentTimeMillis())
        }
        internal fun remove() = folder.deleteRecursively()
        fun keep(image: Bitmap) = picture.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    fun list() = root.listFiles().orEmpty().filter { it.isDirectory && ID.matches(it.name) }.map(::Item)
        .filter { it.file.isFile }.sortedByDescending { it.opened }

    fun find(id: String?) = list().firstOrNull { it.id == id }

    /** Copy an opened file. The same file opened twice stays one entry. */
    fun add(input: InputStream, name: String): Item {
        root.mkdirs()
        root.listFiles().orEmpty().filter { !ID.matches(it.name) }.forEach { it.deleteRecursively() }
        val part = File(root, "part-" + System.nanoTime())
        check(part.mkdirs())
        try {
            val sha = MessageDigest.getInstance("SHA-256")
            val copy = File(part, "model.3mf")
            copy.outputStream().use { out ->
                val from = DigestInputStream(input, sha)
                val buffer = ByteArray(65536)
                var size = 0L
                while (true) {
                    val n = from.read(buffer)
                    if (n < 0) break
                    size += n
                    if (size > LARGEST) throw IOException("The file is larger than 128 MiB")
                    out.write(buffer, 0, n)
                }
            }
            val folder = File(root, sha.digest().take(12).joinToString("") { "%02x".format(it) })
            if (!File(folder, "model.3mf").isFile) {
                folder.deleteRecursively()
                check(part.renameTo(folder))
            }
            return Item(folder).also { it.touch(clean(name)); trim(it.id) }
        } finally { part.deleteRecursively() }
    }

    private fun trim(keep: String) {
        var room = ROOM
        list().forEachIndexed { i, item ->
            room -= item.file.length()
            if (item.id != keep && (i >= MOST || room < 0)) item.remove()
        }
    }

    companion object {
        private const val LARGEST = 128L shl 20
        private const val ROOM = 512L shl 20
        private const val MOST = 12
        private val ID = Regex("[0-9a-f]{24}")
        /** A file name as a title. */
        fun clean(name: String) = name.substringAfterLast('/').removeSuffix(".3mf").removeSuffix(".3MF").replace('_', ' ')
            .filter { !it.isISOControl() }.trim().take(80).ifEmpty { "Model" }
    }
}
