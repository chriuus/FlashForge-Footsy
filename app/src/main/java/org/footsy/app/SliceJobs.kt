package org.footsy.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.*
import java.io.File
import kotlin.concurrent.thread

/**
 * The single slicing job, owned by the app process so it survives rotation. Main thread only.
 * A result belongs to one exact input. Any other plate or tool choice makes it stale.
 */
internal object SliceJobs {
    data class Input(val export: CreatorExport, val project: Project, val plate: Int?, val number: Int,
                     val choice: ToolChoice)

    sealed interface State
    data class Working(val percent: Int, val text: String) : State
    /** [paths] is missing when the engine could not write a layer preview. */
    data class Done(val report: SliceReport, val gcode: File, val paths: File?) : State
    data class Failed(val message: String) : State
    object Canceled : State

    private const val HEADROOM = 1L shl 30
    private const val MAX_OUTPUT = 512L shl 20
    private class Job(val app: Context, val input: Input, val directory: File) {
        var link: ServiceConnection? = null
        var service: Messenger? = null
        var canceling = false
    }

    @Volatile private var job: Job? = null
    var input: Input? = null
        private set
    @Volatile var state: State? = null
        private set
    var listener: (() -> Unit)? = null
    val working get() = job != null

    fun root(context: Context) = File(context.cacheDir, "slice")

    fun start(context: Context, input: Input) {
        check(job == null) { "One slice at a time" }
        val app = context.applicationContext
        root(app).deleteRecursively()
        val current = Job(app, input, File(root(app), System.nanoTime().toString()))
        job = current
        this.input = input
        update(Working(0, "Preparing the Creator 5 project"))
        thread(name = "slice-prepare") {
            val prepared = runCatching {
                check(current.directory.mkdirs())
                check(current.directory.usableSpace > HEADROOM) { "Free at least 1 GB of storage before slicing." }
                val result = input.export.convert(app, input.project, input.choice, input.plate, current.directory)
                check(result.file.renameTo(File(current.directory, "project.3mf")))
                result
            }
            Handler(Looper.getMainLooper()).post {
                if (job !== current) current.directory.deleteRecursively()
                else prepared.onSuccess { bind(current, it) }.onFailure {
                    finish(current, Failed(it.message ?: "Could not prepare this plate for slicing."))
                }
            }
        }
    }

    private fun bind(current: Job, project: CreatorArchive.Result) {
        val replies = Messenger(Handler(Looper.getMainLooper()) { m -> receive(current, m); true })
        val link = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (job !== current) return
                current.service = Messenger(binder)
                val request = Message.obtain(null, SliceService.START).apply {
                    replyTo = replies
                    data = Bundle().apply {
                        putString("directory", current.directory.path)
                        // A single-plate copy is always plate 1 inside its own file.
                        putInt("plate", if (current.input.plate == null) current.input.number else 1)
                        putInt("rows", project.rows)
                        putInt("instances", current.input.project.plates
                            .single { it.number == current.input.number }.objects.size)
                    }
                }
                try { current.service!!.send(request) } catch (_: RemoteException) { lost(current) }
            }
            override fun onServiceDisconnected(name: ComponentName?) = lost(current)
        }
        current.link = link
        if (!current.app.bindService(Intent(current.app, SliceService::class.java), link,
                Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)) lost(current)
    }

    private fun receive(current: Job, m: Message) {
        if (job !== current) return
        val text = m.data.getString("text").orEmpty()
        when (m.what) {
            SliceService.PROGRESS -> if (!current.canceling) update(Working(m.arg1, text))
            SliceService.CANCELED -> finish(current, Canceled)
            SliceService.FAILED -> finish(current, if (current.canceling) Canceled else Failed(text.take(600)))
            SliceService.DONE -> finish(current, runCatching {
                val gcode = File(current.directory, "plate.gcode")
                check(gcode.length() in 1024L..MAX_OUTPUT) { "The sliced file is missing or too large." }
                Done(SliceReport.parse(text), gcode, File(current.directory, "plate.paths").takeIf { it.isFile })
            }.getOrElse { Failed(it.message ?: "The slice result could not be read.") })
        }
    }

    private fun lost(current: Job) {
        if (job !== current) return
        finish(current, if (current.canceling) Canceled else
            Failed("The slicer stopped unexpectedly, possibly from low memory. Your project is unchanged."))
    }

    private fun finish(current: Job, result: State) {
        current.link?.let { runCatching { current.app.unbindService(it) } }
        if (result is Done) File(current.directory, "project.3mf").delete()
        else current.directory.deleteRecursively()
        // The result is in place before the job counts as finished.
        state = result
        job = null
        listener?.invoke()
    }

    fun cancel() {
        val current = job ?: return
        if (current.canceling) return
        current.canceling = true
        val service = current.service ?: return finish(current, Canceled)
        update(Working(0, "Canceling"))
        try { service.send(Message.obtain(null, SliceService.CANCEL)) } catch (_: RemoteException) { lost(current) }
    }

    /** Stop work and drop private output, for example when another project opens. */
    fun clear(context: Context) {
        job?.let {
            it.canceling = true
            finish(it, Canceled)
        }
        input = null
        state = null
        root(context.applicationContext).deleteRecursively()
    }

    private fun update(next: State) {
        state = next
        listener?.invoke()
    }
}
