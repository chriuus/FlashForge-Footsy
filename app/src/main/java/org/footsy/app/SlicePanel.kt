package org.footsy.app

import android.app.Dialog
import android.content.res.ColorStateList
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import kotlin.concurrent.thread

/** The way from the open plate to the print: slice, look, send, start. Only the next step is a big button. */
internal class SlicePanel(private val host: MainActivity, private val project: Project,
                          private val export: CreatorExport) : LinearLayout(host) {
    private val ui = host.ui
    private val look = ui.look
    private val option get() = export.selected
    private var shown: SliceJobs.State? = null
    private var bar: ProgressBar? = null
    private var line: android.widget.TextView? = null

    init {
        orientation = VERTICAL
        refresh()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        SliceJobs.listener = ::refresh
        refresh()
    }
    override fun onDetachedFromWindow() {
        if (SliceJobs.listener == ::refresh) SliceJobs.listener = null
        super.onDetachedFromWindow()
    }

    private fun current(input: SliceJobs.Input?) = input != null && input.export === export &&
        input.fits(option, host.mine.profiles(export)) && input.fits(project)

    fun refresh() {
        val state = SliceJobs.state
        val mine = current(SliceJobs.input)
        val sending = (state as? SliceJobs.Done)?.sending
        if (sending != null && shown === state && bar != null) {
            uploading(sending)
            return
        }
        if (state is SliceJobs.Working && shown is SliceJobs.Working && bar != null) {
            progress(state)
            return
        }
        shown = state
        bar = null
        line = null
        removeAllViews()
        keepScreenOn = state is SliceJobs.Working || sending != null
        host.slicing(state is SliceJobs.Working)
        if (state is SliceJobs.Working) {
            waiting(if (project.plates.size > 1) "Slicing plate ${SliceJobs.input!!.number}" else "Slicing")
            add(ui.text("Keep Footsy open. Slicing pauses when you leave the app.", 13, look.soft), 6)
            add(ui.button(context.getString(R.string.cancel_slice)) { SliceJobs.cancel() }, 10)
            progress(state)
            return
        }
        if (mine) when (state) {
            is SliceJobs.Done -> {
                summary(state, SliceJobs.input!!)
                if (state.printable) send(state, SliceJobs.input!!)
                return
            }
            is SliceJobs.Failed -> add(ui.note("Couldn’t slice this plate. " + state.message, false))
            SliceJobs.Canceled -> add(ui.text("Slicing canceled.", 14, look.soft))
            else -> Unit
        } else if (state is SliceJobs.Done && SliceJobs.input?.export === export)
            add(ui.text("Something changed since the last slice, so slice again.", 14, look.soft))
        if (option.choice == null || export.stale.isNotEmpty()) return
        add(ui.button(context.getString(R.string.slice_plate), Ui.Kind.MAIN) { slice() }, if (childCount > 0) 10 else 0)
    }

    private fun slice() {
        if (option.plate == null && project.plates.size > 1)
            ui.list("Slice which plate?", null, project.plates.map { Ui.Item("Plate ${it.number}") { start(it.number) } })
        else start(option.plate ?: project.plates.single().number)
    }

    private fun waiting(title: String) {
        add(ui.title(title))
        bar = ui.bar().also { add(it, 8, ui.dp(10)) }
        line = ui.text("", 14, look.soft).also { it.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE; add(it, 6) }
    }

    /** Time and filament at a glance. Everything else is one tap away. */
    private fun summary(done: SliceJobs.Done, input: SliceJobs.Input) {
        add(ui.row().apply {
            fill(ui.column().apply {
                addView(ui.text(done.report.time, 26, look.ink, 800).apply { letterSpacing = -.02f; includeFontPadding = false })
                addView(ui.text("%.1f g of filament".format(done.report.grams), 14, look.soft))
            })
            if (done.paths != null) addView(ui.round(R.drawable.ic_layers, context.getString(R.string.view_layers), under = look.well) { host.showLayers() })
            addView(ui.button(context.getString(R.string.slice_details)) { details(done, input) }, LayoutParams(-2, -2).apply { marginStart = ui.dp(8) })
        })
        val news = if (!done.printable) "Don’t print this slice. It did not pass the safety check." else done.report.warnings.firstOrNull()
        news?.let { text -> add(ui.note(text, false).apply { isClickable = true; setOnClickListener { details(done, input) } }, 10) }
    }

    private fun name(number: Int) = "Footsy-Plate-$number-" +
        java.text.SimpleDateFormat("MMdd-HHmmss", java.util.Locale.US).format(java.util.Date()) + ".gcode"

    private fun uploading(percent: Int) {
        bar?.progress = percent
        val text = if (percent < 100) "$percent%" else "Your printer is checking the file"
        if (line?.text?.toString() != text) line?.text = text
    }

    /** Uploading and starting are two steps. The upload never starts a print. */
    private fun send(done: SliceJobs.Done, input: SliceJobs.Input) {
        val sent = done.sent
        val begun = done.begun
        when {
            begun != null -> {
                add(ui.note(begun, sent != null && begun == STARTED), 10)
                add(ui.button(context.getString(R.string.watch_print), icon = R.drawable.ic_printer) { host.goHome() }, 10)
            }
            done.sending != null -> {
                add(View(context), 6, 1)
                waiting("Sending to your printer")
                uploading(done.sending!!)
            }
            sent == null -> add(ui.button(context.getString(R.string.send_printer), Ui.Kind.MAIN) { host.printer { address -> upload(address, done, input.number) } }, 12)
            else -> {
                add(ui.text("On your printer, not started", 14, look.good, 600), 10)
                add(ui.button(context.getString(R.string.start_print), Ui.Kind.MAIN) { host.printer { address -> review(address, done, sent, input) } }, 8)
            }
        }
    }

    private fun upload(address: String, done: SliceJobs.Done, number: Int) {
        if (done.sending != null || done.sent != null || done.begun != null) return
        done.sending = 0
        refresh()
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val name = name(number)
        SliceJobs.withPrinter(address, { link ->
            link.upload(name, done.gcode, done.check.sha) { percent -> main.post { if (done.sending != null) { done.sending = percent; SliceJobs.changed() } } }
        }) { result ->
            done.sending = null
            result.onSuccess {
                done.sent = it
                // Known from the check of every line. Needed to leave out a part while it prints.
                host.mine.remember(PrintParts.Record(it, done.check.parts, done.check.fixed))
            }.onFailure {
                if (it is StartUnclear) done.begun = it.message else problem("Couldn’t send the file", it)
            }
            SliceJobs.changed()
        }
    }

    /** Look at the printer first, so the question shows what is really loaded. */
    private fun review(address: String, done: SliceJobs.Done, sent: Sent, input: SliceJobs.Input) {
        if (done.asking || done.begun != null) return
        done.asking = true
        val wait = ui.wait("Checking your printer")
        SliceJobs.withPrinter(address, { it.requireIdle(); it.requireSame(sent); it.spools() }) { result ->
            done.asking = false
            if (!isAttachedToWindow) return@withPrinter
            wait.dismiss()
            result.onSuccess { read ->
                val spools = host.mine.remember(read)
                val wrong = PrintStart.problems(input, spools)
                if (wrong.isEmpty()) confirm(address, done, sent, input, read, spools)
                else problem("Not ready to print", PrinterProblem(wrong.joinToString("\n")))
                refresh()
            }.onFailure {
                // Offer to send it again when the printer no longer has the same file.
                if (it is FileGone) { done.sent = null; SliceJobs.changed() }
                problem("Not ready to print", it)
            }
        }
    }

    private fun confirm(address: String, done: SliceJobs.Done, sent: Sent, input: SliceJobs.Input, read: Map<Int, Spool>, spools: Map<Int, Spool>) {
        ui.sheet("Start this print?") { close ->
            add(ui.row().apply {
                done.picture?.let { picture -> addView(ImageView(context).apply {
                    setImageBitmap(picture)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    background = ui.shape(look.well, 20)
                    setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8))
                    contentDescription = context.getString(R.string.plate_picture)
                }, LayoutParams(ui.dp(132), ui.dp(132)).apply { marginEnd = ui.dp(16) }) }
                fill(ui.column().apply {
                    addView(ui.text(done.report.time, 24, look.ink, 800))
                    addView(ui.text("%.1f g of filament".format(done.report.grams), 15, look.soft))
                })
            })
            val lines = PrintStart.lines(input.choice.used, input.choice.spools, spools)
            PrintStart.order(input.choice.used, spools).zip(lines).forEachIndexed { i, (tool, text) -> add(ui.row().apply {
                addView(ui.dot(spools[tool]?.hex))
                fill(ui.text(text, 15), 12)
            }, if (i == 0) 16 else 8) }
            val start = ui.button(context.getString(R.string.start_print), Ui.Kind.MAIN) { close(); begin(address, done, sent, read) }
            ui.enable(start, false)
            add(android.widget.CheckBox(context).apply {
                setText(R.string.bed_clear)
                textSize = 16f
                setTextColor(look.ink)
                buttonTintList = ColorStateList.valueOf(look.accent)
                minHeight = ui.dp(52)
                setPadding(ui.dp(8), 0, 0, 0)
                setOnCheckedChangeListener { _, on -> ui.enable(start, on) }
            }, 14)
            add(ui.text("The printer heats up and moves as soon as you tap Start print. Stay with it, ready to stop it.", 14, look.soft), 4)
            add(start, 14)
            add(ui.button("Not now", Ui.Kind.PLAIN) { close() }, 4)
        }
    }

    private fun begin(address: String, done: SliceJobs.Done, sent: Sent, read: Map<Int, Spool>) {
        if (done.asking || done.begun != null) return
        done.asking = true
        done.begun = "Starting the print…"
        refresh()
        SliceJobs.withPrinter(address, { link ->
            if (link.spools() != read) throw PrinterProblem("The spools on the printer changed. Check them and tap Start print again.")
            link.start(sent)
        }) { result ->
            done.asking = false
            result.onSuccess { done.begun = STARTED }.onFailure {
                // Only a start that certainly did not happen may be tried again.
                done.begun = if (it is PrinterProblem && it !is StartUnclear) null else it.message ?: "Look at the printer. The print may be running."
                if (it is FileGone) done.sent = null
                if (done.begun == null) problem("The print did not start", PrinterProblem((it as PrinterProblem).message.orEmpty() +
                    if (it is FileGone) "" else "\n\nNothing was started. You can tap Start print again."))
            }
            SliceJobs.changed()
        }
    }

    private fun problem(title: String, why: Throwable) {
        if (!isAttachedToWindow) return
        ui.tell(title, if (why is PrinterProblem) why.message.orEmpty() else "Something went wrong on this phone. Slice again, then try again.")
    }

    private companion object {
        const val STARTED = "Print started. Stay with it, ready to stop it on the printer or its web page."
    }

    private fun save(done: SliceJobs.Done, number: Int, close: () -> Unit) {
        val app = context.applicationContext
        val name = name(number)
        thread(name = "slice-save") {
            val result = runCatching { Downloads.save(app, name, done.gcode, done.check) }
            post {
                close()
                if (result.isSuccess) { done.saved = name; ui.tell("Sliced file saved", "Downloads/Footsy/$name") }
                else ui.tell("Couldn’t save the sliced file", "Check the free storage, then try again or slice again.")
            }
        }
    }

    private fun start(number: Int) {
        if (!SliceJobs.working)
            SliceJobs.start(context, SliceJobs.Input(export, project, option.plate, number, option.choice!!, host.mine.profiles(export)))
    }

    private fun progress(state: SliceJobs.Working) {
        bar?.isIndeterminate = state.percent == 0
        bar?.progress = state.percent
        val text = if (state.percent == 0) state.text.ifEmpty { "Starting Orca" } else "${state.percent}%  ·  ${state.text}"
        if (line?.text?.toString() != text) line?.text = text
    }

    /** Everything that is known about the slice. */
    internal fun details(done: SliceJobs.Done, input: SliceJobs.Input): Dialog = ui.sheet("Slice details") { close ->
        val r = done.report
        val check = done.check
        if (check.passed) add(ui.note("Safety check passed. Known commands only, inside the build area, safe heat and speed.", true))
        else add(ui.note((listOf("Safety check failed. Don’t print this slice.") + check.problems).joinToString("\n"), false))
        if (r.outside) add(ui.note("Some paths leave the build area. Don’t print this slice.", false), 8)
        if (r.collision) add(ui.note("Orca found paths that collide. Don’t print this slice.", false), 8)
        for (w in r.warnings) add(ui.note(w, false), 8)
        add(ui.text("${r.time}  ·  ${r.layers} layers  ·  %.1f g".format(r.grams), 17, look.ink, 700), 16)
        val mine = host.mine
        for (use in r.uses.sortedBy { mine.heads[it.row] }) add(ui.row().apply {
            addView(ui.dot(input.choice.spools[use.row]))
            fill(ui.column().apply {
                addView(ui.text("${mine.name(use.row)}   %.1f g".format(use.grams), 16, look.ink, 600))
                addView(ui.text(listOfNotNull(input.filaments[use.row]?.name ?: Filaments.base(input.work.rows[input.choice.blends.keys.first() - 1].material),
                    if (use.tower >= .05) "%.1f g tower".format(use.tower) else null,
                    if (use.support >= .05) "%.1f g support".format(use.support) else null).joinToString("  ·  "), 13, look.soft))
            }, 12)
        }, 10)
        val facts = listOfNotNull(
            if (input.choice.blends.size > input.choice.used.size || input.choice.mixed.isNotEmpty())
                "${input.choice.blends.size} colors printed with ${input.choice.used.size} spools" +
                    input.choice.mixed.size.let { if (it > 0) ", $it of them mixed" else "" } + "." else null,
            if (r.toolCommands > 0) "${r.toolCommands} tool selections" + (r.firstRow?.let { ", the model starts with ${mine.name(it)}" } ?: "") + "." else null,
            if (r.nested) "Some parts sit very near or inside each other. Orca compared the printed paths of every layer and found no collision." else null,
            if (r.heatCommands == 0) "Only one tool prints, so OpenCreator takes the heating from the file’s settings. Footsy checked those." else null,
            done.sent?.let { "On your printer as ${it.name}." },
            done.saved?.let { "Saved as Downloads/Footsy/$it." },
            "Sliced by Orca on this phone.")
        add(ui.text(facts.joinToString("\n"), 14, look.soft), 14)
        if (done.printable && done.saved == null) add(ui.button(context.getString(R.string.save_slice), icon = R.drawable.ic_open) { it.isEnabled = false; save(done, input.number, close) }, 16)
    }
}
