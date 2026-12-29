package org.footsy.app

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.widget.ImageView
import android.widget.LinearLayout

/** The last look before any print: what prints, with which spools, and whether the bed is empty. Nothing starts without this. */
internal fun Ui.startSheet(picture: Bitmap?, time: String, grams: Double?, used: Set<Int>, colors: Map<Int, String>,
                           spools: Map<Int, Spool>, start: () -> Unit) = sheet("Start this print?") { close ->
    add(row().apply {
        picture?.let { addView(ImageView(context).apply {
            setImageBitmap(it)
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = shape(look.well, 20)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            contentDescription = context.getString(R.string.plate_picture)
        }, LinearLayout.LayoutParams(dp(132), dp(132)).apply { marginEnd = dp(16) }) }
        fill(column().apply {
            addView(text(time, 24, look.ink, 800))
            grams?.let { addView(text("%.1f g of filament".format(it), 15, look.soft)) }
        })
    })
    PrintStart.order(used, spools).zip(PrintStart.lines(used, colors, spools)).forEachIndexed { i, (tool, line) -> add(row().apply {
        addView(dot(spools[tool]?.hex))
        fill(text(line, 15), 12)
    }, if (i == 0) 16 else 8) }
    val go = button(context.getString(R.string.start_print), Ui.Kind.MAIN) { close(); start() }
    enable(go, false)
    add(android.widget.CheckBox(context).apply {
        setText(R.string.bed_clear)
        textSize = 16f
        setTextColor(look.ink)
        buttonTintList = ColorStateList.valueOf(look.accent)
        minHeight = dp(52)
        setPadding(dp(8), 0, 0, 0)
        setOnCheckedChangeListener { _, on -> enable(go, on) }
    }, 14)
    add(text("The printer heats up and moves as soon as you tap Start print. Stay with it, ready to stop it.", 14, look.soft), 4)
    add(go, 14)
    add(button("Not now", Ui.Kind.PLAIN) { close() }, 4)
}
