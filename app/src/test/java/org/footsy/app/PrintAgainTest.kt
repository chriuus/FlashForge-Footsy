package org.footsy.app

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Date
import kotlin.concurrent.thread

class PrintAgainTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun namesFilesAfterTheModel() {
        val at = Date(0)
        val time = Regex("[0-9]{4}-[0-9]{6}")
        fun name(model: String?, plate: Int = 1) = JobName.of(model, plate, at).replace(time, "T")
        assertEquals("Footsy-Mini_Bag_Clip-Plate-1-T.gcode", name("Mini Bag Clip"))
        assertEquals("Footsy-Grosse_Frosche-Plate-2-T.gcode", name("Große Frösche!".replace("ß", "ss"), 2))
        for (none in listOf(null, "", "  ", "---", "模型", "Frog 模型")) assertEquals("Footsy-Plate-1-T.gcode", name(none))
        assertTrue(name("x".repeat(200)).length < 80)
        assertEquals("Footsy-etc_passwd-Plate-1-T.gcode", name("../etc/passwd"))
        for (model in listOf("Mini Bag Clip", null, "x".repeat(200), "a-b\"\r\nc", "Plate-7")) assertTrue(JobName.mine(JobName.of(model, 1)))

        assertEquals("Mini Bag Clip", JobName.title("Footsy-Mini_Bag_Clip-Plate-1-1228-160800.gcode"))
        assertEquals("Mini Bag Clip, plate 2", JobName.title("Footsy-Mini_Bag_Clip-Plate-2-1228-160800.gcode"))
        assertEquals("Your Footsy print", JobName.title("Footsy-Plate-1-1228-160800.gcode"))
        assertEquals("frog PLA 2h", JobName.title("folder/frog_PLA_2h.gcode"))
        for (other in listOf("frog.gcode", "Footsy.gcode", "x/Footsy-Plate-1-1228-160800.gcode", "Footsy-Plate-1-1228-160800.gcode.gcode", "Footsy-Plate-1-1228-160800")) assertFalse(other, JobName.mine(other))
    }

    private val tail = """
; filament used [mm] = 0.00, 12.50, 3.00, 0.00, 0.00
; filament_colour = #212121;#ffeb3b;#00BCD4;#E91E63;#41DC8B
; filament_settings_id = "OpenCreator Generic PLA @Flashforge (project)";"OpenCreator SUNLU PLA+ (project)";"OpenCreator Generic PLA @Flashforge (project)";"a";"b"
; filament_type = PLA;PLA;PLA;PETG;PLA
; enable_mixed_color_sublayer = 0
"""

    @Test fun readsWhatAFileWasSlicedFor() {
        val made = SlicedFor.parse(tail)!!
        assertEquals(SlicedFor("PLA", mapOf(2 to "#FFEB3B", 3 to "#00BCD4"), mapOf(2 to "SUNLU PLA+", 3 to "Generic PLA"), false), made)
        assertEquals(made, SlicedFor.read(JsonParser.parseString(made.write().toString()).asJsonObject))
        assertTrue(SlicedFor.parse(tail.replace("sublayer = 0", "sublayer = 1"))!!.sublayers)
        // Only the end of a long file counts.
        val file = folder.newFile().apply { writeText("; filament_type = ABS\n" + "G1 X1\n".repeat(20_000) + tail) }
        assertEquals(made, SlicedFor.read(file))
        // Anything unclear is no answer.
        for ((from, to) in listOf("12.50" to "x", "#ffeb3b" to "yellow", "PLA;PLA;PLA" to "PLA;PETG;PLA", "PLA;PLA;PLA" to "PLA;ABS;ABS", "0.00, 0.00\n" to "0.00, 9.00\n",
            "; filament_type" to "; filament_kind", "0.00, 12.50, 3.00" to "0.00, 0.00, 0.00")) assertNull(to, SlicedFor.parse(tail.replace(from, to)))
        assertNull(SlicedFor.parse(tail + tail))
        assertNull(SlicedFor.parse(""))
    }

    @Test fun keepsWhatItKnowsAboutASentFile() {
        val made = SlicedFor.parse(tail)
        val full = PrintParts.Record(Sent("a.gcode", 5, 1.5), listOf("A"), setOf("A"), made, "0123")
        val plain = PrintParts.Record(Sent("b.gcode", 5, 1.5), emptyList(), emptySet())
        assertEquals(listOf(full, plain), PrintParts.read(PrintParts.write(listOf(full, plain))))
        // As version 0.10 wrote it.
        assertEquals(listOf(plain), PrintParts.read("""[{"name":"b.gcode","size":5,"modified":1.5,"parts":[],"fixed":[]}]"""))
    }

    /** The profile of a spool and the name in the file mean the same filament, also when both are the plain one. */
    @Test fun comparesFilamentsByName() {
        val plain = Filaments.Profile("Flashforge HS PETG", "Flashforge", "PETG", emptyMap())
        fun check(sliced: Map<Int, String>, profile: Filaments.Profile?) =
            PrintStart.problems(setOf(1), mapOf(1 to "#4CAF50"), sliced, "PETG", mapOf(1 to Spool("#4CAF50", "PETG", "x"))) { profile }
        for (sliced in listOf(emptyMap(), mapOf(1 to "Flashforge HS PETG"))) for (profile in listOf(null, plain)) assertEquals(emptyList<String>(), check(sliced, profile))
        assertEquals(1, check(mapOf(1 to "SUNLU PETG"), null).size)
    }

    private fun job(status: String, exists: Boolean = true, name: String = "Footsy-Plate-1-1228-160800.gcode") = """{"job_id":"00001$status","filename":"$name","status":"$status",
        "start_time":1798495696.4,"end_time":1798511388.9,"print_duration":15462.7,"exists":$exists,"metadata":${if (!exists) "{}" else """{"size":9710726,"modified":1798495684.33,
        "estimated_time":16842,"filament_type":"PLA;PLA;PLA","filament_colors":["#212121","#FFEB3B","#41DC8B"],"filament_weights":[1.5,2.0,0.0],"filament_weight_total":3.5,
        "thumbnails":[{"width":32,"height":32,"size":562,"relative_path":".thumbs/a-32x32.png"},{"width":300,"height":300,"size":6319,"relative_path":".thumbs/a-300x300.png"}]}"""}}"""

    @Test fun readsTheHistory() {
        val list = PrinterLink.history(JsonParser.parseString("""{"count":9,"jobs":[${job("completed")},${job("cancelled")},${job("klippy_shutdown")},${job("in_progress")},
            ${job("completed", false)},${job("completed", name = "frog.gcode")},{"status":"completed"},7,{"filename":"odd.gcode","status":4,"metadata":[],"exists":true}]}""").asJsonObject)
        val first = list[0]
        assertEquals(Sent("Footsy-Plate-1-1228-160800.gcode", 9710726, 1798495684.33), first.sent)
        assertEquals(PastPrint("00001completed", first.file, PastPrint.Result.FINISHED, 1798495696.4, 15462.7, first.sent, 16842.0, 3.5, "PLA", listOf("#212121", "#FFEB3B"), ".thumbs/a-300x300.png"), first)
        assertEquals(listOf("FINISHED", "CANCELED", "FAILED", "RUNNING", "FINISHED", "FINISHED", "FAILED"), list.map { it.result.name })
        assertEquals(listOf(null, null, null, "It is printing", "The sliced file is no", "Footsy didn’t slice", "Footsy didn’t slice"), list.zip(listOf(0, 0, 0, 14, 21, 19, 19)).map { (p, n) -> p.refusal?.take(n) })
        assertEquals(emptyList<PastPrint>(), PrinterLink.history(JsonParser.parseString("{}").asJsonObject))
    }

    @Test fun readsAFileBack() {
        val name = "Footsy-Frog-Plate-1-1228-160800.gcode"
        val body = "G1 X1 Y1\n".repeat(30_000)
        val sent = Sent(name, body.length.toLong(), 7.5)
        var modified = 7.5
        var give = body
        var code = 200
        val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            thread(isDaemon = true) { while (true) { val socket = runCatching { server.accept() }.getOrNull() ?: break; runCatching { socket.use {
                val reader = it.getInputStream().bufferedReader()
                val line = reader.readLine() ?: return@use
                while (!reader.readLine().isNullOrEmpty()) Unit
                seen.add(line)
                val (status, text) = when {
                    "/server/files/metadata?" in line -> 200 to """{"result":{"size":${body.length},"modified":$modified}}"""
                    "/server/files/gcodes/$name " in line -> code to give
                    "/server/history/list" in line -> code to """{"result":{"count":1,"jobs":[${job("completed")}]}}"""
                    else -> 500 to "{}"
                }
                // Claims the whole length, also when it stops earlier.
                it.getOutputStream().write("HTTP/1.1 $status X\r\nConnection: close\r\nContent-Length: ${if (status == 200 && text === give) body.length else text.length}\r\n\r\n$text".toByteArray())
            } } } }
            val link = PrinterLink("127.0.0.1:${server.localPort}")
            val file = folder.newFile()
            val steps = mutableListOf<Int>()
            link.fetch(sent, file) { steps.add(it) }
            assertEquals(body, file.readText())
            assertEquals(100, steps.last())
            assertEquals(steps.sorted().distinct(), steps)

            fun fails(part: String) = assertThrows(PrinterProblem::class.java) { link.fetch(sent, file) }.let { assertTrue(it.message, it.message!!.contains(part)) }
            give = body.dropLast(100); fails("interrupted")
            give = body; code = 404; fails("did not hand over")
            code = 200; modified = 99.0; fails("has changed")
            modified = 7.5
            assertThrows(PrinterProblem::class.java) { link.fetch(sent, file, { true }) }

            assertEquals(1, link.history()!!.size)
            code = 404
            assertNull(link.history())
            assertTrue(seen.toString(), seen.all { it.startsWith("GET ") })
        }
    }
}
