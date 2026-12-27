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
        if (state is SliceJobs.Working && shown is SliceJobs.Working && bar != null) {
            progress(state)
            return
        }
        shown = state
        bar = null
        line = null
        removeAllViews()
        keepScreenOn = state is SliceJobs.Working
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
                if (state.printable) save(state, SliceJobs.input!!.number)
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

    private fun save(done: SliceJobs.Done, number: Int) {
        if (done.saved == null) action(R.string.save_slice, false) {
            val app = context.applicationContext
            val name = "Footsy-Plate-$number-" + java.text.SimpleDateFormat("MMdd-HHmmss", java.util.Locale.US).format(java.util.Date()) + ".gcode"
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
            label("Upload it on your printer’s web page and start it there. Stay with the first prints, ready to stop them.", 14)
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
        label("Sliced by Orca on this phone. Footsy can’t send files to the printer yet.", 13)
    }
}
