package org.footsy.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

/** Finished files in Downloads/Footsy. A file that could not be written completely is removed again. */
internal object Downloads {
    fun require() { if (Build.VERSION.SDK_INT < 29) error("Saving requires Android 10 or later") }

    fun save(context: Context, name: String, type: String, write: (OutputStream) -> Unit): Uri {
        if (Build.VERSION.SDK_INT < 29) error("Saving requires Android 10 or later")
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, type)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Footsy")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val output = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        try {
            requireNotNull(resolver.openOutputStream(output)).use(write)
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            check(resolver.update(output, values, null, null) == 1)
        } catch (e: Exception) {
            resolver.delete(output, null, null)
            throw e
        }
        return output
    }

    /** Only the exact bytes that passed the safety check leave the app. */
    fun save(context: Context, name: String, gcode: File, result: GcodeCheck.Result): Uri {
        check(result.passed) { "This slice did not pass the safety check." }
        return save(context, name, "application/octet-stream") { out ->
            val sha = MessageDigest.getInstance("SHA-256")
            gcode.inputStream().use { it.copyTo(DigestOutputStream(out, sha)) }
            check(sha.digest().joinToString("") { "%02x".format(it) } == result.sha) { "The sliced file changed after the safety check." }
        }
    }
}
