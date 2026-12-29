package org.footsy.app

import android.annotation.SuppressLint
import android.content.res.Configuration
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.abs

/** One model: how it looks, which spools it needs, and the way to the finished print. */
@SuppressLint("ViewConstructor")
internal class ModelScreen(private val host: MainActivity, session: MainActivity.Session, start: Int) : LinearLayout(host) {
    private enum class Mode { VIEW, ARRANGE, SECTION }
    private val ui = host.ui
    private val look = ui.look
    private val mine = host.mine
    private val project = session.project
    private val export = session.export
    private val title = session.item.name
    private val wide = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    private var mode = Mode.VIEW
    private var original = false
    private var locked = false
    private var matching = false
    /** The last layout that was tried for every plate, and the plates that wait for another try. */
    private val tried = mutableMapOf<Int, Arrangement>()
    private val retried = mutableSetOf<Int>()
    private var detail: TextView? = null

    val view = PlateView(host, project) { text -> detail?.let { it.setTextColor(look.soft); it.text = text } }
    val plate get() = project.plates.indexOf(view.plate)
    private val panel = ui.column()
    private val tools = ui.column()
    private val swap = ui.round(R.drawable.ic_palette, "Show the original colors") { original = !original; refresh() }
    private val dock = ui.column()
    private val slicer: SlicePanel?

    init {
        orientation = if (wide) HORIZONTAL else VERTICAL
        setBackgroundColor(look.surface)
        val stage = FrameLayout(host)
        val busy = ui.busy(context.getString(R.string.preparing_preview))
        val top = ui.row()
        view.whenReady { stage.removeView(busy) }
        stage.addView(view, -1, -1)
        stage.at(busy, Gravity.CENTER)
        top.addView(ui.round(R.drawable.ic_back, "Back to start") { if (!back()) host.leave() })
        top.addView(View(host), LayoutParams(0, 1, 1f))
        top.addView(swap)
        stage.at(top, Gravity.TOP, -1)
        stage.at(tools, Gravity.END or Gravity.TOP)

        val scroll = CappedScroll(host, if (wide) Int.MAX_VALUE else (resources.displayMetrics.heightPixels * .46f).toInt())
        scroll.addView(panel)
        panel.setPadding(ui.dp(20), ui.dp(20), ui.dp(20), ui.dp(12))
        dock.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(14))
        slicer = if (export != null && SliceEngine.available(host)) SlicePanel(host, project, export, ::plated) else null
        slicer?.let { dock.add(it) }
        if (slicer == null && export != null) dock.add(ui.button(context.getString(R.string.save_copy), Ui.Kind.MAIN) { if (export.stale.isEmpty() && export.choice != null) plated { save() } })
        if (wide) {
            addView(stage, LayoutParams(0, -1, 1f))
            addView(ui.column().apply {
                addView(scroll, LayoutParams(-1, 0, 1f))
                addView(dock, -1, -2)
            }, LayoutParams(minOf(ui.dp(420), resources.displayMetrics.widthPixels / 2), -1))
        } else {
            addView(stage, LayoutParams(-1, 0, 1f))
            scroll.background = ui.rising(look.surface, 26)
            scroll.clipToOutline = true
            // The panel overlaps the plate a little, so its round corners have something behind them.
            addView(scroll, LayoutParams(-1, -2).apply { topMargin = -ui.dp(26) })
            addView(dock, -1, -2)
        }
        setOnApplyWindowInsetsListener { v, i ->
            @Suppress("DEPRECATION")
            val top0 = i.systemWindowInsetTop; @Suppress("DEPRECATION") val bottom = i.systemWindowInsetBottom
            @Suppress("DEPRECATION")
            v.setPadding(i.systemWindowInsetLeft, 0, i.systemWindowInsetRight, bottom)
            top.setPadding(ui.dp(14), top0 + ui.dp(10), ui.dp(14), 0)
            tools.setPadding(0, top0 + ui.dp(68), ui.dp(14), 0)
            panel.setPadding(ui.dp(20), ui.dp(20) + if (wide) top0 else 0, ui.dp(20), ui.dp(12))
            i
        }
        // A plate that could not be prepared before may be fine now.
        for (plate in project.plates) tried[plate.number] = plate.arrangement()
        view.onEdit = { retry(view.plate); refresh() }
        select(project.plates.getOrElse(start) { project.plates.first() })
        rematch()
    }

    /** Leaves a tool first. False when there is nothing to leave. */
    fun back(): Boolean {
        if (mode == Mode.VIEW) return false
        enter(Mode.VIEW)
        return true
    }

    private fun select(plate: Plate) {
        view.switch(plate, false)
        export?.let { e -> e.options.firstOrNull { it.plate == plate.number }?.let { e.selected = it } }
        refresh()
        slicer?.refresh()
    }

    private fun enter(next: Mode) {
        mode = next
        view.switch(view.plate, next == Mode.ARRANGE)
        refresh()
    }

    fun lock(on: Boolean) {
        if (locked == on) return
        locked = on
        if (!on && late) spoolsRead()
        refresh()
    }

    /** The spools changed during slicing. */
    private var late = false

    /** The printer reported other spools. Follow them, but leave a finished slice and choices made by hand alone. */
    fun spoolsRead() {
        val export = export ?: return
        late = locked
        if (locked || export.stale.isNotEmpty()) return
        // The tools can have other numbers now, so show them again.
        if (SliceJobs.input?.export === export && SliceJobs.state is SliceJobs.Done) { if (mode == Mode.VIEW) refresh(); return }
        val before = export.options.map { it.choice }
        mine.follow(export, false)
        if (export.options.map { it.choice } != before) slicer?.refresh()
        if (mode == Mode.VIEW) refresh()
    }

    /** Colors depend on which models print. Match them again in the background. */
    private fun rematch() {
        val export = export ?: return
        if (matching || export.stale.isEmpty()) return
        val plates = export.stale.toSet()
        val copy = project.frozen()
        matching = true
        host.worker.execute {
            val next = runCatching { export.rematch(copy, plates) }.getOrNull()
            host.runOnUiThread {
                matching = false
                if (host.isDestroyed || host.isFinishing) return@runOnUiThread
                val same = copy.plates.zip(project.plates).all { (a, b) -> a.content == b.content && a.number !in retried || a.arrangement() == b.arrangement() }
                retried.clear()
                if (next != null && same) {
                    export.stale.clear()
                    export.apply(next, project, mine::usable)
                } else if (next == null) export.stale.clear()
                rematch()
                refresh()
                slicer?.refresh()
            }
        }
    }

    private fun choice() = export?.let { e -> e.selected.takeIf { it.plate == null && it.choice != null } ?: e.covering(view.plate.number) }?.choice

    private fun paint() {
        val choice = choice()
        val differs = choice != null && choice.changed(project.rows).isNotEmpty()
        view.paint(if (differs && !original) project.rows.map { it.copy(hex = choice!!.printed(it, project.rows).hex) } else project.rows)
        swap.visibility = if (differs) VISIBLE else GONE
        swap.background = ui.touch(ui.shape(if (original) look.accent else look.surface, 24), 24)
        swap.imageTintList = android.content.res.ColorStateList.valueOf(if (original) look.onAccent else look.ink)
        swap.contentDescription = if (original) "Show the colors as they will print" else "Show the original colors"
        swap.isSelected = original
    }

    private fun refresh() {
        paint()
        tools.removeAllViews()
        val advanced = mine.advanced
        fun tool(icon: Int, label: String, to: Mode) {
            val on = mode == to
            tools.addView(ui.round(icon, if (on) "Close $label" else label, on) { enter(if (on) Mode.VIEW else to) }.also { ui.enable(it, !locked) },
                LayoutParams(ui.dp(48), ui.dp(48)).apply { bottomMargin = ui.dp(10) })
        }
        if (advanced || mode == Mode.ARRANGE || view.plate.warning() != null) tool(R.drawable.ic_move, "Arrange models", Mode.ARRANGE)
        if (advanced || mode == Mode.SECTION) tool(R.drawable.ic_section, "Look inside", Mode.SECTION)
        dock.visibility = if (mode == Mode.VIEW && dock.childCount > 0 && (slicer != null || export?.choice != null || export?.stale?.isNotEmpty() == true)) VISIBLE else GONE
        panel.removeAllViews()
        detail = null
        when (mode) {
            Mode.VIEW -> options()
            Mode.ARRANGE -> arrange()
            Mode.SECTION -> section()
        }
        if (locked) { freeze(panel); panel.alpha = .45f } else panel.alpha = 1f
    }

    private fun freeze(v: View) {
        if (v.isClickable) v.isEnabled = false
        (v as? ViewGroup)?.let { for (i in 0 until it.childCount) freeze(it.getChildAt(i)) }
    }

    private fun change(next: ToolChoice) {
        export!!.selected.choice = next
        refresh()
        slicer?.refresh()
    }

    // ---- What to print and with which spools ----

    private fun options() {
        val option = export?.selected
        panel.add(ui.text(title, 22, look.ink, 800).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; letterSpacing = -.01f; isAccessibilityHeading = true })
        if (project.plates.size > 1) panel.add(plates(), 10)
        view.plate.note?.let { panel.add(ui.note(it, true), 12) }
        val refused = export != null && option?.choice == null
        view.plate.warning()?.let { if (!refused) panel.add(ui.note(it, false), 12) }
        if (export == null || option == null) {
            panel.add(ui.text("This version of Footsy shows models but can’t prepare them for the printer.", 15, look.soft), 6)
            panel.add(row(project.physical.map { ui.dot(it.hex) }), 12)
            return
        }
        if (export.stale.isNotEmpty()) return panel.add(ui.busy(context.getString(R.string.matching_colors)), 8)
        val choice = option.choice ?: run {
            panel.add(ui.note(option.message, false), 12)
            view.plate.printing.firstOrNull(BedFit::tooLarge)?.let { panel.add(fitting(it), 12) }
            return
        }
        if (option.slots.size > 4) panel.add(ui.text("${option.slots.size} colors, printed with four spools. Footsy mixes or combines the rest.", 15, look.soft), 4)
        panel.add(spools(option, choice), 16)
        panel.add(ready(option, choice), 14)
        panel.add(ui.title("Quality"), 20)
        panel.add(quality(option, choice), 8)
        panel.add(ui.setting("Build plate", if (!mine.coolPlate) "Normal" else mine.cool(option.slots.first().material)?.let { "Cool plate, $it °C" } ?: "Cool plate, no temperature yet") {
            host.sheets.plate(option.slots.first().material, ::printerChosen) }, 14)
        if (choice.mixed.isNotEmpty() && (choice.height ?: option.height) > .13)
            panel.add(ui.text("Mixed colors look smoother with thinner layers.", 14, look.soft), 8)
        if (export.vase) panel.add(ui.text("The author made this in vase mode: one wall and no infill.", 14, look.soft), 14) else {
            panel.add(ui.setting("Infill", export.extras.infill?.let(::percent) ?: asInFile(export.fileInfill?.let(::percent), Extras.INFILL)) { infill() }, 14)
            panel.add(ui.setting("Walls", export.extras.walls?.toString() ?: asInFile(export.fileWalls?.toString(), Extras.WALL)) { walls() }, 6)
        }
        panel.add(ui.setting("Supports", export.extras.support.let { if (it == Extras.Support.FILE) (if (export.fileSupports) "On, as in the file" else "Off, as in the file") else it.title }) { supports() }, 6)
        panel.add(ui.setting("Brim", export.extras.brim.let { if (it == Extras.Brim.FILE) "${export.fileBrim.replaceFirstChar(Char::uppercase)}, as in the file" else it.title }) { brim() }, 6)
        if (slicer != null) panel.add(ui.setting("Timelapse", if (mine.timelapse) "On" else "Off") { host.sheets.timelapse(::printerChosen) }, 6)
        if (mine.advanced) advanced(option, choice)
        panel.add(ui.button(if (mine.advanced) "Show fewer options" else "More options", Ui.Kind.PLAIN) {
            mine.advanced = !mine.advanced
            refresh()
        }, 10)
    }

    private fun row(views: List<View>) = ui.row().apply {
        views.forEachIndexed { i, v -> addView(v, LayoutParams(v.layoutParams.width, v.layoutParams.height).apply { if (i > 0) marginStart = ui.dp(8) }) }
    }

    private fun plates() = HorizontalScrollView(host).apply {
        isHorizontalScrollBarEnabled = false
        val line = ui.row()
        fun chip(text: String, on: Boolean, run: () -> Unit) = line.addView(ui.text(text, 15, if (on) look.surface else look.ink, 600).apply {
            gravity = Gravity.CENTER
            minHeight = ui.dp(48)
            setPadding(ui.dp(18), 0, ui.dp(18), 0)
            background = ui.touch(ui.shape(if (on) look.ink else look.well, 24), 24)
            isSelected = on
            contentDescription = if (on) "$text, selected" else text
            setOnClickListener { run() }
        }, LayoutParams(-2, ui.dp(48)).apply { if (line.childCount > 0) marginStart = ui.dp(8) })
        val every = export?.options?.firstOrNull()?.takeIf { it.plate == null && mine.advanced }
        for (p in project.plates) chip("Plate ${p.number}", p === view.plate && (export == null || export.selected !== every)) { select(p) }
        if (every != null) chip("All plates", export?.selected === every) { export!!.selected = every; refresh(); slicer?.refresh() }
        addView(line)
    }

    /** Which tools already hold what this choice needs. Null when nothing is known about the printer. */
    private fun compare(option: CreatorExport.Option, choice: ToolChoice): Map<Int, Int>? {
        val here = mine.usable(option)
        if (mine.spools.isEmpty()) return null
        return choice.used.associateWith { tool ->
            val wanted = choice.spools.getValue(tool)
            here[tool]?.let { if (ToolChoice.same(it, wanted)) 0 else if (ToolChoice.near(it, wanted)) 1 else 2 } ?: 2
        }
    }

    private fun spools(option: CreatorExport.Option, choice: ToolChoice) = LinearLayout(host).apply {
        val known = compare(option, choice)
        for (tool in mine.order) {
            val hex = choice.spools[tool]
            val used = tool in choice.used
            val need = known?.get(tool)
            addView(ui.column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                background = ui.touch(ui.shape(look.surface, 16), 16)
                setPadding(0, ui.dp(4), 0, ui.dp(4))
                addView(SpoolView(ui, mine.heads.getValue(tool), hex, when (need) { null -> SpoolView.Mark.NONE; 2 -> SpoolView.Mark.LOAD; else -> SpoolView.Mark.READY }), ui.dp(68), ui.dp(68))
                val name = if (!used) "Not used" else if (need == 2) "Load this" else (if (need == null) null else mine.spools[tool]?.title?.ifEmpty { null }) ?: option.slots.first().material
                addView(ui.text(name, 12, if (need == 2) look.warn else look.soft, if (need == 2) 700 else 400).apply {
                    gravity = Gravity.CENTER_HORIZONTAL; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(ui.dp(2), ui.dp(6), ui.dp(2), 0) })
                alpha = if (used) 1f else .5f
                contentDescription = "${mine.name(tool)}, " + (hex?.let { "color ${it.take(7)}, $name" } ?: "empty") + ". Change"
                setOnClickListener { chooseSpool(tool) }
            }, LayoutParams(0, -2, 1f))
        }
    }

    private fun ready(option: CreatorExport.Option, choice: ToolChoice): View {
        val known = compare(option, choice)
        val family = option.slots.first().material
        if (known == null) return if (mine.address == null) ui.button("Connect my printer", icon = R.drawable.ic_printer) { host.sheets.address(::follow) }
            else ui.setting("Spools on your printer", "Not known yet") { printerSpools() }
        fun tools(list: Collection<Int>) = if (list.size == 1) mine.name(list.single()) else "Tools " + list.map(mine.heads::getValue).sorted().let { it.dropLast(1).joinToString(", ") + " and ${it.last()}" }
        val load = known.filterValues { it == 2 }.keys
        val other = load.filter { tool -> mine.spools[tool]?.let { !it.suits(family) } == true }
        val near = known.filterValues { it == 1 }.keys
        val here = mine.usable(option)
        val text = when {
            // The right material in another color prints fine, so that is up to the user.
            load.isNotEmpty() && here.isNotEmpty() -> (if (option.slots.size == 1) "Your $family has another color than this model." else "Some colors of this model aren’t loaded.") +
                " You can print with what you have, or load the color shown on ${tools(load)}."
            other.size == 1 -> "This model needs $family. Your printer has ${mine.spools.getValue(other.single()).material} on ${tools(other)}."
            other.isNotEmpty() -> "This model needs $family. ${tools(other)} hold another material."
            load.isNotEmpty() -> "Load the color shown on ${tools(load)}, or tap a spool to choose another one."
            near.isNotEmpty() -> "Your spools are ready. ${tools(near)} ${if (near.size == 1) "is" else "are"} a slightly different shade."
            else -> "Your spools are ready."
        }
        val note = ui.note(text, load.isEmpty()).apply {
            isClickable = true
            setOnClickListener { if (load.isEmpty()) printerSpools() else chooseSet() }
        }
        val address = mine.address
        if (load.isEmpty() || address == null) return note
        return ui.column().apply {
            add(note)
            if (here.isNotEmpty()) add(ui.button("Print with what’s loaded", icon = R.drawable.ic_check) { match(option) { option.fit(here, choice.height).arrange(here) } }, 10)
            add(ui.button("Check the printer again", icon = R.drawable.ic_refresh) { host.sheets.read(address, ::follow) }, 10)
        }
    }

    /** Put the colors on the tools that hold them, after the printer or the user said what is loaded. */
    private fun follow() {
        val export = export ?: return refresh()
        val option = export.selected
        val hand = option.choice != option.suggested
        mine.follow(export, false)
        if (hand) option.choice = option.choice?.arrange(mine.usable(option))
        refresh()
        slicer?.refresh()
    }

    private fun printerSpools() = host.sheets.spools(export, ::follow)

    private fun quality(option: CreatorExport.Option, choice: ToolChoice): View {
        val now = choice.height ?: option.height
        fun same(a: Double, b: Double) = abs(a - b) < .001
        val names = listOf(.08 to "Finest", .12 to "Fine", .16 to "Detailed", .2 to "Standard", .24 to "Quick", .28 to "Fast")
        // Always offer the height of the file and the present one, then fill up with the usual ones.
        val heights = mutableListOf(option.height)
        for (h in listOf(now) + (if (choice.mixed.isNotEmpty()) listOf(.08) else emptyList()) + listOf(.12, .2, .28))
            if (heights.size < 4 && heights.none { same(it, h) }) heights.add(h)
        heights.sort()
        return ui.choices(heights.map { h -> Triple(names.firstOrNull { same(it.first, h) }?.second ?: "From file", "%.2f mm".format(h)) {
            setHeight(if (same(h, option.height)) null else h) } }, heights.indexOfFirst { same(it, now) })
    }

    /** A choice made by hand stays. Automatic mixes are matched again, since thin layers allow longer patterns. */
    private fun setHeight(height: Double?) {
        val option = export!!.selected
        val choice = option.choice!!
        change(if (choice == option.fit(choice.spools, choice.height)) option.fit(choice.spools, height) else choice.copy(height = height))
    }

    private fun printerChosen() {
        refresh()
        slicer?.refresh()
    }
    /** A cool plate needs the number that is printed on it, for every material once. */
    private fun plated(then: () -> Unit) {
        val family = export?.slots?.firstOrNull()?.material
        if (family == null || !mine.coolPlate || mine.cool(family) != null) then()
        else host.sheets.temperature(family) { printerChosen(); then() }
    }

    private fun extras(next: Extras) {
        export!!.extras = next
        refresh()
        slicer?.refresh()
    }
    private fun percent(n: Int) = when (n) { 0 -> "Hollow"; 100 -> "Solid"; else -> "$n%" }
    private fun asInFile(value: String?, key: String) = when {
        value == null -> "As in the file"
        export!!.varies(key) -> "$value, some parts differ"
        else -> "$value, as in the file"
    }
    /** What the choice "As in the file" means. */
    private fun fromFile(value: String?, key: String) = value?.let { if (export!!.varies(key)) "$it, but some parts have their own" else it }

    private val usualInfills = listOf(5 to "Display pieces", 10 to "Light", 15 to "Right for most prints", 20 to null,
        30 to "Stronger", 50 to "For parts under load", 100 to "Heavy and slow")
    private fun infill() = ui.list("Infill", "How much of the inside is filled. More is stronger, heavier and slower.", buildList {
        val now = export!!.extras.infill
        fun choose(n: Int?) = extras(export.extras.copy(infill = n))
        add(Ui.Item("As in the file", fromFile(export.fileInfill?.let(::percent), Extras.INFILL), chosen = now == null) { choose(null) })
        for ((n, detail) in usualInfills) add(Ui.Item(percent(n), detail, chosen = now == n) { choose(n) })
        add(Ui.Item("Other amount", now?.takeIf { n -> usualInfills.none { it.first == n } }?.let(::percent), chosen = now != null && usualInfills.none { it.first == now }) {
            ui.ask("Infill", "From 0 (hollow) to 100 percent (solid).", now?.toString().orEmpty(), "Percent", android.text.InputType.TYPE_CLASS_NUMBER, 3, "Use it") { text ->
                val n = text.toIntOrNull()?.takeIf { it in 0..100 }
                if (n != null) choose(n) else if (text.isNotBlank()) ui.tell("That doesn’t work", "Type a number from 0 to 100.")
            }
        })
    })
    private fun walls() = ui.list("Walls", "Lines around the outside. More walls often help strength more than extra infill.", buildList {
        val now = export!!.extras.walls
        fun choose(n: Int?) = extras(export.extras.copy(walls = n))
        add(Ui.Item("As in the file", fromFile(export.fileWalls?.toString(), Extras.WALL), chosen = now == null) { choose(null) })
        for ((n, detail) in listOf(2 to "Right for most prints", 3 to "Stronger", 4 to "For parts under load", 5 to null, 6 to "Very strong and slow"))
            add(Ui.Item("$n walls", listOfNotNull("About %.1f mm thick".format(.42 + .45 * (n - 1)), detail).joinToString(". "), chosen = now == n) { choose(n) })
    })
    private fun pattern() = ui.list("Infill pattern", "The shape inside the model.", Extras.Pattern.entries.map {
        Ui.Item(it.title, it.detail, chosen = it == export!!.extras.pattern) { extras(export.extras.copy(pattern = it)) } })
    private fun supports() = ui.list("Supports", "They hold up parts that would print in the air. You break them off afterwards.", Extras.Support.entries.map {
        Ui.Item(it.title, if (it == Extras.Support.FILE) (if (export!!.fileSupports) "On" else "Off") else it.detail, chosen = it == export!!.extras.support) {
            extras(export.extras.copy(support = it)) } })
    private fun brim() = ui.list("Brim", "A thin flat edge around the model that helps it stay on the plate.", Extras.Brim.entries.map {
        Ui.Item(it.title, if (it == Extras.Brim.FILE) export!!.fileBrim.replaceFirstChar(Char::uppercase) else it.detail, chosen = it == export!!.extras.brim) {
            extras(export.extras.copy(brim = it)) } })

    // ---- Advanced ----

    private fun advanced(option: CreatorExport.Option, choice: ToolChoice) {
        panel.add(ui.title("Colors"), 22)
        val changed = choice.changed(project.rows)
        val facts = listOfNotNull("${choice.used.size} of 4 tools", choice.mixed.size.takeIf { it > 0 }?.let { "$it mixed" },
            (changed - choice.mixed.toSet()).size.takeIf { it > 0 }?.let { "$it combined" },
            option.mixes.takeIf { it > 0 }?.let { "$it mixes by the author" })
        panel.add(ui.text(facts.joinToString("  ·  "), 14, look.soft), 2)
        option.slots.forEachIndexed { i, row -> panel.add(colorRow(option, choice, row), if (i == 0) 10 else 6) }
        if (choice.mixed.isNotEmpty()) panel.add(ui.text("Mixed colors alternate whole layers, so they blend on sides and slopes. Flat tops show one spool. Colors on screen are an estimate.", 13, look.soft), 8)
        panel.add(ui.setting("Spool set", if (option.onPrinter && choice == option.suggested) "On your printer" else "Choose") { chooseSet() }, 12)
        panel.add(ui.setting("Spools on your printer", mine.spools.size.let { if (it == 0) "Not known" else "$it loaded" }) { printerSpools() }, 6)
        panel.add(ui.setting("Layer height", "%.2f mm".format(choice.height ?: option.height)) { chooseHeight() }, 6)
        if (!export!!.vase && (export.extras.infill ?: export.fileInfill) !in setOf(0, 100))
            panel.add(ui.setting("Infill pattern", export.extras.pattern.title) { pattern() }, 6)
        view.plate.tower?.let { panel.add(ui.setting("Prime tower", if (view.plate.showTower) "Shown on the plate" else "Hidden on the plate") {
            view.plate.showTower = !view.plate.showTower; view.redraw(); refresh() }, 6) }
        if (slicer != null) panel.add(ui.setting("Creator 5 project copy", "Save") { plated { save() } }, 6)
        panel.add(ui.setting("About this file", "${project.physical.size} filaments") { about() }, 6)
    }

    private fun describe(blend: Blend) = blend.tool?.let(mine::name) ?: mine.heads.let { heads ->
        blend.parts.mapKeys { heads.getValue(it.key) }.toSortedMap().entries.joinToString(" + ") { (head, layers) -> if (layers == 1) "T$head" else "$layers× T$head" } }

    /** One source color: how it looks in the file, what it prints as, and the tools that make it. */
    private fun colorRow(option: CreatorExport.Option, choice: ToolChoice, row: ColorRow): View {
        val blend = choice.blends.getValue(row.id)
        val seen = choice.look(blend)
        val same = seen.equals(row.hex.take(7), true)
        return ui.row().apply {
            minimumHeight = ui.dp(54)
            background = ui.touch(ui.shape(look.well, 16), 16)
            setPadding(ui.dp(14), ui.dp(6), ui.dp(12), ui.dp(6))
            addView(ui.dot(row.hex))
            if (!same) addView(ui.dot(seen), LayoutParams(ui.dp(28), ui.dp(28)).apply { marginStart = -ui.dp(8) })
            fill(ui.text(if (same) "Color ${row.id}" else if (blend.tool == null) "Color ${row.id}, mixed" else "Color ${row.id}, combined", 15, look.ink, 500), 12)
            addView(ui.text(describe(blend), 15, look.accent, 700))
            contentDescription = "Color ${row.id}, " + (if (same) "" else "changes, ") + "printed with ${describe(blend)}. Change"
            setOnClickListener {
                val ranked = option.ranked(row, choice)
                val picks = ranked.filter { it.tool != null } + ranked.filter { it.tool == null }.take(6)
                ui.list("Print color ${row.id} with", "The left dot is the color in the file.", picks.map {
                    Ui.Item(describe(it), if (it == ranked.first()) "Closest match" else null, listOf(row.hex, choice.look(it)), chosen = it == blend) { change(choice.print(row.id, it)) } })
            }
        }
    }

    private fun chooseSpool(tool: Int) {
        val option = export!!.selected
        val choice = option.choice!!
        val current = choice.spools[tool]
        fun load(hex: String?) = change(option.fit(if (hex == null) choice.spools - tool else choice.spools + (tool to hex), choice.height))
        fun free(hex: String) = choice.spools.values.none { it.equals(hex, true) }
        val items = mutableListOf<Ui.Item>()
        mine.usable(option)[tool]?.takeIf { it != current?.take(7) }?.let {
            items.add(Ui.Item("Use what is loaded", mine.spools[tool]?.title?.ifEmpty { null }, listOf(it)) { load(it) }) }
        for (row in option.slots) if (free(row.hex)) items.add(Ui.Item("Color ${row.id} of this model", hexes = listOf(row.hex)) { load(row.hex) })
        for ((name, hex) in ToolChoice.BASICS) if (free(hex)) items.add(Ui.Item(name, hexes = listOf(hex)) { load(hex) })
        items.add(Ui.Item("Enter a color code", icon = R.drawable.ic_palette) { host.sheets.color(tool, current, ::load) })
        for (other in mine.order) if (other != tool && (current != null || other in choice.spools))
            items.add(Ui.Item("Swap with ${mine.name(other)}", icon = R.drawable.ic_move) { change(choice.swap(tool, other)) })
        if (current != null && choice.spools.size > 1) items.add(Ui.Item("Leave ${mine.name(tool)} empty", icon = R.drawable.ic_close) { load(null) })
        ui.list("Spool on ${mine.name(tool)}", "Footsy matches the model’s colors to the spools you pick.", items)
    }

    /** Comparing every set of four can take a moment for a model with many colors. */
    private fun match(option: CreatorExport.Option, make: () -> ToolChoice) {
        val wait = ui.wait("Matching colors")
        host.worker.execute {
            val next = runCatching(make).getOrNull()
            host.runOnUiThread {
                if (host.isDestroyed || host.isFinishing) return@runOnUiThread
                wait.dismiss()
                if (next != null && export!!.selected === option) change(next)
            }
        }
    }

    private fun chooseSet() {
        val option = export!!.selected
        val height = option.choice!!.height
        val basics = ToolChoice.BASICS.toMap()
        val here = mine.usable(option)
        fun set(vararg names: String) = names.withIndex().associate { (i, n) -> i + 1 to basics.getValue(n) }
        val own = option.ideal!!.spools
        fun hexes(spools: Map<Int, String>) = spools.toSortedMap().values.map { it.take(7) }
        val cmyk = set("Cyan", "Magenta", "Yellow", "Black"); val cmyw = set("Cyan", "Magenta", "Yellow", "White")
        fun item(title: String, detail: String?, hexes: List<String>?, make: () -> ToolChoice) =
            Ui.Item(title, detail, hexes, if (hexes == null) R.drawable.ic_palette else 0) { match(option) { make().arrange(here) } }
        ui.list("Which spools do you want to use?", null, listOfNotNull(
            here.takeIf { it.isNotEmpty() }?.let { item("What’s on my printer", "Nothing to load", hexes(it)) { option.fit(it, height) } },
            item("This model’s colors", if (option.slots.size > 4) "Mixes the colors that don’t fit" else null, hexes(own)) { option.fit(own, height) },
            if (option.slots.size > 4) item("This model’s colors, no mixing", "Combines similar colors instead", hexes(own)) { option.fit(own, height, false) } else null,
            item("Best color from any spools", "Compares every set of four", null) { option.best(option.slots.map { it.hex } + basics.values + here.values, height) },
            item("Cyan, magenta, yellow, black", null, hexes(cmyk)) { option.fit(cmyk, height) },
            item("Cyan, magenta, yellow, white", null, hexes(cmyw)) { option.fit(cmyw, height) }))
    }

    private fun chooseHeight() {
        val option = export!!.selected
        val now = option.choice!!.height
        val heights = listOf<Double?>(null) + ToolChoice.HEIGHTS.filter { it != option.height }.reversed()
        ui.list("Layer height", "Thinner layers look smoother and take longer.", heights.map { h ->
            Ui.Item("%.2f mm".format(h ?: option.height), if (h == null) "From the file" else if (h < option.height) "About %.1f times the layers".format(option.height / h) else null,
                chosen = h == now) { setHeight(h) } })
    }

    private fun save() {
        val export = export!!
        val option = export.selected
        val choice = option.choice!!
        val work = project.frozen()
        val filaments = mine.profiles(export)
        val extras = mine.extras(export)
        val wait = ui.wait(context.getString(R.string.converting_project))
        host.worker.execute {
            val result = runCatching { export.save(host.applicationContext, work, choice, option.plate, filaments, extras) }
            host.runOnUiThread {
                if (host.isDestroyed || host.isFinishing) return@runOnUiThread
                wait.dismiss()
                result.onSuccess { ui.tell("Copy saved", it.summary + "\nYour original file is unchanged.") }.onFailure { problem ->
                    ui.tell("Couldn’t save a copy", (problem as? TowerSpace)?.message ?: "Reopen the original and check its geometry, tower clearance and available storage.") }
            }
        }
    }

    private fun about() {
        fun percent(value: Double) = java.text.NumberFormat.getPercentInstance().apply { maximumFractionDigits = 2 }.format(value)
        ui.sheet("About this file", "The filaments as the author defined them, including unused ones. Footsy never changes this file.") {
            for (row in project.rows) {
                val recipe = row.recipe
                val g = recipe?.gradient
                val text = when {
                    recipe == null -> "${row.material}   ${row.hex}"
                    g != null -> "Gradient of ${recipe.ids.joinToString(" and ")}, first ${percent(g.range[0])} to ${percent(g.range[1])}" +
                        (if (g.curve.isNotEmpty()) ", custom curve" else "") + if (g.perPart) ", per part" else ""
                    else -> "Mix of " + recipe.ids.zip(recipe.ratios).joinToString(" + ") { (id, ratio) -> "$id (${percent(ratio)})" }
                }
                add(ui.row().apply { addView(ui.dot(row.hex)); fill(ui.text("${row.id}.  $text", 15), 12) }, 10)
            }
            if (project.mixes.isNotEmpty()) add(ui.text("Mixed sublayers are ${if (project.sublayers) "on" else "off"} in this file.", 14, look.soft), 12)
        }
    }

    // ---- Arrange ----

    /** Moving, turning or shrinking can bring a refused plate onto the bed. Then its colors can be matched. */
    private fun retry(plate: Plate) {
        val export = export ?: return
        val now = plate.arrangement()
        if (tried[plate.number] == now || export.options.none { (it.plate == null || it.plate == plate.number) && it.choice == null }) return
        if (plate.printing.any { !it.bounds.onBed() }) return
        tried[plate.number] = now
        retried.add(plate.number)
        export.stale.add(plate.number)
        rematch()
    }

    /** Only a model that starts or stops printing can change the colors that are needed. */
    private fun edit(run: (Plate) -> Unit) {
        val plate = view.plate
        val before = plate.content
        run(plate)
        retry(plate)
        if (plate.content != before) {
            export?.stale?.add(plate.number)
            rematch()
        }
        view.redraw()
        refresh()
    }

    private fun arrange() {
        val plate = view.plate
        val chosen = view.picked.filter { !it.tower }
        val off = plate.objects.count { !it.on }
        panel.add(head("Arrange") {
            addView(ui.round(R.drawable.ic_undo, "Undo", under = look.well) { edit { it.undo() } }.also { ui.enable(it, plate.canUndo) })
            addView(ui.round(R.drawable.ic_redo, "Redo", under = look.well) { edit { it.redo() } }.also { ui.enable(it, plate.canRedo) },
                LayoutParams(ui.dp(48), ui.dp(48)).apply { marginStart = ui.dp(8) })
        })
        val warn = plate.warning()
        fun mm(x: Float) = if (x < 10) "%.1f".format(x) else "%.0f".format(x)
        val size = if (chosen.isEmpty()) "" else chosen.map { it.bounds }.let { b ->
            "\n${mm(b.maxOf { it.r } - b.minOf { it.l })} × ${mm(b.maxOf { it.t } - b.minOf { it.b })} × ${mm(b.maxOf { it.height })} mm" }
        panel.add(ui.text((warn ?: when {
            view.picked.isEmpty() -> "Tap models to select them, then drag." + if (off > 0) " $off won’t print." else ""
            view.picked.size == 1 -> "1 selected. Drag it to move it."
            else -> "${view.picked.size} selected. Drag one to move them together."
        }) + size, 15, if (warn == null) look.soft else look.warn).apply { minLines = 2 }.also { detail = it }, 6)
        if (chosen.isEmpty()) {
            panel.add(pair(if (view.picked.isEmpty()) ui.button("Select all") { view.pick(view.plate.objects.toSet()) } else ui.button("Clear selection") { view.pick(emptySet()) },
                ui.button("Reset plate") { edit { it.reset() } }), 10)
            return panel.add(ui.button("Done", Ui.Kind.MAIN) { enter(Mode.VIEW) }, 10)
        }
        val items = chosen.toSet()
        chosen.firstOrNull(BedFit::tooLarge)?.let { panel.add(fitting(it), 10) }
        val angle = chosen.first().turn.takeIf { a -> chosen.all { it.turn == a } }
        fun plain(x: Float) = java.math.BigDecimal(x.toDouble()).setScale(1, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        panel.add(stepper("Turn", angle?.let { "${plain(it)}°" } ?: "Mixed", "Turn right", "Turn left", R.drawable.ic_turn, { turn(items, -45f) }, { turn(items, 45f) }) {
            number(if (angle == null) "Turn by how many degrees?" else "Which angle?", "Seen from above. More degrees turn it to the left.", angle?.let(::plain) ?: "", "45", -360f..360f, "Turn") { turn(items, it - (angle ?: 0f)) } }, 10)
        val percent = chosen.first().size.takeIf { s -> chosen.all { it.size == s } }?.times(100)
        val base = percent ?: 100f
        fun to(next: Float) {
            var full = false
            edit { p -> p.edit { full = p.resize(items, next / base) } }
            if (full) detail?.append(" That’s the largest that fits your bed.")
        }
        panel.add(stepper("Size", percent?.let { "${plain(it)}%" } ?: "Mixed", "Smaller", "Larger", 0,
            { to(maxOf(10f, kotlin.math.ceil(base / 10 - .01f) * 10 - 10)) }, { to(kotlin.math.floor(base / 10 + .01f) * 10 + 10) }) {
            number("Which size?", "In percent of ${if (percent == null) "the size now" else "the size in the file"}.", plain(base), "100", 5f..2000f, "Resize", ::to) }, 6)
        val copies = chosen.all { it.original != null }
        val on = chosen.none { it.on }
        panel.add(pair(ui.button("Copy", icon = R.drawable.ic_copy) { copy(items) },
            ui.button(if (copies) "Remove" else if (on) "Print" else "Don’t print") { edit { p -> p.edit { chosen.forEach { if (copies) it.gone = true else it.on = on } } } }), 10)
        panel.add(pair(ui.button("Clear selection") { view.pick(emptySet()) }, ui.button("Done", Ui.Kind.MAIN) { enter(Mode.VIEW) }), 10)
    }

    /** One tap for a part that is larger than the bed: turned when that is enough, otherwise smaller. */
    private fun fitting(large: Placement): View {
        val turn = BedFit.turnToFit(large)
        if (turn != null) return ui.button("Turn it to fit the bed", icon = R.drawable.ic_turn) { edit { p -> p.edit { p.turn(setOf(large), turn); p.center(large) } } }
        val factor = 255 / large.bounds.run { maxOf(r - l, t - b, height) }
        return ui.button("Shrink it to ${(large.size * factor * 100).toInt()}% to fit", icon = R.drawable.ic_minus) { edit { p -> p.edit { p.resize(setOf(large), factor); p.center(large) } } }
    }

    private fun turn(items: Set<Placement>, degrees: Float) = edit { p -> p.edit { p.turn(items, degrees) } }

    private fun copy(items: Set<Placement>) {
        var made: Set<Placement>? = null
        edit { p -> p.edit { made = p.duplicate(items) } }
        made?.let(view::pick) ?: ui.tell("No room for another copy", "Move the models closer together or make them smaller. Then try again.")
    }

    private fun number(title: String, message: String, now: String, hint: String, range: ClosedFloatingPointRange<Float>, action: String, done: (Float) -> Unit) {
        ui.ask(title, message, now, hint, android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or
            (if (range.start < 0) android.text.InputType.TYPE_NUMBER_FLAG_SIGNED else 0), 7, action) {
            val value = it.trim().replace(',', '.').toFloatOrNull()
            if (value != null && value in range) done(value)
            else ui.tell("That doesn’t work", "Use a number from ${range.start.toInt()} to ${range.endInclusive.toInt()}.", "Try again") { number(title, message, now, hint, range, action, done) }
        }
    }

    /** A value with a button on each side. Tapping the value itself asks for an exact number. */
    private fun stepper(name: String, value: String, less: String, more: String, icon: Int, down: () -> Unit, up: () -> Unit, exact: () -> Unit) = ui.row().apply {
        background = ui.shape(look.well, 16)
        minimumHeight = ui.dp(56)
        setPadding(ui.dp(16), ui.dp(4), ui.dp(4), ui.dp(4))
        fill(ui.text(name, 16, look.ink, 500))
        addView(ui.round(if (icon == 0) R.drawable.ic_minus else icon, less, run = down), ui.dp(48), ui.dp(48))
        addView(ui.text(value, 16, look.accent, 700).apply {
            gravity = Gravity.CENTER
            background = ui.touch(ui.shape(look.well, 24), 24)
            contentDescription = "$name $value. Enter a number"
            setOnClickListener { exact() }
        }, ui.dp(84), ui.dp(48))
        // Turning left is the same picture in the mirror.
        addView(ui.round(if (icon == 0) R.drawable.ic_plus else icon, more, run = up).apply { if (icon != 0) scaleX = -1f }, ui.dp(48), ui.dp(48))
    }

    private fun head(title: String, end: LinearLayout.() -> Unit) = ui.row().apply {
        minimumHeight = ui.dp(48)
        fill(ui.text(title, 22, look.ink, 800).apply { isAccessibilityHeading = true })
        end()
    }
    private fun pair(a: View, b: View) = ui.row().apply { fill(a); fill(b, 10) }

    // ---- Look inside ----

    private fun section() {
        val grid = SectionPlanes(project.layout, view.plate.objects.maxOf { it.bounds.height })
        val slider = SeekBar(host).apply {
            max = grid.count - 1
            progress = max / 2
            progressTintList = android.content.res.ColorStateList.valueOf(look.accent)
            thumbTintList = progressTintList
            contentDescription = "Height of the cut"
        }
        val height = ui.text("", 15, look.ink, 600)
        val state = ui.text("", 14, look.soft).apply { minLines = 2 }
        val kinds = FrameLayout(host)
        var walls = false
        val less = ui.round(R.drawable.ic_down, "Lower", under = look.well) { slider.progress-- }
        val more = ui.round(R.drawable.ic_down, "Higher", under = look.well) { slider.progress++ }.apply { rotation = 180f }
        fun show() {
            val z = grid.center(slider.progress)
            height.text = "%.2f mm high".format(z)
            ui.enable(less, slider.progress > 0)
            ui.enable(more, slider.progress < slider.max)
            view.sectionAt(z, walls, export?.takeIf { !it.vase }?.extras?.walls)
        }
        fun kinds() {
            kinds.removeAllViews()
            kinds.addView(ui.choices(listOf(Triple("Colors", null) { walls = false; kinds(); show() }, Triple("Walls", null) { walls = true; kinds(); show() }), if (walls) 1 else 0))
        }
        view.onSectionResult { count ->
            if (mode != Mode.SECTION) return@onSectionResult
            state.setTextColor(if (count < 0) look.warn else look.soft)
            state.text = when {
                count == -3 -> context.getString(R.string.wall_settings)
                count == -2 -> context.getString(R.string.wall_open)
                count < 0 -> context.getString(R.string.section_limit)
                walls && count == 0 -> context.getString(R.string.wall_empty)
                walls -> context.getString(R.string.wall_loops, count)
                count == 0 -> context.getString(R.string.section_empty)
                else -> context.getString(R.string.section_hint)
            }
        }
        panel.add(head("Look inside") { addView(ui.button("Done") { enter(Mode.VIEW) }) })
        panel.add(ui.row().apply { fill(height); addView(less); addView(more, LayoutParams(ui.dp(48), ui.dp(48)).apply { marginStart = ui.dp(8) }) }, 8)
        panel.add(slider, 4, ui.dp(44))
        kinds()
        panel.add(kinds, 6)
        panel.add(state, 10)
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, progress: Int, user: Boolean) = show()
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        show()
    }
}
