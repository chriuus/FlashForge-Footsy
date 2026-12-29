package org.footsy.app

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.widget.ImageView
import android.widget.LinearLayout

/** The last look before any print: what prints, with which spools, and whether the bed is empty. Nothing starts without this. */
internal fun Ui.startSheet(picture: Bitmap?, time: String, grams: Double?, used: Set<Int>, colors: Map<Int, String>,
                           spools: Map<Int, Spool>, made: SlicedFor?, coolPlate: Boolean,
                           /** Null without a timelapse, false when the printer does not take the pictures. */
                           video: Boolean?, start: () -> Unit) = sheet("Start this print?") { close ->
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
    // The wrong plate either lets go of the print or gets hotter than it can take.
    if (made != null && made.cool != coolPlate) add(note(if (made.cool) "This file is for a cool plate${made.bed?.let { " at $it °C" }.orEmpty()}, but Footsy is set to a normal plate. A print may not stick to that one."
        else "This file heats the bed for a normal plate${made.bed?.let { ", to $it °C" }.orEmpty()}, but Footsy is set to a cool plate. Change the plate, or slice the model again.", false), 14)
    fun fact(icon: Int, it: String) = add(row().apply {
        addView(ImageView(context).apply { setImageResource(icon); imageTintList = ColorStateList.valueOf(look.soft); scaleType = ImageView.ScaleType.CENTER }, dp(28), dp(28))
        fill(text(it, 15), 12)
    }, 8)
    if (made != null && made.cool == coolPlate) made.plate?.let { fact(R.drawable.ic_layers, it) }
    if (video == true) fact(R.drawable.ic_camera, "Records a timelapse")
    if (video == false) add(note("The timelapse is turned off on the printer, so there will be no video. You can turn it on in Fluidd’s settings.", false), 14)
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
