package org.footsy.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.opengl.EGL14.*
import android.opengl.EGLConfig
import android.opengl.GLES30
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.*

/** Runs [draw] with its own OpenGL context, away from the screen. */
internal fun <T> offscreen(width: Int, height: Int, draw: () -> T): T {
    val display = eglGetDisplay(EGL_DEFAULT_DISPLAY)
    // Never terminate the display: it is shared with the plate view of this process.
    check(eglInitialize(display, null, 0, null, 0))
    var surface = EGL_NO_SURFACE
    var context = EGL_NO_CONTEXT
    try {
        val config = arrayOfNulls<EGLConfig>(1)
        val attrs = intArrayOf(EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_RENDERABLE_TYPE, 0x40,
            EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_DEPTH_SIZE, 24, EGL_NONE)
        check(eglChooseConfig(display, attrs, 0, config, 0, 1, IntArray(1), 0) && config[0] != null)
        surface = eglCreatePbufferSurface(display, config[0], intArrayOf(EGL_WIDTH, width, EGL_HEIGHT, height, EGL_NONE), 0)
        context = eglCreateContext(display, config[0], EGL_NO_CONTEXT, intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE), 0)
        check(eglMakeCurrent(display, surface, surface, context))
        return draw()
    } finally {
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT)
        if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context)
        if (surface != EGL_NO_SURFACE) eglDestroySurface(display, surface)
        eglReleaseThread()
    }
}

/** The models of one plate as they will print, for the start question, the printer's screen and its web page. */
internal object PlatePicture {
    private const val SIDE = 900
    private const val YAW = -.35f
    private const val TILT = .95f
    /** OpenCreator looks for the start values in the first 64 KB, so the pictures must leave plenty of it. */
    const val MOST = 30_000

    /** Without bed and tower, cropped to the models, on a clear background. */
    fun draw(project: Project, plate: Plate, rows: List<ColorRow>): Bitmap {
        val models = plate.printing
        require(models.isNotEmpty())
        // Where the corners of the models land on the screen, in millimeters.
        var l = Float.MAX_VALUE; var r = -l; var b = l; var t = -l
        for (m in models) with(m.bounds) {
            for (x in listOf(this.l, this.r)) for (y in listOf(this.b, this.t)) for (z in listOf(0f, height)) {
                val px = x - 128f; val py = y - 128f
                val sx = cos(YAW) * px - sin(YAW) * py
                val sy = cos(TILT) * (sin(YAW) * px + cos(YAW) * py) + sin(TILT) * z
                l = min(l, sx); r = max(r, sx); b = min(b, sy); t = max(t, sy)
            }
        }
        val dx = -(l + r) / 2
        val dy = -(b + t) / 2 / cos(TILT)
        val zoom = 150f / (max(r - l, t - b) / 2 * 1.02f).coerceAtLeast(1f)
        val pixels = ByteBuffer.allocateDirect(SIDE * SIDE * 4)
        offscreen(SIDE, SIDE) {
            val renderer = BedRenderer(project, true)
            renderer.rows = rows.map { it.copy(hex = visible(it.hex)) }
            renderer.onSurfaceCreated(null, null)
            renderer.onSurfaceChanged(null, SIDE, SIDE)
            renderer.frame = Frame(models.flatMap { m -> m.parts.map { Piece(it, m.dx, m.dy, null) } }, YAW, TILT, zoom, 512f,
                panX = cos(YAW) * dx + sin(YAW) * dy, panY = -sin(YAW) * dx + cos(YAW) * dy)
            renderer.onDrawFrame(null)
            GLES30.glReadPixels(0, 0, SIDE, SIDE, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
            check(GLES30.glGetError() == GLES30.GL_NO_ERROR)
        }
        // OpenGL starts at the bottom row.
        val colors = IntArray(SIDE * SIDE)
        val box = Rect(SIDE, SIDE, 0, 0)
        for (y in 0 until SIDE) for (x in 0 until SIDE) {
            val at = ((SIDE - 1 - y) * SIDE + x) * 4
            if (pixels.get(at + 3).toInt() == 0) continue
            fun part(i: Int) = pixels.get(at + i).toInt() and 255
            colors[y * SIDE + x] = -0x1000000 or (part(0) shl 16) or (part(1) shl 8) or part(2)
            box.union(x, y, x + 1, y + 1)
        }
        check(!box.isEmpty) { "Nothing was drawn" }
        val whole = Bitmap.createBitmap(colors, SIDE, SIDE, Bitmap.Config.ARGB_8888)
        val side = max(box.width(), box.height())
        return Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).also {
            Canvas(it).drawBitmap(whole, box, Rect((side - box.width()) / 2, (side - box.height()) / 2,
                (side + box.width()) / 2, (side + box.height()) / 2), null)
        }
    }

    /** The printer's screen is dark, so black filament is shown as dark gray. */
    fun visible(hex: String): String {
        val c = (1..5 step 2).map { hex.substring(it, it + 2).toInt(16) }
        val lift = (80 - c.max()).coerceAtLeast(0)
        return "#" + c.joinToString("") { "%02X".format(it + lift) }
    }

    /** The picture centered in the given size. */
    fun fit(picture: Bitmap, width: Int, height: Int): Bitmap {
        // Halving first keeps thin edges smooth.
        var from = picture
        val side = min(width, height) * .94f
        while (from.width > side * 2) from = Bitmap.createScaledBitmap(from, from.width / 2, from.height / 2, true)
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            Canvas(it).drawBitmap(from, null, RectF((width - side) / 2, (height - side) / 2, (width + side) / 2, (height + side) / 2),
                Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        }
    }

    /** Comments in the form Orca writes them: one for the size in the printer profile and the largest one that fits. */
    fun comments(picture: Bitmap): String {
        fun png(w: Int, h: Int) = IntArray(w * h).let { fit(picture, w, h).getPixels(it, 0, w, 0, 0, w, h); png(it, w) }
        val small = block(140, 110, png(140, 110))
        for (side in listOf(300, 260, 220, 180)) (small + block(side, side, png(side, side))).let { if (it.length <= MOST) return it }
        return small.takeIf { it.length <= MOST }.orEmpty()
    }

    /**
     * A PNG with at most [most] colors. Android only writes full color, which is several times larger
     * for painted models and would leave no room for a sharp picture.
     */
    fun png(pixels: IntArray, width: Int, most: Int = 64): ByteArray {
        val clear = pixels.map { if (it ushr 24 == 0) 0 else it }.toIntArray()
        val counts = clear.toTypedArray().groupingBy { it }.eachCount()
        fun part(color: Int, i: Int) = color ushr (8 * i) and 255
        // Median cut: keep splitting the group with the widest, most common range of colors.
        class Group(val colors: List<Int>) {
            val axis = (0..3).maxBy { i -> colors.maxOf { part(it, i) } - colors.minOf { part(it, i) } }
            val size = colors.sumOf { counts.getValue(it).toLong() }
            val weight = (colors.maxOf { part(it, axis) } - colors.minOf { part(it, axis) }) * sqrt(size.toDouble())
            fun split(): List<Group> {
                val sorted = colors.sortedBy { part(it, axis) }
                var sum = 0L
                val at = sorted.indexOfFirst { sum += counts.getValue(it); sum * 2 >= size }.plus(1).coerceIn(1, sorted.size - 1)
                return listOf(Group(sorted.subList(0, at)), Group(sorted.subList(at, sorted.size)))
            }
            fun mean() = (0..3).fold(0) { all, i -> all or ((colors.sumOf { part(it, i).toLong() * counts.getValue(it) } / size).toInt() shl (8 * i)) }
        }
        // Fully clear pixels keep a color of their own.
        val groups = listOfNotNull(counts.keys.filter { it != 0 }.ifEmpty { null }?.let(::Group)).toMutableList()
        while (groups.size < most - 1) {
            val widest = groups.filter { it.colors.size > 1 }.maxByOrNull { it.weight } ?: break
            groups.remove(widest)
            groups.addAll(widest.split())
        }
        val palette = listOf(0) + groups.map { it.mean() }
        val index = HashMap<Int, Int>().apply { put(0, 0); groups.forEachIndexed { i, g -> g.colors.forEach { put(it, i + 1) } } }
        val height = pixels.size / width
        val rows = ByteArray((width + 1) * height)
        for (y in 0 until height) for (x in 0 until width) rows[y * (width + 1) + x + 1] = index.getValue(clear[y * width + x]).toByte()
        val packed = ByteArrayOutputStream()
        java.util.zip.DeflaterOutputStream(packed, java.util.zip.Deflater(9)).use { it.write(rows) }
        val out = ByteArrayOutputStream()
        val data = java.io.DataOutputStream(out)
        fun chunk(name: String, body: ByteArray) {
            val both = name.toByteArray() + body
            data.writeInt(body.size); data.write(both)
            data.writeInt(java.util.zip.CRC32().apply { update(both) }.value.toInt())
        }
        data.write(byteArrayOf(0x89.toByte(), 80, 78, 71, 13, 10, 26, 10))
        chunk("IHDR", ByteBuffer.allocate(13).putInt(width).putInt(height).put(8).put(3).array())
        chunk("PLTE", palette.flatMap { listOf(part(it, 2), part(it, 1), part(it, 0)) }.map { it.toByte() }.toByteArray())
        chunk("tRNS", palette.map { part(it, 3).toByte() }.toByteArray())
        chunk("IDAT", packed.toByteArray())
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    fun block(width: Int, height: Int, png: ByteArray): String {
        val text = java.util.Base64.getEncoder().encodeToString(png)
        return "; THUMBNAIL_BLOCK_START\n\n;\n; thumbnail begin ${width}x$height ${text.length}\n" +
            text.chunked(78).joinToString("") { "; $it\n" } + "; thumbnail end\n; THUMBNAIL_BLOCK_END\n\n"
    }

    /** Copies [from] to [to] with the comments right after Orca's header. Every other byte stays the same. */
    fun insert(from: File, to: File, comments: String): Boolean {
        require(comments.lineSequence().all { it.isEmpty() || it.startsWith(";") })
        val mark = "; HEADER_BLOCK_END\n"
        from.inputStream().use { input ->
            val head = ByteArray(65536)
            var n = 0
            while (n < head.size) { val more = input.read(head, n, head.size - n); if (more < 0) break; n += more }
            val at = String(head, 0, n, Charsets.ISO_8859_1).indexOf(mark)
            if (at < 0 || comments.isEmpty()) return false
            to.outputStream().use { out ->
                out.write(head, 0, at + mark.length)
                out.write(("\n" + comments).toByteArray())
                out.write(head, at + mark.length, n - at - mark.length)
                input.copyTo(out)
            }
        }
        return true
    }
}
