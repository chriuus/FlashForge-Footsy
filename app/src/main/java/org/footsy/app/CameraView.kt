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
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Live video from the printer’s camera, or single pictures when it has no stream that Footsy can read. It only reads,
 * and only while it is on the screen. It pauses by itself after a few minutes, to go easy on the printer. [whole] fills the screen instead of taking the height of the picture.
 */
@SuppressLint("ViewConstructor", "AppCompatCustomView")
internal class CameraView(private val host: MainActivity, val whole: Boolean) : ImageView(host) {
    /** Called after [fresh] or [problem] changed. */
    var changed: () -> Unit = {}
    /** The picture is from now, not from before the camera went away. */
    var fresh = false
        private set
    var problem: String? = null
        private set
    var paused = !whole && held
        private set
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var turn = 0
    private var reader: Thread? = null
    /** Pictures take turns in the same memory. The screen may still be drawing the one before. */
    private val memory = arrayOfNulls<Bitmap>(3)
    private var slot = 0

    init {
        adjustViewBounds = !whole
        scaleType = ScaleType.FIT_CENTER
        contentDescription = "Camera picture"
        last?.takeIf { it.first == host.mine.address }?.let { setImageBitmap(it.second) }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE) {
            // Coming back after it paused by itself plays again. A pause by hand stays.
            if (paused && (whole || !held)) { paused = false; changed() }
            start()
        } else stop()
    }
    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }

    fun play() {
        held = false
        paused = false
        start()
        changed()
    }
    fun pause(byHand: Boolean) {
        if (byHand && !whole) held = true
        paused = true
        fresh = false
        problem = null
        stop()
        changed()
    }

    private fun start() {
        if (reader != null || paused) return
        main.postDelayed({ pause(false) }, WATCH)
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
        var streams = true
        val waiting = AtomicBoolean()
        // Reading never waits for decoding, so a slow phone skips pictures instead of falling behind.
        val decoder = Executors.newSingleThreadExecutor()
        fun show(bytes: ByteArray, from: Camera, address: String): Boolean {
            if (turn == mine && waiting.compareAndSet(false, true)) decoder.execute {
                val picture = runCatching { decode(bytes, from) }.getOrNull()
                if (picture == null) waiting.set(false)
                else main.post { waiting.set(false); if (turn == mine) { setImageBitmap(picture); last = address to picture; say(true, null) } }
            }
            return turn == mine
        }
        fun fail(why: String) = main.post { if (turn == mine) say(false, why) }
        try { while (turn == mine) {
            val address = host.mine.address
            if (address != found?.first) { found = null; streams = true }
            if (address == null) { fail("Connect your printer first."); Thread.sleep(2000); continue }
            try {
                val link = PrinterLink(address)
                val from = found?.second ?: link.camera()
                if (from == null) { fail("Your printer doesn’t list a camera."); Thread.sleep(30_000); continue }
                found = address to from
                if (streams) {
                    val began = SystemClock.elapsedRealtime()
                    var seen = false
                    val worked = link.stream(from) { seen = true; show(it, from, address) }
                    // No stream that Footsy can read. Single pictures work with every camera.
                    if (!worked && !seen) streams = false
                    else if (SystemClock.elapsedRealtime() - began < 1000) Thread.sleep(1000)
                } else {
                    show(link.still(from), from, address)
                    Thread.sleep(400)
                }
            } catch (e: java.io.IOException) {
                found = null
                streams = true
                fail((e as? PrinterProblem)?.message ?: "The camera did not answer.")
                Thread.sleep(5000)
            }
        } } finally { decoder.shutdown() }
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
        val how = BitmapFactory.Options().apply {
            inMutable = true
            inSampleSize = 1
            while (maxOf(size.outWidth, size.outHeight) / inSampleSize > 2048) inSampleSize *= 2
            slot = (slot + 1) % memory.size
            inBitmap = memory[slot]?.takeIf { inSampleSize == 1 && it.width == size.outWidth && it.height == size.outHeight }
        }
        val picture = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, how) ?: return null
        memory[slot] = picture
        if (!camera.flipX && !camera.flipY && camera.turn == 0) return picture
        val change = Matrix().apply {
            postScale(if (camera.flipX) -1f else 1f, if (camera.flipY) -1f else 1f)
            postRotate(camera.turn.toFloat())
        }
        return Bitmap.createBitmap(picture, 0, 0, picture.width, picture.height, change, true)
    }

    /** The camera that was found last, so the next screen shows it at once. */
    private companion object {
        const val WATCH = 4 * 60_000L
        @Volatile var found: Pair<String, Camera>? = null
        /** The newest picture and the printer it is from. */
        var last: Pair<String, Bitmap>? = null
        /** Paused by hand on the home screen. */
        var held = false
    }
}

/** The picture with its buttons, on the home screen and on the whole screen. */
@SuppressLint("ViewConstructor")
internal class CameraPlayer(host: MainActivity, whole: Boolean) : FrameLayout(host) {
    private val ui = host.ui
    val camera = CameraView(host, whole)
    var changed: () -> Unit = {}
    private val note = ui.text(if (whole) "Connecting to the camera" else "", 15, Color.WHITE, 600).apply {
        gravity = Gravity.CENTER
        setPadding(ui.dp(32), 0, ui.dp(32), 0)
    }
    private val toggle = ui.round(R.drawable.ic_pause, "Pause the video") { if (camera.paused) camera.play() else camera.pause(true) }
    /** The buttons, kept clear of the edges and system bars by whoever shows this. */
    val controls = FrameLayout(host).apply {
        setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10))
        at(toggle, Gravity.BOTTOM or Gravity.START, ui.dp(44))
    }

    init {
        setBackgroundColor(Color.BLACK)
        addView(camera, LayoutParams(-1, if (whole) -1 else -2))
        addView(note, LayoutParams(-1, -2, Gravity.CENTER))
        addView(controls, LayoutParams(-1, -1))
        camera.changed = ::refresh
        refresh()
    }

    private fun refresh() {
        toggle.setImageResource(if (camera.paused) R.drawable.ic_play else R.drawable.ic_pause)
        toggle.contentDescription = if (camera.paused) "Play the video" else "Pause the video"
        toggle.tooltipText = toggle.contentDescription
        if (camera.paused) note.text = "Paused" else camera.problem?.let { note.text = it }
        note.visibility = if (camera.fresh) GONE else VISIBLE
        // An old picture must not pass for a live one.
        camera.alpha = if (camera.fresh) 1f else .35f
        camera.keepScreenOn = camera.fresh && camera.whole
        changed()
    }
}

/** The camera on the whole screen. */
@SuppressLint("ViewConstructor")
internal class CameraScreen(host: MainActivity) : FrameLayout(host) {
    init {
        val ui = host.ui
        val player = CameraPlayer(host, true)
        player.controls.at(ui.round(R.drawable.ic_back, "Back") { host.goHome() }, Gravity.TOP or Gravity.START, ui.dp(48))
        addView(player, LayoutParams(-1, -1))
        setOnApplyWindowInsetsListener { _, i ->
            val edge = ui.dp(12)
            @Suppress("DEPRECATION")
            player.controls.setPadding(i.systemWindowInsetLeft + edge, i.systemWindowInsetTop + edge, i.systemWindowInsetRight + edge, i.systemWindowInsetBottom + edge)
            i
        }
    }
}
