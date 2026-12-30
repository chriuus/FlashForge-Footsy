package org.footsy.app

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import kotlin.concurrent.thread

/** Upload and start against a pretend printer. No test ever talks to a real one. */
class PrinterSendTest {
    @get:Rule val folder = TemporaryFolder()
    private val name = "Footsy-Plate-1-0102-030405.gcode"

    private class Request(val line: String, val headers: String, val body: ByteArray)

    /** Speaks enough of Moonraker to upload, look and start. Null as an answer drops the connection. */
    private inner class Fake(val link: ServerSocket) {
        val seen: MutableList<Request> = java.util.Collections.synchronizedList(mutableListOf<Request>())
        var printer = "ready"; var job = "standby"; var idle = "Idle"
        var size = -1L; var modified = 1000.5
        var flags = "\"print_started\":false,\"print_queued\":false"
        var upload: (Request) -> Pair<Int, String>? = { r ->
            val text = r.body.toString(Charsets.ISO_8859_1)
            size = (text.substringAfter("octet-stream\r\n\r\n").substringBeforeLast("\r\n--footsy-")).length.toLong()
            201 to """{"item":{"path":"$name","root":"gcodes","size":$size,"modified":$modified},$flags,"action":"create_file"}"""
        }
        var file = ""
        var order: (String) -> Pair<Int, String>? = { path ->
            job = when (path) { "pause" -> "paused"; "resume" -> "printing"; else -> "cancelled" }
            200 to """{"result":"ok"}"""
        }
        var layer = "3"
        var elapsed = "0.0"
        var objects = listOf("FROG_ID_0_COPY_0", "FROG_ID_0_COPY_1", "LILY.STL_ID_1_COPY_0")
        val gone = java.util.concurrent.CopyOnWriteArrayList<String>()
        var flow = "1.0"; var fan: String? = "0.3"; var head = "extruder"; var busy = false
        val heat = java.util.concurrent.ConcurrentHashMap(mapOf("extruder" to 235.0, "extruder1" to 0.0, "extruder2" to 0.0, "extruder3" to 0.0, "heater_bed" to 85.0))
        /** Materials on the four toolheads. */
        var loaded = listOf("PETG-HF", "PLA+", "", "ABS")
        var map = listOf(0, 1, 2, 3)
        var frames = """{"enable":true,"park":{"enable":false}}"""; var hyper = "false"
        /** As a real Creator 5 reported it on 2026-12-29 after T0 ran out. */
        var paused = true; var reason = "runout"; var ran = 0; var asked = 0; var temp = "235.0"; var docked = 0; var active = "0"
        var full = listOf(false, true, true, true)
        var types = "PLA;PLA;PLA;PLA"; var macros = listOf("_OC_RUNOUT_LOAD_CONTINUE", "_OC_RUNOUT_SWITCH")
        val runout get() = """"pause_resume":{"is_paused":$paused},"idle_timeout":{"state":"$idle"},"gcode_macro RESUME":{"state":{"reason":"$reason","tool":$ran,"temps":[235.0,0.0,0.0,0.0]},"parked":false},
            "gcode_macro C5_FILAMENT_RUNOUT":{"tool":$asked,"temp":$temp,"docked":$docked},"creator5_toolchanger":{"active_tool":$active,"busy":$busy},"filament_switch_sensor extruder_tool_start":{},
            ${full.withIndex().joinToString { (i, on) -> "\"filament_switch_sensor extruder${i}_tool_start\":{\"filament_detected\":$on}" }}"""
        var speed = "1.0"; var light: String? = "[[0.0,0.0,0.0,1.0]]"
        var script: (String) -> Pair<Int, String>? = {
            if (it.startsWith("M220 S")) speed = "${it.substring(6).toInt() / 100.0}"
            else if (it.startsWith("M221 S")) flow = "${it.substring(6).toInt() / 100.0}"
            else if (it.startsWith("SET_FAN_SPEED FAN=fanM106 SPEED=")) fan = it.substringAfterLast('=')
            else if (it.startsWith("SET_HEATER_TEMPERATURE HEATER=")) heat[it.substringAfter("HEATER=").substringBefore(' ')] = it.substringAfterLast('=').toDouble()
            else if (it.startsWith("SET_LED LED=chamber_led WHITE=")) light = "[[0.0,0.0,0.0,${it.substring(30, 31)}.0]]"
            else if (it.startsWith("SET_PIN PIN=purge_wipe VALUE=")) wipe = it.substringAfterLast('=') + ".0"
            else gone.add(it.removePrefix("EXCLUDE_OBJECT NAME=")); 200 to """{"result":"ok"}""" }
        var wipe: String? = "0.0"
        var start: () -> Pair<Int, String>? = { 200 to """{"result":"ok"}""" }
        val posts get() = seen.filter { it.line.startsWith("POST") }

        private fun answer(r: Request): Pair<Int, String>? = when {
            r.line.startsWith("POST /server/files/upload ") -> upload(r)
            r.line.startsWith("POST /printer/print/start ") -> start()
            r.line.startsWith("POST /printer/print/") -> order(r.line.split(' ')[1].substringAfterLast('/'))
            r.line.startsWith("GET /server/files/metadata?filename=$name ") ->
                if (size < 0) 404 to "{}" else 200 to """{"result":{"size":$size,"modified":$modified,"filename":"$name","filament_type":"$types"}}"""
            r.line.startsWith("GET /printer/objects/query?webhooks&print_stats&extruder&extruder1&extruder2&extruder3&pause_resume&") ->
                200 to """{"result":{"status":{"webhooks":{"state":"$printer"},"print_stats":{"state":"$job","filename":"$file"},$runout,
                    ${heat.filterKeys { it != "heater_bed" }.entries.joinToString { (k, v) -> "\"$k\":{\"temperature\":${if (v > 0 && k == "extruder") v else 25.0},\"target\":$v}" }}}}}"""
            r.line.startsWith("POST /printer/gcode/script ") -> script(JsonParser.parseString(r.body.decodeToString()).asJsonObject["script"].asString)
            r.line.startsWith("GET /printer/objects/query?webhooks&print_stats&exclude_object ") ->
                200 to """{"result":{"status":{"webhooks":{"state":"$printer"},"print_stats":{"state":"$job","filename":"$file","info":{"current_layer":$layer,"total_layer":9}},
                    "exclude_object":{"objects":[${objects.joinToString { "{\"name\":\"$it\",\"center\":[10,20.5],\"polygon\":[[0,0],[20,0],[20,41],[0,41]]}" }}],
                    "excluded_objects":[${gone.joinToString { "\"$it\"" }}],"current_object":"FROG_ID_0_COPY_0"}}}}"""
            r.line.startsWith("GET /printer/objects/query?webhooks&print_stats&idle_timeout ") ->
                200 to """{"result":{"status":{"webhooks":{"state":"$printer"},"print_stats":{"state":"$job","filename":"$file"},"idle_timeout":{"state":"$idle"}}}}"""
            r.line.startsWith("GET /printer/objects/query?gcode_move ") -> 200 to """{"result":{"status":{"gcode_move":{"speed_factor":$speed,"extrude_factor":$flow}}}}"""
            r.line.startsWith("GET /printer/objects/query?webhooks&print_stats&gcode_move ") ->
                200 to """{"result":{"status":{"webhooks":{"state":"$printer"},"print_stats":{"state":"$job","filename":"$file","print_duration":$elapsed,"info":{"current_layer":$layer}},
                    "gcode_move":{"speed_factor":$speed,"extrude_factor":$flow}}}}"""
            r.line.startsWith("GET /printer/objects/query?webhooks&print_stats ") || r.line.startsWith("GET /printer/objects/query?webhooks&print_stats&toolhead&creator5_toolchanger ") ->
                200 to """{"result":{"status":{"webhooks":{"state":"$printer"},"print_stats":{"state":"$job","filename":"$file","print_duration":$elapsed,"info":{"current_layer":$layer}},
                    "toolhead":{"extruder":"$head"},"creator5_toolchanger":{"busy":$busy}}}}"""
            r.line.startsWith("GET /printer/objects/query?fan_generic%20fanM106 ") -> 200 to """{"result":{"status":{"fan_generic fanM106":{"speed":$fan}}}}"""
            r.line.startsWith("GET /printer/objects/query?gcode_macro%20TIMELAPSE_TAKE_FRAME&gcode_macro%20HYPERLAPSE ") ->
                200 to """{"result":{"status":{"gcode_macro TIMELAPSE_TAKE_FRAME":$frames,"gcode_macro HYPERLAPSE":{"run":$hyper}}}}"""
            r.line.startsWith("GET /printer/objects/list ") -> 200 to """{"result":{"objects":["AFC",${(0..3).joinToString { "\"AFC_lane extruder$it\"" }},${macros.joinToString { "\"gcode_macro $it\"" }}]}}"""
            r.line.startsWith("GET /printer/objects/query?AFC ") -> 200 to """{"result":{"status":{"AFC":{"lanes":[${(0..3).joinToString { "\"extruder$it\"" }}]}}}}"""
            r.line.startsWith("GET /printer/objects/query?AFC_lane") -> 200 to """{"result":{"status":{${(0..3).joinToString {
                "\"AFC_lane extruder$it\":{\"load\":true,\"map\":[\"T${map[it]}\"],\"material\":\"${loaded[it]}\",\"color\":\"#112233\"}" }}}}}"""
            Regex("GET /printer/objects/query[?](extruder[1-3]?|heater_bed) .*").matches(r.line) -> r.line.substringAfter('?').substringBefore(' ').let { name ->
                200 to """{"result":{"status":{"$name":{${heat[name]?.let { "\"temperature\":25.0,\"target\":$it" }.orEmpty()}}}}}""" }
            r.line.startsWith("GET /printer/objects/query?led%20chamber_led ") ->
                200 to """{"result":{"status":{"led chamber_led":${light?.let { "{\"color_data\":$it}" } ?: "{}"}}}}"""
            r.line.startsWith("GET /printer/objects/query?output_pin%20purge_wipe ") ->
                200 to """{"result":{"status":{${wipe?.let { "\"output_pin purge_wipe\":{\"value\":$it}" }.orEmpty()}}}}"""
            else -> 500 to "{}"
        }

        fun serve() {
            while (true) {
                val socket = runCatching { link.accept() }.getOrNull() ?: return
                socket.use {
                    val input = it.getInputStream().buffered()
                    fun line(): String { val b = StringBuilder(); while (true) { val c = input.read(); if (c < 0 || c == 10) return b.trim().toString(); b.append(c.toChar()) } }
                    val first = line()
                    if (first.isEmpty()) return@use
                    val headers = generateSequence { line().ifEmpty { null } }.joinToString("\n")
                    val length = Regex("(?i)content-length: (\\d+)").find(headers)?.groupValues?.get(1)?.toInt() ?: 0
                    val request = Request(first, headers, input.readNBytes(length))
                    seen.add(request)
                    val (code, body) = answer(request) ?: return@use
                    it.getOutputStream().write("HTTP/1.1 $code X\r\nConnection: close\r\nContent-Length: ${body.toByteArray().size}\r\n\r\n$body".toByteArray())
                }
            }
        }
    }

    private fun printer(test: Fake.(PrinterLink) -> Unit) = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
        val fake = Fake(server)
        thread(isDaemon = true) { fake.serve() }
        fake.test(PrinterLink("127.0.0.1:${server.localPort}"))
    }

    private fun gcode(size: Int = 200_000): Pair<File, String> {
        val file = folder.newFile().apply { writeBytes(ByteArray(size) { (32 + it % 90).toByte() }) }
        return file to MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
    }
    private fun problem(part: String, run: () -> Unit): PrinterProblem = assertThrows(PrinterProblem::class.java) { run() }
        .also { assertTrue(it.message, it.message!!.contains(part)) }

    @Test fun uploadsTheExactFileAndNeverStartsIt() = printer { link ->
        val (file, sha) = gcode()
        val steps = mutableListOf<Int>()
        assertEquals(Sent(name, file.length(), 1000.5), link.upload(name, file, sha) { steps.add(it) })
        val post = posts.single()
        assertTrue(post.line, post.line.startsWith("POST /server/files/upload "))
        val parts = post.body.toString(Charsets.ISO_8859_1).split(Regex("--footsy-[0-9a-f-]{36}(--)?\r\n")).filter { it.isNotEmpty() }
        assertEquals(4, parts.size)
        fun part(key: String) = parts.single { it.startsWith("Content-Disposition: form-data; name=\"$key\"") }.substringAfter("\r\n\r\n").removeSuffix("\r\n")
        assertEquals("gcodes", part("root"))
        assertEquals("false", part("print"))
        assertEquals(sha, part("checksum"))
        assertEquals(file.readText(Charsets.ISO_8859_1), part("file"))
        assertTrue(parts.last().contains("filename=\"$name\""))
        assertEquals(100, steps.last())
        assertEquals(steps.sorted().distinct(), steps)
    }

    @Test fun uploadsOnlyToAnIdlePrinter() = printer { link ->
        val (file, sha) = gcode(2000)
        fun refused(part: String) { problem(part) { link.upload(name, file, sha) } }
        printer = "shutdown"; refused("not ready"); printer = "ready"
        job = "printing"; refused("is printing"); job = "paused"; refused("paused"); job = "new"; refused("did not say"); job = "complete"
        idle = "Printing"; refused("busy"); idle = "Ready"
        assertTrue(posts.isEmpty())
        link.upload(name, file, sha)
        for (bad in listOf("../x.gcode", "Footsy-a\"b.gcode", "other.gcode", "Footsy-1.cfg"))
            assertThrows(bad, IllegalArgumentException::class.java) { link.upload(bad, file, sha) }
        assertEquals(1, posts.size)
    }

    @Test fun reportsEveryUploadThatWentWrong() = printer { link ->
        val (file, sha) = gcode(2000)
        val good = upload
        upload = { 422 to "{}" }; problem("damaged") { link.upload(name, file, sha) }
        upload = { 413 to "{}" }; problem("too large") { link.upload(name, file, sha) }
        upload = { 403 to "{}" }; problem("refused") { link.upload(name, file, sha) }
        upload = { null }; problem("interrupted") { link.upload(name, file, sha) }
        upload = { 201 to """{"item":{"path":"$name","size":12,"modified":1}}""" }; problem("did not confirm") { link.upload(name, file, sha) }
        upload = { 201 to """{"item":{"path":"Footsy-Else.gcode","size":2000,"modified":1}}""" }; problem("did not confirm") { link.upload(name, file, sha) }
        // Never repeated on its own, not even after a dropped connection.
        assertEquals(6, posts.size)
        upload = good
        flags = "\"print_started\":true"
        assertTrue(problem("Look at the printer now") { link.upload(name, file, sha) } is StartUnclear)
        flags = "\"print_queued\":true"
        assertTrue(problem("queued") { link.upload(name, file, sha) } is StartUnclear)
    }

    @Test fun startsTheUploadedFileOnce() = printer { link ->
        val (file, sha) = gcode(2000)
        val sent = link.upload(name, file, sha)
        link.start(sent)
        val post = posts.last()
        assertEquals("POST /printer/print/start HTTP/1.1", post.line)
        assertEquals("""{"filename":"$name"}""", post.body.decodeToString())
        assertEquals(2, posts.size)
    }

    /** With parking on, the head would leave the print at every layer. */
    @Test fun startsATimelapseOnlyWhenTheHeadStays() = printer { link ->
        val (file, sha) = gcode(2000)
        val sent = link.upload(name, file, sha)
        assertTrue(link.timelapse())
        frames = """{"enable":false,"park":{"enable":false}}"""; assertFalse(link.timelapse())
        frames = """{"enable":true,"park":{"enable":false}}"""; hyper = "true"; assertFalse(link.timelapse())
        hyper = "false"
        for (bad in listOf("true", "\"True\"", "1", "null")) {
            frames = """{"enable":true,"park":{"enable":$bad}}"""
            problem(if (bad == "null") "no timelapse" else "park its head") { link.start(sent, true) }
        }
        frames = "{}"; problem("no timelapse") { link.start(sent, true) }
        assertEquals(1, posts.size)
        // Without pictures in the file the setting does not matter.
        link.start(sent)
        assertEquals(2, posts.size)
        frames = """{"enable":true,"park":{"enable":false}}"""
        link.start(sent, true)
        assertEquals(3, posts.size)
    }

    /** The printer misses the first attempt to connect. That is not a reason to give up, and nothing is sent twice. */
    @Test fun triesAgainWhenThePrinterDoesNotPickUp() {
        val local = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 5, local).use { it.localPort }
        val link = PrinterLink("127.0.0.1:$port")
        fun later(run: Fake.() -> Unit) {
            val opened = java.util.concurrent.CompletableFuture<ServerSocket>()
            thread(isDaemon = true) {
                Thread.sleep(150)
                val server = ServerSocket(port, 5, local)
                opened.complete(server)
                Fake(server).also(run).serve()
            }
            link.requireIdle()
            opened.get().close()
        }
        later { }
        problem("did not answer") { link.requireIdle() }
    }

    @Test fun refusesToStartWhenAnythingChanged() = printer { link ->
        val (file, sha) = gcode(2000)
        val sent = link.upload(name, file, sha)
        size = 2001; assertTrue(problem("has changed") { link.start(sent) } is FileGone)
        size = 2000; modified = 2000.0; problem("has changed") { link.start(sent) }
        modified = 1000.5; size = -1; problem("no longer") { link.start(sent) }
        size = 2000; job = "printing"; problem("is printing") { link.start(sent) }
        job = "standby"; printer = "error"; problem("not ready") { link.start(sent) }
        assertEquals(1, posts.size)
    }

    @Test fun neverRepeatsAStartWithoutAnAnswer() = printer { link ->
        val (file, sha) = gcode(2000)
        val sent = link.upload(name, file, sha)
        start = { null }
        assertTrue(problem("may be running") { link.start(sent) } is StartUnclear)
        assertEquals(2, posts.size)
        start = { 504 to "" }
        assertTrue(problem("may be running") { link.start(sent) } is StartUnclear)
        assertEquals(3, posts.size)
        // A clear refusal did not start anything, so the user may try again.
        start = { 400 to """{"error":{"code":400,"message":"No hotend\n temperature found"}}""" }
        assertFalse(problem("refused to start. No hotend temperature found") { link.start(sent) } is StartUnclear)
    }

    @Test fun pausesResumesAndCancelsThePrintThatIsShown() = printer { link ->
        job = "printing"; file = "a b/frog.gcode"
        link.order(Order.PAUSE, file); assertEquals("paused", job)
        link.order(Order.RESUME, file); assertEquals("printing", job)
        link.order(Order.CANCEL, file); assertEquals("cancelled", job)
        assertEquals(listOf("pause", "resume", "cancel").map { "POST /printer/print/$it HTTP/1.1" }, posts.map { it.line })
        assertTrue(posts.all { it.body.decodeToString() == "{}" })
    }

    @Test fun ordersNeverReachAnotherPrint() = printer { link ->
        file = "frog.gcode"
        for (idle in listOf("standby", "complete", "cancelled", "error")) for (order in Order.entries) {
            job = idle; problem("nothing was sent") { link.order(order, file) }
        }
        job = "printing"; problem("nothing was sent") { link.order(Order.RESUME, file) }
        job = "paused"; problem("nothing was sent") { link.order(Order.PAUSE, file) }
        for (order in Order.entries) problem("nothing was sent") { link.order(order, "old.gcode") }
        printer = "shutdown"; problem("nothing was sent") { link.order(Order.CANCEL, file) }
        assertTrue(posts.isEmpty())
    }

    @Test fun ordersAreSentOnceEvenWithoutAnAnswer() = printer { link ->
        job = "printing"; file = "frog.gcode"
        order = { null }
        assertTrue(problem("did not confirm") { link.order(Order.CANCEL, file) } is StartUnclear)
        order = { 504 to "" }
        assertTrue(problem("did not confirm") { link.order(Order.PAUSE, file) } is StartUnclear)
        assertEquals(2, posts.size)
        // The answer was lost, but the printer did it.
        order = { job = "paused"; null }
        link.order(Order.PAUSE, file)
        order = { 400 to """{"error":{"message":"Printer is not printing"}}""" }
        assertFalse(problem("refused. Printer is not printing") { link.order(Order.CANCEL, file) } is StartUnclear)
        assertEquals(4, posts.size)
    }

    private val record = PrintParts.Record(Sent(name, 500, 1000.5), listOf("Frog_id_0_copy_0", "Frog_id_0_copy_1", "Lily.stl_id_1_copy_0"), setOf("Frog_id_0_copy_1"))
    private fun Fake.running() { size = 500; job = "printing"; file = name }

    private val Fake.scripts get() = posts.map { JsonParser.parseString(it.body.decodeToString()).asJsonObject["script"].asString }

    @Test fun changesTheSpeedOfTheShownPrintOnly() = printer { link ->
        running()
        for (percent in PrinterLink.SPEEDS) { link.speed(percent, name); assertEquals(percent / 100.0, speed.toDouble(), 1e-9) }
        assertEquals(PrinterLink.SPEEDS.map { "M220 S$it" }, scripts)
        layer = "null"; elapsed = "12.5"; link.speed(100, name)
        val before = posts.size
        fun refused(part: String) { assertTrue(problem(part) { link.speed(75, name) }.message!!.endsWith("Nothing was sent.")) }
        elapsed = "0.0"; refused("first layer"); layer = "0"; elapsed = "9.0"; refused("first layer"); layer = "3"
        job = "paused"; refused("Resume the print first"); job = "complete"; refused("not printing"); job = "printing"
        printer = "shutdown"; refused("not printing"); printer = "ready"
        file = "other.gcode"; refused("something else"); file = name
        speed = "null"; refused("does not report"); speed = "1.0"
        for (bad in listOf(0, -50, 1, 130, 200, 1000)) assertThrows(IllegalArgumentException::class.java) { link.speed(bad, name) }
        assertEquals(before, posts.size)
        script = { null }; problem("did not confirm") { link.speed(75, name) }
        script = { speed = "0.75"; null }; link.speed(75, name)
        assertEquals(before + 2, posts.size)
    }

    @Test fun switchesTheLight() = printer { link ->
        link.light(false); assertEquals("[[0.0,0.0,0.0,0.0]]", light)
        running(); link.light(true)
        assertEquals(listOf(0, 1).map { "SET_LED LED=chamber_led WHITE=$it SYNC=0" }, scripts)
        script = { null }; problem("later") { link.light(false) }
        light = null; problem("does not report a chamber light") { link.light(true) }
        assertEquals(3, posts.size)
    }

    @Test fun switchesTheWipeAfterAPurge() = printer { link ->
        assertEquals(false, link.wipes())
        link.wipe(true); assertEquals(true, link.wipes())
        // A loose pad can be switched off at any time.
        for (state in listOf("printing", "paused")) { job = state; wipe = "1.0"; link.wipe(false); assertEquals(false, link.wipes()) }
        assertEquals(listOf(1, 0, 0).map { "SET_PIN PIN=purge_wipe VALUE=$it" }, scripts)
    }

    @Test fun turnsTheWipeOnOnlyWhenThePrinterCanTakeIt() = printer { link ->
        for (state in listOf("printing" to "is printing", "paused" to "is paused")) { job = state.first; problem(state.second) { link.wipe(true) } }
        job = "standby"; idle = "Printing"; problem("busy") { link.wipe(true) }; idle = "Ready"
        printer = "shutdown"; problem("not ready") { link.wipe(true) }; printer = "ready"
        wipe = null; assertNull(link.wipes()); unsent("can’t wipe after a purge") { link.wipe(true) }; wipe = "0.0"
        assertEquals(0, posts.size)
        // The reason of OpenCreator reaches the user.
        script = { 400 to """{"error":{"message":"Pad too close to the docks"}}""" }; problem("Pad too close to the docks") { link.wipe(true) }
        script = { 200 to """{"result":"ok"}""" }; problem("did not change this") { link.wipe(true) }
        // A lost answer is never sent twice. What the printer reports counts.
        script = { null }; problem("did not confirm") { link.wipe(true) }
        script = { wipe = "1.0"; null }; link.wipe(true)
        assertEquals(4, posts.size)
    }

    private fun Fake.unsent(part: String, run: () -> Unit) {
        val before = posts.size
        assertTrue(problem(part, run).message!!.let { it.endsWith("Nothing was sent.") || it.startsWith("The printer is printing.") || it.startsWith("The printer is busy") || it.startsWith("The printer is not ready") })
        assertEquals(before, posts.size)
    }

    @Test fun changesTheFlowOfTheShownPrintOnly() = printer { link ->
        running()
        for (percent in listOf(80, 97, 100, 120)) { link.flow(percent, name); assertEquals(percent / 100.0, flow.toDouble(), 1e-9) }
        assertEquals(listOf(80, 97, 100, 120).map { "M221 S$it" }, scripts)
        layer = "0"; unsent("first layer") { link.flow(95, name) }; layer = "3"
        job = "paused"; unsent("Resume the print first") { link.flow(95, name) }; job = "printing"
        unsent("something else") { link.flow(95, "other.gcode") }
        flow = "null"; unsent("does not report") { link.flow(95, name) }; flow = "1.0"
        for (bad in listOf(0, 79, 121)) assertThrows(IllegalArgumentException::class.java) { link.flow(bad, name) }
        script = { null }; problem("did not confirm the new flow") { link.flow(95, name) }
        script = { flow = "0.95"; null }; link.flow(95, name)
        assertEquals(6, posts.size)
    }

    @Test fun heatsOnlyTheToolInUseWhilePrinting() = printer { link ->
        running()
        link.heat(1, 240, name); link.heat(null, 80, name)
        assertEquals(listOf("SET_HEATER_TEMPERATURE HEATER=extruder TARGET=240", "SET_HEATER_TEMPERATURE HEATER=heater_bed TARGET=80"), scripts)
        // Never cold: OpenCreator would push filament through anyway.
        for (bad in listOf(0, 25, 209, 261, 350)) unsent("210 to 260") { link.heat(1, bad, name) }
        for (bad in listOf(0, 34, 91, 130)) unsent("35 to 90") { link.heat(null, bad, name) }
        unsent("another tool") { link.heat(2, 210, name) }
        busy = true; unsent("changing tools") { link.heat(1, 235, name) }; busy = false
        layer = "0"; unsent("first layer") { link.heat(1, 235, name) }; layer = "3"
        job = "paused"; unsent("Resume the print first") { link.heat(1, 235, name) }; job = "printing"
        unsent("something else") { link.heat(null, 80, "other.gcode") }
        unsent("is printing") { link.heat(1, 235, null) }; unsent("print is running") { link.heat(1, 0, null) }
        head = "extruder1"; unsent("180 to 240 °C for PLA") { link.heat(2, 245, name) }; unsent("35 to 70") { link.heat(null, 85, name) }
        head = "extruder2"; unsent("PLA and PETG only") { link.heat(3, 220, name) }; unsent("PLA and PETG only") { link.heat(null, 60, name) }
        head = "extruder3"; unsent("PLA and PETG only") { link.heat(4, 240, name) }
        head = "stepper"; unsent("which tool") { link.heat(1, 235, name) }
        // The tool map does not matter for what sits on a toolhead.
        head = "extruder1"; map = listOf(1, 0, 2, 3); link.heat(2, 215, name)
        assertEquals("SET_HEATER_TEMPERATURE HEATER=extruder1 TARGET=215", scripts.last())
        script = { null }; problem("did not confirm the new temperature") { link.heat(2, 220, name) }
        script = { heat["extruder1"] = 225.0; null }; link.heat(2, 225, name)
        assertThrows(IllegalArgumentException::class.java) { link.heat(5, 200, name) }
    }

    @Test fun preheatsWithinTheLimitsOfTheFilament() = printer { link ->
        link.heat(2, 220, null); link.heat(null, 85, null)
        unsent("180 to 240 °C for PLA") { link.heat(2, 250, null) }
        unsent("35 to 90") { link.heat(null, 100, null) }
        unsent("on Tool 4") { link.heat(4, 240, null) }
        idle = "Printing"; unsent("busy") { link.heat(2, 200, null) }
        // Switching off always works, also for filament that Footsy does not know.
        for (head in listOf(1, 2, 3, 4, null)) link.heat(head, 0, null)
        assertTrue(heat.values.all { it == 0.0 })
        assertEquals(7, posts.size)
        heat.remove("heater_bed"); unsent("does not report the bed") { link.heat(null, 0, null) }
        printer = "shutdown"; unsent("not ready") { link.heat(2, 0, null) }; unsent("not ready") { link.heat(2, 220, null) }
    }

    @Test fun setsOnlyThePartFan() = printer { link ->
        running()
        for (percent in listOf(0, 7, 29, 30, 100)) link.fan(percent, name)
        assertEquals(listOf("0.0", "0.07", "0.29", "0.3", "1.0").map { "SET_FAN_SPEED FAN=fanM106 SPEED=$it" }, scripts)
        job = "paused"; unsent("Resume the print first") { link.fan(50, name) }
        unsent("running now") { link.fan(0, null) }
        job = "standby"; link.fan(50, null); assertEquals("0.5", fan)
        fan = null; unsent("does not report this fan") { link.fan(20, null) }
        for (bad in listOf(-1, 101)) assertThrows(IllegalArgumentException::class.java) { link.fan(bad, null) }
    }

    private fun Fake.ranOut() { running(); job = "paused"; loaded = listOf("", "PLA+", "PLA+", "PETG") }

    @Test fun goesOnAfterARunoutWithTheMacrosOfThePrinter() = printer { link ->
        ranOut()
        script = { job = "printing"; 200 to """{"result":"ok"}""" }
        // Loading needs new filament in the same tool.
        unsent("doesn’t feel filament in Tool 1") { link.refill(1, null, name) }
        full = listOf(true, true, true, true); link.refill(1, null, name)
        ranOut(); link.refill(1, 2, name)
        ranOut(); docked = 1; active = "null"; link.refill(1, 3, name)
        assertEquals(listOf("_OC_RUNOUT_LOAD_CONTINUE", "_OC_RUNOUT_SWITCH TO=1", "_OC_RUNOUT_SWITCH TO=2"), scripts)
        for ((out, to) in listOf(0 to null, 5 to null, 1 to 1, 1 to 0, 1 to 5)) assertThrows(IllegalArgumentException::class.java) { link.refill(out, to, name) }
        assertEquals(3, posts.size)
    }

    @Test fun refusesEveryUnclearRunout() = printer { link ->
        ranOut()
        full = listOf(true, true, false, true)
        fun refused(part: String, to: Int? = 2, out: Int = 1) = unsent(part) { link.refill(out, to, name) }
        refused("Tool 3 is empty", 3); refused("Tool 4 has PETG, but this print needs PLA", 4)
        // Several materials in the file: the temperature decides.
        types = "PLA;PETG"; temp = "205.0"; refused("Tool 4 has PETG, but this print runs at 205°", 4); temp = "250.0"; refused("Tool 2 has PLA+, but this print runs at 250°"); temp = "235.0"; types = "PLA"
        refused("doesn’t wait for filament in Tool 2", 3, 2)
        file = "other.gcode"; refused("doesn’t wait"); file = name
        job = "printing"; refused("doesn’t wait"); job = "paused"
        reason = ""; refused("doesn’t wait"); reason = "runout"
        // The tool changer is between two tools after an older runout.
        paused = false; refused("doesn’t wait"); paused = true
        active = "null"; refused("doesn’t wait"); active = "1"; refused("doesn’t wait"); active = "0"
        idle = "Printing"; refused("busy with it"); idle = "Ready"; busy = true; refused("busy with it"); busy = false
        asked = 2; refused("busy with it"); asked = 0
        heat["extruder1"] = 235.0; refused("busy with it"); heat["extruder1"] = 0.0
        for (bad in listOf("0", "40.0", "null", "330.0")) { temp = bad; refused("how hot") }; temp = "235.0"
        macros = listOf("_OC_RUNOUT_SWITCH"); unsent("version of OpenCreator") { link.refill(1, null, name) }
        printer = "shutdown"; refused("doesn’t wait")
        assertTrue(posts.isEmpty())
    }

    @Test fun ordersAfterARunoutAreSentOnce() = printer { link ->
        val look = PrinterLink.LOOK
        PrinterLink.LOOK = 5
        try {
            ranOut()
            // The macro answers, but the print stays paused.
            script = { 200 to """{"result":"ok"}""" }
            problem("did not continue") { link.refill(1, 2, name) }
            script = { null }
            problem("did not confirm") { link.refill(1, 2, name) }
            // Heating takes longer than an answer may. The printer is still at it.
            script = { heat["extruder1"] = 235.0; null }
            link.refill(1, 2, name)
            heat["extruder1"] = 0.0
            script = { job = "printing"; null }
            link.refill(1, 2, name); ranOut()
            script = { 400 to """{"error":{"message":"T1 is attached but the print paused with T0"}}""" }
            problem("refused. T1 is attached") { link.refill(1, 2, name) }
            assertEquals(5, posts.size)
        } finally { PrinterLink.LOOK = look }
    }

    @Test fun aNewPrintStartsWithTheSlicedFlow() = printer { link ->
        size = 2000; flow = "0.9"
        val sent = Sent(name, 2000, 1000.5)
        link.start(sent)
        assertEquals("""{"script":"M221 S100"}""", posts.first().body.decodeToString())
        assertEquals(2, posts.size)
        flow = "1.1"; script = { null }
        problem("another flow") { link.start(sent) }
        assertEquals(1, posts.count { it.line.contains("/print/start") })
    }

    @Test fun aNewPrintStartsAtTheSlicedSpeed() = printer { link ->
        size = 2000; speed = "1.25"
        val sent = Sent(name, 2000, 1000.5)
        link.start(sent)
        assertEquals(listOf("/printer/gcode/script", "/printer/print/start"), posts.map { it.line.split(' ')[1] })
        assertEquals("1.0", speed)
        speed = "0.5"; script = { null }
        assertFalse(problem("Nothing was started") { link.start(sent) } is StartUnclear)
        assertEquals(1, posts.count { it.line.contains("/print/start") })
    }

    @Test fun skipsOnePartWithOneCommand() = printer { link ->
        running()
        val parts = link.parts()
        assertEquals(objects, parts.parts.map { it.name })
        assertEquals(10f to 20.5f, parts.parts[0].center)
        assertTrue(parts.parts[0].covers(5f, 40f) && !parts.parts[0].covers(21f, 40f))
        assertEquals("FROG_ID_0_COPY_0", parts.now)
        assertEquals(listOf("Frog (1)", "Frog (2)", "Lily"), record.titles)
        assertEquals(listOf("Part (1)", "Part (2)", "My frog"), record.copy(parts = listOf("id_0_copy_0", "id_1_copy_0", "My_frog_id_12_copy_3")).titles)
        link.skip("Lily.stl_id_1_copy_0", record)
        assertEquals(listOf("""{"script":"EXCLUDE_OBJECT NAME=LILY.STL_ID_1_COPY_0"}"""), posts.map { it.body.decodeToString() })
        assertEquals("POST /printer/gcode/script HTTP/1.1", posts.single().line)
        assertEquals(setOf("LILY.STL_ID_1_COPY_0"), link.parts().skipped)
        problem("already skipped") { link.skip("Lily.stl_id_1_copy_0", record) }
        assertEquals(1, posts.size)
    }

    @Test fun skipsNothingThatCouldDisturbThePrint() = printer { link ->
        running()
        val part = "Frog_id_0_copy_0"
        fun refused(why: String, name: String = part, record: PrintParts.Record = this@PrinterSendTest.record) { problem(why) { link.skip(name, record) } }
        refused("changes tools", "Frog_id_0_copy_1")
        job = "paused"; refused("Resume the print first")
        job = "complete"; refused("not printing"); job = "standby"; refused("not printing"); job = "printing"
        printer = "shutdown"; refused("not printing"); printer = "ready"
        layer = "0"; refused("first layer"); layer = "null"; refused("first layer"); layer = "1"
        file = "other.gcode"; refused("something else"); file = name
        size = 501; refused("has changed"); size = -1; refused("no longer on the printer"); size = 500
        val all = objects
        objects = all.dropLast(1); refused("other parts"); objects = all + "MORE"; refused("other parts"); objects = emptyList(); refused("other parts"); objects = all
        gone.addAll(all.drop(1)); refused("last part"); gone.clear()
        for (name in listOf("Lily", "a b", "x\nG28", "")) assertThrows(IllegalArgumentException::class.java) { link.skip(name, record) }
        assertThrows(IllegalArgumentException::class.java) { link.skip("x\nG28", record.copy(parts = listOf("x\nG28"))) }
        assertTrue(posts.isEmpty())
    }

    @Test fun aSkipWithoutAnAnswerIsNotRepeated() = printer { link ->
        running()
        script = { null }
        problem("did not confirm") { link.skip("Frog_id_0_copy_0", record) }
        script = { 200 to """{"result":"ok"}""" }
        problem("did not confirm") { link.skip("Frog_id_0_copy_0", record) }
        script = { 400 to """{"error":{"message":"Unknown command"}}""" }
        problem("refused. Unknown command") { link.skip("Frog_id_0_copy_0", record) }
        assertEquals(3, posts.size)
        // The answer was lost, but the printer did it.
        script = { gone.add("FROG_ID_0_COPY_0"); null }
        link.skip("Frog_id_0_copy_0", record)
        assertEquals(4, posts.size)
    }

    @Test fun remembersWhatIsKnownAboutSentFiles() {
        val other = record.copy(sent = Sent("b.gcode", 5_000_000_000, 1.25), fixed = emptySet())
        assertEquals(listOf(record, other), PrintParts.read(PrintParts.write(listOf(record, other))))
        assertEquals(60, PrintParts.read(PrintParts.write(List(70) { record })).size)
        for (bad in listOf(null, "", "[]", "[1]", "{}", "[{\"name\":\"a\"}]")) assertEquals(emptyList<PrintParts.Record>(), PrintParts.read(bad))
    }

    @Test fun comparesTheLoadedSpools() {
        val profile = Filaments.Profile("SUNLU PLA+", "SUNLU", "PLA", emptyMap())
        val colors = mapOf(1 to "#212121", 2 to "#FFEB3B")
        fun check(spools: Map<Int, Spool>, sliced: Map<Int, String> = mapOf(2 to profile.name)) =
            PrintStart.problems(setOf(1, 2), colors, sliced, "PLA", spools) { if (it.material == "PLA+") profile else null }
        val good = mapOf(1 to Spool("#212121", "PLA", "SUNLU"), 2 to Spool("#FFEB3B", "PLA+", "SUNLU"), 4 to Spool("#FFFFFF", "PETG"))
        assertEquals(emptyList<String>(), check(good))
        assertEquals(listOf("Tool 2 has no filament."), check(good - 2))
        assertTrue(check(good + (1 to Spool("#212121", "PETG"))).single().contains("sliced for PLA"))
        assertTrue(check(good, emptyMap()).single().contains("Slice again"))
        // Another color is the user's choice, but it is always shown.
        val other = good + (2 to Spool("#0A2989", "PLA+", "SUNLU"))
        assertEquals(emptyList<String>(), check(other, emptyMap()))
        assertEquals(listOf("Tool 1: SUNLU PLA", "Tool 2: SUNLU PLA+ in a different color than you chose"), PrintStart.lines(setOf(2, 1), colors, other))
        // The printer's tool map changed after slicing: every color is there, but the file would print them swapped.
        val swapped = mapOf(1 to Spool("#FFEB3B", "PLA+", "SUNLU", head = 2), 2 to Spool("#212121", "PLA", "SUNLU", head = 1))
        assertEquals(listOf("Tool 1 is on Tool 2", "Tool 2 is on Tool 1"), check(swapped, emptyMap()).map {
            Regex("The color this file prints with (Tool .) (is on Tool .)[.] .*slice again[.]").matchEntire(it)!!.destructured.let { (a, b) -> "$a $b" } })
        // Two spools look alike and one of them is replaced or gone: nothing moved.
        val alike = mapOf(1 to "#112231", 2 to "#112232")
        fun like(second: Spool?) = PrintStart.problems(setOf(1, 2), alike, emptyMap(), "PLA",
            listOfNotNull(1 to Spool("#112231", "PLA"), second?.let { 2 to it }).toMap()) { null }
        assertEquals(listOf("Tool 2 has no filament."), like(null))
        assertEquals(emptyList<String>(), like(Spool("#FFEB3B", "PLA")))
        // A map that was there when slicing is fine. The names follow the toolheads.
        val mapped = mapOf(1 to Spool("#212121", "PLA", "SUNLU", head = 3), 2 to Spool("#FFEB3B", "PLA+", "SUNLU", head = 2))
        assertEquals(emptyList<String>(), check(mapped))
        assertEquals(listOf("Tool 2: SUNLU PLA+", "Tool 3: SUNLU PLA"), PrintStart.lines(setOf(1, 2), colors, mapped))
    }
}
