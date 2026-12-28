package org.footsy.app

import android.os.Handler
import android.os.Looper
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** One file on its way from MakerWorld into the recent models. It survives a turned screen. Main thread only. */
internal class ShopDownload(private val recents: Recents, private val url: String, val name: String,
                            private val agent: String, private val cookies: (String) -> String?) {
    /** Shown to the user as it is. */
    class Problem(message: String) : IOException(message)

    /** From 0 to 100, or null while the size is unknown. */
    var percent: Int? = null
        private set
    var result: Result<Recents.Item>? = null
        private set
    var changed: (() -> Unit)? = null
    @Volatile private var canceled = false
    @Volatile private var open: HttpURLConnection? = null
    private val main = Handler(Looper.getMainLooper())

    fun start() = apply {
        thread(name = "shop-download") {
            val made = runCatching { fetch() }
            main.post {
                if (canceled) made.getOrNull()?.remove() else {
                    result = made
                    changed?.invoke()
                }
            }
        }
    }

    fun cancel() {
        canceled = true
        changed = null
        val link = open
        // Closing a connection can wait for the network.
        thread(name = "shop-cancel") { link?.disconnect() }
    }

    private fun fetch(): Recents.Item {
        var at = url
        repeat(6) {
            if (!allowed(at)) throw Problem("MakerWorld pointed to an address that isn’t secure, so Footsy didn’t open it.")
            val link = connect(URL(at))
            open = link
            try {
                link.instanceFollowRedirects = false
                link.connectTimeout = 15_000
                link.readTimeout = 30_000
                link.setRequestProperty("User-Agent", agent)
                // Only what the site itself stored for exactly this address, as a browser does.
                cookies(at)?.let { link.setRequestProperty("Cookie", it) }
                val code = link.responseCode
                if (code in 300..399) {
                    at = URL(URL(at), link.getHeaderField("Location") ?: throw Problem("The download led nowhere. Try again.")).toString()
                    return@repeat
                }
                if (code == 401 || code == 403) throw Problem("MakerWorld didn’t allow this download. Sign in, or tap the download again.")
                if (code != 200) throw Problem("MakerWorld answered with error $code. Try again in a moment.")
                val size = link.contentLengthLong
                if (size > Recents.LARGEST) throw Problem("This file is larger than 128 MiB, the most Footsy can open.")
                val input = link.inputStream.buffered()
                input.mark(8)
                if (input.read() != 'P'.code || input.read() != 'K'.code) throw Problem(
                    if (link.contentType.orEmpty().startsWith("text/html")) "MakerWorld sent a web page instead of the file. Check that you are signed in."
                    else "This isn’t a 3MF. On the model’s page, choose Download 3MF.")
                input.reset()
                return recents.add(Counted(input, size), name)
            } finally { link.disconnect() }
        }
        throw Problem("The download led nowhere. Try again.")
    }

    private inner class Counted(input: InputStream, private val size: Long) : FilterInputStream(input) {
        private var done = 0L
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (canceled) throw IOException("Canceled")
            val n = super.read(b, off, len)
            if (n > 0) done += n
            else if (size > 0 && done != size) throw Problem("The connection broke off. Try again.")
            val now = if (size > 0) (done * 100 / size).toInt().coerceIn(0, 100) else null
            main.post { if (now != percent) { percent = now; changed?.invoke() } }
            return n
        }
    }

    companion object {
        /** Replaced only by tests, which never use the network. */
        internal var connect: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }
        internal var allowed: (String) -> Boolean = { it.startsWith("https://") }
    }
}
