package org.footsy.app

import android.annotation.SuppressLint
import android.graphics.Color
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import java.io.File
import kotlin.concurrent.thread

/** Orca's sliced paths, layer by layer. Shows the file as sliced and never changes it. */
@SuppressLint("ViewConstructor")
internal class LayerScreen(private val host: MainActivity, private val input: SliceJobs.Input,
                           file: File, close: () -> Unit) : LinearLayout(host) {
    private val ui = host.ui
    private val look = ui.look
    private val toolColors = IntArray(4) { i ->
        input.choice.spools[i + 1]?.let { Color.parseColor(it.take(7)) and 0xFFFFFF } ?: 0x808080
    }
    val view = LayerView(host, toolColors)
    private var paths: LayerPaths? = null
    private val level = ui.text("", 18, look.ink, 700)
    private val legend = ui.text("", 14, look.ink).apply { minLines = 2 }
    private val note = ui.text("", 13, look.soft)
    private val slider = SeekBar(host)
    private val controls = mutableListOf<View>()
    private val body = ui.column()
    private val kinds = LinearLayout(host)

    init {
        val wide = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        orientation = if (wide) HORIZONTAL else VERTICAL
        setBackgroundColor(look.surface)
        val stage = FrameLayout(host)
        val busy = ui.busy(context.getString(R.string.loading_layers))
        val top = ui.row().apply { addView(ui.round(R.drawable.ic_back, "Back to the model") { close() }) }
        stage.addView(view, -1, -1)
        stage.at(busy, Gravity.CENTER)
        stage.at(top, Gravity.TOP or Gravity.START)
        if (wide) {
            addView(stage, LayoutParams(0, -1, 1f))
            addView(android.widget.ScrollView(host).apply { addView(body) }, LayoutParams(minOf(ui.dp(400), resources.displayMetrics.widthPixels / 2), -1))
        } else {
            addView(stage, LayoutParams(-1, 0, 1f))
            body.background = ui.rising(look.surface, 26)
            addView(body, LayoutParams(-1, -2).apply { topMargin = -ui.dp(26) })
        }
        setOnApplyWindowInsetsListener { v, i ->
            @Suppress("DEPRECATION")
            val inset = i.systemWindowInsetTop
            @Suppress("DEPRECATION")
            v.setPadding(i.systemWindowInsetLeft, 0, i.systemWindowInsetRight, i.systemWindowInsetBottom)
            top.setPadding(ui.dp(14), inset + ui.dp(10), 0, 0)
            body.setPadding(ui.dp(20), ui.dp(16) + if (wide) inset else 0, ui.dp(20), ui.dp(16))
            i
        }
        val less = ui.round(R.drawable.ic_down, context.getString(R.string.layer_below), under = look.well) { slider.progress-- }
        val more = ui.round(R.drawable.ic_down, context.getString(R.string.layer_above), under = look.well) { slider.progress++ }.apply { rotation = 180f }
        controls.addAll(listOf(less, more))
        body.add(ui.row().apply { fill(level); addView(less); addView(more, LayoutParams(ui.dp(48), ui.dp(48)).apply { marginStart = ui.dp(8) }) })
        slider.contentDescription = context.getString(R.string.layer_slider)
        slider.progressTintList = android.content.res.ColorStateList.valueOf(look.accent)
        slider.thumbTintList = slider.progressTintList
        body.add(slider, 4, ui.dp(44))
        body.add(kinds, 4)
        body.add(legend, 14)
        body.add(note, 6)
        fun refresh() {
            fun pick(first: Int, second: Int, on: Boolean, set: (Boolean) -> Unit) = ui.choices(listOf(
                Triple(context.getString(first), null) { set(false); refresh() }, Triple(context.getString(second), null) { set(true); refresh() }), if (on) 1 else 0)
            kinds.removeAllViews()
            kinds.fill(pick(R.string.layers_model, R.string.layers_single, view.flat) { view.flat = it })
            kinds.fill(pick(R.string.layers_colors, R.string.layers_types, view.roles) { view.roles = it }, 10)
            describe()
        }
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, progress: Int, user: Boolean) {
                view.layer = progress
                describe()
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        refresh()
        ready(false)
        thread(name = "layers") {
            val loaded = runCatching { LayerPaths.open(file).let { it to it.shell() } }
            host.runOnUiThread {
                if (host.isDestroyed) return@runOnUiThread
                loaded.onSuccess { (read, shell) ->
                    paths = read
                    note.setText(if (shell.skipped) R.string.layers_skipped else R.string.layers_note)
                    slider.max = read.layers - 1
                    view.show(read, shell) { stage.removeView(busy) }
                    slider.progress = read.layers - 1
                    ready(true)
                    describe()
                }.onFailure {
                    stage.removeView(busy)
                    legend.setTextColor(look.warn)
                    legend.setText(R.string.layers_failed)
                }
            }
        }
    }

    private fun ready(on: Boolean) {
        (controls + slider).forEach { ui.enable(it, on) }
        kinds.visibility = if (on) VISIBLE else INVISIBLE
    }

    private fun describe() {
        val p = paths ?: return
        val layer = slider.progress
        level.text = context.getString(R.string.layer_height, layer + 1, p.layers, p.height(layer))
        val text = SpannableStringBuilder()
        fun chip(color: Int, name: String) {
            if (text.isNotEmpty()) text.append("     ")
            text.append("⬤", ForegroundColorSpan(color or 0xFF000000.toInt()), 0).append(" ").append(name.replace(' ', '\u00A0'))
        }
        if (view.roles) p.roles(layer).mapNotNull { LayerPaths.ROLES[it] }.distinct().forEach { chip(it.second, it.first) }
        else (if (view.flat) p.rows(layer) else (0..layer).flatMap(p::rows).distinct()).sortedBy { host.mine.heads[it] }.forEach { chip(toolColors.getOrElse(it - 1) { 0x808080 }, host.mine.name(it)) }
        legend.text = text
    }
}
