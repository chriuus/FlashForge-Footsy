package org.footsy.app

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    internal val mint = Color.parseColor("#74ECD0")
    private val soft = Color.parseColor("#B4C9CB")
    private lateinit var body: LinearLayout
    private lateinit var open: Button
    private lateinit var inspector: ScrollView
    private var viewport: PlateView? = null
    private var unregisterBack: (() -> Unit)? = null
    internal fun dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()
    internal fun loading(message: Int) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        setPadding(dp(16),dp(16),dp(16),dp(16))
        background = shape(Color.parseColor("#20373F"), 16)
        addView(ProgressBar(context).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(mint)
        }, dp(32), dp(32))
        addView(TextView(context).apply {
            setPadding(dp(14),0,0,0)
            setText(message)
            setTextColor(Color.WHITE)
            textSize = 16f
        })
    }
    internal fun shape(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    internal fun LinearLayout.label(value: String, size: Int = 15, ink: Int = soft, bold: Boolean = false) =
        TextView(context).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(ink)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(5), 0, dp(5))
        }.also { addView(it) }

    /** Inputs stay fixed while the engine works on them. */
    private var lock: ((Boolean) -> Unit)? = null
    internal fun slicing(active: Boolean) { lock?.invoke(active) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0E1B20"))
            setOnApplyWindowInsetsListener { v, insets ->
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                insets
            }
        }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(26), dp(22), dp(32))
            addView(ImageView(context).apply { setImageResource(R.drawable.footsy) }, dp(58), dp(58))
            label("FlashForge Footsy", 30, Color.WHITE, true)
            label("CREATOR 5 SERIES    /    PROJECT INSPECTOR", 12, mint, true)
            label("Inspect the colors and arrange a 3MF on a Creator 5 plate.")
            open = Button(context).apply {
                setText(R.string.open_file)
                isAllCaps = false
                setTextColor(Color.parseColor("#102329"))
                background = shape(mint, 14)
                setOnClickListener {
                    val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                        putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                    }
                    @Suppress("DEPRECATION")
                    startActivityForResult(pick, 1)
                }
            }
            addView(open, LinearLayout.LayoutParams(-1, dp(52)).apply { setMargins(0,dp(18),0,dp(14)) })
            body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            addView(body)
            label(if (CreatorExport.available(context)) "Offline  ·  Save a Creator 5 copy from Filaments  ·  128 MiB limit"
                else "Offline preview build  ·  Read only  ·  128 MiB limit", 13)
            label("Layout changes stay in memory. " +
                if (SliceEngine.available(context)) "Printing is unavailable." else "Slicing and printing are unavailable.", 13)
        }
        scroll.addView(page)
        inspector = scroll
        setContentView(inspector)
        // Output left behind by an earlier process that was killed.
        if (SliceJobs.input == null) SliceJobs.clear(this)
        (lastNonConfigurationInstance as? Session)?.let { (project, export) ->
            conversion = export
            render(project)
            val index = savedInstanceState?.getInt("plate",-1) ?: -1
            if (savedInstanceState?.getBoolean("layers") == true) showLayers()
            else if (index in project.plates.indices) showPlate(project,index)
        }
    }

    private var displayed: Project? = null
    private data class Session(val project: Project, val export: CreatorExport?)
    private var conversion: CreatorExport? = null
    override fun onSaveInstanceState(outState: Bundle) {
        viewport?.let { outState.putInt("plate",displayed?.plates?.indexOf(it.plate) ?: -1) }
        outState.putBoolean("layers",layers != null)
        super.onSaveInstanceState(outState)
    }
    @Deprecated("Platform retention for this small read-only screen")
    override fun onRetainNonConfigurationInstance(): Any? = displayed?.let { Session(it,conversion) }

    @Deprecated("Platform document picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (requestCode != 1 || resultCode != RESULT_OK || uri.scheme != "content") return
        open.isEnabled = false
        displayed = null
        conversion = null
        SliceJobs.clear(this)
        lock = null
        body.removeAllViews()
        body.addView(loading(R.string.opening_project))
        inspector.scrollTo(0,0)
        worker.execute {
            val result = try {
                CreatorExport.inspect(this, uri)
            } catch (_: Exception) { null }
            runOnUiThread {
                if (!isDestroyed && !isFinishing) {
                    open.isEnabled = true
                    body.removeAllViews()
                    if (result != null) {
                        conversion = result.second
                        result.second?.let { export -> loaded()?.let { spools -> export.options.forEach { it.arrange(spools) } } }
                        render(result.first)
                        if (result.first.plates.isNotEmpty()) showPlate(result.first)
                    }
                    else body.label("Couldn’t read this project. Choose a Bambu Studio 3MF with supported filament settings, up to 128 MiB.", 16, Color.parseColor("#FFC591"))
                }
            }
        }
    }

    private fun render(p: Project): Unit = with(body) {
        displayed = p
        if (p.plates.isNotEmpty()) {
            val preview = Button(context).apply {
                setText(R.string.view_plate)
                isAllCaps = false
                setOnClickListener {
                    val n = conversion?.selected?.plate
                    showPlate(p,p.plates.indexOfFirst { it.number == n }.coerceAtLeast(0))
                }
            }
            addView(preview)
            conversion?.let { conversionPanel(p,it,preview) }
        } else label(p.previewIssue ?: "Plate preview unavailable. This project has missing or unsupported geometry.",14,Color.parseColor("#FFCE89"))
        label("Source file", 16, mint, true)
        label("${p.physical.size} physical  ·  ${p.mixes.size} mixed  ·  ${p.rows.size} total", 19, Color.WHITE, true)
        label("These are the source definitions, including unused colors. Loaded spools have not been checked.", 14)
        if (p.mixes.isNotEmpty()) {
            label("Gradients  ${p.gradients}     /     Mixed sublayers  ${if (p.sublayers) "on" else "off"}", 14, mint)
        }
        label("Physical filaments", 18, Color.WHITE, true)
        for (row in p.physical) swatch(row, row.material + "    " + row.hex)
        if (p.mixes.isNotEmpty()) label("Mix recipes", 18, Color.WHITE, true)
        for (row in p.mixes) {
            val recipe = row.recipe!!
            val g = recipe.gradient
            val info = if (g != null) {
                "Slots ${recipe.ids.joinToString(" + ")}   ·   first ${percent(g.range[0])} → ${percent(g.range[1])}" +
                    (if (g.curve.isNotEmpty()) "   ·   custom curve" else "") +
                    (if (g.perPart) "   ·   per part" else "")
            } else recipe.ids.zip(recipe.ratios).joinToString("  +  ") { (id, ratio) -> "#$id  ${percent(ratio)}" }
            swatch(row, info)
        }
    }

    private fun percent(value: Double) = java.text.NumberFormat.getPercentInstance().apply {
        maximumFractionDigits = 2
    }.format(value)

    private fun swatch(row: ColorRow, detail: String) {
        body.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = shape(Color.parseColor("#1C3138"), 12)
            addView(View(context).apply {
                background = shape(Color.parseColor(row.hex.take(7)), 8).apply { setStroke(dp(1), 0x50FFFFFF) }
            }, dp(30), dp(30))
            label("   ${row.id}     ", 15, Color.WHITE, true)
            label(detail, 14)
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
    }

    private fun conversionPanel(project: Project, export: CreatorExport, preview: Button) = with(body) {
        label("Creator 5  ·  OpenCreator", 20, Color.WHITE, true)
        val plate = export.selected.plate
        val selector = if (export.options.size > 1) Button(context).apply {
            isAllCaps = false
            text = getString(R.string.select_plate, export.selected.label)
            setOnClickListener {
                android.app.AlertDialog.Builder(context).setTitle("Choose plates to save")
                    .setItems(export.options.map { it.label }.toTypedArray()) { _, i ->
                        export.selected = export.options[i]
                        body.removeAllViews()
                        render(project)
                    }.show()
            }
        } else null
        if (selector != null) {
            if (export.options.first().plate != null)
                label("Save one plate at a time. Each plate has its own tool assignments.",14)
            addView(selector)
        }
        if (export.slots.isEmpty()) {
            label(export.message,14,Color.parseColor("#FFCE89"))
            return@with
        }
        val combine = export.slots.size > 4
        if (combine) {
            label("${export.slots.size} colors on 4 tools",18,Color.WHITE,true)
            label("The Creator 5 loads four spools. Footsy picked the four that recreate this model best and mixes or " +
                "combines the rest. Tap a spool or a color to change it, then check the 3D view.",14,Color.parseColor("#FFCE89"))
        } else label("Load these spools. Tap a spool to change it, or a color to choose how it prints.",14)
        val counts = label("",15,mint)
        val slicer = if (SliceEngine.available(context)) SlicePanel(this@MainActivity, project, export) else null
        val colors = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val spools = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val tuning = LinearLayout(context)
        addView(spools)
        val mapped = label("",14)
        addView(tuning,LinearLayout.LayoutParams(-1,-2).apply { setMargins(0,dp(8),0,dp(8)) })
        addView(colors)
        val blended = label("",13)
        var locked = false
        fun refresh() {
            val choice = export.choice!!
            val changed = choice.changed(project.rows)
            counts.text = listOfNotNull("${choice.used.size}/4 tools", choice.mixed.size.takeIf { it > 0 }?.let { "$it mixed" },
                (changed - choice.mixed.toSet()).size.takeIf { it > 0 }?.let { "$it combined" },
                export.selected.mixes.takeIf { it > 0 }?.let { "$it author mixes" }, export.message).joinToString("  ·  ")
            val change = { next: ToolChoice ->
                export.selected.choice = next
                refresh()
                slicer?.refresh()
                Unit
            }
            fun View.locks() = apply { isEnabled = !locked; if (locked) alpha = .5f }
            spools.removeAllViews()
            spools.addView(spoolBar(export,change).apply { for (i in 0 until childCount) getChildAt(i).locks() })
            tuning.removeAllViews()
            fun tune(text: String, run: () -> Unit) = tuning.addView(Button(context).apply {
                this.text = text
                isAllCaps = false
                setOnClickListener { run() }
            }.locks(),LinearLayout.LayoutParams(0,-2,1f))
            val here = loaded()
            mapped.text = if (here == null) "Tap My printer to tell Footsy which spools are loaded. It then puts each color on the tool that already has it."
                else {
                    val (ready, rest) = choice.used.partition { tool -> here[tool]?.let { ToolChoice.same(it,choice.spools.getValue(tool)) } == true }
                    val (near, need) = rest.partition { tool -> here[tool]?.let { ToolChoice.near(it,choice.spools.getValue(tool)) } == true }
                    fun tools(list: List<Int>) = "Tool " + list.joinToString(", ")
                    listOfNotNull(if (ready.isEmpty()) null else "Already on your printer: ${tools(ready)}.",
                        if (near.isEmpty()) null else "Similar color on your printer: ${tools(near)}.",
                        if (need.isEmpty()) null else "Load ${tools(need)}.").joinToString(" ")
                }
            tune("Spools") { chooseSet(export,change) }
            tune("My printer") { printerSpools(export,change) }
            tune("%.2f mm".format(choice.height ?: export.selected.height)) { chooseHeight(export,change) }
            colors.removeAllViews()
            for (row in export.slots) colors.addView(colorRow(export,row,change).locks(),
                LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = dp(6) })
            blended.visibility = if (choice.mixed.isEmpty()) View.GONE else View.VISIBLE
            blended.text = "Mixed colors alternate whole layers, so they blend on sides and slopes. Flat tops show one spool. " +
                "Colors on screen are an estimate. " + if ((choice.height ?: export.selected.height) > .13)
                    "At this layer height you may see stripes up close. 0.08 to 0.12 mm blends better but takes longer." else ""
        }
        fun lockColors(on: Boolean) { locked = on; refresh() }
        refresh()
        label("Uses the file’s original layout and a fitted prime tower for multiple tools. Preview edits stay here. Review the saved copy in Orca before printing.",14)
        val status = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val save = Button(context).apply {
            if (plate == null) setText(R.string.save_copy) else text = getString(R.string.save_plate,plate)
            isAllCaps = false
            background = shape(mint,14)
            setTextColor(Color.parseColor("#102329"))
            setOnClickListener {
                val choice = export.choice!!
                open.isEnabled = false
                selector?.isEnabled = false
                preview.isEnabled = false
                isEnabled = false
                lockColors(true)
                status.removeAllViews()
                status.addView(loading(R.string.converting_project))
                worker.execute {
                    val result = runCatching { export.save(applicationContext, project, choice, plate) }
                    runOnUiThread {
                        if (isDestroyed || isFinishing) return@runOnUiThread
                        open.isEnabled = true
                        selector?.isEnabled = true
                        preview.isEnabled = true
                        isEnabled = true
                        lockColors(false)
                        status.removeAllViews()
                        result.onSuccess { status.label(it.summary,14,mint) }.onFailure { problem ->
                            status.label((problem as? TowerSpace)?.message ?: "Couldn’t create a copy. Reopen the original and check its geometry, tower clearance and available storage.",14,Color.parseColor("#FFCE89"))
                        }
                    }
                }
            }
        }
        addView(save,LinearLayout.LayoutParams(-1,dp(52)).apply { setMargins(0,dp(8),0,dp(8)) })
        addView(status)
        slicer?.let {
            lock = { active ->
                listOfNotNull(selector, save).forEach {
                    it.isEnabled = !active
                    it.alpha = if (active) .5f else 1f
                }
                if (locked != active) lockColors(active)
            }
            addView(it)
            it.refresh()
        }
    }

    private fun dot(hex: String, text: String) = android.text.SpannableStringBuilder()
        .append("⬤",android.text.style.ForegroundColorSpan(Color.parseColor(hex.take(7))),0).append("   ").append(text)

    private fun chip(hex: String?, size: Int = 30) = View(this).apply {
        background = shape(if (hex == null) Color.TRANSPARENT else Color.parseColor(hex.take(7)),7).apply { setStroke(dp(1),0x50FFFFFF) }
        layoutParams = LinearLayout.LayoutParams(dp(size),dp(size))
    }

    private fun describe(blend: Blend) = blend.tool?.let { "Tool $it" } ?:
        blend.parts.toSortedMap().entries.joinToString(" + ") { (tool, layers) -> if (layers == 1) "T$tool" else "$layers× T$tool" }

    /** One source color: how it looks in the file, what it prints as, and the tools that make it. */
    private fun colorRow(export: CreatorExport, row: ColorRow, change: (ToolChoice) -> Unit): View {
        val choice = export.choice!!
        val blend = choice.blends.getValue(row.id)
        val look = choice.look(blend)
        val same = look.equals(row.hex.take(7),true)
        val line = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10),dp(8),dp(10),dp(8))
            background = shape(Color.parseColor("#1C3138"),12)
        }
        line.addView(chip(row.hex))
        if (!same) {
            line.label("  →  ",16,Color.WHITE,true)
            line.addView(chip(look))
        }
        line.label("   #${row.id}" + if (same) "   ${row.hex.take(7)}" else if (blend.tool == null) "   mixed" else "   combined",15,Color.WHITE)
        line.addView(View(this),LinearLayout.LayoutParams(0,1,1f))
        line.label(describe(blend) + "  ▾",15,mint,true)
        line.contentDescription = "Color ${row.id}, " + (if (same) "" else "changes, ") + "printed with ${describe(blend)}. Change"
        line.minimumHeight = dp(48)
        line.setOnClickListener {
            val ranked = export.selected.ranked(row,choice)
            val options = ranked.filter { it.tool != null } + ranked.filter { it.tool == null }.take(6)
            android.app.AlertDialog.Builder(this).setTitle("Print color #${row.id} with")
                .setItems(options.map { dot(choice.look(it), describe(it) + when (it) {
                    blend -> "   (now)"; ranked.first() -> "   (closest)"; else -> "" }) }.toTypedArray()) { _, i ->
                    change(choice.print(row.id,options[i])) }.show()
        }
        return line
    }

    /** The four spools side by side. A dimmed spool is loaded but not needed. */
    private fun spoolBar(export: CreatorExport, change: (ToolChoice) -> Unit) = LinearLayout(this).apply {
        val choice = export.choice!!
        for (tool in 1..4) addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0,dp(8),0,dp(8))
            background = shape(Color.parseColor("#20373F"),12)
            val hex = choice.spools[tool]
            addView(chip(hex,34))
            label("Tool $tool",13,if (hex == null) soft else Color.WHITE,true).gravity = Gravity.CENTER_HORIZONTAL
            alpha = if (tool in choice.used) 1f else .55f
            contentDescription = "Tool $tool, " + (hex?.let { "spool ${it.take(7)}" + if (tool in choice.used) "" else ", not needed" } ?: "empty") + ". Change"
            setOnClickListener { chooseSpool(export,tool,change) }
        },LinearLayout.LayoutParams(0,-2,1f).apply { if (tool > 1) marginStart = dp(6) })
    }

    private fun chooseSpool(export: CreatorExport, tool: Int, change: (ToolChoice) -> Unit) {
        val choice = export.choice!!
        val current = choice.spools[tool]
        fun load(hex: String?) {
            val spools = if (hex == null) choice.spools - tool else choice.spools + (tool to hex)
            change(export.selected.fit(spools,choice.height))
        }
        val options = mutableListOf<Pair<CharSequence, () -> Unit>>()
        for (row in export.slots) if (choice.spools.values.none { it.equals(row.hex,true) })
            options.add(dot(row.hex,"Load color #${row.id}") to { load(row.hex) })
        for ((name, hex) in ToolChoice.BASICS) if (choice.spools.values.none { it.equals(hex,true) })
            options.add(dot(hex,"Load $name") to { load(hex) })
        options.add("Enter a color code" to { askColor(tool,current,::load) })
        for (other in 1..4) if (other != tool && (current != null || other in choice.spools))
            options.add("Swap with Tool $other" to { change(choice.swap(tool,other)) })
        if (current != null && choice.spools.size > 1) options.add("Leave Tool $tool empty" to { load(null) })
        android.app.AlertDialog.Builder(this).setTitle("Spool on Tool $tool")
            .setItems(options.map { it.first }.toTypedArray()) { _, i -> options[i].second() }.show()
    }

    private fun askColor(tool: Int, current: String?, done: (String) -> Unit) {
        val field = android.widget.EditText(this).apply {
            setText(current?.take(7) ?: "#")
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            filters = arrayOf(android.text.InputFilter.LengthFilter(7))
            setSelection(text.length)
        }
        android.app.AlertDialog.Builder(this).setTitle("Color of the spool on Tool $tool")
            .setMessage("The code is often printed on the spool or its product page, for example #0086D6.")
            .setView(field).setNegativeButton("Cancel",null).setPositiveButton("OK") { _, _ ->
                val hex = "#" + field.text.toString().trim().removePrefix("#")
                if (Regex("#[0-9A-Fa-f]{6}").matches(hex)) done(hex.uppercase(java.util.Locale.ROOT))
                else android.widget.Toast.makeText(this,"Use six digits or letters A to F after the #.",android.widget.Toast.LENGTH_LONG).show()
            }.show()
    }

    /** What the user says is on the printer. Footsy does not read it from the printer yet. */
    private fun saveLoaded(spools: Map<Int, String>) = getPreferences(MODE_PRIVATE).edit().remove("spools")
        .putString("loaded",spools.entries.joinToString(" ") { "${it.key}=${it.value.take(7)}" }).apply()
    private fun loaded(): Map<Int, String>? = runCatching {
        getPreferences(MODE_PRIVATE).getString("loaded",null)!!.split(' ').associate { it.substringBefore('=').toInt() to it.substringAfter('=') }
            .also { spools -> require(spools.all { (t, hex) -> t in 1..4 && Regex("#[0-9A-Fa-f]{6}").matches(hex) }) }
    }.getOrNull()

    private fun printerSpools(export: CreatorExport, change: (ToolChoice) -> Unit) {
        val here = loaded().orEmpty()
        val choice = export.choice!!
        /** Mapping again keeps the chosen colors and only moves them between tools. */
        fun save(spools: Map<Int, String>) {
            if (spools.isEmpty()) getPreferences(MODE_PRIVATE).edit().remove("loaded").apply() else saveLoaded(spools)
            export.options.forEach { if (it !== export.selected && it.choice == it.suggested) it.arrange(spools) }
            change(choice.arrange(spools))
        }
        val options = mutableListOf<Pair<CharSequence, () -> Unit>>()
        for (tool in 1..4) options.add((here[tool]?.let { dot(it,"Tool $tool   $it") } ?: "Tool $tool   not set") to {
            val picks = mutableListOf<Pair<CharSequence, () -> Unit>>()
            for ((name, hex) in ToolChoice.BASICS + listOf("Red" to "#C12E1F", "Orange" to "#FF6A13", "Green" to "#00AE42", "Blue" to "#0A2989", "Purple" to "#5E43B7", "Gray" to "#8E9089"))
                picks.add(dot(hex,name) to { save(here + (tool to hex)); printerSpools(export,change) })
            picks.add("Enter a color code" to { askColor(tool,here[tool]) { save(here + (tool to it)); printerSpools(export,change) } })
            if (tool in here) picks.add("Empty" to { save(here - tool); printerSpools(export,change) })
            android.app.AlertDialog.Builder(this).setTitle("On Tool $tool now").setItems(picks.map { it.first }.toTypedArray()) { _, i -> picks[i].second() }.show()
            Unit
        })
        options.add("Same as this plate shows" to { save(choice.spools) })
        android.app.AlertDialog.Builder(this).setTitle("Spools on your printer")
            .setItems(options.map { it.first }.toTypedArray()) { _, i -> options[i].second() }
            .setNegativeButton("Close",null).apply {
                if (here.isNotEmpty()) setPositiveButton("Print with these") { _, _ -> change(export.selected.fit(here,choice.height)) }
            }.show()
    }

    private fun chooseSet(export: CreatorExport, change: (ToolChoice) -> Unit) {
        val height = export.choice!!.height
        val option = export.selected
        val basics = ToolChoice.BASICS.toMap()
        val here = loaded().orEmpty()
        fun set(vararg names: String) = names.withIndex().associate { (i, n) -> i + 1 to basics.getValue(n) }
        val own = option.suggested!!.spools
        val sets = listOfNotNull("Best color, from any spools" to { option.best((option.slots.map { it.hex } + basics.values + here.values),height) },
            "This model’s colors, with mixing" to { option.fit(own,height) },
            "This model’s colors, no mixing" to { option.fit(own,height,false) },
            here.takeIf { it.isNotEmpty() }?.let { "What’s on my printer" to { option.fit(it,height) } },
            "Cyan, magenta, yellow, black" to { option.fit(set("Cyan","Magenta","Yellow","Black"),height) },
            "Cyan, magenta, yellow, white" to { option.fit(set("Cyan","Magenta","Yellow","White"),height) })
        android.app.AlertDialog.Builder(this).setTitle("Which spools do you want to use?")
            .setItems(sets.map { it.first }.toTypedArray()) { _, i ->
                // Comparing every set of four can take a moment for a model with many colors.
                val wait = android.app.AlertDialog.Builder(this).setMessage("Matching colors…").setCancelable(false).show()
                worker.execute {
                    val next = runCatching { sets[i].second().arrange(here) }.getOrNull()
                    runOnUiThread {
                        if (isDestroyed || isFinishing) return@runOnUiThread
                        wait.dismiss()
                        if (next != null && export === conversion && export.selected === option) change(next)
                    }
                }
            }.show()
    }

    private fun chooseHeight(export: CreatorExport, change: (ToolChoice) -> Unit) {
        val choice = export.choice!!
        val option = export.selected
        val heights = listOf<Double?>(null) + ToolChoice.HEIGHTS.filter { it != option.height }.reversed()
        android.app.AlertDialog.Builder(this).setTitle("Layer height")
            .setItems(heights.map { h -> if (h == null) "%.2f mm, from the file".format(option.height) else
                "%.2f mm".format(h) + if (h < option.height) ", about %.1f× the layers".format(option.height/h) else "" }.toTypedArray()) { _, i ->
                // A choice made by hand stays. Automatic mixes are matched again, since thin layers allow longer patterns.
                val auto = choice == option.fit(choice.spools,choice.height)
                change(if (auto) option.fit(choice.spools,heights[i]) else choice.copy(height = heights[i])) }.show()
    }

    private var layers: LayerScreen? = null

    /** Take over the screen until Back. Older versions use onKeyUp. */
    private fun cover(panel: View, close: () -> Unit) {
        unregisterBack?.invoke()
        unregisterBack = null
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val callback = android.window.OnBackInvokedCallback { close() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
            unregisterBack = { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback) }
        }
        setContentView(panel)
    }

    internal fun showLayers() {
        val done = SliceJobs.state as? SliceJobs.Done ?: return
        val project = displayed ?: return
        val input = SliceJobs.input ?: return
        val file = done.paths ?: return
        if (input.project !== project) return
        val screen = LayerScreen(this, project, input, file, ::closeLayers)
        layers = screen
        cover(screen, ::closeLayers)
    }

    private fun closeLayers() {
        unregisterBack?.invoke()
        unregisterBack = null
        layers = null
        setContentView(inspector)
    }

    private fun closePlate() {
        unregisterBack?.invoke()
        unregisterBack = null
        val number = viewport?.plate?.number
        viewport = null
        conversion?.let { export ->
            if (export.selected.plate != null && number != export.selected.plate) {
                export.options.firstOrNull { it.plate == number }?.let {
                    export.selected = it
                    body.removeAllViews()
                    render(requireNotNull(displayed))
                    inspector.scrollTo(0,0)
                }
            }
        }
        setContentView(inspector)
    }

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 33 && keyCode == android.view.KeyEvent.KEYCODE_BACK &&
            !event.isCanceled && (viewport != null || layers != null)) {
            if (layers != null) closeLayers() else closePlate()
            return true
        }
        return super.onKeyUp(keyCode,event)
    }

    override fun onResume() { super.onResume(); viewport?.onResume(); layers?.view?.onResume() }
    override fun onPause() { viewport?.onPause(); layers?.view?.onPause(); super.onPause() }

    private fun showPlate(p: Project, index: Int = 0) {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0E1B20"))
            setOnApplyWindowInsetsListener { v, i ->
                @Suppress("DEPRECATION")
                v.setPadding(dp(16)+i.systemWindowInsetLeft,i.systemWindowInsetTop+dp(8),
                    dp(16)+i.systemWindowInsetRight,i.systemWindowInsetBottom+dp(12))
                i
            }
        }
        fun row() = LinearLayout(this).also { panel.addView(it,-1,-2) }
        fun LinearLayout.control(title: String): Button {
            val b = Button(context).apply {
                text = title
                isAllCaps = false
                textSize = 14f
                setPadding(dp(3),0,dp(3),0)
            }
            addView(b,LinearLayout.LayoutParams(0,dp(48),1f).apply { setMargins(dp(2),dp(2),dp(2),dp(2)) })
            return b
        }
        fun Button.active(on: Boolean) {
            background = shape(if (on) mint else Color.parseColor("#20373F"),12)
            setTextColor(if (on) Color.parseColor("#0E1B20") else Color.WHITE)
        }
        val title = TextView(this).apply { textSize = 21f; setTextColor(Color.WHITE); setTypeface(typeface,Typeface.BOLD) }
        panel.addView(title)
        val summary = TextView(this).apply { textSize = 14f; setTextColor(mint) }
        panel.addView(summary)
        val status = TextView(this).apply { textSize = 14f; minLines = 2 }
        val view = PlateView(this,p) { detail ->
            val w = viewport?.plate?.warning()
            status.setTextColor(if (w == null) soft else Color.parseColor("#FFCE89"))
            status.text = listOfNotNull(detail,w).joinToString("\n")
        }
        viewport = view
        if (index != 0) view.switch(p.plates[index],false)
        val stage = FrameLayout(this)
        val busy = loading(R.string.preparing_preview)
        view.whenReady { stage.removeView(busy) }
        stage.addView(view,-1,-1)
        stage.addView(busy,FrameLayout.LayoutParams(-2,-2,Gravity.CENTER))
        panel.addView(stage,LinearLayout.LayoutParams(-1,0,1f))
        panel.addView(status)
        val height = TextView(this).apply { textSize = 13f; setTextColor(soft) }
        panel.addView(height)
        val slider = SeekBar(this).apply { max = 100; progress = 100 }
        panel.addView(slider,-1,dp(42))
        val sectionModes = row()
        val painted = sectionModes.control("Painted outline")
        val walls = sectionModes.control("Wall preview")
        val modes = row()
        val orbit = modes.control("3D view")
        val move = modes.control("Move")
        val section = modes.control("Section")
        val reset = modes.control("Reset")
        val actions = row()
        val colors = actions.control("Filaments")
        val look = actions.control("")
        val tower = actions.control("Tower")
        val prevLayer = actions.control("− 1")
        val nextLayer = actions.control("+ 1")
        prevLayer.contentDescription = "Previous section"
        nextLayer.contentDescription = "Next section"
        val next = if (p.plates.size > 1) actions.control("Next plate") else null
        val note = TextView(this).apply { textSize = 12f; setTextColor(soft); setPadding(dp(2),dp(8),0,0) }
        panel.addView(note)
        var planes: SectionPlanes? = null
        var wallMode = false
        var updating = false
        view.onSectionResult { count ->
            if (planes != null) {
                status.setTextColor(if (count<0) Color.parseColor("#FFCE89") else soft)
                status.text = when {
                    count == -3 -> getString(R.string.wall_settings)
                    count == -2 -> getString(R.string.wall_open)
                    count < 0 -> getString(R.string.section_limit)
                    wallMode && count == 0 -> getString(R.string.wall_empty)
                    wallMode -> getString(R.string.wall_loops,count)
                    count == 0 -> getString(R.string.section_empty)
                    else -> getString(R.string.section_hint)
                }
            }
        }
        fun setHeight(progress: Int) {
            if (updating) return
            planes?.let { grid ->
                val z = grid.center(progress)
                height.text = getString(R.string.section_height,progress+1,grid.count,z)
                prevLayer.isEnabled = progress > 0
                nextLayer.isEnabled = progress < grid.count-1
                view.sectionAt(z,wallMode)
                return
            }
            view.clip(progress)
            height.text = if (progress==100) "Full height   •   Slide to cut away the surface"
            else "Geometry cutaway   •   %.1f mm".format(view.plate.objects.maxOf { it.initial.height }*progress/100)
        }
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, progress: Int, user: Boolean) = setHeight(progress)
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        var original = false
        fun refresh() {
            val plate = view.plate
            val choice = conversion?.covering(plate.number)?.choice
            val combined = choice != null && choice.changed(p.rows).isNotEmpty()
            look.visibility = if (combined) View.VISIBLE else View.GONE
            look.active(original)
            look.setText(if (original) R.string.look_original else R.string.look_printed)
            view.paint(if (combined && !original) p.rows.map { it.copy(hex = choice!!.printed(it,p.rows).hex) } else p.rows)
            title.text = getString(R.string.plate_title,plate.number)
            val ids = plate.spools(p)
            val mixes = plate.colors.count { p.rows[it-1].recipe != null }
            summary.text = getString(R.string.plate_summary,ids.joinToString(),mixes)
            val warn = plate.warning()
            status.text = listOfNotNull(if (view.moving) "Drag a model or amber tower • pinch to zoom"
                else "Drag to orbit • pinch to zoom",warn).joinToString("\n")
            status.setTextColor(if (warn==null) soft else Color.parseColor("#FFCE89"))
            val inspecting = planes != null
            sectionModes.visibility = if (inspecting) View.VISIBLE else View.GONE
            painted.active(!wallMode)
            walls.active(wallMode)
            orbit.active(!view.moving && !inspecting); move.active(view.moving); reset.active(false)
            section.active(inspecting)
            for (step in listOf(prevLayer,nextLayer)) {
                step.visibility = if (inspecting) View.VISIBLE else View.GONE
                step.active(false)
            }
            colors.active(false); next?.active(false)
            tower.visibility = if (plate.tower==null || inspecting) View.GONE else View.VISIBLE
            tower.active(plate.showTower)
            tower.setText(if (plate.showTower) R.string.tower_on else R.string.bin_mode)
            note.setText(when {
                inspecting && wallMode -> R.string.note_walls
                inspecting -> R.string.note_section
                plate.tower == null -> R.string.note_no_tower
                plate.showTower -> R.string.note_tower
                else -> R.string.note_bin
            })
            setHeight(slider.progress)
        }
        fun mode(plate: Plate, moving: Boolean, inspecting: Boolean, resetHeight: Boolean = false) {
            val old = slider.progress
            val wasSection = planes != null
            if (!inspecting) wallMode = false
            updating = true
            view.switch(plate,moving)
            planes = if (inspecting) SectionPlanes(p.layout,plate.objects.maxOf { it.initial.height }) else null
            slider.max = planes?.let { it.count-1 } ?: 100
            slider.progress = when {
                inspecting -> slider.max/2
                resetHeight || wasSection -> 100
                else -> old
            }
            updating = false
            refresh()
        }
        orbit.setOnClickListener { mode(view.plate,false,false) }
        move.setOnClickListener { mode(view.plate,true,false) }
        painted.setOnClickListener { wallMode=false; refresh() }
        walls.setOnClickListener { wallMode=true; refresh() }
        section.setOnClickListener { mode(view.plate,false,true) }
        prevLayer.setOnClickListener { slider.incrementProgressBy(-1) }
        nextLayer.setOnClickListener { slider.incrementProgressBy(1) }
        look.setOnClickListener { original = !original; refresh() }
        reset.setOnClickListener {
            if (planes==null) view.plate.reset()
            mode(view.plate,view.moving,planes!=null,true)
        }
        colors.setOnClickListener { closePlate() }
        tower.setOnClickListener { view.plate.showTower = !view.plate.showTower; refresh() }
        next?.setOnClickListener {
            mode(p.plates[(p.plates.indexOf(view.plate)+1)%p.plates.size],view.moving,planes!=null,true)
        }
        refresh()
        cover(panel) { closePlate() }
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }
}
