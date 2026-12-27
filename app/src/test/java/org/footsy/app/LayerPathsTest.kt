package org.footsy.app

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class LayerPathsTest {
    /** Each layer is a list of roles. All paths use row (role % 4). */
    private fun file(vararg layers: List<Int>): ByteBuffer {
        val out = ByteBuffer.allocate(16 + layers.size * 16 + layers.sumOf { it.size } * 16).order(ByteOrder.LITTLE_ENDIAN)
        out.put("FTSYPTH1".toByteArray()).putInt(layers.size).putInt(layers.sumOf { it.size })
        var first = 0
        layers.forEachIndexed { i, roles ->
            out.putInt(first).putInt(roles.size).putFloat(.2f * (i + 1)).putInt(roles.fold(0) { bits, r -> bits or (1 shl r % 4) })
            first += roles.size
        }
        layers.forEachIndexed { i, roles -> roles.forEach { role ->
            for (v in listOf(10 * 256, 20 * 256, 200 * 256, 30 * 256, 51 * (i + 1), 0)) out.putShort(v.toShort())
            out.put(42).put(20).put((role % 4).toByte()).put(role.toByte())
        } }
        return out.apply { flip() }
    }

    @Test fun readsLayersAndUnsignedCoordinates() {
        val p = LayerPaths(file(listOf(2, 4), emptyList(), listOf(17)))
        assertEquals(3, p.layers)
        assertEquals(listOf(1, 3), p.rows(0))
        assertEquals(setOf(2, 4), p.roles(0))
        assertEquals(emptySet<Int>(), p.roles(1))
        assertEquals(.6f, p.height(2), .001f)
        assertEquals(16, p.records(2).remaining())
        val shell = p.shell()
        // Infill is hidden, an empty layer adds nothing, and x = 200 mm needs the unsigned range.
        assertArrayEquals(intArrayOf(1, 1, 2), shell.ends)
        assertEquals(listOf(10f, 20f, 200f, 30f), listOf(shell.left, shell.bottom, shell.right, shell.top))
        assertFalse(shell.skipped)
    }

    @Test fun largeModelsSkipWholeLayers() {
        val shell = LayerPaths(file(*Array(10) { List(10) { 2 } })).shell(50)
        assertTrue(shell.skipped)
        assertArrayEquals(intArrayOf(10, 10, 20, 20, 30, 30, 40, 40, 50, 50), shell.ends)
    }

    @Test fun rejectsDamagedFiles() {
        val good = file(listOf(2, 2), listOf(2))
        fun broken(change: (ByteBuffer) -> Unit) = ByteBuffer.wrap(good.array().copyOf()).order(ByteOrder.LITTLE_ENDIAN).also(change)
        for (bad in listOf(broken { it.put(0, 0) }, broken { it.putInt(12, 4) }, broken { it.putInt(20, 90) }, broken { it.putInt(8, -1) },
            ByteBuffer.wrap(good.array().copyOf(good.capacity() - 1))))
            assertThrows(IllegalArgumentException::class.java) { LayerPaths(bad) }
    }
}
