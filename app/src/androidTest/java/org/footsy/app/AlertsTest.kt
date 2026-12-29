@file:Suppress("DEPRECATION")
package org.footsy.app

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.test.InstrumentationTestCase
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** Follows a pretend print inside this test after Footsy was left. Emulator only, because it replaces the saved address. */
class AlertsTest : InstrumentationTestCase() {
    private val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var state = "printing"
    @Volatile private var progress = .5
    @Volatile private var ready = "ready"
    @Volatile private var more = ""
    @Volatile private var elapsed = 100
    private val ranOut = ""","pause_resume":{"is_paused":true},"idle_timeout":{"state":"Ready"},"creator5_toolchanger":{"active_tool":0,"busy":false},"gcode_macro RESUME":{"state":{"reason":"runout","tool":0,"temps":[235.0,0,0,0]}},
        "gcode_macro C5_FILAMENT_RUNOUT":{"tool":0,"temp":235.0,"docked":0},"filament_switch_sensor extruder0_tool_start":{"filament_detected":true},"filament_switch_sensor extruder1_tool_start":{"filament_detected":true}""".replace("\n", "")
    private val file = "Footsy-Frog-Plate-1-1228-160800.gcode"

    private fun serve(server: ServerSocket) = thread(isDaemon = true) {
        while (true) {
            val socket = runCatching { server.accept() }.getOrNull() ?: break
            runCatching { socket.use {
                val lines = it.getInputStream().bufferedReader()
                val first = lines.readLine() ?: return@use
                while (!lines.readLine().isNullOrEmpty()) Unit
                seen.add(first)
                val out = (when {
                    "webhooks" in first -> """{"result":{"status":{"webhooks":{"state":"$ready"},"print_stats":{"state":"$state","filename":"$file","print_duration":$elapsed},"virtual_sdcard":{"progress":$progress},"display_status":{"progress":$progress}$more}}}"""
                    "/server/files/metadata?" in first -> """{"result":{"size":5,"modified":5.5,"estimated_time":7200}}"""
                    else -> """{"result":{"objects":[]}}"""
                }).toByteArray()
                it.getOutputStream().write("HTTP/1.1 200 X\r\nConnection: close\r\nContent-Length: ${out.size}\r\n\r\n".toByteArray() + out)
            } }
        }
    }

    fun testTellsWhenAPrintPausesAndEnds() {
        if (android.os.Build.HARDWARE !in setOf("ranchu", "goldfish")) return
        val context = instrumentation.targetContext
        val prefs = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
        val before = prefs.all.toMap()
        val notices = context.getSystemService(NotificationManager::class.java)
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        fun text(id: Int) = notices.activeNotifications.firstOrNull { it.id == id }?.notification?.extras?.let { "${it.getCharSequence("android.title")} | ${it.getCharSequence("android.text")}" }
        fun wait(what: String, ok: () -> Boolean) {
            val end = SystemClock.uptimeMillis() + 15_000
            while (!ok()) { check(SystemClock.uptimeMillis() < end) { "Timed out: $what. ${text(1)} ${text(2)} $seen" }; SystemClock.sleep(50) }
        }
        val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        serve(server)
        val (pause, quick) = PrintAlerts.PAUSE to PrintAlerts.QUICK
        PrintAlerts.PAUSE = 300; PrintAlerts.QUICK = 200
        prefs.edit().clear().putString("printer", "127.0.0.1:${server.localPort}").commit()
        fun open() = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        var screen = open()
        fun leave() { instrumentation.runOnMainSync { screen.finish() }; wait("left") { PrintAlerts.visible == null } }
        try {
            // Nothing runs before the user asks for it.
            wait("status") { screen.watch.status?.active == true }
            assertFalse(PrintAlerts.running)
            instrumentation.runOnMainSync { screen.alerts(true) {} }
            wait("progress") { text(1) == "1 h 0 min left  ·  Frog | 50% done" }

            leave()
            progress = .6
            wait("goes on") { text(1)?.contains("60%") == true }
            assertNull(text(2))
            state = "paused"
            wait("pause") { text(2)?.startsWith("Your print is paused") == true }
            state = "printing"
            wait("resumed") { text(2) == null }
            // Empty filament offers what the printer's screen offers. The buttons only ask, so nothing is sent.
            more = ranOut; state = "paused"
            wait("runout") { text(2)?.startsWith("Tool 1 ran out of filament") == true && text(1)?.startsWith("Out of filament") == true }
            val news = notices.activeNotifications.first { it.id == 2 }.notification
            assertEquals(listOf("Load", "Switch tool"), news.actions.map { it.title.toString() })
            notices.cancel(2)
            SystemClock.sleep(900)
            assertNull(text(2))
            // It ran out again before the next look saw it printing.
            elapsed = 150
            wait("second runout") { text(2)?.startsWith("Tool 1 ran out") == true }
            val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
            instrumentation.runOnMainSync { news.actions[0].actionIntent.send() }
            screen = instrumentation.waitForMonitorWithTimeout(monitor, 10_000) as? MainActivity ?: screen
            wait("question") { instrumentation.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText("Load Tool 1 and continue?")?.isNotEmpty() == true }
            assertEquals(1, screen.watch.status?.runout?.head)
            // Footsy still waits in the background and remembers a print that was fine.
            more = ""; state = "printing"
            wait("prints") { screen.watch.status?.state == PrinterStatus.State.PRINTING }
            instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
            wait("background") { PrintAlerts.visible == null && text(2) == null }
            more = ranOut; state = "paused"; elapsed = 200
            wait("third runout") { text(2)?.startsWith("Tool 1 ran out") == true }
            val again = notices.activeNotifications.first { it.id == 2 }.notification
            instrumentation.runOnMainSync { again.actions[1].actionIntent.send() }
            wait("other tools") { instrumentation.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText("Continue with another tool")?.isNotEmpty() == true }
            leave()
            more = ""; state = "printing"
            wait("goes on again") { text(1)?.contains("60%") == true && text(1)?.startsWith("Out") == false }
            // Klipper is away for one look only.
            ready = "startup"; SystemClock.sleep(80); ready = "ready"
            SystemClock.sleep(400)
            assertNull(text(2))
            state = "complete"
            wait("done") { text(2) == "Your print is done | Frog is finished. Clear the bed before the next print." }
            wait("gone") { text(1) == null && !PrintAlerts.running }
            val asked = seen.size
            SystemClock.sleep(900)
            assertEquals(asked, seen.size)
            notices.cancelAll()

            // Whoever looks at Footsy needs no notification.
            state = "printing"; progress = .2
            screen = open()
            wait("again") { text(1)?.contains("20%") == true }
            state = "error"
            wait("ended") { !PrintAlerts.running }
            assertNull(text(2))

            // Browsing in Footsy does not show the printer, so the notification comes.
            state = "printing"
            wait("fourth") { PrintAlerts.running && text(1)?.contains("20%") == true }
            instrumentation.runOnMainSync { screen.showHistory() }
            state = "complete"
            wait("told in the app") { text(2)?.startsWith("Your print is done") == true }
            wait("ended again") { !PrintAlerts.running }
            instrumentation.runOnMainSync { screen.goHome() }

            // Android ended the process during a print that is over by now.
            leave()
            prefs.edit().putString("following", file).commit()
            notices.cancelAll()
            context.startForegroundService(Intent(context, PrintAlerts::class.java))
            wait("after a restart") { text(2)?.startsWith("Your print is done") == true }
            wait("ended after a restart") { !PrintAlerts.running }
            assertNull(prefs.getString("following", null))
            screen = open()
            wait("seen") { text(2) == null }

            // Off means off.
            state = "printing"
            wait("third") { PrintAlerts.running }
            instrumentation.runOnMainSync { screen.alerts(false) {} }
            wait("off") { text(1) == null && !PrintAlerts.running }
            assertTrue(seen.all { it.startsWith("GET ") })
            leave()
        } finally {
            instrumentation.runOnMainSync { PrintAlerts.stop(context); screen.finish() }
            server.close()
            notices.cancelAll()
            PrintAlerts.PAUSE = pause; PrintAlerts.QUICK = quick
            prefs.edit().clear().apply { before.forEach { (k, v) -> if (v is Boolean) putBoolean(k, v) else putString(k, v as String) } }.commit()
        }
    }
}
