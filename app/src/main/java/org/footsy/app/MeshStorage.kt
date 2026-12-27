package org.footsy.app

import android.system.Os
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

internal class PreviewLimit(message: String) : IllegalArgumentException(message)

/** Keep small arrays in memory. Large buffers are private, unlinked, pageable cache mappings. */
internal class MeshStorage(private val directory: File?) {
    private val heap = Runtime.getRuntime().maxMemory()
    val plateLimit = (heap / 2 / 24).coerceIn(1_200_000, 5_000_000).toInt()
    private var smallBytes = 0L

    fun allocate(bytes: Int): ByteBuffer {
        require(bytes in 1..(128 shl 20))
        return try {
            val buffer = if (directory == null || (bytes < 1024*1024 && smallBytes + bytes <= heap/12)) {
                smallBytes += bytes
                ByteBuffer.allocateDirect(bytes)
            } else {
                if (directory.usableSpace < bytes + (64L shl 20))
                    throw PreviewLimit("Free some device storage for this large preview.")
                val file = File.createTempFile("mesh-", ".tmp", directory)
                try {
                    RandomAccessFile(file,"rw").use { handle ->
                        check(file.delete())
                        // Reserve space before writable mapping to avoid faults on a full filesystem.
                        Os.posix_fallocate(handle.fd,0,bytes.toLong())
                        handle.channel.map(FileChannel.MapMode.READ_WRITE,0,bytes.toLong())
                    }
                } finally {
                    if (file.exists()) file.delete()
                }
            }
            buffer.order(ByteOrder.nativeOrder())
        } catch (_: OutOfMemoryError) {
            throw PreviewLimit("Insufficient memory for this model. Try closing other projects.")
        }
    }
}
