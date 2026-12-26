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
    private val mint = Color.parseColor("#74ECD0")
    private val soft = Color.parseColor("#B4C9CB")
    private lateinit var body: LinearLayout
    private lateinit var open: Button
    private fun dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()
    private fun shape(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    private fun LinearLayout.label(value: String, size: Int = 15, ink: Int = soft, bold: Boolean = false) {
        addView(TextView(context).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(ink)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(5), 0, dp(5))
        })
    }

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
            label("Check the colors in a Bambu Studio project before preparing your plate.")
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
            label("Offline preview build  ·  Read only  ·  128 MiB limit", 13)
            label("Plate editing, slicing and printing are still in development.", 13)
        }
        scroll.addView(page)
        setContentView(scroll)
        (lastNonConfigurationInstance as? Project)?.let { render(it) }
    }

    private var displayed: Project? = null
    @Deprecated("Platform retention for this small read-only screen")
    override fun onRetainNonConfigurationInstance(): Any? = displayed

    @Deprecated("Platform document picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (requestCode != 1 || resultCode != RESULT_OK || uri.scheme != "content") return
        open.isEnabled = false
        displayed = null
        body.removeAllViews()
        body.label("Reading project…")
        worker.execute {
            val result = try {
                contentResolver.openInputStream(uri)?.use { ProjectReader.inspect(it, cacheDir) }
            } catch (_: Exception) { null }
            runOnUiThread {
                if (!isDestroyed && !isFinishing) {
                    open.isEnabled = true
                    body.removeAllViews()
                    if (result != null) render(result)
                    else body.label("Couldn’t read this project. Choose a Bambu Studio 3MF with supported filament settings, up to 128 MiB.", 16, Color.parseColor("#FFC591"))
                }
            }
        }
    }

    private fun render(p: Project) = with(body) {
        displayed = p
        label("${p.physical.size} physical  ·  ${p.mixes.size} mixed  ·  ${p.rows.size} total", 19, Color.WHITE, true)
        label("These are definitions in the file. Unused spools are included. Required tools have not been checked.", 14)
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

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }
}
