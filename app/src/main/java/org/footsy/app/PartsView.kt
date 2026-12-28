package org.footsy.app

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

/** The bed from above with every part of the running print, as the printer describes them. The numbers match a list. */
@SuppressLint("ViewConstructor")
internal class PartsView(private val ui: Ui, private val parts: List<Item>, private val picked: (Int) -> Unit) : View(ui.context) {
    class Item(val part: PrintParts.Part, val skipped: Boolean, val now: Boolean)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val bed = RectF()
    private val side get() = minOf(width, height).toFloat()
    private fun px(x: Float) = (width - side) / 2 + x / BED * side
    private fun py(y: Float) = (height + side) / 2 - y / BED * side

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO } // The list below says the same.

    override fun onMeasure(w: Int, h: Int) {
        val wide = MeasureSpec.getSize(w)
        setMeasuredDimension(wide, minOf(wide, ui.dp(260)))
    }

    override fun onDraw(canvas: Canvas) {
        val look = ui.look
        paint.style = Paint.Style.FILL
        paint.color = look.well
        bed.set(px(0f), py(BED), px(BED), py(0f))
        canvas.drawRoundRect(bed, ui.dp(14).toFloat(), ui.dp(14).toFloat(), paint)
        for (item in parts) {
            path.rewind()
            item.part.outline.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(px(x), py(y)) else path.lineTo(px(x), py(y)) }
            path.close()
            paint.style = Paint.Style.FILL
            paint.color = if (item.now) look.accent else look.soft
            paint.alpha = if (item.skipped) 40 else if (item.now) 255 else 110
            canvas.drawPath(path, paint)
        }
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = ui.face(700)
        paint.textSize = ui.dp(14).toFloat()
        parts.forEachIndexed { i, item ->
            val (x, y) = item.part.center
            paint.alpha = 255
            paint.color = look.surface
            canvas.drawCircle(px(x), py(y), ui.dp(12).toFloat(), paint)
            paint.color = if (item.skipped) look.soft else look.ink
            canvas.drawText("${i + 1}", px(x), py(y) - (paint.ascent() + paint.descent()) / 2, paint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP) {
            val x = (event.x - (width - side) / 2) / side * BED
            val y = ((height + side) / 2 - event.y) / side * BED
            // Parts can stand close together, so the outline decides before the distance to the number does.
            val hit = parts.indices.firstOrNull { parts[it].part.covers(x, y) }
                ?: parts.indices.minByOrNull { parts[it].part.away(x, y) }?.takeIf { parts[it].part.away(x, y) < 24 }
            if (hit != null) picked(hit)
        }
        return true
    }

    private companion object { const val BED = 256f }
}
