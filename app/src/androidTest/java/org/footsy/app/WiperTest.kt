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

/** Switches the wiper of a pretend printer inside this test. Emulator only, because it replaces the saved address. */
class WiperTest : InstrumentationTestCase() {
    private val sent = java.util.Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var wipe: Int? = 0
    @Volatile private var state = "standby"

    private fun answer(line: String, body: String): String = when {
        line.startsWith("POST ") -> { sent.add(body); wipe = body.substringAfter("VALUE=").take(1).toInt(); """{"result":"ok"}""" }
        "output_pin%20purge_wipe" in line -> """{"result":{"status":{${wipe?.let { "\"output_pin purge_wipe\":{\"value\":$it.0}" }.orEmpty()}}}}"""
        else -> """{"result":{"status":{"webhooks":{"state":"ready"},"print_stats":{"state":"$state","filename":""},"idle_timeout":{"state":"Idle"}}}}"""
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
                val body = ByteArray(length).also { b -> java.io.DataInputStream(input).readFully(b) }.decodeToString()
                val out = answer(first, body).toByteArray()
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
        while (!ok()) { check(SystemClock.uptimeMillis() < end) { "Timed out: $what, $sent" }; SystemClock.sleep(50) }
        instrumentation.waitForIdleSync()
    }
    private fun waitFor(text: String) = wait(text) { node { text in (it.text ?: "") } != null }
    private fun tap(label: String) {
        fun it() = node { n -> n.isClickable && (n.contentDescription?.startsWith(label) == true || n.text?.toString()?.trim() == label) }
        wait(label) { it() != null }
        assertTrue(it()!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        instrumentation.waitForIdleSync()
    }

    fun testWiper() {
        if (android.os.Build.HARDWARE !in setOf("ranchu", "goldfish")) return
        val context = instrumentation.targetContext
        val prefs = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
        val before = prefs.all.toMap()
        val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        serve(server)
        prefs.edit().clear().putString("printer", "127.0.0.1:${server.localPort}").commit()
        val screen = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            // Turning it on asks for the parts first and only then sends one command.
            tap("Settings and help"); tap("Nozzle wiper"); waitFor("not at every tool change")
            assertNotNull(node { it.contentDescription == "Off, selected" })
            tap("On, Needs a wipe pad"); waitFor("Is the wiper installed?")
            tap("No, show me the parts"); waitFor("Spam N Rice made this purge bucket"); tap("Back"); waitFor("Is the wiper installed?")
            assertTrue(sent.isEmpty())
            tap("Yes, turn it on"); waitFor("The wiper is on")
            // The test is explained, never sent.
            tap("How to test it"); waitFor("C5_PURGE_WIPE_TRACE"); tap("Back")
            waitFor("not at every tool change")
            assertNotNull(node { it.contentDescription?.endsWith("selected") == true && it.contentDescription.startsWith("On") })
            tap("Wipers for each tool"); waitFor("nothing to turn on or off"); tap("Back")

            // During a print it can only be turned off.
            state = "printing"
            tap("Off"); waitFor("The wiper is off"); tap("OK")
            instrumentation.runOnMainSync { screen.sheets.wiper() }
            tap("On, Needs a wipe pad"); tap("Yes, turn it on"); waitFor("The printer is printing"); tap("OK")
            assertEquals(listOf(1, 0).map { "SET_PIN PIN=purge_wipe VALUE=$it" }, sent.map { com.google.gson.JsonParser.parseString(it).asJsonObject["script"].asString })

            // An older OpenCreator has no such setting.
            wipe = null
            instrumentation.runOnMainSync { screen.sheets.wiper() }
            waitFor("No nozzle wiper here"); tap("OK")
        } finally {
            instrumentation.runOnMainSync { screen.finish() }
            server.close()
            prefs.edit().clear().apply { for ((k, v) in before) when (v) {
                is String -> putString(k, v); is Boolean -> putBoolean(k, v); is Int -> putInt(k, v); is Long -> putLong(k, v); is Float -> putFloat(k, v)
            } }.commit()
        }
    }
}
