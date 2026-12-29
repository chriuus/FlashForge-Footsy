package org.footsy.app

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout

/** A main screen above the bar that switches to the others. The bar makes room for the keyboard. */
@SuppressLint("ViewConstructor")
internal class TabScreen(ui: Ui, screen: View, tabs: List<Tab>) : LinearLayout(ui.context) {
    class Tab(val name: String, val icon: Int, val on: Boolean, val open: () -> Unit)

    init {
        val look = ui.look
        orientation = VERTICAL
        setBackgroundColor(look.surface)
        // A screen that waited in the background is still inside its last bar.
        (screen.parent as? ViewGroup)?.removeView(screen)
        addView(screen, LayoutParams(-1, 0, 1f))
        val bar = ui.column().apply {
            addView(View(context).apply { setBackgroundColor(look.line) }, LayoutParams(-1, maxOf(1, ui.dp(1) / 2)))
            addView(LinearLayout(context).apply {
                for (tab in tabs) addView(ui.column().apply {
                    val ink = if (tab.on) look.accent else look.soft
                    gravity = Gravity.CENTER
                    minimumHeight = ui.dp(64)
                    setPadding(0, ui.dp(6), 0, ui.dp(6))
                    background = ui.touch(ui.shape(Color.TRANSPARENT, 0), 0)
                    addView(ImageView(context).apply {
                        setImageResource(tab.icon)
                        imageTintList = ColorStateList.valueOf(ink)
                        background = ui.shape(if (tab.on) look.well else Color.TRANSPARENT, 16)
                        setPadding(0, ui.dp(4), 0, ui.dp(4))
                    }, LayoutParams(ui.dp(60), ui.dp(32)))
                    addView(ui.text(tab.name, 12, ink, if (tab.on) 700 else 500).apply { maxLines = 1 }, LayoutParams(-2, -2).apply { topMargin = ui.dp(2) })
                    contentDescription = tab.name
                    isSelected = tab.on
                    setOnClickListener { tab.open() }
                }, LayoutParams(0, -2, 1f))
            })
        }
        addView(bar, LayoutParams(-1, -2))
        setOnApplyWindowInsetsListener { _, i ->
            @Suppress("DEPRECATION")
            val bottom = i.systemWindowInsetBottom
            val typing = if (android.os.Build.VERSION.SDK_INT >= 30) i.isVisible(android.view.WindowInsets.Type.ime()) else bottom > ui.dp(120)
            bar.visibility = if (typing) View.GONE else View.VISIBLE
            @Suppress("DEPRECATION")
            bar.setPadding(i.systemWindowInsetLeft, 0, i.systemWindowInsetRight, bottom)
            @Suppress("DEPRECATION")
            if (typing) i else i.replaceSystemWindowInsets(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, 0)
        }
    }
}
