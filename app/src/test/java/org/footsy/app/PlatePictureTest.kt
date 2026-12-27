package org.footsy.app

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlatePictureTest {
    @get:Rule val folder = TemporaryFolder()
    private val png = ByteArray(1000) { (it * 7).toByte() }

    /** The same steps as Moonraker's metadata reader. */
    @Test fun moonrakerCanReadThePicture() {
        val text = "; HEADER_BLOCK_END\n\n" + PlatePicture.block(140, 110, png) + PlatePicture.block(300, 300, png)
        val found = Regex("(thumbnail(?:_[A-Za-z0-9]+)?) begin([;/+=\\w\\s]+?); \\1 end").findAll(text).toList()
        assertEquals(2, found.size)
        for ((match, size) in found.zip(listOf(140 to 110, 300 to 300))) {
            val lines = match.groupValues[2].replace("; ", "").split("\n")
            val info = Regex("[0-9]+").findAll(lines[0]).map { it.value.toInt() }.toList()
            val data = lines.subList(1, lines.size - 1).joinToString("")
            assertEquals(listOf(size.first, size.second, data.length), info)
            assertArrayEquals(png, java.util.Base64.getDecoder().decode(data))
        }
    }

    @Test fun writesValidSmallPictures() {
        fun check(pixels: IntArray, width: Int, off: Int) {
            // The PC's own reader, which Android's class list does not know.
            val image = Class.forName("javax.imageio.ImageIO").getMethod("read", java.io.InputStream::class.java)
                .invoke(null, PlatePicture.png(pixels, width).inputStream())!!
            fun ask(name: String, vararg at: Int) = image.javaClass.getMethod(name, *Array(at.size) { Int::class.java }).invoke(image, *at.toTypedArray()) as Int
            assertEquals(width to pixels.size / width, ask("getWidth") to ask("getHeight"))
            for (i in pixels.indices) {
                val got = ask("getRGB", i % width, i / width)
                if (pixels[i] ushr 24 == 0) assertEquals(0, got ushr 24)
                else for (s in listOf(0, 8, 16, 24)) assertEquals((pixels[i] ushr s and 255).toDouble(), (got ushr s and 255).toDouble(), off.toDouble())
            }
        }
        // Few colors stay exact, also with clear and half-clear pixels.
        check(IntArray(60) { listOf(0, 0x00FFFFFF, -0x10000, 0x40112233, -0xFFFF01, -1)[it % 6] }, 10, 0)
        check(IntArray(12), 4, 0)
        check(IntArray(9) { -0xFFFF01 }, 3, 0)
        // Many colors are merged with their neighbors.
        check(IntArray(1024) { -0x1000000 or (it / 4 shl 16) or (it / 4 shl 8) or it / 4 }, 32, 5)
    }

    @Test fun blackStaysVisible() {
        assertEquals(listOf("#505050", "#505050", "#E91E63", "#0A2989"), listOf("#000000", "#212121", "#E91E63FF", "#0a2989").map(PlatePicture::visible))
    }

    @Test fun onlyAddsComments() {
        val before = "; HEADER_BLOCK_START\n; HEADER_BLOCK_END\n\nT0\n" + "G1 X1 Y1\n".repeat(20_000)
        val from = folder.newFile().apply { writeText(before) }
        val to = folder.newFile()
        val block = PlatePicture.block(140, 110, png)
        assertTrue(PlatePicture.insert(from, to, block))
        assertEquals(before, to.readText().replace("\n$block", ""))
        assertThrows(IllegalArgumentException::class.java) { PlatePicture.insert(from, to, "; a\nG28\n") }
        assertFalse(PlatePicture.insert(from, to, ""))
        assertFalse(PlatePicture.insert(folder.newFile().apply { writeText("T0\n") }, to, block))
    }
}
