package org.footsy.app

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** Orca's extrusion moves for one sliced plate, mapped from the engine's private file. See write_paths() in engine/probe.cpp. */
internal class LayerPaths(data: ByteBuffer) {
    private val data = data.duplicate().order(ByteOrder.LITTLE_ENDIAN)
    val layers: Int
    val paths: Int
    private val start: Int

    init {
        require(data.capacity() >= HEADER && (0 until 8).all { this.data.get(it) == MAGIC[it].code.toByte() }) { "Not a layer preview" }
        layers = this.data.getInt(8)
        paths = this.data.getInt(12)
        require(layers in 1..100_001 && paths in 1..30_000_000)
        start = HEADER + layers * 16
        require(data.capacity().toLong() == start + paths.toLong() * RECORD) { "Incomplete layer preview" }
        var next = 0
        for (i in 0 until layers) {
            require(first(i) == next && count(i) >= 0 && count(i) <= paths - next)
            next += count(i)
        }
        require(next == paths)
    }

    fun first(layer: Int) = data.getInt(HEADER + layer * 16)
    fun count(layer: Int) = data.getInt(HEADER + layer * 16 + 4)
    fun height(layer: Int) = data.getFloat(HEADER + layer * 16 + 8)
    fun rows(layer: Int) = data.getInt(HEADER + layer * 16 + 12).let { bits -> (1..32).filter { bits ushr (it - 1) and 1 == 1 } }
    fun roles(layer: Int): Set<Int> {
        val seen = BooleanArray(256)
        val at = start + first(layer) * RECORD
        for (i in 0 until count(layer)) seen[data.get(at + i * RECORD + 15).toInt() and 255] = true
        return seen.indices.filter { seen[it] }.toSortedSet()
    }

    /** The untouched records of one layer, ready for the GPU. */
    fun records(layer: Int): ByteBuffer = data.duplicate().run {
        position(start + first(layer) * RECORD)
        limit(position() + count(layer) * RECORD)
        slice().order(ByteOrder.nativeOrder())
    }

    /** Outside surfaces only. Whole layers are skipped evenly when a model exceeds the limit. */
    class Shell(val data: ByteBuffer, val ends: IntArray, val skipped: Boolean,
                val left: Float, val bottom: Float, val right: Float, val top: Float)

    fun shell(limit: Int = 1_500_000): Shell {
        val visible = IntArray(layers)
        var l = 65535; var b = 65535; var r = 0; var t = 0
        fun outside(at: Int) = (data.get(at + 15).toInt() and 255) in SURFACE
        for (i in 0 until layers) {
            var at = start + first(i) * RECORD
            repeat(count(i)) {
                for (side in 0..4 step 4) {
                    val x = data.getShort(at + side).toInt() and 65535
                    val y = data.getShort(at + side + 2).toInt() and 65535
                    if (x < l) l = x
                    if (x > r) r = x
                    if (y < b) b = y
                    if (y > t) t = y
                }
                if (outside(at)) visible[i]++
                at += RECORD
            }
        }
        val step = ((visible.sumOf { it.toLong() } + limit - 1) / limit).toInt().coerceAtLeast(1)
        val kept = (0 until layers).filter { it % step == 0 }
        val total = kept.sumOf { visible[it].toLong() }.coerceAtMost(limit.toLong()).toInt()
        val out = ByteBuffer.allocateDirect(total * RECORD).order(ByteOrder.LITTLE_ENDIAN)
        val ends = IntArray(layers)
        for (i in 0 until layers) {
            if (i % step == 0) {
                var at = start + first(i) * RECORD
                repeat(count(i)) {
                    if (out.hasRemaining() && outside(at)) out.putLong(data.getLong(at)).putLong(data.getLong(at + 8))
                    at += RECORD
                }
            }
            ends[i] = out.position() / RECORD
        }
        out.flip()
        return Shell(out, ends, step > 1, l / 256f, b / 256f, r / 256f, t / 256f)
    }

    companion object {
        const val RECORD = 16
        private const val HEADER = 16
        private const val MAGIC = "FTSYPTH1"
        // libslic3r ExtrusionRole values that can be seen from outside the finished print.
        private val SURFACE = setOf(2, 3, 6, 7, 8, 9, 12, 13, 14, 15, 16, 17)
        val ROLES = mapOf(1 to ("Inner wall" to 0xFFE64D), 2 to ("Outer wall" to 0xFF7D38), 3 to ("Overhang wall" to 0x5C7CFA),
            4 to ("Sparse infill" to 0xD0524A), 5 to ("Solid infill" to 0xA56BE0), 6 to ("Top surface" to 0xF0504F),
            7 to ("Bottom surface" to 0x6C8CD5), 8 to ("Ironing" to 0xFF8C69), 9 to ("Bridge" to 0x4D80BA),
            10 to ("Internal bridge" to 0x6FA3D8), 11 to ("Gap fill" to 0xF5F5F5), 12 to ("Skirt" to 0x2FA885),
            13 to ("Brim" to 0x2FA885), 14 to ("Support" to 0x3FCF5F), 15 to ("Support interface" to 0x1F8F3F),
            16 to ("Support transition" to 0x67B77A), 17 to ("Prime tower" to 0xB9E3AB), 18 to ("Custom" to 0x5ED194))

        fun open(file: File): LayerPaths = RandomAccessFile(file, "r").use {
            require(it.length() in HEADER.toLong()..Int.MAX_VALUE.toLong())
            LayerPaths(it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length()))
        }
    }
}
