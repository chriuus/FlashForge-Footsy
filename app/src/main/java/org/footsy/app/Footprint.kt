package org.footsy.app

import kotlin.math.ceil
import kotlin.math.floor

/** Bed area under the models in 1 mm cells, seen from above. Always covers at least the real outline. */
internal class Footprint(objects: List<Placement>) {
    // Running totals, so any rectangle can be tested in constant time.
    private val sums = IntArray((SIZE + 1) * (SIZE + 1))

    init {
        val used = BooleanArray(SIZE * SIZE)
        fun mark(l: Float, b: Float, r: Float, t: Float) {
            for (y in floor(b).toInt().coerceIn(0, SIZE - 1)..floor(t).toInt().coerceIn(0, SIZE - 1))
                used.fill(true, y * SIZE + floor(l).toInt().coerceIn(0, SIZE - 1), y * SIZE + floor(r).toInt().coerceIn(0, SIZE - 1) + 1)
        }
        for (part in objects) {
            val x = part.dx
            val y = part.dy
            if (part.parts.isEmpty()) with(part.bounds) { mark(l, b, r, t) }
            for (mesh in part.parts) {
                if (mesh.data.capacity() < 24) { with(mesh.bounds.offset(x, y)) { mark(l, b, r, t) }; continue }
                val data = mesh.data.duplicate().order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
                val v = ShortArray(12)
                for (i in 0 until data.limit() / 12) {
                    data.position(i * 12)
                    data.get(v)
                    mark(minOf(v[0], v[4], v[8]) / 64f + x, minOf(v[1], v[5], v[9]) / 64f + y,
                        maxOf(v[0], v[4], v[8]) / 64f + x, maxOf(v[1], v[5], v[9]) / 64f + y)
                }
            }
        }
        for (y in 0 until SIZE) for (x in 0 until SIZE) sums[at(x + 1, y + 1)] =
            sums[at(x, y + 1)] + sums[at(x + 1, y)] - sums[at(x, y)] + if (used[y * SIZE + x]) 1 else 0
    }

    private fun at(x: Int, y: Int) = y * (SIZE + 1) + x

    fun clear(l: Double, b: Double, r: Double, t: Double): Boolean {
        val x0 = floor(l).toInt().coerceIn(0, SIZE); val x1 = ceil(r).toInt().coerceIn(0, SIZE)
        val y0 = floor(b).toInt().coerceIn(0, SIZE); val y1 = ceil(t).toInt().coerceIn(0, SIZE)
        return sums[at(x1, y1)] - sums[at(x0, y1)] - sums[at(x1, y0)] + sums[at(x0, y0)] == 0
    }

    private companion object { const val SIZE = 256 }
}
