package org.footsy.app

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import kotlin.math.hypot

/**
 * Decides whether a sliced file may ever be sent to a Creator 5 with OpenCreator. It knows the exact commands Orca
 * writes for this printer and refuses everything else, including commands that are harmless elsewhere. It also follows
 * position, tool and temperature through the whole file. It never repairs or edits a file.
 *
 * This proves commands and limits. It cannot prove that a print sticks, or that the printer itself is set up well.
 */
internal class GcodeCheck private constructor(private val tools: Set<Int>, private val family: String,
                                      private val sublayers: Boolean) {
    /** [sha] identifies the exact bytes that were checked. Only those bytes may be sent. */
    class Result(val problems: List<String>, val sha: String, val lines: Int, val height: Double, val fastest: Double,
                 /** Every part that the file names, and those among them that must not be skipped during the print. */
                 val parts: List<String> = emptyList(), val fixed: Set<String> = emptySet(),
                 /** The printer is asked for a picture at every layer. */
                 val timelapse: Boolean = false) {
        val passed get() = problems.isEmpty()
    }

    private val problems = LinkedHashSet<String>()
    private var line = 0
    private var text = ByteArray(0)
    private var start = 0
    private var end = 0

    private var x = Double.NaN
    private var y = Double.NaN
    private var z = Double.NaN
    private var speed = 0.0
    /** Height of the highest printed line. */
    private var top = 0.0
    /** The nozzle must never go below this. Mixed sublayers may move within the layer that is being printed. */
    private var floor = 0.0
    private var highest = 0.0
    private var fastest = 0.0
    private var absolute = false
    private var relativeExtrusion = false
    private var tool = -1
    private val selected = sortedSetOf<Int>()
    private val printed = sortedSetOf<Int>()
    private var first = -1
    private var firstHeight = 0.0
    private val target = IntArray(4) { -1 }
    private val hot = BooleanArray(4)
    private val heats = Array(4) { sortedSetOf<Int>() }
    /** Tools that extruded before the file heated them. OpenCreator can do that from the settings block. */
    private val trusted = sortedSetOf<Int>()
    private var layers = -1
    private var layer = 0
    /** The last layer with a picture. */
    private var framed = 0
    private var complete = false
    private val objects = linkedSetOf<String>()
    private var inside: String? = null
    /** The part that was printed last, until the nozzle is somewhere else. */
    private var left: String? = null
    /** Parts with a tool change during their turn or right behind it. */
    private val fixed = mutableSetOf<String>()
    /** Every temperature that the bed is heated to. */
    private val warmed = sortedSetOf<Double>()
    private enum class Part { HEAD, BODY, TAIL, SETTINGS, DONE }
    private var part = Part.HEAD
    private val settings = mutableMapOf<String, String>()

    private val nozzle = Limits.nozzle(family)
    private val bed = Limits.bed(family)

    private fun problem(what: String) {
        if (problems.size < 8) problems.add("Line $line: $what")
    }

    private fun run(input: InputStream): Result {
        require(family == "PLA" || family == "PETG")
        require(tools.isNotEmpty() && tools.all { it in 0..3 })
        val sha = MessageDigest.getInstance("SHA-256")
        var held = 0
        val head = java.io.ByteArrayOutputStream()
        var tail = ByteArray(0)
        text = ByteArray(1 shl 18)
        while (true) {
            if (held == text.size) {
                if (held >= LONGEST) { line++; problem("the line is too long."); break }
                text = text.copyOf(held * 2)
            }
            val n = input.read(text, held, text.size - held)
            if (n < 0) break
            sha.update(text, held, n)
            if (head.size() < WINDOW) head.write(text, held, minOf(n, WINDOW - head.size()))
            tail = if (n >= WINDOW) text.copyOfRange(held + n - WINDOW, held + n)
                else (tail + text.copyOfRange(held, held + n)).let { it.copyOfRange(maxOf(0, it.size - WINDOW), it.size) }
            val size = held + n
            var from = 0
            for (i in held until size) if (text[i] == '\n'.code.toByte()) {
                read(from, i)
                from = i + 1
            }
            text.copyInto(text, 0, from, size)
            held = size - from
        }
        if (held > 0) read(0, held)
        // Keep the fingerprint of the whole file, also after an early stop.
        val rest = ByteArray(65536)
        while (true) { val n = input.read(rest); if (n < 0) break; sha.update(rest, 0, n) }
        finish()
        if (problems.isEmpty()) startup(head.toString("UTF-8"), String(tail, Charsets.UTF_8))
        return Result(problems.toList(), sha.digest().joinToString("") { "%02x".format(it) }, line, highest, fastest / 60, objects.toList(), fixed, framed > 0)
    }

    private fun read(from: Int, to: Int) {
        line++
        start = from
        end = to
        if (end > start && text[end - 1] == '\r'.code.toByte()) end--
        if (start == end) return
        if (text[start] == ';'.code.toByte()) return comment()
        // A trailing comment is Orca's own explanation.
        for (i in start until end) if (text[i] == ';'.code.toByte()) { end = i; break }
        while (end > start && text[end - 1] == ' '.code.toByte()) end--
        if (start == end) return
        if (part != Part.BODY) return problem("a command outside the print section.")
        when {
            text[start] == 'G'.code.toByte() && end > start + 2 && text[start + 1] == '1'.code.toByte() && text[start + 2] == ' '.code.toByte() -> move()
            else -> command(String(text, start, end - start, Charsets.ISO_8859_1))
        }
    }

    private fun comment() {
        if (part == Part.SETTINGS) {
            val whole = String(text, start, end - start, Charsets.UTF_8)
            if (whole == "; CONFIG_BLOCK_END") { part = Part.DONE; return }
            val at = whole.indexOf(" = ")
            if (at > 2) whole.substring(2, at).let { if (it in KEEP && settings.put(it, whole.substring(at + 3)) != null) problem("the setting $it appears twice.") }
            return
        }
        if (end - start > 40) return
        val next = when (String(text, start, end - start, Charsets.ISO_8859_1)) {
            "; EXECUTABLE_BLOCK_START" -> Part.HEAD to Part.BODY
            "; EXECUTABLE_BLOCK_END" -> Part.BODY to Part.TAIL
            "; CONFIG_BLOCK_START" -> Part.TAIL to Part.SETTINGS
            else -> return
        }
        if (part != next.first) problem("the sections of the file are out of order.")
        part = next.second
    }

    /** A plain decimal number. Anything else is NaN, which every later comparison refuses. */
    private fun number(from: Int, to: Int): Double {
        var i = from
        val minus = i < to && text[i] == '-'.code.toByte()
        if (minus) i++
        var value = 0L
        var scale = 1L
        var digits = 0
        var point = false
        while (i < to) {
            val c = text[i++].toInt()
            if (c == '.'.code && !point) point = true
            else if (c in 48..57 && digits < 15) {
                value = value * 10 + (c - 48)
                digits++
                if (point) scale *= 10
            } else return Double.NaN
        }
        if (digits == 0) return Double.NaN
        return (if (minus) -value else value).toDouble() / scale
    }

    private fun move() {
        var nx = x; var ny = y; var nz = z
        var e = 0.0
        var seen = 0
        var i = start + 3
        while (i < end) {
            if (text[i] == ' '.code.toByte()) { i++; continue }
            val letter = text[i].toInt().toChar()
            var stop = i + 1
            while (stop < end && text[stop] != ' '.code.toByte()) stop++
            val value = number(i + 1, stop)
            val bit = 1 shl "XYZEF".indexOf(letter).let { if (it < 0) 5 else it }
            if (bit == 32 || seen and bit != 0 || value.isNaN()) return problem("a move Footsy cannot read.")
            seen = seen or bit
            when (letter) { 'X' -> nx = value; 'Y' -> ny = value; 'Z' -> nz = value; 'E' -> e = value; else -> speed = value }
            i = stop
        }
        if (seen == 0) return problem("a move Footsy cannot read.")
        if (!absolute || !relativeExtrusion) return problem("a move before the coordinate mode is set.")
        if (seen and 16 != 0 && speed !in 1.0..FASTEST * 60) return problem("a speed of %.0f mm/s. The limit is %.0f.".format(speed / 60, FASTEST))
        if (seen and 7 != 0 && speed == 0.0) return problem("a move before any speed is set.")
        val flat = seen and 3 != 0
        if (seen and 1 != 0 && nx !in 0.0..BED || seen and 2 != 0 && ny !in 0.0..BED)
            problem("a move to X %.1f Y %.1f, outside the 256 mm bed.".format(nx, ny))
        if (seen and 4 != 0 && nz !in LOWEST..BED) problem("a move to height %.2f mm. Allowed is %.2f to 256.".format(nz, LOWEST))
        // Orca may travel to the first model at the height where OpenCreator left the nozzle.
        if (flat && z.isNaN() && seen and 4 == 0 && (e != 0.0 || printed.isNotEmpty())) problem("a sideways move before any height is set.")
        // The nozzle would hit the print. Printing one object after another also ends up here.
        if ((flat || seen and 4 != 0) && nz < floor - .002) problem("the nozzle goes down to %.2f mm beside finished layers at %.2f mm.".format(nz, floor))
        if (e != 0.0) {
            if (tool < 0 && tools.size > 1) problem("filament moves before a tool is selected.")
            val now = if (tool < 0) tools.single() else tool
            if (target[now] < 0) trusted.add(now)
            else if (!hot[now]) problem("filament moves while T$now is not hot.")
            if (e < -MOST_BACK) problem("filament is pulled back %.1f mm.".format(-e))
            if (e > 0 && !flat && e > MOST_BACK) problem("%.1f mm of filament is pushed out in one place.".format(e))
            if (e > 0 && flat) {
                if (printed.add(now) && printed.size == 1) { first = now; firstHeight = nz }
                val length = hypot(nx - x, ny - y)
                // Filament area over path length is the size of the printed line.
                if (length.isNaN()) problem("printing before the position is known.")
                else if (e * FILAMENT > THICKEST * maxOf(length, .05)) problem("far too much filament for a %.2f mm line.".format(length))
                if (nz > top) top = nz
                if (!sublayers) floor = top
            }
        }
        if (seen and 7 != 0) fastest = maxOf(fastest, speed)
        if (inside != left && (nx != x || ny != y)) left = null
        x = nx; y = ny; z = nz
        if (nz > highest) highest = nz
    }

    private fun command(raw: String) {
        val words = raw.split(' ').filter { it.isNotEmpty() }
        val name = words[0]
        val rest = words.drop(1)
        fun refuse() = problem("the command “${raw.take(40)}” is not on the list for this printer.")
        /** Letter and number words, each at most once and only from [allowed]. */
        fun values(allowed: String): Map<Char, Double>? {
            val out = mutableMapOf<Char, Double>()
            for (w in rest) {
                val v = if (NUMBER.matches(w.drop(1))) w.drop(1).toDouble() else return null
                if (w[0] !in allowed || out.put(w[0], v) != null) return null
            }
            return out
        }
        /** The single NAME=value word of a Klipper command. */
        fun single(key: String) = rest.singleOrNull()?.takeIf { it.startsWith("$key=") }?.substringAfter('=')
        when (name) {
            "G90", "G21", "M83", "M400" -> {
                if (rest.isNotEmpty()) return refuse()
                if (name == "G90") absolute = true
                if (name == "M83") relativeExtrusion = true
            }
            "G92" -> if (rest != listOf("E0")) refuse()
            "M220" -> if (rest != listOf("S100")) refuse()
            "M191" -> if (rest != listOf("S0")) refuse() // The standard Creator 5 has no chamber heater.
            "M73" -> {
                val v = values("PR")
                if (v == null || v['P'] == null || v.getValue('P') !in 0.0..100.0) return refuse()
                if (v['P'] == 100.0) complete = true
            }
            "M106" -> {
                val v = values("PS") ?: return refuse()
                if ((v['P'] ?: 0.0) !in listOf(0.0, 1.0, 2.0, 3.0) || (v['S'] ?: 0.0) !in 0.0..255.0) refuse()
            }
            "M140", "M190" -> {
                val s = values("S")?.get('S') ?: return refuse()
                if (s !in 0.0..bed.toDouble()) problem("the bed is set to %.0f °C. The limit for $family is $bed.".format(s))
                if (s > 0) warmed.add(s)
            }
            "M104", "M109" -> {
                val v = values("ST")
                val s = v?.get('S') ?: return refuse()
                val t = v['T']?.toInt() ?: if (tool >= 0) tool else tools.singleOrNull() ?: return refuse()
                if (t !in tools || v['T']?.let { it != t.toDouble() } == true) return problem("T$t is heated but this plate does not use it.")
                if (s !in 0.0..nozzle.last.toDouble()) return problem("T$t is set to %.0f °C. The limit for $family is ${nozzle.last}.".format(s))
                target[t] = s.toInt()
                if (s >= nozzle.first) heats[t].add(s.toInt())
                // Standby needs a wait before the tool prints again.
                if (s < nozzle.first) hot[t] = false else if (name == "M109") hot[t] = true
            }
            "T0", "T1", "T2", "T3" -> {
                if (rest.isNotEmpty()) return refuse()
                tool = name[1] - '0'
                if (tool !in tools) problem("T$tool is selected but this plate does not use it.")
                selected.add(tool)
                // For a skipped part Klipper leaves out all moves of its turn, also those of the printer's tool change.
                inside?.let(fixed::add)
                left?.let(fixed::add)
            }
            "SET_VELOCITY_LIMIT" -> if (single("ACCEL")?.toWhole() !in 1..30000) refuse()
            "SET_PRESSURE_ADVANCE" -> {
                val v = single("ADVANCE")?.takeIf(NUMBER::matches)?.toDouble()
                if (v == null || v !in 0.0..0.2) refuse()
            }
            "SET_PRINT_STATS_INFO" -> {
                val total = single("TOTAL_LAYER")?.toWhole()
                val now = single("CURRENT_LAYER")?.toWhole()
                if (total != null && layers < 0 && total > 0) layers = total
                else if (now != null) { if (now != layer + 1) problem("layer $now follows layer $layer."); layer = now; floor = top }
                else refuse()
            }
            // The printer's own macro for a timelapse, once per layer and between the parts. It only takes a picture
            // unless it is set to park the head. Footsy asks the printer about that before the start.
            Extras.FRAME -> if (rest.isNotEmpty() || layer < 1 || framed == layer || inside != null) refuse() else framed = layer
            "EXCLUDE_OBJECT_DEFINE" -> {
                val id = rest.firstOrNull()?.takeIf { it.startsWith("NAME=") }?.drop(5)
                if (rest.size != 3 || id == null || !NAME.matches(id) || !CENTER.matches(rest[1].replace(TINY, "")) || !POLYGON.matches(rest[2].replace(TINY, ""))) return refuse()
                objects.add(id)
            }
            "EXCLUDE_OBJECT_START" -> {
                val id = single("NAME")
                if (id !in objects || inside != null) return refuse()
                inside = id
            }
            "EXCLUDE_OBJECT_END" -> {
                if (inside == null || single("NAME") != inside) return refuse()
                left = inside
                inside = null
            }
            else -> refuse()
        }
    }

    private fun String.toWhole() = if (WHOLE.matches(this)) toInt() else null

    /** The file has to be whole, and what OpenCreator reads from its settings has to agree with the commands. */
    private fun finish() {
        fun wrong(what: String) { if (problems.size < 8) problems.add(what) }
        if (problems.isEmpty() && (part != Part.DONE || !complete || layers < 1 || layer != layers || inside != null))
            wrong("The file is incomplete.")
        if (problems.isEmpty() && printed != tools) wrong("The file does not print with the tools you chose.")
        if (part != Part.DONE) return
        fun numbers(key: String) = settings[key]?.split(',')?.map { if (NUMBER.matches(it.trim())) it.trim().toDouble() else Double.NaN }
        for (key in NOZZLES) {
            val list = numbers(key)
            if (list == null || tools.any { list.getOrNull(it)?.let { t -> t >= nozzle.first && t <= nozzle.last } != true })
                wrong("The nozzle temperature in the file’s settings is outside ${nozzle.first} to ${nozzle.last} °C.")
        }
        for (key in BEDS) if (numbers(key)?.all { it in 0.0..bed.toDouble() } != true)
            wrong("The bed temperature in the file’s settings is above $bed °C.")
        // For a cool plate the user's own number counts, and nothing else may reach the bed.
        when (settings["curr_bed_type"]) {
            null, Extras.NORMAL_PLATE -> Unit
            Extras.COOL_PLATE -> {
                val asked = Extras.COOL.flatMap { numbers(it).orEmpty() }.toSet()
                if (asked.isEmpty() || asked.any { it.isNaN() || it < Limits.cool(family).first || it > bed } || !asked.containsAll(warmed))
                    wrong("The bed is heated to ${warmed.joinToString(" and ") { "%.0f".format(it) }} °C, which is not what your cool plate needs.")
            }
            else -> wrong("The file is for a build plate that Footsy doesn’t know.")
        }
        if (settings["gcode_flavor"] != "klipper" || settings["printer_settings_id"]?.contains("Creator 5") != true)
            wrong("The file was not made for a Creator 5 with OpenCreator.")
        // Each tool has to be heated for its own filament.
        for (t in tools) if (heats[t].any { heat -> NOZZLES.none { numbers(it)?.getOrNull(t) == heat.toDouble() } })
            wrong("T$t is heated to ${heats[t].joinToString(" and ")} °C, but its filament is set to ${numbers(NOZZLES[0])?.getOrNull(t)?.toInt()} °C.")
        val materials = settings["filament_type"]?.split(';')
        if (materials == null || tools.any { materials.getOrNull(it)?.trim('"', ' ') != family }) wrong("The file is not sliced for $family.")
        // With several tools Orca always heats and waits itself. Only a single-tool file may leave it to OpenCreator.
        if (trusted.isNotEmpty() && tools.size > 1) wrong("T${trusted.first()} prints before it is heated.")
    }

    /**
     * OpenCreator builds its own start (homing, heating, purging, leveling) from the first and last 64 KB of the file.
     * This follows its published rules and refuses a file from which it would read something else than what is printed.
     * https://opencreatorcfw.github.io/reference/print-workflow/print-start/
     */
    private fun startup(head: String, tail: String) {
        fun wrong(what: String) { if (problems.size < 8) problems.add("OpenCreator could start this file wrongly: $what") }
        fun command(pattern: String) = Regex("(?m)^$pattern").find(head)?.groupValues?.get(1)
        fun setting(key: String) = Regex("(?m)^; ${Regex.escape(key)} = (.*)$").findAll(tail).map { it.groupValues[1].trim() }.toList().singleOrNull()
        fun numbers(key: String) = setting(key)?.split(',')?.map { it.trim().toDoubleOrNull() ?: Double.NaN }
        val used = numbers("filament used [mm]")
        if (used == null || used.indices.filter { !(used[it] <= 0) }.toSet() != tools) return wrong("the list of used filaments does not match.")
        // Orca leaves out tool and heat when only Tool 1 prints.
        val start = command("T([0-3])\\b")?.toInt() ?: used.indexOfFirst { it > 0 }
        if (start != first || tools.size > 1 && command("T([0-3])\\b") == null) wrong("the first tool is unclear.")
        val initial = numbers("nozzle_temperature_initial_layer")
        val heat = (command("M109 S([0-9.]+)") ?: command("M104 S([0-9.]+)"))?.toDoubleOrNull() ?: initial?.getOrNull(start)
        if (heat == null || heat < nozzle.first || heat > nozzle.last || heat != initial?.getOrNull(start)) wrong("the first nozzle temperature is unclear.")
        val warm = command("M1[49]0 S([0-9.]+)")?.toDoubleOrNull()
        if (warm == null || warm <= 0 || warm > bed) wrong("the bed temperature is unclear.")
        val height = setting("first_layer_height")?.toDoubleOrNull()
        if (height == null || height !in LOWEST..0.4 || !sublayers && kotlin.math.abs(height - firstHeight) > .002) wrong("the first layer height does not match.")
        val route = numbers("filament_nozzle_map")
        if (route == null || tools.any { route.getOrNull(it) != it.toDouble() }) wrong("filaments are routed to other tools.")
        if (numbers("idle_temperature")?.all { it >= 0 && it <= nozzle.last } != true) wrong("the waiting temperature is out of range.")
        for (word in listOf("poop=", "C5_PRINT_START")) if (head.contains(word, true) || tail.contains(word, true)) wrong("it contains $word.")
    }

    companion object {
        /** How much OpenCreator reads from each end of a file. */
        private const val WINDOW = 65536
        private const val BED = 256.0
        private const val LOWEST = .08
        private const val FASTEST = 600.0
        private const val MOST_BACK = 5.0
        /** Cross-section of 1.75 mm filament, and the largest line a 0.4 mm nozzle could sensibly print, in mm². */
        private const val FILAMENT = 2.405
        private const val THICKEST = 1.5
        private const val LONGEST = 1 shl 21
        private val NUMBER = Regex("-?([0-9]{1,9}([.][0-9]{0,9})?|[.][0-9]{1,9})")
        private val WHOLE = Regex("[0-9]{1,6}")
        private val NAME = Regex("[A-Za-z0-9_.-]{1,120}")
        /** Orca writes outlines with exponents when a corner is almost at zero, such as 4e-06. Only tiny numbers look like that. */
        private val TINY = Regex("(?<=[0-9])e-[0-9]{2}(?=[,\\]]|$)")
        private val CENTER = Regex("CENTER=-?[0-9.]{1,12},-?[0-9.]{1,12}")
        private val POLYGON = Regex("POLYGON=\\[[0-9.,\\[\\]-]*\\]")
        private val NOZZLES = listOf("nozzle_temperature", "nozzle_temperature_initial_layer")
        private val BEDS = listOf("textured_plate_temp", "textured_plate_temp_initial_layer", "hot_plate_temp", "hot_plate_temp_initial_layer")
        private val KEEP = (NOZZLES + BEDS + Extras.COOL + listOf("curr_bed_type", "gcode_flavor", "printer_settings_id", "filament_type")).toSet()

        /**
         * [tools] are the zero-based T numbers that this plate must use, no more and no fewer.
         * [sublayers] is true when the author split layers to mix colors.
         */
        fun run(file: File, tools: Set<Int>, family: String, sublayers: Boolean): Result = file.inputStream().use { run(it, tools, family, sublayers) }
        fun run(input: InputStream, tools: Set<Int>, family: String, sublayers: Boolean): Result = GcodeCheck(tools, family, sublayers).run(input)
    }
}
