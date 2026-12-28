package org.footsy.app

import java.io.InputStream
import java.io.OutputStream
import java.io.Writer
import java.util.zip.CRC32
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

/**
 * Reads the geometry files of a 3MF, which can hold millions of tiny elements. A general parser makes several objects
 * for each of them. This one hands out the same [Fields] every time and leaves the numbers in the buffer.
 * It knows the XML that slicers write and refuses everything else: DTDs, comments, CDATA, foreign encodings, bad nesting.
 */
internal class ModelXml(private val source: InputStream, private val handler: DefaultHandler,
                       private val size: Long, private val sum: Long) {
    private var data = ByteArray(1 shl 18)
    private var at = 0
    private var end = 0
    /** What has to stay in the buffer because the current tag points to it. */
    private var keep = -1
    private val crc = CRC32()
    private var total = 0L
    private val fields = Fields()
    private val names = Names()

    /** Reads everything and compares it with what the archive promised. */
    fun read() {
        val open = ArrayList<String>()
        var rooted = false
        if (more() && data[0] == 0xEF.toByte()) { need(0xEF); need(0xBB); need(0xBF) }
        while (true) {
            // Text between tags has no meaning in these files.
            val b = next()
            if (b < 0) break
            if (b != LT) {
                require(open.isNotEmpty() || blank(b)) { "Text outside of the model" }
                continue
            }
            when (val c = next()) {
                '?'.code -> { var was = 0; while (true) { val n = need(); if (was == '?'.code && n == GT) break; was = n } }
                '/'.code -> {
                    val name = name(need())
                    require(open.isNotEmpty() && open.removeAt(open.lastIndex) === name) { "Bad nesting" }
                    require(gap() == GT)
                    handler.endElement(null, null, name)
                }
                else -> {
                    require(open.isNotEmpty() || !rooted) { "More than one model" }
                    rooted = true
                    if (tag(c, open)) handler.endElement(null, null, open.removeAt(open.lastIndex))
                }
            }
        }
        require(rooted && open.isEmpty()) { "The model ends too early" }
        require(total == size && crc.value == sum) { "The model is damaged" }
    }

    /** One start tag. True when it also ends the element. */
    private fun tag(first: Int, open: ArrayList<String>): Boolean {
        keep = at - 1
        fields.count = 0
        val name = name(first)
        var b = data[at - 1].toInt()
        val closed: Boolean
        while (true) {
            val spaced = blank(b)
            if (spaced) b = gap()
            if (b == GT) { closed = false; break }
            if (b == '/'.code) { need(GT); closed = true; break }
            require(spaced) { "Bad tag" }
            val key = name(b)
            b = data[at - 1].toInt()
            if (blank(b)) b = gap()
            require(b == '='.code) { "Bad attribute" }
            val quote = gap()
            require(quote == '"'.code || quote == '\''.code) { "Bad attribute" }
            val from = at - keep
            var plain = true
            while (true) {
                if (at == end && !more()) throw IllegalArgumentException("The model ends too early")
                val v = data[at++].toInt()
                if (v == quote) break
                if (v == LT || v == 0) throw IllegalArgumentException("Bad value")
                if (v == '&'.code || v in 1..31) plain = false
            }
            fields.add(key, from, at - 1 - keep, plain)
            b = need()
        }
        open.add(name)
        require(open.size <= 64)
        fields.shift = keep
        handler.startElement(null, null, name, fields)
        keep = -1
        return closed
    }

    /** The name that starts with [first]. Reads one byte more than the name, which stays at data[at-1]. */
    private fun name(first: Int): String {
        require(letter(first)) { "Bad name" }
        val held = keep
        if (held < 0) keep = at - 1
        val from = at - 1 - keep
        while (true) { val b = need(); if (!letter(b) && b !in 48..57 && b != '-'.code && b != '.'.code) break }
        val name = names.of(data, keep + from, at - 1)
        if (held < 0) {
            keep = -1
            // The caller of a closing tag reads on from here.
            at--
        }
        return name
    }

    private fun letter(b: Int) = b in 97..122 || b in 65..90 || b == '_'.code || b == ':'.code
    private fun blank(b: Int) = b == 32 || b == 10 || b == 13 || b == 9
    /** The next byte that is not blank. */
    private fun gap(): Int { while (true) { val b = need(); if (!blank(b)) return b } }
    private fun next(): Int {
        if (at == end && !more()) return -1
        return (data[at++].toInt() and 255).also { require(it != 0) }
    }
    private fun need(): Int = next().also { require(it >= 0) { "The model ends too early" } }
    private fun need(byte: Int) = require(need() == byte) { "Unexpected text" }

    private fun more(): Boolean {
        val from = if (keep >= 0) keep else end
        val left = end - from
        if (from > 0) System.arraycopy(data, from, data, 0, left)
        else if (left == data.size) {
            require(data.size < LARGEST) { "A tag is too long" }
            data = data.copyOf(data.size * 2)
        }
        at -= from
        end = left
        if (keep >= 0) keep = 0
        val n = source.read(data, end, data.size - end)
        if (n < 0) return false
        total += n
        require(n > 0 && total <= size) { "The model is larger than stated" }
        crc.update(data, end, n)
        end += n
        return true
    }

    /** The attributes of the current element. Valid until the handler returns. */
    inner class Fields : Attributes {
        var count = 0
        var shift = 0
        private var keys = arrayOfNulls<String>(8)
        private var spots = IntArray(16)
        private var plain = BooleanArray(8)
        fun add(key: String, from: Int, to: Int, simple: Boolean) {
            for (i in 0 until count) require(keys[i] !== key) { "Repeated attribute" }
            require(count < 96)
            if (count == keys.size) { keys = keys.copyOf(count * 2); spots = spots.copyOf(count * 4); plain = plain.copyOf(count * 2) }
            keys[count] = key
            spots[count * 2] = from
            spots[count * 2 + 1] = to
            plain[count++] = simple
        }
        private fun from(i: Int) = shift + spots[i * 2]
        private fun to(i: Int) = shift + spots[i * 2 + 1]
        fun size(i: Int) = to(i) - from(i)

        override fun getLength() = count
        override fun getQName(i: Int) = keys[i]!!
        override fun getIndex(key: String): Int { for (i in 0 until count) if (keys[i] == key) return i; return -1 }
        override fun getValue(key: String): String? = getIndex(key).let { if (it < 0) null else getValue(it) }
        override fun getValue(i: Int): String {
            val text = String(data, from(i), size(i), Charsets.UTF_8)
            return if (plain[i]) text else decode(text)
        }
        override fun getURI(i: Int) = ""
        override fun getLocalName(i: Int) = getQName(i)
        override fun getType(i: Int) = "CDATA"
        override fun getIndex(uri: String?, local: String) = getIndex(local)
        override fun getType(uri: String?, local: String) = "CDATA"
        override fun getType(key: String) = "CDATA"
        override fun getValue(uri: String?, local: String) = getValue(local)

        fun required(key: String) = getIndex(key).also { require(it >= 0) { "Missing $key" } }

        fun int(key: String): Int {
            val i = required(key)
            var n = 0
            if (size(i) !in 1..9) return getValue(i).toInt()
            for (p in from(i) until to(i)) {
                val d = data[p] - 48
                if (d !in 0..9) return getValue(i).toInt()
                n = n * 10 + d
            }
            return n
        }

        /** The exact number for everything that slicers write. Anything unusual goes the slow way. */
        fun double(i: Int): Double {
            var p = from(i)
            val stop = to(i)
            val minus = p < stop && data[p].toInt() == '-'.code
            if (minus) p++
            var digits = 0L
            var seen = 0
            var power = 0
            var dot = false
            while (p < stop) {
                val b = data[p].toInt()
                if (b == '.'.code && !dot) dot = true
                else if (b in 48..57) {
                    digits = digits * 10 + (b - 48)
                    if (dot) power--
                    if (++seen > 17) return getValue(i).toDouble()
                } else break
                p++
            }
            if (p < stop) {
                if (seen == 0 || data[p].toInt() or 32 != 'e'.code || ++p == stop) return getValue(i).toDouble()
                val down = data[p].toInt() == '-'.code
                if (down || data[p].toInt() == '+'.code) p++
                if (stop - p !in 1..3) return getValue(i).toDouble()
                var e = 0
                while (p < stop) { val d = data[p++] - 48; if (d !in 0..9) return getValue(i).toDouble(); e = e * 10 + d }
                power += if (down) -e else e
            }
            if (seen == 0 || power !in -22..22 || digits >= 1L shl 53) return getValue(i).toDouble()
            val value = if (power < 0) digits / TENS[-power] else digits * TENS[power]
            return if (minus) -value else value
        }
        fun float(key: String) = double(required(key)).toFloat()

        /** Whether this is written like a plain decimal number, so it can be copied as it is. */
        fun decimal(i: Int): Boolean {
            var p = from(i)
            val stop = to(i)
            if (p < stop && data[p].toInt() == '-'.code) p++
            var next = past(p, stop)
            var n = next - p
            p = next
            if (p < stop && data[p].toInt() == '.'.code) { next = past(++p, stop); n += next - p; p = next }
            if (n == 0) return false
            if (p < stop && data[p].toInt() or 32 == 'e'.code) {
                p++
                if (p < stop && (data[p].toInt() == '-'.code || data[p].toInt() == '+'.code)) p++
                next = past(p, stop)
                if (next == p) return false
                p = next
            }
            return p == stop
        }
        /** The end of the digits that start at [p]. */
        private fun past(p: Int, stop: Int): Int { var q = p; while (q < stop && data[q].toInt() in 48..57) q++; return q }
        fun digits(i: Int): Boolean { for (p in from(i) until to(i)) if (data[p].toInt() !in 48..57) return false; return size(i) > 0 }
        fun digit(i: Int, at: Int): Int = Character.digit(data[from(i) + at].toInt(), 16).also { require(it >= 0) }
        fun copy(i: Int, out: Plain) = out.bytes(data, from(i), size(i))
    }

    private fun decode(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i++]
            if (c != '&') { out.append(if (c < ' ') ' ' else c); continue }
            val stop = text.indexOf(';', i)
            require(stop in i + 1..i + 10) { "Bad character" }
            val word = text.substring(i, stop)
            i = stop + 1
            when (word) {
                "amp" -> out.append('&'); "lt" -> out.append('<'); "gt" -> out.append('>')
                "quot" -> out.append('"'); "apos" -> out.append('\'')
                else -> {
                    require(word[0] == '#') { "Unknown entity" }
                    val code = if (word[1] == 'x') word.substring(2).toInt(16) else word.substring(1).toInt()
                    require(code in 9..0x10FFFF && code !in 0xD800..0xDFFF)
                    out.appendCodePoint(code)
                }
            }
        }
        return out.toString()
    }

    /** Every name becomes one String object, which is quick to find and to compare. */
    private class Names {
        private val texts = arrayOfNulls<String>(SLOTS)
        private val bytes = arrayOfNulls<ByteArray>(SLOTS)
        private var count = 0
        fun of(data: ByteArray, from: Int, to: Int): String {
            var hash = to - from
            for (p in from until to) hash = hash * 31 + data[p]
            var slot = (hash xor (hash ushr 12)) and SLOTS - 1
            search@ while (true) {
                val known = bytes[slot] ?: break
                if (known.size == to - from) {
                    for (i in known.indices) if (known[i] != data[from + i]) { slot = slot + 1 and SLOTS - 1; continue@search }
                    return texts[slot]!!
                }
                slot = slot + 1 and SLOTS - 1
            }
            require(++count < SLOTS / 2) { "Too many names" }
            bytes[slot] = data.copyOfRange(from, to)
            return String(data, from, to - from, Charsets.US_ASCII).intern().also { texts[slot] = it }
        }
        private companion object { const val SLOTS = 1024 }
    }

    private companion object {
        const val LT = '<'.code
        const val GT = '>'.code
        const val LARGEST = 1 shl 21
        val TENS = DoubleArray(23).also { it[0] = 1.0; for (i in 1..22) it[i] = it[i - 1] * 10 }
    }
}

/** Text as UTF-8, with a short way for bytes that are already right. */
internal class Plain(private val out: OutputStream) : Writer() {
    private val buffer = ByteArray(1 shl 16)
    private var used = 0
    override fun write(text: String) {
        if (text.length > buffer.size - used) { push(); if (text.length > buffer.size) return out.write(text.toByteArray()) }
        for (i in text.indices) {
            val c = text[i].code
            if (c > 127) {
                // The rest in one piece, so that no pair of characters is torn apart.
                push()
                return out.write(text.substring(i).toByteArray())
            }
            buffer[used++] = c.toByte()
        }
    }
    override fun write(c: Int) = write(c.toChar().toString())
    override fun write(text: String, from: Int, length: Int) = write(text.substring(from, from + length))
    override fun write(text: CharArray, from: Int, length: Int) = write(String(text, from, length))
    fun bytes(data: ByteArray, from: Int, length: Int) {
        if (length > buffer.size - used) { push(); if (length > buffer.size) return out.write(data, from, length) }
        System.arraycopy(data, from, buffer, used, length)
        used += length
    }
    private fun push() { out.write(buffer, 0, used); used = 0 }
    override fun flush() { push(); out.flush() }
    override fun close() = flush()
}
