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
    class Input(val export: CreatorExport, val project: Project, private val asked: Int?, val number: Int,
                private val chosen: ToolChoice, profiles: Map<Int, Filaments.Profile> = emptyMap(),
                val extras: Extras = Extras()) {
        /** A slice is one plate. Picked from all plates, it still only needs the colors and tools of that plate. */
        private val own = if (asked != null || project.plates.size < 2) null else export.options.firstOrNull { it.plate == number }
            ?.slots?.map { it.id }?.takeIf { it.isNotEmpty() && chosen.blends.keys.containsAll(it) }
        val plate = if (own != null) number else asked
        val choice = if (own != null) chosen.copy(blends = chosen.blends.filterKeys { it in own }) else chosen
        val filaments = profiles.filterKeys { it in choice.used }
        /** Nothing was chosen differently since. */
        fun fits(option: CreatorExport.Option, now: Map<Int, Filaments.Profile>, extras: Extras) =
            asked == option.plate && chosen == option.choice && filaments == now.filterKeys { it in choice.used } && this.extras == extras
        /** The layout when the job began. Later edits do not reach it. */
        val work = project.frozen()
        /** The same models in the same places as now. */
        fun fits(now: Project) = now.plates.zip(work.plates).all { (a, b) ->
            (plate != null && a.number != plate) || a.arrangement() == b.arrangement() }
    }

    sealed interface State
    data class Working(val percent: Int, val text: String) : State
    /** [paths] is missing when the engine could not write a layer preview. */
    data class Done(val report: SliceReport, val gcode: File, val paths: File?, val check: GcodeCheck.Result,
                    /** The plate as it will print. The same picture is inside the file, unless it did not fit. */
                    val picture: android.graphics.Bitmap? = null) : State {
        /** Nothing found by Orca or by Footsy speaks against printing this file. */
        val printable get() = check.passed && !report.outside && !report.collision
        /** Where the user saved this slice, once they did. */
        var saved: String? = null
        /** The upload of exactly this file, and what became of it. Main thread only, like the rest. */
        var sent: Sent? = null
        var sending: Int? = null
        var asking = false
        /** Text about a start that was sent. After that Footsy offers no second one. */
        var begun: String? = null
    }
    data class Failed(val message: String) : State
    object Canceled : State

    private const val HEADROOM = 1L shl 30
    private const val MAX_OUTPUT = 512L shl 20
    private class Job(val app: Context, val input: Input, val directory: File) {
        var link: ServiceConnection? = null
        var service: Messenger? = null
        var canceling = false
        fun release() {
            link?.let { runCatching { app.unbindService(it) } }
            link = null
            service = null
        }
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
                val result = input.export.convert(app, input.work, input.choice, input.plate, current.directory, input.filaments, input.extras)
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
                if (job !== current || current.link !== this) return
                current.service = Messenger(binder)
                val request = Message.obtain(null, SliceService.START).apply {
                    replyTo = replies
                    data = Bundle().apply {
                        putString("directory", current.directory.path)
                        // A single-plate copy is always plate 1 inside its own file.
                        putInt("plate", if (current.input.plate == null) current.input.number else 1)
                        putInt("rows", project.rows)
                        putInt("instances", current.input.work.plates
                            .single { it.number == current.input.number }.printing.size)
                    }
                }
                try { current.service!!.send(request) } catch (_: RemoteException) { lost(current) }
            }
            override fun onServiceDisconnected(name: ComponentName?) { if (current.link === this) lost(current) }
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
            SliceService.DONE -> verify(current, text)
        }
    }

    /** Orca is finished, so its process can go. Every sliced file is checked before anyone sees it as done. */
    private fun verify(current: Job, text: String) {
        current.release()
        update(Working(100, "Checking the sliced file"))
        thread(name = "slice-check") {
            val result = runCatching {
                val gcode = File(current.directory, "plate.gcode")
                check(gcode.length() in 1024L..MAX_OUTPUT) { "The sliced file is missing or too large." }
                val input = current.input
                val tools = input.choice.used.map { it - 1 }.toSet()
                val family = input.work.rows[input.choice.blends.keys.first() - 1].material
                fun check(file: File) = GcodeCheck.run(file, tools, family, input.work.sublayers)
                val picture = runCatching {
                    val rows = input.work.rows
                    PlatePicture.draw(input.work, input.work.plates.single { it.number == input.number },
                        rows.map { it.copy(hex = input.choice.printed(it, rows).hex) })
                }.getOrNull()
                val pictured = File(current.directory, "plate-pictured.gcode")
                // A picture is a nicety. If the file with it does not pass, the plain file decides.
                val best = picture?.let { runCatching { if (pictured.parentFile!!.usableSpace > gcode.length() * 2 &&
                    PlatePicture.insert(gcode, pictured, PlatePicture.comments(it))) check(pictured) else null }.getOrNull() }?.takeIf { it.passed }
                val file = if (best != null) pictured else gcode
                (if (best != null) gcode else pictured).delete()
                Done(SliceReport.parse(text), file, File(current.directory, "plate.paths").takeIf { it.isFile },
                    best ?: check(gcode), picture?.let { PlatePicture.fit(it, 480, 480) })
            }.getOrElse { Failed(it.message ?: "The slice result could not be read.") }
            Handler(Looper.getMainLooper()).post {
                if (job === current) finish(current, if (current.canceling) Canceled else result)
            }
        }
    }

    private fun lost(current: Job) {
        if (job !== current) return
        finish(current, if (current.canceling) Canceled else
            Failed("The slicer stopped unexpectedly, possibly from low memory. Your project is unchanged."))
    }

    private fun finish(current: Job, result: State) {
        current.release()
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

    /** Work with the printer for a finished slice. It outlives the screen, and its result returns on the main thread. */
    fun <T> withPrinter(address: String, work: (PrinterLink) -> T, done: (Result<T>) -> Unit) {
        thread(name = "printer-send") {
            val result = runCatching { work(PrinterLink(address)) }
            Handler(Looper.getMainLooper()).post { done(result) }
        }
    }
    fun changed() { listener?.invoke() }

    private fun update(next: State) {
        state = next
        listener?.invoke()
    }
}
