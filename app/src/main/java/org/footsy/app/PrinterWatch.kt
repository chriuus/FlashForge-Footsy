package org.footsy.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import kotlin.concurrent.thread

/** What the printer is doing. Every value comes from a status request. */
internal data class PrinterStatus(val state: State, val file: String = "", val progress: Double = 0.0, val elapsed: Double = 0.0,
                                  val layer: Int? = null, val layers: Int? = null, val nozzles: List<Heat> = emptyList(),
                                  val bed: Heat? = null, val message: String = "") {
    enum class State { IDLE, PRINTING, PAUSED, FINISHED, CANCELED, FAILED, NOT_READY }
    data class Heat(val now: Double, val target: Double)
    val active get() = state == State.PRINTING || state == State.PAUSED
}

/** What the printer knows about a file: Orca's time estimate and the picture inside it. */
internal data class PrintFile(val name: String, val estimate: Double?, val picture: ByteArray?)

/**
 * Follows the printer while Footsy is on the screen. It only asks for status, one question at a time,
 * and stops as soon as the app is left. Main thread only.
 */
internal class PrinterWatch(private val mine: MyPrinter, private val changed: () -> Unit, private val spoolsRead: () -> Unit) {
    var status: PrinterStatus? = null
        private set
    /** Why there is no status. */
    var problem: String? = null
        private set
    var picture: Bitmap? = null
        private set
    /** Seconds left, estimated from the progress. */
    val left: Double? get() = status?.takeIf { it.active }?.let { s ->
        file?.takeIf { it.name == s.file }?.estimate?.let { (it * (1 - s.progress)).coerceAtLeast(0.0) } }
    private var file: PrintFile? = null
    private var asked = ""
    private var spoolsDone = false
    private var round = 0
    private var running = false
    private val main = Handler(Looper.getMainLooper())

    fun start() {
        if (running) return
        running = true
        spoolsDone = false
        ask(++round)
    }
    fun stop() {
        running = false
        round++
        main.removeCallbacksAndMessages(null)
    }
    /** Ask now, for example after the address changed. */
    fun again() {
        if (!running) return
        stop()
        status = null; problem = null
        start()
        changed()
    }

    private fun ask(turn: Int) {
        val address = mine.address ?: run { status = null; problem = null; return }
        val known = asked
        val wantSpools = !spoolsDone
        thread(name = "printer-watch") {
            val result = runCatching {
                val link = PrinterLink(address)
                val now = link.status()
                val spools = if (wantSpools) runCatching { link.spools() }.getOrNull() else null
                val about = if (now.file.isNotEmpty() && now.state != PrinterStatus.State.IDLE && now.file != known)
                    runCatching { link.about(now.file) }.getOrNull() else null
                val image = about?.picture?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }
                Answer(now, spools, about, image)
            }
            main.post {
                if (turn != round) return@post
                result.onSuccess { (now, spools, about, image) ->
                    status = now
                    problem = null
                    if (now.file != known) { asked = now.file; file = about; picture = image }
                    if (spools != null) { mine.remember(spools); spoolsDone = true; spoolsRead() }
                }.onFailure {
                    status = null
                    problem = (it as? PrinterProblem)?.message ?: "Couldn’t read the printer."
                }
                changed()
                main.postDelayed({ if (turn == round) ask(turn) }, if (status?.active == true) 4000 else 10000)
            }
        }
    }
    private data class Answer(val now: PrinterStatus, val spools: Map<Int, Spool>?, val about: PrintFile?, val image: Bitmap?)
}
