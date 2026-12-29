package org.footsy.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import kotlin.concurrent.thread

/** What the printer is doing. Every value comes from a status request. */
internal data class PrinterStatus(val state: State, val file: String = "", val progress: Double = 0.0, val elapsed: Double = 0.0,
                                  val layer: Int? = null, val layers: Int? = null, val nozzles: List<Heat> = emptyList(),
                                  val bed: Heat? = null, val message: String = "",
                                  /** Percent of the sliced speed. */
                                  val speed: Int? = null,
                                  /** Whether the chamber light is on. Null when there is none. */
                                  val light: Boolean? = null,
                                  /** Percent of the sliced amount of filament. */
                                  val flow: Int? = null,
                                  /** The toolhead in use, 1 to 4. */
                                  val head: Int? = null,
                                  /** The part cooling fan comes first when there is one. */
                                  val fans: List<Fan> = emptyList(),
                                  /** The print is paused because this filament ran out. */
                                  val runout: Runout? = null) {
    enum class State { IDLE, PRINTING, PAUSED, FINISHED, CANCELED, FAILED, NOT_READY }
    /** [head] is the toolhead, 1 to 4, or 0 for the bed. */
    data class Heat(val now: Double, val target: Double, val head: Int = 0)
    data class Fan(val name: String, val percent: Int, val turns: Int?, val part: Boolean = false)
    val fan get() = fans.firstOrNull { it.part }
    val active get() = state == State.PRINTING || state == State.PAUSED
    /** Seconds left, from Orca's [estimate] for the whole print. */
    fun left(estimate: Double?) = estimate?.let { (it * (1 - progress) * 100 / (speed ?: 100).coerceAtLeast(1)).coerceAtLeast(0.0) }
    /** The first layer has begun. A file from another slicer may not count its layers. */
    val under get() = layer?.let { it >= 1 } ?: (elapsed > 0)
}

/** What the printer knows about a file: Orca's time estimate, the picture inside it and its material, if there is only one. */
internal data class PrintFile(val name: String, val estimate: Double?, val picture: ByteArray?, val material: String? = null)

/**
 * Follows the printer while Footsy is on the screen. It only asks for status, one question at a time,
 * and stops as soon as the app is left. Main thread only.
 */
internal class PrinterWatch(private val mine: MyPrinter, private val changed: () -> Unit, private val spoolsRead: () -> Unit,
                            private val alarm: () -> Unit, private val failed: (String) -> Unit) {
    var status: PrinterStatus? = null
        private set
    /** The status is from after Footsy came back to the screen, not from before. */
    var fresh = false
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
    /** The speed, the light or something like it is being changed. */
    val changing get() = busy
    /** What the printer does after filament ran out, in words. Null when Footsy did not just ask for it. */
    val refilling get() = refill
    /** What the running print was sliced for. */
    val material get() = file?.takeIf { it.name == status?.file }?.material
    private var aiAfter = 0L
    private var missed = 0
    /** Seconds left, estimated from the progress and the speed it runs at now. */
    val left: Double? get() = status?.takeIf { it.active }?.let { s ->
        s.left(file?.takeIf { it.name == s.file }?.estimate) }
    private var file: PrintFile? = null
    private var asked = ""
    private var spoolsAfter = 0L
    private var round = 0
    private var running = false
    private val main = Handler(Looper.getMainLooper())

    fun start() {
        if (running) return
        running = true
        fresh = false
        spoolsAfter = 0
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
        if (pending != null || busy || mine.address == null) return
        pending = what
        send { it.order(what, file) }
    }
    fun speed(percent: Int, file: String) = change { it.speed(percent, file) }
    fun light(on: Boolean) = change { it.light(on) }
    fun flow(percent: Int, file: String) = change { it.flow(percent, file) }
    /** [file] is the running print, or null when the printer is free. The same goes for [fan]. */
    fun heat(head: Int?, celsius: Int, file: String?) = change { it.heat(head, celsius, file) }
    fun fan(percent: Int, file: String?) = change { it.fan(percent, file) }
    /** Goes on after the filament on [out] ran out, with new filament there or with the tool [to]. */
    fun refill(out: Int, to: Int?, file: String) {
        if (pending != null || busy || mine.address == null) return
        refill = if (to == null) "Loading Tool $out" else "Switching to Tool $to"
        change { it.refill(out, to, file) }
    }
    private fun change(work: (PrinterLink) -> Unit) {
        if (pending != null || busy || mine.address == null) return
        busy = true
        send(work)
    }

    private fun send(work: (PrinterLink) -> Unit) {
        val address = mine.address ?: return
        changed()
        thread(name = "printer-order") {
            val result = runCatching { work(PrinterLink(address)) }
            // Not the handler of this screen, which may be gone or paused when the printer answers.
            Handler(Looper.getMainLooper()).post {
                pending = null
                busy = false
                refill = null
                trouble = result.exceptionOrNull()?.let { (it as? PrinterProblem)?.message ?: "The printer did not answer." }
                current?.let { it.stop(); it.start(); it.changed() }
            }
        }
    }

    private fun ask(turn: Int) {
        val address = mine.address ?: run { status = null; problem = null; return }
        val known = asked
        val wantSpools = android.os.SystemClock.elapsedRealtime() >= spoolsAfter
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
                    fresh = true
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
                    // Spools change while the app is open, for example when a model needs another material.
                    if (spools != null) {
                        spoolsAfter = android.os.SystemClock.elapsedRealtime() + 9000
                        if (mine.notice(spools)) spoolsRead()
                    }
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
        var busy = false
        var refill: String? = null
        var trouble: String? = null
        var warned: String? = null
    }
}
