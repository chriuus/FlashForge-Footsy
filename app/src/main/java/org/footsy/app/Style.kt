package org.footsy.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.min
import kotlin.math.roundToInt

/** Neutral surroundings, so the filament colors are the brightest thing on the screen. One accent marks the next step. */
internal class Look(val night: Boolean) {
    private fun pick(light: String, dark: String) = Color.parseColor(if (night) dark else light)
    val ground = pick("#F1F2F5", "#121317")
    val surface = pick("#FFFFFF", "#1D1F25")
    val well = pick("#EBEDF1", "#2A2D35")
    val line = pick("#D5D9E0", "#3A3E48")
    val ink = pick("#16181D", "#F3F4F7")
    val soft = pick("#596070", "#A7ADBA")
    val accent = pick("#C2005D", "#FF7AB0")
    val onAccent = pick("#FFFFFF", "#2B0015")
    val good = pick("#0A7045", "#62D9A3")
    val warn = pick("#7F4B00", "#FFC872")
    val warnWell = pick("#FFEFD2", "#3B2D14")
    val stage = pick("#DDE1E7", "#17191E")
    val bed = pick("#F6F7F9", "#2B2E36")
    val grid = pick("#DCE0E6", "#3A3E48")

    companion object {
        fun of(context: Context) = Look(context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
    }
}

/** A scroll view that grows with its content up to [most] pixels. */
internal class CappedScroll(context: Context, private val most: Int) : ScrollView(context) {
    override fun onMeasure(width: Int, height: Int) {
        val limit = if (View.MeasureSpec.getMode(height) == View.MeasureSpec.UNSPECIFIED) most else min(most, View.MeasureSpec.getSize(height))
        super.onMeasure(width, View.MeasureSpec.makeMeasureSpec(limit, View.MeasureSpec.AT_MOST))
    }
}

/** One spool seen from the side of its label: a ring of filament with the tool number in the middle. */
@SuppressLint("ViewConstructor")
internal class SpoolView(private val ui: Ui, private val tool: Int, private val hex: String?, private val mark: Mark = Mark.NONE) : View(ui.context) {
    enum class Mark { NONE, READY, LOAD }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onDraw(canvas: Canvas) {
        val look = ui.look
        val r = min(width, height) / 2f - ui.dp(2)
        val x = width / 2f; val y = height / 2f
        val band = r * .42f
        paint.style = Paint.Style.STROKE
        if (hex == null) {
            paint.strokeWidth = ui.dp(2).toFloat()
            paint.color = look.line
            paint.pathEffect = DashPathEffect(floatArrayOf(ui.dp(5).toFloat(), ui.dp(5).toFloat()), 0f)
            canvas.drawCircle(x, y, r - band / 2, paint)
            paint.pathEffect = null
        } else {
            paint.strokeWidth = band
            paint.color = Color.parseColor(hex.take(7))
            canvas.drawCircle(x, y, r - band / 2, paint)
            // Thin edges keep white and black spools visible on any background.
            paint.strokeWidth = ui.dp(1).toFloat()
            paint.color = if (look.night) 0x55FFFFFF else 0x40000000
            canvas.drawCircle(x, y, r, paint)
            canvas.drawCircle(x, y, r - band, paint)
        }
        paint.style = Paint.Style.FILL
        paint.color = if (hex == null) look.soft else look.ink
        paint.typeface = ui.face(700)
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = r * .62f
        canvas.drawText("$tool", x, y - (paint.ascent() + paint.descent()) / 2, paint)
        if (mark == Mark.NONE) return
        val br = ui.dp(9).toFloat()
        val bx = x + r * .72f; val by = y - r * .72f
        paint.color = look.surface
        canvas.drawCircle(bx, by, br + ui.dp(2), paint)
        paint.color = if (mark == Mark.READY) look.good else look.warn
        canvas.drawCircle(bx, by, br, paint)
        val icon = context.getDrawable(if (mark == Mark.READY) R.drawable.ic_check else R.drawable.ic_alert)!!.mutate()
        icon.setTint(look.surface)
        val h = (br * .8f).roundToInt()
        icon.setBounds(bx.roundToInt() - h, by.roundToInt() - h, bx.roundToInt() + h, by.roundToInt() + h)
        icon.draw(canvas)
    }
}

/** The few building blocks that every screen uses. */
internal class Ui(val context: Context) {
    val look = Look.of(context)
    fun dp(n: Int) = (n * context.resources.displayMetrics.density).roundToInt()
    fun face(weight: Int): Typeface = Typeface.create(Typeface.DEFAULT, weight, false)

    fun shape(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    /** Rounded at the top only, for panels that rise from the bottom edge. */
    fun rising(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        val r = dp(radius).toFloat()
        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
    }
    fun touch(under: GradientDrawable, radius: Int) =
        RippleDrawable(ColorStateList.valueOf(if (look.night) 0x33FFFFFF else 0x22000000), under, shape(Color.BLACK, radius))

    fun text(value: CharSequence, size: Int = 16, color: Int = look.ink, weight: Int = 400) = TextView(context).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        typeface = face(weight)
        setLineSpacing(0f, 1.12f)
    }
    fun title(value: CharSequence) = text(value, 18, look.ink, 700).apply { if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true }

    fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    fun row() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    fun card(pad: Int = 18) = column().apply { background = shape(look.surface, 24); setPadding(dp(pad), dp(pad), dp(pad), dp(pad)) }

    enum class Kind { MAIN, QUIET, PLAIN }
    fun button(label: CharSequence, kind: Kind = Kind.QUIET, icon: Int = 0, run: (Button) -> Unit) = Button(context).apply {
        text = label
        isAllCaps = false
        textSize = if (kind == Kind.MAIN) 18f else 16f
        typeface = face(if (kind == Kind.PLAIN) 600 else 700)
        stateListAnimator = null
        minHeight = dp(if (kind == Kind.MAIN) 58 else 50)
        minimumHeight = minHeight
        val ink = when (kind) { Kind.MAIN -> look.onAccent; Kind.QUIET -> look.ink; Kind.PLAIN -> look.accent }
        setTextColor(ink)
        background = touch(shape(when (kind) { Kind.MAIN -> look.accent; Kind.QUIET -> look.well; Kind.PLAIN -> Color.TRANSPARENT }, 18), 18)
        setPadding(dp(16), 0, dp(16), 0)
        if (icon != 0) {
            val image = context.getDrawable(icon)!!.mutate().apply { setTint(ink); setBounds(0, 0, dp(22), dp(22)) }
            // Centered together with the label.
            text = android.text.SpannableStringBuilder("  ").append("  ").append(label).apply {
                setSpan(object : android.text.style.ReplacementSpan() {
                    override fun getSize(p: Paint, t: CharSequence?, s: Int, e: Int, f: Paint.FontMetricsInt?) = dp(22)
                    override fun draw(c: Canvas, t: CharSequence?, s: Int, e: Int, x: Float, top: Int, y: Int, bottom: Int, p: Paint) {
                        c.save(); c.translate(x, (top + bottom - dp(22)) / 2f); image.draw(c); c.restore()
                    }
                }, 0, 1, 0)
            }
            contentDescription = label
        }
        setOnClickListener { run(this) }
    }
    /** Equal parts side by side, with button labels on one line. Very large text gets the full width instead. */
    fun beside(views: List<View>, gap: Int = 10) = LinearLayout(context).apply {
        val stack = context.resources.configuration.fontScale > 1.3f
        orientation = if (stack) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        isBaselineAligned = false
        views.forEachIndexed { i, view ->
            if (view is Button && !stack) {
                view.setPadding(dp(8), 0, dp(8), 0)
                view.maxLines = 1
                view.setAutoSizeTextTypeUniformWithConfiguration(11, 16, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            }
            if (stack) add(view, if (i > 0) gap else 0)
            else addView(view, LinearLayout.LayoutParams(0, -1, 1f).apply { if (i > 0) marginStart = dp(gap) })
        }
    }
    fun enable(view: View, on: Boolean) { view.isEnabled = on; view.alpha = if (on) 1f else .4f }

    /** Round button that floats over a picture or sits in a header. */
    fun round(icon: Int, label: String, on: Boolean = false, under: Int = look.surface, run: () -> Unit) = ImageButton(context).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(if (on) look.onAccent else look.ink)
        background = touch(shape(if (on) look.accent else under, 24), 24)
        contentDescription = label
        tooltipText = label
        isSelected = on
        scaleType = ImageView.ScaleType.CENTER
        setOnClickListener { run() }
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
    }

    /** A few choices side by side. The second line is optional. */
    fun choices(items: List<Triple<String, String?, () -> Unit>>, chosen: Int) = row().apply {
        background = shape(look.well, 18)
        setPadding(dp(4), dp(4), dp(4), dp(4))
        items.forEachIndexed { i, (top, bottom, run) ->
            addView(column().apply {
                gravity = Gravity.CENTER
                minimumHeight = dp(48)
                val on = i == chosen
                background = touch(shape(if (on) look.surface else Color.TRANSPARENT, 14), 14)
                addView(text(top, 14, if (on) look.ink else look.soft, if (on) 700 else 500).apply { gravity = Gravity.CENTER; maxLines = 1 })
                bottom?.let { addView(text(it, 12, look.soft).apply { gravity = Gravity.CENTER; maxLines = 1 }) }
                contentDescription = listOfNotNull(top, bottom).joinToString(", ") + if (on) ", selected" else ""
                isSelected = on
                isClickable = true
                setOnClickListener { if (!on) run() }
            }, LinearLayout.LayoutParams(0, -1, 1f))
        }
    }

    /** One setting with its value. Tapping it opens the choices. */
    fun setting(name: String, value: String, run: () -> Unit) = row().apply {
        minimumHeight = dp(54)
        background = touch(shape(look.well, 16), 16)
        setPadding(dp(16), dp(6), dp(12), dp(6))
        addView(text(name, 16, look.ink, 500))
        addView(text(value, 15, look.soft).apply { gravity = Gravity.END; maxLines = 2 }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
        addView(ImageView(context).apply { setImageResource(R.drawable.ic_down); imageTintList = ColorStateList.valueOf(look.soft); rotation = -90f }, dp(24), dp(24))
        contentDescription = "$name, $value. Change"
        setOnClickListener { run() }
    }

    /** One line of news with an icon: green when all is well, amber when something needs a hand. */
    fun note(value: CharSequence, good: Boolean) = row().apply {
        background = shape(if (good) look.well else look.warnWell, 16)
        setPadding(dp(14), dp(11), dp(14), dp(11))
        addView(ImageView(context).apply {
            setImageResource(if (good) R.drawable.ic_check else R.drawable.ic_alert)
            imageTintList = ColorStateList.valueOf(if (good) look.good else look.warn)
        }, dp(22), dp(22))
        addView(text(value, 15, if (good) look.ink else look.warn, 500), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) })
    }
    fun busy(value: CharSequence) = row().apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        setPadding(0, dp(8), 0, dp(8))
        addView(ProgressBar(context).apply { isIndeterminate = true; indeterminateTintList = ColorStateList.valueOf(look.accent) }, dp(28), dp(28))
        addView(text(value, 16, look.ink, 500), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(14) })
    }
    fun bar() = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100
        progressTintList = ColorStateList.valueOf(look.accent)
        progressBackgroundTintList = ColorStateList.valueOf(look.line)
        indeterminateTintList = ColorStateList.valueOf(look.accent)
    }
    fun dot(hex: String?, size: Int = 28) = View(context).apply {
        background = shape(if (hex == null) Color.TRANSPARENT else Color.parseColor(hex.take(7)), size / 2).apply {
            setStroke(dp(1), if (look.night) 0x55FFFFFF else 0x40000000) }
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    class Item(val title: CharSequence, val detail: String? = null, val hexes: List<String>? = null, val icon: Int = 0,
               val chosen: Boolean = false, val run: () -> Unit)

    /** A panel from the bottom edge. [build] fills it and gets a function that closes it. */
    fun sheet(title: String, message: String? = null, closable: Boolean = true, build: LinearLayout.(close: () -> Unit) -> Unit): Dialog {
        val dialog = Dialog(context, R.style.FootsySheet)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val box = column().apply {
            setPadding(dp(22), dp(22), dp(22), dp(16))
            clipToPadding = false
            addView(text(title, 22, look.ink, 700).apply { isAccessibilityHeading = true })
            message?.let { addView(text(it, 15, look.soft), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }) }
            addView(View(context), 1, dp(12))
            build { dialog.dismiss() }
        }
        val scroll = CappedScroll(context, (context.resources.displayMetrics.heightPixels * .84f).toInt()).apply {
            background = rising(look.surface, 28)
            clipToOutline = true
            addView(box)
            isClickable = true // A tap on the panel itself does not close it.
        }
        // The window covers the screen, so it can keep the panel above the keyboard.
        val room = FrameLayout(context).apply {
            at(scroll, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, min(context.resources.displayMetrics.widthPixels, dp(560)))
            setOnClickListener { if (closable) dialog.cancel() }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            if (android.os.Build.VERSION.SDK_INT >= 30) setOnApplyWindowInsetsListener { v, i ->
                val bars = i.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                val keys = i.getInsets(android.view.WindowInsets.Type.ime()).bottom
                v.setPadding(bars.left, bars.top, bars.right, keys)
                scroll.setPadding(0, 0, 0, if (keys > 0) 0 else bars.bottom)
                i
            }
        }
        dialog.setContentView(room, ViewGroup.LayoutParams(-1, -1))
        dialog.setCancelable(closable)
        dialog.window?.apply {
            setLayout(-1, -1)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.5f)
            if (android.os.Build.VERSION.SDK_INT >= 30) setDecorFitsSystemWindows(false)
            @Suppress("DEPRECATION")
            setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        if ((context as? Activity)?.let { it.isFinishing || it.isDestroyed } != true) dialog.show()
        return dialog
    }

    fun item(entry: Item, close: () -> Unit) = row().apply {
        minimumHeight = dp(56)
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background = touch(shape(if (entry.chosen) look.well else Color.TRANSPARENT, 16), 16)
        entry.hexes?.forEachIndexed { i, hex -> addView(dot(hex), LinearLayout.LayoutParams(dp(28), dp(28)).apply { if (i > 0) marginStart = -dp(9) }) }
        if (entry.icon != 0) addView(ImageView(context).apply {
            setImageResource(entry.icon); imageTintList = ColorStateList.valueOf(look.soft) }, dp(24), dp(24))
        addView(column().apply {
            addView(text(entry.title, 16, look.ink, 500))
            entry.detail?.let { addView(text(it, 13, look.soft)) }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = if (entry.hexes != null || entry.icon != 0) dp(14) else 0 })
        if (entry.chosen) addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_check); imageTintList = ColorStateList.valueOf(look.good) }, dp(22), dp(22))
        contentDescription = listOfNotNull(entry.title, entry.detail, if (entry.chosen) "selected" else null).joinToString(", ")
        setOnClickListener { close(); entry.run() }
    }

    fun list(title: String, message: String? = null, items: List<Item>) = sheet(title, message) { close ->
        items.forEach { addView(item(it, close), LinearLayout.LayoutParams(-1, -2).apply { marginStart = -dp(10); marginEnd = -dp(10) }) }
    }

    fun tell(title: String, message: String, action: String = "OK", run: () -> Unit = {}) = sheet(title, message) { close ->
        addView(button(action, Kind.MAIN) { close(); run() }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }

    fun ask(title: String, message: String, value: String, hint: String, type: Int, most: Int, action: String, done: (String) -> Unit) = sheet(title, message) { close ->
        val field = EditText(context).apply {
            setText(value)
            this.hint = hint
            inputType = type
            filters = arrayOf(android.text.InputFilter.LengthFilter(most))
            setSelection(text.length)
            textSize = 18f
            setTextColor(look.ink)
            setHintTextColor(look.soft)
            background = shape(look.well, 16)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val submit = { close(); done(field.text.toString()) }
        field.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        field.setOnEditorActionListener { _, _, event -> if (event == null || event.action == android.view.KeyEvent.ACTION_DOWN) submit(); true }
        addView(field, -1, -2)
        // Ready to type. The keyboard only opens for a window that already has the focus.
        field.viewTreeObserver.addOnWindowFocusChangeListener(object : android.view.ViewTreeObserver.OnWindowFocusChangeListener {
            override fun onWindowFocusChanged(on: Boolean) {
                if (!on) return
                field.viewTreeObserver.removeOnWindowFocusChangeListener(this)
                field.requestFocus()
                field.post { context.getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(field, 0) }
            }
        })
        addView(button(action, Kind.MAIN) { submit() }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
    }

    fun wait(message: String): Dialog = sheet(message, closable = false) { addView(bar().apply { isIndeterminate = true }, -1, dp(24)) }
}

internal fun LinearLayout.add(view: View, top: Int = 0, height: Int = -2) =
    addView(view, LinearLayout.LayoutParams(-1, height).apply { topMargin = (top * resources.displayMetrics.density).roundToInt() })
internal fun LinearLayout.fill(view: View, start: Int = 0) =
    addView(view, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = (start * resources.displayMetrics.density).roundToInt() })
internal fun FrameLayout.at(view: View, gravity: Int, width: Int = -2, height: Int = -2) =
    addView(view, FrameLayout.LayoutParams(width, height, gravity))

/** Time as people say it. */
internal fun duration(seconds: Double): String {
    val minutes = (seconds / 60).roundToInt()
    return if (minutes < 1) "under a minute" else if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
}
