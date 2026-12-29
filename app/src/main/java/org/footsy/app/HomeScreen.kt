package org.footsy.app

import android.annotation.SuppressLint
import android.graphics.BitmapFactory
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import org.footsy.app.PrinterStatus.State
import kotlin.math.roundToInt

/** The printer, the way to open a model, and the models opened before. */
@SuppressLint("ViewConstructor")
internal class HomeScreen(private val host: MainActivity) : ScrollView(host) {
    private val ui = host.ui
    private val look = ui.look
    private val printer = ui.card()
    /** The card is built anew with every look at the printer. The video between these two stays, or it would start over each time. */
    private val above = ui.column()
    private val below = ui.column()
    private val recent = ui.column()
    private var shown: Any? = null
    private val player = CameraPlayer(host, false)
    private val live = FrameLayout(host).apply {
        background = ui.shape(look.well, 18)
        clipToOutline = true
        visibility = View.GONE // Until there is a picture.
        contentDescription = "Camera. Open it full screen"
        addView(player, FrameLayout.LayoutParams(-1, -2))
        player.controls.at(ui.round(R.drawable.ic_expand, "Full screen") { host.showCamera() }, Gravity.BOTTOM or Gravity.END, ui.dp(44))
        setOnClickListener { host.showCamera() }
    }

    init {
        setBackgroundColor(look.ground)
        isFillViewport = true
        clipToPadding = false
        setOnApplyWindowInsetsListener { v, i ->
            @Suppress("DEPRECATION")
            v.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom)
            i
        }
        val page = ui.column().apply { setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(24)) }
        page.add(ui.row().apply {
            addView(ImageView(host).apply {
                setImageResource(R.mipmap.icon)
            }, ui.dp(44), ui.dp(44))
            fill(ui.text("Footsy", 28, look.ink, 800).apply { setPadding(ui.dp(12), 0, 0, 0); letterSpacing = -.02f })
            addView(ui.round(R.drawable.ic_settings, "Settings and help") { host.more.menu() }, ui.dp(48), ui.dp(48))
        })
        printer.background = ui.touch(ui.shape(look.surface, 24), 24)
        printer.add(above)
        printer.add(live, 14)
        printer.add(below)
        page.add(printer, 18)
        fun show() { live.visibility = if (player.camera.fresh || player.camera.paused && player.camera.drawable != null && host.mine.address != null) View.VISIBLE else View.GONE }
        player.changed = ::show
        show()
        page.add(ui.button(context.getString(R.string.open_file), Ui.Kind.MAIN, R.drawable.ic_open) { host.pick() }, 16)
        page.add(ui.button("Print history", Ui.Kind.QUIET, R.drawable.ic_history) { host.showHistory() }.apply { background = ui.touch(ui.shape(look.surface, 18), 18) }, 10)
        page.add(recent, 26)
        addView(FrameLayout(host).apply { at(page, Gravity.CENTER_HORIZONTAL, minOf(resources.displayMetrics.widthPixels, ui.dp(600))) })
        printer.setOnClickListener { if (host.mine.address == null) host.sheets.address {} else host.sheets.spools(null) { refreshPrinter() } }
        refreshPrinter()
        refreshRecent()
    }

    fun refreshPrinter() {
        val mine = host.mine
        val watch = host.watch
        val status = watch.status
        val key = listOf(mine.address, status, watch.problem, mine.spools, watch.left?.let(::duration), watch.picture, watch.ai, watch.order, watch.changing, watch.refilling, watch.material, mine.alerts)
        if (key == shown) return
        shown = key
        above.removeAllViews()
        below.removeAllViews()
        if (mine.address == null) {
            above.add(ui.title("Connect your printer"))
            above.add(ui.text("Footsy matches models to the spools you have loaded, sends your prints and shows how they are going.", 15, look.soft), 4)
            above.add(ui.button("Connect") { host.sheets.address {} }, 14)
            return
        }
        val (word, ink) = when (status?.state) {
            null -> if (watch.problem == null) "Checking" to look.soft else "Offline" to look.soft
            State.IDLE -> "Ready" to look.good
            State.PRINTING -> "Printing" to look.accent
            State.PAUSED -> (if (status.runout == null) "Paused" else "Out of filament") to look.warn
            State.FINISHED -> "Finished" to look.good
            State.CANCELED -> "Canceled" to look.soft
            State.FAILED -> "Stopped with a problem" to look.warn
            State.NOT_READY -> "Not ready" to look.warn
        }
        above.add(ui.row().apply {
            fill(ui.title("My printer"))
            addView(ui.text(word, 15, ink, 700))
            status?.light?.let { on ->
                addView(ui.round(R.drawable.ic_light, if (on) "Turn the printer’s light off" else "Turn the printer’s light on", under = look.well) { watch.light(!on) }
                    .apply { isSelected = on; imageTintList = android.content.res.ColorStateList.valueOf(if (on) look.warn else look.soft); ui.enable(this, !watch.changing && watch.order == null) }, LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)).apply { marginStart = ui.dp(12) })
            }
        })
        if (status?.active == true) {
            above.add(progress(status), 14)
            below.add(controls(status))
        }
        else {
            val file = status?.file.orEmpty()
            val line = when (status?.state) {
                null -> watch.problem
                State.FINISHED -> "${name(file)} is done. Clear the bed before the next print."
                State.CANCELED -> name(file).ifEmpty { null }
                State.FAILED, State.NOT_READY -> status.message.ifEmpty { "Look at the printer’s screen." }
                else -> null
            }
            line?.let { above.add(ui.text(it, 15, look.soft), 4) }
            if (status == null && watch.problem != null) above.add(ui.button("Not at home?") { host.more.away() }, 12)
        }
        if (status != null && status.state != State.NOT_READY) readings(status)?.let { below.add(it, 14) }
        below.add(LinearLayout(host).apply {
            for (tool in mine.order) {
                val spool = mine.spools[tool]
                addView(ui.column().apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    addView(SpoolView(ui, mine.heads.getValue(tool), if (spool == null) null else spool.hex ?: "#9A9FAA"), ui.dp(58), ui.dp(58))
                    addView(ui.text(if (spool == null) "Empty" else spool.title.ifEmpty { "Loaded" }, 12, look.soft).apply {
                        gravity = Gravity.CENTER_HORIZONTAL; maxLines = 2; setPadding(ui.dp(2), ui.dp(6), ui.dp(2), 0) })
                    contentDescription = "${mine.name(tool)}, " + (spool?.let { it.title.ifEmpty { "loaded" } } ?: "empty")
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
        }, 16)
    }

    private fun progress(s: PrinterStatus) = ui.column().apply {
        val percent = (s.progress * 100).roundToInt()
        addView(ui.row().apply {
            host.watch.picture?.let { picture ->
                addView(ImageView(host).apply {
                    setImageBitmap(picture)
                    setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6))
                    background = ui.shape(look.well, 18)
                    contentDescription = "Picture of the print"
                }, LinearLayout.LayoutParams(ui.dp(92), ui.dp(92)).apply { marginEnd = ui.dp(16) })
            }
            fill(ui.column().apply {
                add(ui.text("$percent%", 40, look.ink, 800).apply { letterSpacing = -.03f; includeFontPadding = false })
                host.watch.left?.let { add(ui.text("About ${duration(it)} left", 16, look.ink, 500)) }
                add(ui.text(name(s.file), 14, look.soft).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            })
        })
        add(ui.bar().apply { progress = percent }, 10, ui.dp(10))
        if (s.layer != null && s.layers != null) add(ui.text("Layer ${s.layer} of ${s.layers}", 14, look.soft), 8)
    }

    private fun controls(s: PrinterStatus) = ui.column().apply {
        host.watch.ai?.takeIf { s.runout == null }?.let { ai ->
            val (text, good) = when {
                ai.raised -> "AI check: your print may have failed" to false
                ai.error.isNotEmpty() -> "AI check has a problem" to false
                ai.score == null -> "AI check is on" to true
                ai.doubt -> "AI check: keeping an eye on it" to false
                else -> "AI check: looks fine" to true
            }
            add(ui.note(text, good).apply { setOnClickListener { host.sheets.ai() } }, 12)
        }
        val order = host.watch.order
        val out = s.runout
        if (host.watch.refilling != null) return@apply add(ui.busy(host.watch.refilling!!), 12)
        if (order == null && out != null) return@apply runout(out)
        if (order != null) add(ui.busy(when (order) { Order.PAUSE -> "Pausing"; Order.RESUME -> "Resuming"; Order.CANCEL -> "Canceling" }), 12)
        else {
            val main = if (s.state == State.PAUSED) ui.button("Resume", icon = R.drawable.ic_play) { host.sheets.order(Order.RESUME) }
                else ui.button("Pause", icon = R.drawable.ic_pause) { host.sheets.order(Order.PAUSE) }
            add(ui.beside(listOf(main, ui.button("Cancel", icon = R.drawable.ic_stop) { host.sheets.order(Order.CANCEL) })), 14)
        }
        if (order == null) {
            val printing = s.state == State.PRINTING
            val more = listOfNotNull(
                s.speed?.takeIf { printing }?.let { ui.button("Speed $it%", icon = R.drawable.ic_speed) { host.sheets.speed() }.apply { ui.enable(this, !host.watch.changing) } },
                s.flow?.takeIf { printing }?.let { ui.button("Flow $it%", icon = R.drawable.ic_flow) { host.sheets.flow() }.apply { ui.enable(this, !host.watch.changing) } })
            if (more.isNotEmpty()) add(ui.beside(more), 10)
            if (host.mine.alerts == null) add(ui.button("Tell me when it’s done", icon = R.drawable.ic_bell) { host.alerts(true, ::refreshPrinter) }, 10)
            if (host.sheets.skippable) add(ui.button("Skip a part", icon = R.drawable.ic_skip) { host.sheets.parts() }, 10)
        }
    }

    /** The same choices as on the printer's screen. A plain resume is missing, because the printer would go on with an empty nozzle. */
    private fun LinearLayout.runout(out: Runout) {
        val cancel = ui.button("Cancel the print", icon = R.drawable.ic_stop) { host.sheets.order(Order.CANCEL) }
        if (out.busy) {
            add(ui.busy("Tool ${out.head} ran out. The printer is working on it"), 12)
            add(ui.text("If nothing happens for a few minutes, look at the printer’s screen.", 14, look.soft), 8)
            add(cancel, 12)
            return
        }
        add(ui.note("Tool ${out.head} ran out of filament", false), 12)
        add(ui.text(if (out.refilled) "The printer feels the new filament. It is ready to load." else
            "Push new filament into Tool ${out.head} until it stops. Then you can load it.", 15, look.soft), 10)
        add(ui.button("Load and continue", Ui.Kind.MAIN, R.drawable.ic_play) { host.sheets.load() }.apply { ui.enable(this, out.refilled && !host.watch.changing) }, 12)
        val (good, bad) = host.sheets.others(out)
        good.forEachIndexed { i, to -> add(ui.item(host.sheets.other(out, to), {}), if (i == 0) 10 else 0) }
        bad.forEach { to -> out.refusal(to, host.mine.spools, host.watch.material)?.let { add(ui.text(it, 14, look.soft), 8) } }
        add(cancel, 10)
    }

    /** Nozzle, bed and fan, as on the printer's own screen. Amber means that it is being heated. */
    private fun readings(s: PrinterStatus): View? {
        fun one(name: String, value: String, detail: String, warm: Boolean, run: () -> Unit) = ui.column().apply {
            background = ui.touch(ui.shape(if (warm) look.warnWell else look.well, 16), 16)
            setPadding(ui.dp(12), ui.dp(10), ui.dp(8), ui.dp(10))
            addView(ui.text(name, 13, look.soft, 500).apply { maxLines = 1 })
            addView(ui.text(value, 22, if (warm) look.warn else look.ink, 700).apply { maxLines = 1; includeFontPadding = false })
            addView(ui.text(detail, 13, look.soft).apply { maxLines = 1 })
            contentDescription = "$name, $value, $detail. Change"
            ui.enable(this, !host.watch.changing && host.watch.order == null)
            setOnClickListener { run() }
        }
        fun heat(name: String, h: PrinterStatus.Heat, run: () -> Unit) =
            one(name, "${h.now.roundToInt()}°", if (h.target > 0) "of ${h.target.roundToInt()}°" else "Off", h.target > 0, run)
        val nozzle = (if (s.active) s.nozzles.firstOrNull { it.head == s.head } else null) ?: s.nozzles.maxWithOrNull(compareBy({ it.target }, { it.now }))
        val all = listOfNotNull(
            nozzle?.let { heat(if (s.active || it.target > 0) "Nozzle ${it.head}" else "Nozzles", it) { host.sheets.nozzle() } },
            s.bed?.let { heat("Bed", it) { host.sheets.bed() } },
            s.fan?.let { one("Part fan", if (it.percent == 0) "Off" else "${it.percent}%", it.turns?.takeIf { n -> n > 0 }?.let { n -> "$n rpm" } ?: "Cooling", false) { host.sheets.fans() } })
        return if (all.isEmpty()) null else ui.beside(all, 8)
    }

    private fun name(file: String) = JobName.title(file)

    fun refreshRecent() {
        recent.removeAllViews()
        val items = host.recents.list()
        if (items.isEmpty()) {
            recent.add(ui.text("Tap MakerWorld below to find a model, then choose Download 3MF next to the green button. It opens right here.", 15, look.soft).apply { gravity = Gravity.CENTER_HORIZONTAL })
            return
        }
        recent.add(ui.title("Recent models"))
        val across = if (resources.configuration.screenWidthDp >= 560) 3 else 2
        items.chunked(across).forEachIndexed { r, line ->
            recent.add(LinearLayout(host).apply {
                for (i in 0 until across) addView(line.getOrNull(i)?.let(::tile) ?: View(host),
                    LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = ui.dp(12) })
            }, if (r == 0) 10 else 12)
        }
    }

    private fun tile(item: Recents.Item) = ui.column().apply {
        background = ui.touch(ui.shape(look.surface, 20), 20)
        setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(14))
        addView(ImageView(host).apply {
            background = ui.shape(look.well, 14)
            val pad = ui.dp(8)
            setPadding(pad, pad, pad, pad)
            val picture = if (item.picture.isFile) BitmapFactory.decodeFile(item.picture.path) else null
            if (picture != null) setImageBitmap(picture) else {
                setImageResource(R.drawable.ic_cube)
                imageTintList = android.content.res.ColorStateList.valueOf(look.soft)
            }
        }, LinearLayout.LayoutParams(-1, ui.dp(132)))
        add(ui.text(item.name, 15, look.ink, 600).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }, 10)
        add(ui.text(if (System.currentTimeMillis() - item.opened < 60_000) "Just now" else
            DateUtils.getRelativeTimeSpanString(item.opened, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS), 13, look.soft), 2)
        setOnClickListener { host.open(item) }
        setOnLongClickListener {
            ui.list(item.name, null, listOf(
                Ui.Item("Open", icon = R.drawable.ic_cube) { host.open(item) },
                Ui.Item("Remove from this list", "Your downloaded file stays where it is.", icon = R.drawable.ic_close) { host.forget(item) }))
            true
        }
    }
}
