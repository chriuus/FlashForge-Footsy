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
internal class PrinterWatch(private val mine: MyPrinter, private val changed: () -> Unit, private val spoolsRead: () -> Unit,
                            private val alarm: () -> Unit, private val failed: (String) -> Unit) {
    var status: PrinterStatus? = null
        private set
    /** Why there is no status. */
    var problem: String? = null
        private set
    var picture: Bitmap? = null
        private set
    /** The AI check of the running print. Null when the printer has none. */
    var ai: AiStatus? = null
        private set
    /** What the printer was just told and has not confirmed yet. */
    val order get() = pending
    private var aiAfter = 0L
    private var missed = 0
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
        current = this
        trouble?.let { trouble = null; failed(it) }
        ask(++round)
    }
    fun stop() {
        running = false
        if (current === this) current = null
        round++
        main.removeCallbacksAndMessages(null)
    }
    /** Ask now, for example after the address changed. */
    fun again() {
        if (!running) return
        stop()
        status = null; problem = null; ai = null; aiAfter = 0
        start()
        changed()
    }

    /** Sends one order for the print that is shown. */
    fun tell(what: Order, file: String) {
        val address = mine.address
        if (pending != null || address == null) return
        pending = what
        changed()
        thread(name = "printer-order") {
            val result = runCatching { PrinterLink(address).order(what, file) }
            // Not the handler of this screen, which may be gone or paused when the printer answers.
            Handler(Looper.getMainLooper()).post {
                pending = null
                trouble = result.exceptionOrNull()?.let { (it as? PrinterProblem)?.message ?: "The printer did not answer." }
                current?.let { it.stop(); it.start(); it.changed() }
            }
        }
    }

    private fun ask(turn: Int) {
        val address = mine.address ?: run { status = null; problem = null; return }
        val known = asked
        val wantSpools = !spoolsDone
        val wantAi = android.os.SystemClock.elapsedRealtime() >= aiAfter
        thread(name = "printer-watch") {
            val result = runCatching {
                val link = PrinterLink(address)
                val now = link.status()
                val spools = if (wantSpools) runCatching { link.spools() }.getOrNull() else null
                val about = if (now.file.isNotEmpty() && now.state != PrinterStatus.State.IDLE && now.file != known)
                    runCatching { link.about(now.file) }.getOrNull() else null
                val image = about?.picture?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }
                // Without the plugin, only look for it once a minute.
                Answer(now, spools, about, image, if (wantAi && now.active) runCatching { link.ai() }.getOrNull() else null)
            }
            main.post {
                if (turn != round) return@post
                result.onSuccess { (now, spools, about, image, check) ->
                    status = now
                    problem = null
                    missed = 0
                    if (!now.active) { ai = null; aiAfter = 0 }
                    else if (wantAi) {
                        ai = check
                        aiAfter = if (check == null) android.os.SystemClock.elapsedRealtime() + 60_000 else 0
                    }
                    // Once for each warning, also when the screen was turned in between.
                    if (ai?.raised != true) { if (ai != null || !now.active) warned = null }
                    else if (warned != now.file) { warned = now.file; alarm() }
                    if (now.file != known) { asked = now.file; file = about; picture = image }
                    if (spools != null) { mine.remember(spools); spoolsDone = true; spoolsRead() }
                }.onFailure {
                    // One lost answer is normal on Wi-Fi. Keep what is known and ask again soon.
                    if (status != null && ++missed < 3) {
                        main.postDelayed({ if (turn == round) ask(turn) }, 1500)
                        return@post
                    }
                    status = null
                    problem = (it as? PrinterProblem)?.message ?: "Couldn’t read the printer."
                }
                changed()
                main.postDelayed({ if (turn == round) ask(turn) }, if (status?.active == true) 4000 else 10000)
            }
        }
    }
    private data class Answer(val now: PrinterStatus, val spools: Map<Int, Spool>?, val about: PrintFile?, val image: Bitmap?, val ai: AiStatus?)

    /** Shared, because a turned screen gets a new watch while the printer is still working on an order. */
    private companion object {
        var current: PrinterWatch? = null
        var pending: Order? = null
        var trouble: String? = null
        var warned: String? = null
    }
}
