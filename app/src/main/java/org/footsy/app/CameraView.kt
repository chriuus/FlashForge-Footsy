package org.footsy.app

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * The printer’s camera. [live] shows its stream, otherwise a new picture every few seconds, which is easier on the
 * printer. It only reads, and only while it is on the screen.
 */
@SuppressLint("ViewConstructor", "AppCompatCustomView")
internal class CameraView(private val host: MainActivity, private val live: Boolean) : ImageView(host) {
    /** Called after [fresh] or [problem] changed. */
    var changed: () -> Unit = {}
    /** The picture is from now, not from before the camera went away. */
    var fresh = false
        private set
    var problem: String? = null
        private set
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var turn = 0
    private var reader: Thread? = null

    init {
        adjustViewBounds = !live
        scaleType = ScaleType.FIT_CENTER
        contentDescription = "Camera picture"
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE) start() else stop()
    }
    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }

    private fun start() {
        if (reader != null) return
        val mine = ++turn
        reader = thread(name = "printer-camera") { runCatching { read(mine) } }
    }
    private fun stop() {
        turn++
        reader?.interrupt()
        reader = null
        main.removeCallbacksAndMessages(null)
    }

    private fun read(mine: Int) {
        var known: String? = null
        var camera: Camera? = null
        var streams = live
        val waiting = AtomicBoolean()
        fun show(bytes: ByteArray, from: Camera): Boolean {
            // A slow phone skips pictures instead of falling behind.
            if (turn == mine && waiting.compareAndSet(false, true)) {
                val picture = runCatching { decode(bytes, from) }.getOrNull()
                if (picture == null) waiting.set(false)
                else main.post { waiting.set(false); if (turn == mine) { setImageBitmap(picture); say(true, null) } }
            }
            return turn == mine
        }
        fun fail(why: String) = main.post { if (turn == mine) say(false, why) }
        while (turn == mine) {
            val address = host.mine.address
            if (address != known) { known = address; camera = null; streams = live }
            if (address == null) { fail("Connect your printer first."); Thread.sleep(2000); continue }
            try {
                val link = PrinterLink(address)
                val from = camera ?: link.camera()
                if (from == null) { fail("Your printer doesn’t list a camera."); Thread.sleep(30_000); continue }
                camera = from
                if (streams) {
                    val began = SystemClock.elapsedRealtime()
                    var seen = false
                    val worked = link.stream(from) { seen = true; show(it, from) }
                    // No stream that Footsy can read. Single pictures work with every camera.
                    if (!worked && !seen) streams = false
                    else if (SystemClock.elapsedRealtime() - began < 1000) Thread.sleep(1000)
                } else {
                    show(link.still(from), from)
                    Thread.sleep(if (live) 400 else 3000)
                }
            } catch (e: java.io.IOException) {
                camera = null
                streams = live
                fail((e as? PrinterProblem)?.message ?: "The camera did not answer.")
                Thread.sleep(5000)
            }
        }
    }

    private fun say(now: Boolean, why: String?) {
        if (fresh == now && problem == why) return
        fresh = now
        problem = why
        changed()
    }

    private fun decode(bytes: ByteArray, camera: Camera): Bitmap? {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        val most = if (live) 2048 else 1024
        val picture = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = 1
            while (maxOf(size.outWidth, size.outHeight) / inSampleSize > most) inSampleSize *= 2
        }) ?: return null
        if (!camera.flipX && !camera.flipY && camera.turn == 0) return picture
        val change = Matrix().apply {
            postScale(if (camera.flipX) -1f else 1f, if (camera.flipY) -1f else 1f)
            postRotate(camera.turn.toFloat())
        }
        return Bitmap.createBitmap(picture, 0, 0, picture.width, picture.height, change, true)
    }
}

/** The camera on the whole screen. */
@SuppressLint("ViewConstructor")
internal class CameraScreen(host: MainActivity) : FrameLayout(host) {
    init {
        val ui = host.ui
        setBackgroundColor(Color.BLACK)
        keepScreenOn = true
        val camera = CameraView(host, true)
        val note = ui.text("Connecting to the camera", 16, Color.WHITE).apply { gravity = Gravity.CENTER; setPadding(ui.dp(32), 0, ui.dp(32), 0) }
        addView(camera, LayoutParams(-1, -1))
        addView(note, LayoutParams(-1, -2, Gravity.CENTER))
        val controls = FrameLayout(host).apply { at(ui.round(R.drawable.ic_back, "Back") { host.goHome() }, Gravity.TOP or Gravity.START, ui.dp(48)) }
        addView(controls, LayoutParams(-1, -1))
        camera.changed = {
            note.text = camera.problem.orEmpty()
            note.visibility = if (camera.fresh) GONE else VISIBLE
            // An old picture must not pass for a live one.
            camera.alpha = if (camera.fresh) 1f else .25f
        }
        setOnApplyWindowInsetsListener { _, i ->
            @Suppress("DEPRECATION")
            controls.setPadding(i.systemWindowInsetLeft + ui.dp(12), i.systemWindowInsetTop + ui.dp(12), i.systemWindowInsetRight + ui.dp(12), i.systemWindowInsetBottom)
            i
        }
    }
}
