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

    @Test fun readsSpoolsByToolAndOnlyEverReads() {
        printer({ path -> 200 to when (path) {
            "/printer/objects/list" -> """{"result":{"objects":["AFC","AFC_lane extruder0","AFC_lane extruder1","AFC_lane extruder2","AFC_lane extruder3","extruder"]}}"""
            "/printer/objects/query?AFC" -> """{"result":{"status":{"AFC":{"lanes":["extruder0","extruder1","extruder2","extruder3","gone"]}}}}"""
            else -> """{"result":{"status":{$lanes}}}"""
        } }) { link, seen ->
            // T0 prints from the lane that is mapped to it, not from the first lane.
            assertEquals(mapOf(1 to Spool(null, ""), 2 to Spool("#8E9089", "PETG"), 3 to Spool("#C12E1F", "PLA+", "SUNLU")), link.spools())
            assertEquals(3, seen.size)
            assertTrue(seen.all { it.startsWith("GET /printer/objects/list ") || it.startsWith("GET /printer/objects/query?") })
            assertTrue(seen.last().contains("AFC_lane%20extruder0&AFC_lane%20extruder1"))
        }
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
