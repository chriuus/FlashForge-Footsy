package org.footsy.app

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class PrinterLinkTest {
    /** Answers like Moonraker and records every request line. */
    private fun printer(answer: (String) -> Pair<Int, String>, test: (PrinterLink, List<String>) -> Unit) {
        val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            thread(isDaemon = true) {
                while (true) {
                    val link = runCatching { server.accept() }.getOrNull() ?: break
                    link.use {
                        val reader = it.getInputStream().bufferedReader()
                        val line = reader.readLine() ?: return@use
                        while (!reader.readLine().isNullOrEmpty()) Unit
                        seen.add(line)
                        val (code, body) = answer(line.split(' ')[1])
                        it.getOutputStream().write(("HTTP/1.1 $code X\r\nLocation: http://127.0.0.1:1/\r\nConnection: close\r\n" +
                            "Content-Length: ${body.toByteArray().size}\r\n\r\n$body").toByteArray())
                    }
                }
            }
            test(PrinterLink("http://127.0.0.1:${server.localPort}/"), seen)
        }
    }

    private val lanes = """"AFC_lane extruder0":{"map":["T2"],"color":"#C12E1F","material":"PLA+","spool_vendor":"SUNLU","prep":true,"load":true},
        "AFC_lane extruder1":{"map":"T1","color":"8e9089ff","material":"PETG","tool_loaded":true},
        "AFC_lane extruder2":{"map":["T0"],"color":"","material":"","load":true},
        "AFC_lane extruder3":{"map":["T3"],"color":"#FFFFFF","material":"PLA","prep":false,"load":false,"tool_loaded":false}"""

    @Test fun toolsAreShownWithTheNumberOfTheirToolhead() {
        fun heads(vararg of: Pair<Int, Int?>) = Spool.heads(of.associate { (tool, head) -> tool to Spool("#000000", head = head) }).toSortedMap().values.toList()
        assertEquals(listOf(1, 2, 3, 4), heads())
        // The printer sends T0 to its third toolhead and T2 to the first.
        assertEquals(listOf(3, 2, 1, 4), heads(1 to 3, 2 to 2, 3 to 1, 4 to 4))
        // An empty toolhead is not reported, so it gets the number that is left.
        assertEquals(listOf(3, 2, 1, 4), heads(1 to 3, 2 to 2, 4 to 4))
        assertEquals(listOf(1, 2, 3, 4), heads(1 to null, 3 to null))
        assertEquals(listOf(2, 1, 3, 4), heads(1 to 2, 3 to null))
        // Two tools on one toolhead cannot have the same number.
        assertEquals(listOf(1, 2, 3, 4), heads(1 to 3, 2 to 3))
    }

    @Test fun readsSpoolsByToolAndOnlyEverReads() {
        printer({ path -> 200 to when (path) {
            "/printer/objects/list" -> """{"result":{"objects":["AFC","AFC_lane extruder0","AFC_lane extruder1","AFC_lane extruder2","AFC_lane extruder3","extruder"]}}"""
            "/printer/objects/query?AFC" -> """{"result":{"status":{"AFC":{"lanes":["extruder0","extruder1","extruder2","extruder3","gone"]}}}}"""
            else -> """{"result":{"status":{$lanes}}}"""
        } }) { link, seen ->
            // T0 prints from the lane that is mapped to it, not from the first lane.
            assertEquals(mapOf(1 to Spool(null, "", head = 3), 2 to Spool("#8E9089", "PETG", head = 2), 3 to Spool("#C12E1F", "PLA+", "SUNLU", head = 1)), link.spools())
            assertEquals(3, seen.size)
            assertTrue(seen.all { it.startsWith("GET /printer/objects/list ") || it.startsWith("GET /printer/objects/query?") })
            assertTrue(seen.last().contains("AFC_lane%20extruder0&AFC_lane%20extruder1"))
        }
    }

    @Test fun followsAPrintWithStatusRequestsOnly() {
        val busy = """{"webhooks":{"state":"ready"},"print_stats":{"state":"printing","filename":"a b/frog.gcode","print_duration":60.5,"info":{"current_layer":3,"total_layer":90}},
            "display_status":{"progress":0.25},"virtual_sdcard":{"progress":0.3},"heater_bed":{"temperature":59.7,"target":60},"extruder1":{"temperature":219.8,"target":220},"toolhead":{"extruder":"extruder1"},
            "fan_generic fanM106":{"speed":0.298,"rpm":3670.4},"heater_fan heat_fan1":{"speed":1.0,"rpm":null},"fan_generic pcb_fan":{},
            "gcode_move":{"speed_factor":1.1,"extrude_factor":0.95},"led chamber_led":{"color_data":[[0.0,0.0,0.0,0.4]]}}"""
        printer({ path -> 200 to when {
            path.startsWith("/printer/objects/query?webhooks&print_stats&") -> """{"result":{"status":$busy}}"""
            path == "/server/files/metadata?filename=a%20b%2Ffrog.gcode" -> """{"result":{"estimated_time":2000,"thumbnails":[
                {"width":32,"size":100,"relative_path":".thumbs/frog-32.png"},{"width":300,"size":4000,"relative_path":".thumbs/frog-300.png"},
                {"width":900,"size":9000000,"relative_path":".thumbs/huge.png"}]}}"""
            path == "/server/files/gcodes/a%20b/.thumbs/frog-300.png" -> "PNG"
            else -> error(path)
        } }) { link, seen ->
            val s = link.status()
            assertEquals(PrinterStatus(PrinterStatus.State.PRINTING, "a b/frog.gcode", .25, 60.5, 3, 90,
                listOf(PrinterStatus.Heat(219.8, 220.0, 2)), PrinterStatus.Heat(59.7, 60.0), speed = 110, light = true, flow = 95, head = 2,
                fans = listOf(PrinterStatus.Fan("Part cooling", 30, 3670, true), PrinterStatus.Fan("Heatbreak 2", 100, null))), s)
            assertEquals(30, s.fan!!.percent)
            assertTrue(s.active)
            val file = link.about(s.file)
            assertEquals(2000.0, file.estimate!!, 0.0)
            assertEquals("PNG", file.picture!!.decodeToString())
            assertTrue(seen.toString(), seen.size == 3 && seen.all { it.startsWith("GET ") })
        }
        // A path that leaves the folder is not followed.
        printer({ 200 to """{"result":{"thumbnails":[{"width":300,"size":40,"relative_path":"../../config/secret"}]}}""" }) { link, seen ->
            assertNull(link.about("x.gcode").picture)
            assertEquals(1, seen.size)
        }
    }

    @Test fun findsTheCamera() {
        fun camera(text: String) = PrinterLink.camera(JsonParser.parseString(text).asJsonArray.map { it.asJsonObject }, "printer.test")
        assertNull(camera("[]"))
        assertNull(camera("""[{"enabled":false,"stream_url":"/webcam/?action=stream"}]"""))
        val own = "http://printer.test:8080/?action="
        assertEquals(Camera(listOf("http://printer.test/webcam/?action=stream", own + "stream"), listOf("http://printer.test/webcam/?action=snapshot", own + "snapshot"), true, false, 180),
            camera("""[{"enabled":false},{"enabled":true,"stream_url":"/webcam/?action=stream","snapshot_url":"/webcam/?action=snapshot","flip_horizontal":true,"rotation":180}]"""))
        assertEquals(Camera(listOf("http://printer.test:8080/a", own + "stream"), listOf(own + "snapshot")),
            camera("""[{"stream_url":"http://127.0.0.1:8080/a","snapshot_url":"http://localhost:8080/?action=snapshot"}]"""))
        // Not an address on this printer, so only the usual one is left.
        assertEquals(listOf(own + "stream"), camera("""[{"stream_url":"//evil.test/x"}]""")!!.streams)
        assertEquals(listOf(own + "stream"), camera("""[{"stream_url":"file:///etc/passwd"}]""")!!.streams)
        assertEquals("http://localhost.evil.test/", camera("""[{"stream_url":"http://localhost.evil.test/"}]""")!!.streams.first())
    }

    /** One raw answer for each request. */
    private fun raw(answer: ByteArray, test: (String) -> Unit) = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
        thread(isDaemon = true) {
            while (true) (runCatching { server.accept() }.getOrNull() ?: break).use {
                val reader = it.getInputStream().bufferedReader()
                while (!reader.readLine().isNullOrEmpty()) Unit
                runCatching { it.getOutputStream().write(answer) }
            }
        }
        test("http://127.0.0.1:${server.localPort}/x")
    }

    @Test fun readsPicturesFromTheStream() {
        val link = PrinterLink("127.0.0.1")
        val pictures = listOf("one\r\n\r\ntwo", "", "three--b").map { it.toByteArray() }.filter { it.isNotEmpty() }
        val head = "HTTP/1.0 200 OK\r\nContent-Type: multipart/x-mixed-replace;boundary=b\r\n\r\n--b\r\n".toByteArray()
        val body = pictures.fold(head) { all, p -> all + "Content-Type: image/jpeg\r\ncontent-length: ${p.size}\r\nX-Timestamp: 1.5\r\n\r\n".toByteArray() + p + "\r\n--b\r\n".toByteArray() }
        fun read(answer: ByteArray, most: Int = 9): Pair<Boolean, List<String>> {
            val got = mutableListOf<String>()
            var good = false
            raw(answer) { url -> good = link.stream(Camera(listOf(url), listOf(url))) { got.add(it.decodeToString()); got.size < most } }
            return good to got
        }
        assertEquals(pictures.map { it.decodeToString() }, read(body).second)
        assertEquals(true to listOf("one\r\n\r\ntwo"), read(body, 1))
        assertEquals(false to emptyList<String>(), read("HTTP/1.0 200 OK\r\nContent-Type: text/html\r\n\r\nContent-Length: 3\r\n\r\nabc".toByteArray()))
        assertEquals(emptyList<String>(), read(head + "Content-Length: 999999999\r\n\r\nabc".toByteArray()).second)
        assertEquals(emptyList<String>(), read(head + "x".repeat(5000).toByteArray()).second)
        raw("HTTP/1.0 200 OK\r\nContent-Type: image/jpeg\r\n\r\nJPG".toByteArray()) { url -> assertEquals("JPG", link.still(Camera(emptyList(), listOf(url))).decodeToString()) }
        raw("HTTP/1.0 404 No\r\n\r\n".toByteArray()) { url -> assertThrows(PrinterProblem::class.java) { link.still(Camera(emptyList(), listOf(url))) } }
        // Never a camera outside the home network.
        assertThrows(PrinterProblem::class.java) { link.still(Camera(emptyList(), listOf("http://8.8.8.8/x"))) }
    }

    @Test fun readsTheAiCheck() {
        fun read(text: String) = PrinterLink.ai(JsonParser.parseString(text).asJsonObject)
        assertNull(read("{}")); assertNull(read("""{"printing":true}"""))
        assertEquals(AiStatus(true, false, true, .42, .6, true, ""), read("""{"printing":true,"raised":false,"hits":1,"warn_at":0.6,"pause":true,"error":"",
            "labels":[{"name":"ok","score":0.9,"alert":false},{"name":"issue","score":0.42,"alert":true}],"contribute":false}"""))
        assertEquals(AiStatus(true, true, true, null, .6, false, "no camera"), read("""{"printing":true,"raised":true,"hits":3,"error":"no camera","labels":[{"name":"issue","score":null,"alert":true}]}"""))
    }

    @Test fun readsEveryPrinterState() {
        fun read(text: String) = PrinterLink.progress(JsonParser.parseString(text).asJsonObject)
        fun state(word: String) = read("""{"webhooks":{"state":"ready"},"print_stats":{"state":"$word"}}""").state
        assertEquals(listOf("IDLE", "PRINTING", "PAUSED", "FINISHED", "CANCELED", "FAILED", "NOT_READY"),
            listOf("standby", "printing", "paused", "complete", "cancelled", "error", "new").map { state(it).name })
        val down = read("""{"webhooks":{"state":"shutdown","state_message":"MCU lost\nmore"},"print_stats":{"state":"printing"}}""")
        assertEquals(PrinterStatus.State.NOT_READY, down.state)
        assertEquals("MCU lost", down.message)
        assertEquals(PrinterStatus.State.NOT_READY, read("{}").state)
        // The file position stands in while the slicer's own progress is still zero.
        assertEquals(.3, read("""{"display_status":{"progress":0},"virtual_sdcard":{"progress":0.3}}""").progress, 0.0)
    }

    @Test fun explainsWhatWentWrong() {
        fun fails(part: String, code: Int, body: String) = printer({ code to body }) { link, seen ->
            val problem = assertThrows(PrinterProblem::class.java) { link.spools() }
            assertTrue(problem.message, problem.message!!.contains(part))
            assertEquals(1, seen.size)
        }
        fails("refused", 401, "{}")
        fails("error 302", 302, "{}") // Never follow a redirect to another machine.
        fails("not OpenCreator", 200, "<html>router</html>")
        fails("did not report its spools", 200, """{"result":{"objects":["extruder"]}}""")
        fails("too large", 200, "x".repeat((1 shl 20) + 100))
    }

    @Test fun acceptsOnlyPrivateAddresses() {
        for (ok in listOf("192.168.1.5", "10.0.0.2", "172.16.4.4", "127.0.0.1", "169.254.1.1", "100.100.1.1", "fd00::5", "fe80::1"))
            assertTrue(ok, PrinterLink.isPrivate(InetAddress.getByName(ok)))
        for (no in listOf("8.8.8.8", "172.32.0.1", "100.128.0.1", "2001:4860:4860::8888"))
            assertFalse(no, PrinterLink.isPrivate(InetAddress.getByName(no)))
        assertThrows(PrinterProblem::class.java) { PrinterLink("8.8.8.8").spools() }
        for (bad in listOf("", "https://x", "user@host", "host/path", "host:99999", "a b", "-x"))
            assertThrows(bad, PrinterProblem::class.java) { PrinterLink(bad) }
        assertEquals("192.168.1.5", PrinterLink(" http://192.168.1.5:7125/ ").address)
        assertEquals("printer.local:80", PrinterLink("printer.local:80").address)
    }

    @Test fun colorsAndMaterials() {
        assertEquals("#0086D6", PrinterLink.color("0x0086d6"))
        for (none in listOf(null, "", "#", "red", "#12345")) assertNull(PrinterLink.color(none))
        assertTrue(Spool("#000000", "PLA Matte").suits("PLA") && Spool(null).suits("PLA") && Spool(null, "pla+").suits("PLA"))
        assertFalse(Spool(null, "PETG").suits("PLA") || Spool(null, "PLA-CF").suits("PLA"))
        val byName = JsonParser.parseString("""{"AFC_lane extruder1":{"map":["NONE"],"load":true},"AFC_lane lane9":{"load":true},"AFC_lane extruder0":7}""")
        assertEquals(setOf(2), PrinterLink.parse(byName.asJsonObject).keys)
    }
}
