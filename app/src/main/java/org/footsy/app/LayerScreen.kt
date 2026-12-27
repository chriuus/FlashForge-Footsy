package org.footsy.app

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import java.io.File
import kotlin.concurrent.thread

/** Orca's sliced paths, layer by layer. Shows the file as sliced and never changes it. */
@SuppressLint("ViewConstructor")
internal class LayerScreen(private val host: MainActivity, project: Project, private val input: SliceJobs.Input,
                           file: File, close: () -> Unit) : LinearLayout(host) {
    private val amber = Color.parseColor("#FFCE89")
    private val panel = Color.parseColor("#20373F")
    private val toolColors = IntArray(4) { i ->
        input.choice.leads[i + 1]?.let { Color.parseColor(project.rows[it - 1].hex.take(7)) and 0xFFFFFF } ?: 0x808080
    }
    val view = LayerView(host, toolColors)
    private var paths: LayerPaths? = null
    private val title = TextView(host).apply { textSize = 21f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD) }
    private val height = TextView(host).apply { textSize = 15f; setTextColor(host.mint) }
    private val legend = TextView(host).apply { textSize = 14f; setTextColor(Color.WHITE); minLines = 2 }
    private val note = TextView(host).apply { textSize = 12f; setTextColor(Color.parseColor("#B4C9CB")) }
    private val slider = SeekBar(host)
    private val controls = mutableListOf<Button>()

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.parseColor("#0E1B20"))
        setOnApplyWindowInsetsListener { v, i ->
            @Suppress("DEPRECATION")
            v.setPadding(host.dp(16) + i.systemWindowInsetLeft, i.systemWindowInsetTop + host.dp(8),
                host.dp(16) + i.systemWindowInsetRight, i.systemWindowInsetBottom + host.dp(12))
            i
        }
        title.text = context.getString(R.string.layers_title, input.number)
        addView(title)
        addView(height)
        val stage = FrameLayout(host)
        val busy = host.loading(R.string.loading_layers)
        stage.addView(view, -1, -1)
        stage.addView(busy, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        addView(stage, LayoutParams(-1, 0, 1f))
        legend.setPadding(0, host.dp(6), 0, 0)
        addView(legend)
        slider.contentDescription = context.getString(R.string.layer_slider)
        addView(slider, -1, host.dp(44))
        val top = row()
        val model = button(top, R.string.layers_model)
        val single = button(top, R.string.layers_single)
        val less = button(top, R.string.layer_less)
        val more = button(top, R.string.layer_more)
        less.contentDescription = context.getString(R.string.layer_below)
        more.contentDescription = context.getString(R.string.layer_above)
        val bottom = row()
        val tools = button(bottom, R.string.layers_colors)
        val types = button(bottom, R.string.layers_types)
        button(bottom, R.string.layers_done).setOnClickListener { close() }
        note.setPadding(0, host.dp(6), 0, 0)
        addView(note)
        fun refresh() {
            active(model, !view.flat); active(single, view.flat)
            active(tools, !view.roles); active(types, view.roles)
            describe()
        }
        model.setOnClickListener { view.flat = false; refresh() }
        single.setOnClickListener { view.flat = true; refresh() }
        tools.setOnClickListener { view.roles = false; refresh() }
        types.setOnClickListener { view.roles = true; refresh() }
        less.setOnClickListener { slider.progress-- }
        more.setOnClickListener { slider.progress++ }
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
                    legend.setTextColor(amber)
                    legend.setText(R.string.layers_failed)
                }
            }
        }
    }

    private fun row() = LinearLayout(host).also { addView(it, -1, -2) }

    private fun button(row: LinearLayout, text: Int) = Button(host).apply {
        setText(text)
        isAllCaps = false
        textSize = 14f
        setPadding(host.dp(3), 0, host.dp(3), 0)
        active(this, false)
        row.addView(this, LayoutParams(0, host.dp(48), 1f).apply { setMargins(host.dp(2), host.dp(2), host.dp(2), host.dp(2)) })
        if (text != R.string.layers_done) controls.add(this)
    }

    private fun active(b: Button, on: Boolean) {
        b.background = host.shape(if (on) host.mint else panel, 12)
        b.setTextColor(if (on) Color.parseColor("#0E1B20") else Color.WHITE)
        b.isSelected = on
    }

    private fun ready(on: Boolean) { (controls + slider).forEach { it.isEnabled = on } }

    private fun describe() {
        val p = paths ?: return
        val layer = slider.progress
        height.text = context.getString(R.string.layer_height, layer + 1, p.layers, p.height(layer))
        val text = SpannableStringBuilder()
        fun chip(color: Int, name: String) {
            if (text.isNotEmpty()) text.append("     ")
            text.append("⬤", ForegroundColorSpan(color or 0xFF000000.toInt()), 0).append(" ").append(name.replace(' ', '\u00A0'))
        }
        if (view.roles) p.roles(layer).mapNotNull { LayerPaths.ROLES[it] }.distinct().forEach { chip(it.second, it.first) }
        else (if (view.flat) p.rows(layer) else (0..layer).flatMap(p::rows).distinct().sorted()).forEach { chip(toolColors.getOrElse(it - 1) { 0x808080 }, "Tool $it") }
        legend.text = text
    }
}
