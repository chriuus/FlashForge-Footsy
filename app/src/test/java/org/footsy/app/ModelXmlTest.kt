package org.footsy.app

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.CRC32
import javax.xml.parsers.SAXParserFactory
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

class ModelXmlTest {
    private class Log : DefaultHandler() {
        val seen = mutableListOf<String>()
        override fun startElement(uri: String?, local: String?, q: String, a: Attributes) {
            seen.add("<$q " + (0 until a.length).joinToString(" ") { a.getQName(it) + "=[" + a.getValue(it) + "]" })
        }
        override fun endElement(uri: String?, local: String?, q: String) { seen.add("/$q") }
    }
    /** Hands out a few bytes at a time, so every place in the file is the end of the buffer once. */
    private class Drip(bytes: ByteArray, private val most: Int) : InputStream() {
        private val from = ByteArrayInputStream(bytes)
        override fun read() = from.read()
        override fun read(b: ByteArray, off: Int, len: Int) = from.read(b, off, minOf(len, most))
    }
    private fun read(bytes: ByteArray, handler: DefaultHandler, most: Int = Int.MAX_VALUE, size: Long = bytes.size.toLong(),
                     crc: Long = CRC32().apply { update(bytes) }.value) = ModelXml(Drip(bytes, most), handler, size, crc).read()
    private fun read(text: String) = Log().also { read(text.toByteArray(), it) }.seen

    @Test fun agreesWithTheGeneralParser() {
        val text = "\uFEFF<?xml version=\"1.0\" encoding=\"UTF-8\"?>\r\n<model unit=\"millimeter\" xmlns:p='http://x/2015/06' >\n" +
            " <metadata name=\"Title\">Größe &amp; more 日本 > </metadata>\n <metadata\n\tname = \"a&amp;b &lt;&quot;&#65;&#x1F600;\"\r\n value='x \"y\"'/>\n" +
            " <resources ><object id=\"1\"><mesh><vertices><vertex x=\"1.5\" y=\"-2\" z=\"3e-05\"/><vertex x='0' y='0' z='0' ></vertex ></vertices>" +
            "<triangles><triangle v1=\"0\" v2=\"1\" v3=\"2\" paint_color=\"${"4C".repeat(3000)}\"/></triangles></mesh></object></resources><empty/><?note a?b?></model>\n"
        val bytes = text.toByteArray()
        val expected = Log().also { SAXParserFactory.newInstance().newSAXParser().parse(ByteArrayInputStream(bytes), it) }.seen
        assertEquals(12, expected.count { it.startsWith("/") })
        for (most in listOf(1, 2, 3, 7, 4096, Int.MAX_VALUE)) assertEquals(expected, Log().also { read(bytes, it, most) }.seen)
    }

    @Test fun aLongTagGrowsTheBuffer() {
        val value = "0123456789ABCDEF".repeat(40_000)
        assertEquals(listOf("<a x=[$value]", "/a"), read("<a x=\"$value\"/>"))
        assertThrows(IllegalArgumentException::class.java) { read("<a x=\"" + value.repeat(4) + "\"/>") }
    }

    @Test fun refusesWhatSlicersNeverWrite() {
        for (bad in listOf("", "text", "<a>", "<a></b>", "<a/><b/>", "<a/>x", "x<a/>", "<a", "<a x", "<a x=", "<a x=\"1", "<a x=\"1\"", "<a x=1/>",
            "<a x=\"1\"y=\"2\"/>", "<a x=\"1\" x=\"2\"/>", "<a x=\"<\"/>", "<a x=\"&evil;\"/>", "<a x=\"&\"/>", "<a x=\"&#0;\"/>", "<!DOCTYPE a><a/>", "<a><!-- --></a>", "<a><![CDATA[x]]></a>",
            "<a>\u0000</a>", "<a x=\"\u0000\"/>", "< a/>", "<a / >", "</a>", "<a></a></a>", "<1/>", "<ä/>", "<?xml", "<a>".repeat(65) + "</a>".repeat(65)))
            assertThrows(bad.take(30), IllegalArgumentException::class.java) { read(bad) }
        val good = "<a x=\"1\"/>".toByteArray()
        assertThrows(IllegalArgumentException::class.java) { read(good, Log(), size = 9) }
        assertThrows(IllegalArgumentException::class.java) { read(good, Log(), size = 11) }
        assertThrows(IllegalArgumentException::class.java) { read(good, Log(), crc = 1) }
        assertThrows(IllegalArgumentException::class.java) { read(good + ByteArray(1) { -1 }, Log()) }
    }

    private fun <T> field(value: String, test: (ModelXml.Fields) -> T): T {
        var out: Result<T>? = null
        read("<a x=\"$value\"/>".toByteArray(), object : DefaultHandler() {
            override fun startElement(uri: String?, local: String?, q: String, a: Attributes) { out = runCatching { test(a as ModelXml.Fields) } }
        })
        return out!!.getOrThrow()
    }

    @Test fun numbersAreExact() {
        val random = Random(5)
        val texts = listOf("0", "-0", "1", "-1.5", ".5", "5.", "1e3", "1E-7", "3.0000000000000000001", "123456789012345678", "1e300", "2.2250738585072014e-308", "0.1", "007", "1e22", "1e23", "4e-06") +
            List(3000) { val v = random.nextDouble(-300.0, 300.0); when (it % 4) { 0 -> "%.6g".format(java.util.Locale.ROOT, v); 1 -> v.toFloat().toString(); 2 -> v.toString(); else -> "%.9f".format(java.util.Locale.ROOT, v) } }
        for (text in texts) {
            assertEquals(text, text.toDouble(), field(text) { it.double(0) }, 0.0)
            assertEquals(text, text.toDouble().toFloat(), field(text) { it.float("x") }, 0f)
        }
        for (bad in listOf("", "-", ".", "e5", "1e", "1e+", "1,5", "1 2", "0x10", "--1")) assertThrows(bad, NumberFormatException::class.java) { field(bad) { it.double(0) } }
        for ((text, value) in listOf("0" to 0, "12" to 12, "999999999" to 999999999, "2147483647" to Int.MAX_VALUE, "-3" to -3)) assertEquals(value, field(text) { it.int("x") })
        for (bad in listOf("", "1.0", "99999999999", "a")) assertThrows(bad, NumberFormatException::class.java) { field(bad) { it.int("x") } }
        assertThrows(IllegalArgumentException::class.java) { field("1") { it.int("y") } }
    }

    @Test fun onlyPlainNumbersAreCopied() {
        val rule = Regex("-?([0-9]+([.][0-9]*)?|[.][0-9]+)([Ee][+-]?[0-9]+)?")
        val random = Random(9)
        val texts = listOf("", "-", ".", "-.", "1.", ".1", "1e", "1e-", "1e5", "+1", "NaN", "1.2.3", "&#49;") + List(20_000) { String(CharArray(random.nextInt(1, 7)) { "0159.-+eE "[random.nextInt(10)] }) }
        for (text in texts) assertEquals(text, rule.matches(text), field(text) { it.decimal(0) })
        assertTrue(field("0123") { it.digits(0) })
        for (bad in listOf("", "-1", "1.", " 1")) assertFalse(field(bad) { it.digits(0) })
    }

    @Test fun plainWriterKeepsEveryCharacter() {
        val out = ByteArrayOutputStream()
        val text = StringBuilder()
        Plain(out).use { w ->
            repeat(30_000) { i -> val s = if (i % 97 == 0) "ü😀$i" else "abc$i"; w.write(s); text.append(s) }
            val long = "x".repeat(200_000) + "é"
            w.write(long); text.append(long)
            w.bytes("copied".toByteArray(), 1, 4); text.append("opie")
        }
        assertEquals(text.toString(), out.toByteArray().decodeToString())
    }
}
