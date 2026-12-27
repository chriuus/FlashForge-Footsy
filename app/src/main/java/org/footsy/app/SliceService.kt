package org.footsy.app

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.*
import dalvik.system.BaseDexClassLoader
import java.io.File
import java.util.concurrent.CancellationException

/** JNI surface of the optional ARM64 engine. Loaded only inside the slicer process. */
internal class SliceEngine {
    external fun run(directory: String, plate: Int, rows: Int, instances: Int): String
    external fun cancel()
    external fun percent(): Int
    external fun status(): String

    companion object {
        private const val LIBRARY = "footsy_orca"
        /** Lets a test show the slicing screens where the engine is missing. */
        var pretend = false
        /** False in the public build and on other ABIs, where the library is not packaged. */
        fun available(context: Context) = pretend || Build.VERSION.SDK_INT >= 29 && CreatorExport.available(context) &&
            (context.classLoader as? BaseDexClassLoader)?.findLibrary(LIBRARY) != null
        fun load() = SliceEngine().also { System.loadLibrary(LIBRARY) }
    }
}

/**
 * Runs one Orca job in a disposable process. A native crash or memory kill cannot take the app down,
 * and exiting returns all engine memory. This is failure containment under the same app identity, not a sandbox.
 */
class SliceService : Service() {
    private val main = Handler(Looper.getMainLooper(), ::handle)
    private var engine: SliceEngine? = null
    private var client: Messenger? = null
    private var finished = false

    override fun onBind(intent: Intent?): IBinder = Messenger(main).binder

    override fun onDestroy() {
        super.onDestroy()
        // Also stops a job whose client went away.
        Process.killProcess(Process.myPid())
    }

    private fun handle(m: Message): Boolean {
        when (m.what) {
            START -> if (client == null) {
                client = m.replyTo
                begin(m.data)
            }
            CANCEL -> {
                engine?.cancel()
                // Some mesh steps poll for cancellation rarely.
                main.postDelayed({ if (!finished) Process.killProcess(Process.myPid()) }, 3000)
            }
            else -> return false
        }
        return true
    }

    private fun begin(job: Bundle) {
        val poll = object : Runnable {
            override fun run() {
                if (finished) return
                engine?.let { reply(PROGRESS, it.status(), it.percent()) }
                main.postDelayed(this, 250)
            }
        }
        Thread(null, {
            val (what, text) = try {
                val directory = File(requireNotNull(job.getString("directory"))).canonicalFile
                require(directory.parentFile == SliceJobs.root(this).canonicalFile)
                val loaded = SliceEngine.load()
                main.post { engine = loaded; poll.run() }
                DONE to loaded.run(directory.path, job.getInt("plate"), job.getInt("rows"), job.getInt("instances"))
            } catch (_: CancellationException) {
                CANCELED to ""
            } catch (e: Throwable) {
                FAILED to (e.message ?: "The slicer could not start.")
            }
            main.post { finished = true; reply(what, text) }
        }, "orca", 16L shl 20).start()
    }

    private fun reply(what: Int, text: String, percent: Int = 0) {
        try {
            client?.send(Message.obtain(null, what, percent, 0).apply { data = Bundle().apply { putString("text", text) } })
        } catch (_: RemoteException) {
            Process.killProcess(Process.myPid())
        }
    }

    companion object {
        const val START = 1
        const val CANCEL = 2
        const val PROGRESS = 3
        const val DONE = 4
        const val FAILED = 5
        const val CANCELED = 6
    }
}
