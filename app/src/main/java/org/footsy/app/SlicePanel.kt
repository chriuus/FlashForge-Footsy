package org.footsy.app

import android.app.AlertDialog
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import kotlin.concurrent.thread

/** Slice, progress, cancel and the measured result for the current plate and tool choices. */
internal class SlicePanel(private val host: MainActivity, private val project: Project,
                          private val export: CreatorExport) : LinearLayout(host) {
    private val amber = Color.parseColor("#FFCE89")
    private val option = export.selected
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
        input.plate == option.plate && input.choice == option.choice && input.fits(project) &&
        input.filaments == host.profiles(export)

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
            with(host) { label("Slicing plate ${SliceJobs.input!!.number}", 18, Color.WHITE, true) }
            bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).also {
                it.max = 100
                it.progressTintList = android.content.res.ColorStateList.valueOf(host.mint)
                addView(it, LayoutParams(-1, host.dp(24)))
            }
            line = with(host) { label("", 14) }
            line?.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            with(host) { label("Keep Footsy open. Slicing pauses when you leave the app.", 13) }
            action(R.string.cancel_slice, false) { SliceJobs.cancel() }
            progress(state)
            return
        }
        if (mine) when (state) {
            is SliceJobs.Done -> {
                report(state.report, SliceJobs.input!!, state.check)
                if (state.paths != null) action(R.string.view_layers, true) { host.showLayers() }
                if (state.printable) {
                    send(state, SliceJobs.input!!)
                    save(state, SliceJobs.input!!.number)
                }
            }
            is SliceJobs.Failed -> with(host) { label("Couldn’t slice this plate. " + state.message, 14, amber) }
            SliceJobs.Canceled -> with(host) { label("Slicing canceled. Nothing was saved.", 14) }
            else -> Unit
        } else if (state is SliceJobs.Done && SliceJobs.input?.export === export)
            with(host) { label("The plate, layout, tools or filaments changed since the last slice. Slice again to update it.", 14, amber) }
        action(R.string.slice_plate, !(mine && state is SliceJobs.Done && state.paths != null)) {
            if (option.plate == null && project.plates.size > 1)
                AlertDialog.Builder(context).setTitle("Slice which plate?")
                    .setItems(project.plates.map { "Plate ${it.number}" }.toTypedArray()) { _, i ->
                        start(project.plates[i].number)
                    }.show()
            else start(option.plate ?: project.plates.single().number)
        }
    }

    private fun name(number: Int) = "Footsy-Plate-$number-" +
        java.text.SimpleDateFormat("MMdd-HHmmss", java.util.Locale.US).format(java.util.Date()) + ".gcode"

    private fun uploading(percent: Int) {
        bar?.progress = percent
        val text = if (percent < 100) "Sending to your printer  ·  $percent%" else "Your printer is checking the file"
        if (line?.text?.toString() != text) line?.text = text
    }

    /** Uploading and starting are two steps. The upload never starts a print. */
    private fun send(done: SliceJobs.Done, input: SliceJobs.Input) {
        val sent = done.sent
        val begun = done.begun
        when {
            begun != null -> with(host) { label(begun, 15, if (sent != null && begun == STARTED) mint else amber, true) }
            done.sending != null -> {
                bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).also {
                    it.max = 100
                    it.progressTintList = android.content.res.ColorStateList.valueOf(host.mint)
                    addView(it, LayoutParams(-1, host.dp(24)))
                }
                line = with(host) { label("", 14) }
                uploading(done.sending!!)
            }
            sent == null -> action(R.string.send_printer, true) { host.printer { address -> upload(address, done, input.number) } }
            else -> {
                with(host) { label("On your printer, not started\n${sent.name}", 14, mint) }
                action(R.string.start_print, true) { host.printer { address -> review(address, done, sent, input) } }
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
            result.onSuccess { done.sent = it }.onFailure {
                if (it is StartUnclear) done.begun = it.message else problem("Couldn’t send the file", it)
            }
            SliceJobs.changed()
        }
    }

    /** Look at the printer first, so the question shows what is really loaded. */
    private fun review(address: String, done: SliceJobs.Done, sent: Sent, input: SliceJobs.Input) {
        if (done.asking || done.begun != null) return
        done.asking = true
        val wait = AlertDialog.Builder(context).setMessage("Checking your printer…").setCancelable(false).show()
        SliceJobs.withPrinter(address, { it.requireIdle(); it.requireSame(sent); it.spools() }) { result ->
            done.asking = false
            if (!isAttachedToWindow) return@withPrinter
            wait.dismiss()
            result.onSuccess { read ->
                val spools = host.remember(read)
                val wrong = PrintStart.problems(input, spools)
                if (wrong.isEmpty()) confirm(address, done, sent, input, read, spools)
                else problem("Not ready to print", PrinterProblem(wrong.joinToString("\n")))
                refresh()
            }.onFailure { problem("Not ready to print", it) }
        }
    }

    private fun confirm(address: String, done: SliceJobs.Done, sent: Sent, input: SliceJobs.Input, read: Map<Int, Spool>, spools: Map<Int, Spool>) {
        val clear = android.widget.CheckBox(context).apply { setText(R.string.bed_clear); textSize = 16f }
        val text = "${done.report.time}  ·  %.1f g\n\n".format(done.report.grams) +
            PrintStart.lines(input.choice.used, input.choice.spools, spools).joinToString("\n") +
            "\n\nThe printer heats up and moves as soon as you tap Start print. Stay with it, ready to stop it."
        val body = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(host.dp(24), host.dp(12), host.dp(24), 0)
            done.picture?.let { picture -> addView(android.widget.ImageView(context).apply {
                setImageBitmap(picture)
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                contentDescription = context.getString(R.string.plate_picture)
            }, LayoutParams(-1, host.dp(190)).apply { bottomMargin = host.dp(12) }) }
            addView(android.widget.TextView(context).apply { setText(text); textSize = 16f; setTextColor(Color.WHITE) })
            addView(clear, LayoutParams(-1, -2).apply { topMargin = host.dp(12) })
        }
        val dialog = AlertDialog.Builder(context).setTitle("Start this print?")
            .setView(android.widget.ScrollView(context).apply { addView(body) })
            .setNegativeButton("Not now", null)
            .setPositiveButton(R.string.start_print) { _, _ -> begin(address, done, sent, read) }.show()
        val start = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        start.isEnabled = false
        clear.setOnCheckedChangeListener { _, on -> start.isEnabled = on }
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
                if (done.begun == null) problem("The print did not start", it)
            }
            SliceJobs.changed()
        }
    }

    private fun problem(title: String, why: Throwable) {
        if (!isAttachedToWindow) return
        AlertDialog.Builder(context).setTitle(title)
            .setMessage(if (why is PrinterProblem) why.message else "Something went wrong on this phone. Slice again, then try again.")
            .setPositiveButton("OK", null).show()
    }

    private companion object {
        const val STARTED = "Print started. Stay with it, ready to stop it on the printer or its web page."
    }

    private fun save(done: SliceJobs.Done, number: Int) {
        if (done.saved == null) action(R.string.save_slice, false) {
            val app = context.applicationContext
            val name = name(number)
            it.isEnabled = false
            thread(name = "slice-save") {
                val result = runCatching { Downloads.save(app, name, done.gcode, done.check) }
                post {
                    if (result.isSuccess) { done.saved = name; refresh() }
                    else {
                        it.isEnabled = true
                        AlertDialog.Builder(context).setTitle("Couldn’t save the sliced file")
                            .setMessage("Check the free storage, then try again or slice again.").setPositiveButton("OK", null).show()
                    }
                }
            }
        } else with(host) {
            label("Saved in Downloads/Footsy\n${done.saved}", 14, mint)
        }
    }

    private fun start(number: Int) {
        if (!SliceJobs.working)
            SliceJobs.start(context, SliceJobs.Input(export, project, option.plate, number, option.choice!!, host.profiles(export)))
    }

    private fun progress(state: SliceJobs.Working) {
        bar?.isIndeterminate = state.percent == 0
        bar?.progress = state.percent
        val text = if (state.percent == 0) state.text.ifEmpty { "Starting Orca" } else "${state.percent}%  ·  ${state.text}"
        if (line?.text?.toString() != text) line?.text = text
    }

    private fun action(title: Int, primary: Boolean, run: (Button) -> Unit) {
        addView(Button(context).apply {
            setText(title)
            isAllCaps = false
            background = host.shape(if (primary) host.mint else Color.parseColor("#20373F"), 14)
            setTextColor(if (primary) Color.parseColor("#102329") else Color.WHITE)
            setOnClickListener { run(this) }
        }, LayoutParams(-1, host.dp(52)).apply { setMargins(0, host.dp(8), 0, host.dp(8)) })
    }

    private fun report(r: SliceReport, input: SliceJobs.Input, check: GcodeCheck.Result) = with(host) {
        label("Sliced plate ${input.number}", 18, Color.WHITE, true)
        label("${r.time}  ·  ${r.layers} layers  ·  %.1f g".format(r.grams), 17, mint, true)
        for (use in r.uses) addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(View(context).apply {
                background = shape(Color.parseColor(input.choice.spools[use.row]?.take(7) ?: "#808080"), 7)
            }, dp(26), dp(26))
            label("   Tool ${use.row}    %.1f g".format(use.grams) +
                (if (use.tower >= .05) "  ·  %.1f g tower".format(use.tower) else "") +
                (if (use.support >= .05) "  ·  %.1f g support".format(use.support) else "") +
                "\n   " + (input.filaments[use.row]?.name ?: Filaments.base(input.work.rows[input.choice.blends.keys.first() - 1].material)), 15, Color.WHITE)
        }, LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        if (input.choice.blends.size > input.choice.used.size || input.choice.mixed.isNotEmpty())
            label("${input.choice.blends.size} source colors printed with ${input.choice.used.size} spools" +
                input.choice.mixed.size.let { if (it > 0) ", $it of them mixed" else "" }, 14)
        if (r.toolCommands > 0) label("${r.toolCommands} tool selections" +
            (r.firstRow?.let { "  ·  model starts with Tool $it" } ?: ""), 14)
        if (check.passed) label("Safety check passed  ·  known commands only, inside the build area, safe heat and speed", 14, mint)
        else {
            label("Safety check failed. Don’t print this slice.", 16, amber, true)
            for (p in check.problems) label(p, 14, amber)
        }
        if (r.outside) label("Some paths leave the build area. Don’t print this slice.", 14, amber)
        if (r.collision) label("Orca found paths that collide. Don’t print this slice.", 14, amber)
        for (w in r.warnings) label(w, 14, amber)
        if (r.heatCommands == 0) label("Only Tool 1 prints, so Orca leaves heating to OpenCreator, which takes " +
            "it from the file’s settings. Footsy checked those.", 14, amber)
        label("Sliced by Orca on this phone.", 13)
    }
}
