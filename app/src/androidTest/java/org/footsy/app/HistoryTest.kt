@file:Suppress("DEPRECATION")
package org.footsy.app

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.test.InstrumentationTestCase
import android.view.accessibility.AccessibilityNodeInfo
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** Prints an old file again on a pretend printer inside this test. Emulator only, because it replaces the saved address. */
class HistoryTest : InstrumentationTestCase() {
    private val name = "Footsy-Frog-Plate-1-1228-160800.gcode"
    private val gcode = """; HEADER_BLOCK_START
; HEADER_BLOCK_END
; EXECUTABLE_BLOCK_START
EXCLUDE_OBJECT_DEFINE NAME=Frog_id_0_copy_0 CENTER=110,110 POLYGON=[[100,100],[120,100],[120,120],[100,100]]
SET_PRINT_STATS_INFO TOTAL_LAYER=1
M140 S55
G90
G21
M83
T0
M109 S220 T0
G1 Z.2 F30000
SET_PRINT_STATS_INFO CURRENT_LAYER=1
EXCLUDE_OBJECT_START NAME=Frog_id_0_copy_0
G1 X100 Y100
G1 X120 Y100 E.7 F3000
EXCLUDE_OBJECT_END NAME=Frog_id_0_copy_0
T1
M109 S220 T1
G1 X100 Y100 E.7
M73 P100 R0
; EXECUTABLE_BLOCK_END
; filament used [mm] = 0.70, 0.70
; CONFIG_BLOCK_START
; enable_mixed_color_sublayer = 0
; filament_colour = #112231;#445566
; filament_settings_id = "OpenCreator Generic PLA @Flashforge (project)";"OpenCreator Generic PLA @Flashforge (project)"
; filament_type = PLA;PLA
; first_layer_height = 0.200
; filament_nozzle_map = 0,1
; idle_temperature = 0,0
; gcode_flavor = klipper
; hot_plate_temp = 50,50
; hot_plate_temp_initial_layer = 55,55
; nozzle_temperature = 220,220
; nozzle_temperature_initial_layer = 220,220
; printer_settings_id = Flashforge Creator 5 0.4
; textured_plate_temp = 60,60
; textured_plate_temp_initial_layer = 55,55
; CONFIG_BLOCK_END
"""
    private val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var state = "complete"
    @Volatile private var second = """"color":"#445566","material":"PLA","load":true"""
    @Volatile private var file = gcode
    @Volatile private var silent = false

    private fun meta() = """"size":${gcode.length},"modified":5.5,"estimated_time":2220"""
    private fun answer(line: String): String? = when {
        line.startsWith("POST /printer/print/start ") -> if (silent) null else """{"result":"ok"}"""
        "/server/history/list" in line -> """{"result":{"count":2,"jobs":[{"job_id":"2","filename":"$name","status":"completed","start_time":1798495696,"print_duration":2280,"exists":true,"metadata":{${meta()},
            "filament_type":"PLA;PLA","filament_colors":["#112231","#445566"],"filament_weights":[1,1],"filament_weight_total":2}},
            {"job_id":"1","filename":"dragon.gcode","status":"error","start_time":1798400000,"print_duration":60,"exists":true,"metadata":{${meta()}}}]}}"""
        "/server/files/directory?path=timelapse" in line -> """{"result":{"files":[{"filename":"timelapse_${name}_20261228_2140.mp4","size":4,"modified":1798498500}]}}"""
        "/server/files/timelapse/" in line -> "nope"
        "/server/files/gcodes/$name" in line -> file
        "/server/files/metadata?" in line -> """{"result":{${meta()}}}"""
        "webhooks" in line -> """{"result":{"status":{"webhooks":{"state":"ready"},"print_stats":{"state":"$state","filename":"$name"},"idle_timeout":{"state":"Idle"}}}}"""
        "/objects/list" in line -> """{"result":{"objects":["AFC","AFC_lane extruder0","AFC_lane extruder1"]}}"""
        "query?AFC " in line -> """{"result":{"status":{"AFC":{"lanes":["extruder0","extruder1"]}}}}"""
        else -> """{"result":{"status":{"AFC_lane extruder0":{"color":"#112231","material":"PLA","load":true},"AFC_lane extruder1":{$second}}}}"""
    }
    private fun serve(server: ServerSocket) = thread(isDaemon = true) {
        while (true) {
            val socket = runCatching { server.accept() }.getOrNull() ?: break
            runCatching { socket.use {
                val input = it.getInputStream().buffered()
                fun line(): String { val b = StringBuilder(); while (true) { val c = input.read(); if (c < 0 || c == 10) return b.trim().toString(); b.append(c.toChar()) } }
                val first = line().ifEmpty { return@use }
                var length = 0
                while (true) { val h = line().ifEmpty { null } ?: break; if (h.startsWith("content-length:", true)) length = h.substringAfter(':').trim().toInt() }
                java.io.DataInputStream(input).readFully(ByteArray(length))
                seen.add(first)
                val out = answer(first)?.toByteArray() ?: return@use
                it.getOutputStream().write("HTTP/1.1 200 X\r\nConnection: close\r\nContent-Length: ${out.size}\r\n\r\n".toByteArray() + out)
            } }
        }
    }

    private fun node(match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        fun find(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? = n?.let { if (match(it)) it else (0 until it.childCount).firstNotNullOfOrNull { i -> find(it.getChild(i)) } }
        return find(instrumentation.uiAutomation.rootInActiveWindow)
    }
    private fun wait(what: String, ok: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 10_000
        while (!ok()) { check(SystemClock.uptimeMillis() < end) { "Timed out: $what, $seen" }; SystemClock.sleep(50) }
        instrumentation.waitForIdleSync()
    }
    private fun shows(text: String) = node { text in (it.text ?: "") } != null
    private fun tap(label: String) {
        fun it() = node { n -> n.isClickable && n.isEnabled && (n.text?.toString()?.trim()?.endsWith(label) == true || n.contentDescription?.startsWith(label) == true) }
        wait(label) { it() != null }
        assertTrue(it()!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        instrumentation.waitForIdleSync()
    }
    private fun starts() = seen.count { it.startsWith("POST /printer/print/start") }
    private fun reads() = seen.count { "/server/files/gcodes/$name" in it }

    fun testPrintAgain() {
        if (android.os.Build.HARDWARE !in setOf("ranchu", "goldfish") || !CreatorExport.available(instrumentation.targetContext)) return
        val context = instrumentation.targetContext
        val prefs = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
        val before = prefs.all.toMap()
        val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        serve(server)
        prefs.edit().clear().putString("printer", "127.0.0.1:${server.localPort}").commit()
        val screen = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        fun open() { instrumentation.runOnMainSync { screen.showHistory() }; wait("list") { shows("Print history") && shows("Frog") && shows("dragon") } }
        try {
            // A file from elsewhere has no button.
            open()
            tap("dragon"); wait("why") { shows("didn’t slice this file") }
            assertNull(node { it.text?.toString()?.contains("Print again") == true })
            instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            wait("closed") { !shows("didn’t slice this file") }

            // Only the print that has a video offers it. A broken one is reported, not played.
            assertNotNull(node { it.contentDescription?.let { d -> d.startsWith("Frog") && d.endsWith("Timelapse") } == true })
            assertNull(node { it.contentDescription?.let { d -> d.startsWith("dragon") && d.endsWith("Timelapse") } == true })
            tap("Frog"); tap("Watch the timelapse"); wait("broken video") { shows("can’t play the video") }
            instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            wait("player closed") { !shows("can’t play the video") }

            // While something prints, nothing is even read.
            open(); state = "printing"
            tap("Print Frog again"); wait("busy") { shows("The printer is printing") }; tap("OK")
            state = "complete"
            assertEquals(0, reads())

            // Another file under the same name: it does not pass, and nothing starts.
            file = gcode.replace("M140 S55", "M140 S99")
            tap("Print Frog again"); wait("unsafe") { shows("doesn’t pass today’s safety check") }; tap("OK")
            file = gcode

            // A tool without filament.
            second = "\"load\":false"
            tap("Print Frog again"); wait("empty") { shows("Tool 2 has no filament.") }; tap("OK")
            second = """"color":"#445566","material":"PETG","load":true"""
            tap("Print Frog again"); wait("material") { shows("Tool 2 holds PETG, but this file is sliced for PLA.") }; tap("OK")
            assertEquals(0, starts())
            // It passed once, so an unchanged file is not read again.
            assertEquals(2, reads())

            // The question first, and only a clear bed starts the print. Once.
            second = """"color":"#445566","material":"PLA","load":true"""
            tap("Print Frog again"); wait("question") { shows("Start this print?") }
            val start = { node { it.className == "android.widget.Button" && it.text?.toString() == context.getString(R.string.start_print) } }
            assertFalse(start()!!.isEnabled)
            assertTrue(node { it.isCheckable }!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            wait("enabled") { start()?.isEnabled == true }
            assertTrue(shows("Normal plate, bed at 55 °C"))
            assertEquals(0, starts())
            assertTrue(start()!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            wait("home") { shows("My printer") }
            assertEquals(1, starts())

            // The user changed the plate since then.
            prefs.edit().putBoolean("cool", true).commit()
            open(); tap("Print Frog again"); wait("plate") { shows("Footsy is set to a cool plate") }
            tap("Not now")
            prefs.edit().remove("cool").commit()

            // A lost answer is reported and the start is not sent twice.
            silent = true
            open(); tap("Print Frog again"); wait("question") { shows("Start this print?") }
            assertTrue(node { it.isCheckable }!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            wait("enabled") { start()?.isEnabled == true }
            assertTrue(start()!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            wait("unclear") { shows("may be running") }
            SystemClock.sleep(800)
            assertEquals(2, starts())
            assertTrue(seen.filter { it.startsWith("POST") }.all { it.startsWith("POST /printer/print/start ") })
        } finally {
            server.close()
            instrumentation.runOnMainSync { screen.finish() }
            prefs.edit().clear().apply { before.forEach { (k, v) -> if (v is Boolean) putBoolean(k, v) else putString(k, v as String) } }.commit()
        }
    }
}
