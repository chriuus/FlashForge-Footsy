@file:Suppress("DEPRECATION")
package org.footsy.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.MediaStore
import android.test.InstrumentationTestCase
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.TextView
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/**
 * Taps the real buttons against a pretend printer inside this test. Runs only on an emulator,
 * because it replaces the saved printer address.
 */
class SendTest : InstrumentationTestCase() {
    private val context get() = instrumentation.targetContext
    private val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var size = 0
    @Volatile private var name = ""
    @Volatile private var silent = false
    @Volatile private var second = """"color":"#112232","material":"PLA","load":true"""

    private fun answer(line: String, body: ByteArray): String? = when {
        line.startsWith("POST /server/files/upload ") -> {
            val text = body.toString(Charsets.ISO_8859_1)
            size = text.substringAfter("octet-stream\r\n\r\n").substringBeforeLast("\r\n--footsy-").length
            name = text.substringAfter("filename=\"").substringBefore('"')
            """{"item":{"path":"$name","root":"gcodes","size":$size,"modified":5.5},"print_started":false,"print_queued":false}"""
        }
        line.startsWith("POST /printer/print/start ") -> if (silent) null else """{"result":"ok"}"""
        line.contains("/server/files/metadata?") -> """{"result":{"size":$size,"modified":5.5}}"""
        line.contains("webhooks") -> """{"result":{"status":{"webhooks":{"state":"ready"},"print_stats":{"state":"standby"},"idle_timeout":{"state":"Idle"}}}}"""
        line.contains("/objects/list") -> """{"result":{"objects":["AFC","AFC_lane extruder0","AFC_lane extruder1"]}}"""
        line.contains("query?AFC ") -> """{"result":{"status":{"AFC":{"lanes":["extruder0","extruder1"]}}}}"""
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
                val body = ByteArray(length)
                java.io.DataInputStream(input).readFully(body)
                seen.add(first)
                val out = answer(first, body)?.toByteArray() ?: return@use
                it.getOutputStream().write("HTTP/1.1 ${if ("upload" in first) 201 else 200} X\r\nConnection: close\r\nContent-Length: ${out.size}\r\n\r\n".toByteArray() + out)
            } }
        }
    }

    private fun starts() = seen.count { it.startsWith("POST /printer/print/start") }
    private fun wait(what: String, ok: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 15000
        while (!ok()) { check(SystemClock.uptimeMillis() < end) { "Timed out: $what, $seen" }; SystemClock.sleep(50) }
        instrumentation.waitForIdleSync()
    }
    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())
    private fun node(match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        fun find(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? = n?.let { if (match(it)) it else (0 until it.childCount).firstNotNullOfOrNull { i -> find(it.getChild(i)) } }
        return find(instrumentation.uiAutomation.rootInActiveWindow)
    }
    private fun shot(file: String) {
        SystemClock.sleep(400)
        File(context.cacheDir, "send-$file.png").outputStream().use {
            instrumentation.uiAutomation.takeScreenshot().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    fun testSendAndStart() {
        if (android.os.Build.HARDWARE !in setOf("ranchu", "goldfish") || !CreatorExport.available(context)) return
        val uri = requireNotNull(context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 1); put(MediaStore.MediaColumns.DISPLAY_NAME, "Footsy-test-" + System.nanoTime() + ".3mf") }))
        ZipOutputStream(context.contentResolver.openOutputStream(uri)!!).use { zip ->
            fun entry(path: String, value: String) { zip.putNextEntry(ZipEntry(path)); zip.write(value.toByteArray()); zip.closeEntry() }
            val solid = "<mesh><vertices><vertex x=\"100\" y=\"100\" z=\"0\"/><vertex x=\"120\" y=\"100\" z=\"0\"/><vertex x=\"100\" y=\"120\" z=\"0\"/><vertex x=\"100\" y=\"100\" z=\"20\"/></vertices>" +
                "<triangles><triangle v1=\"0\" v2=\"2\" v3=\"1\"/><triangle v1=\"0\" v2=\"1\" v3=\"3\"/><triangle v1=\"1\" v2=\"2\" v3=\"3\"/><triangle v1=\"2\" v2=\"0\" v3=\"3\"/></triangles></mesh>"
            entry("Metadata/project_settings.config", """{"filament_type":["PLA","PLA"],"filament_colour":["#112231","#112232"],"layer_height":"0.2"}""")
            entry("3D/3dmodel.model", "<model><resources><object id=\"1\">$solid</object><object id=\"2\">$solid</object></resources><build><item objectid=\"1\"/><item objectid=\"2\" transform=\"1 0 0 0 1 0 0 0 1 40 0 0\"/></build></model>")
            entry("Metadata/model_settings.config", "<config>" + (1..2).joinToString("") { "<object id=\"$it\"><metadata key=\"extruder\" value=\"$it\"/></object>" } +
                "<plate><metadata key=\"plater_id\" value=\"1\"/>" + (1..2).joinToString("") { "<model_instance><metadata key=\"object_id\" value=\"$it\"/><metadata key=\"instance_id\" value=\"0\"/><metadata key=\"identify_id\" value=\"${it + 10}\"/></model_instance>" } + "</plate></config>")
        }
        val prefs = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
        val before = prefs.all.toMap()
        val gcode = File(context.cacheDir, "send-test.gcode").apply { writeBytes(ByteArray(3_000_000) { (32 + it % 90).toByte() }) }
        val sha = MessageDigest.getInstance("SHA-256").digest(gcode.readBytes()).joinToString("") { "%02x".format(it) }
        val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        serve(server)
        prefs.edit().clear().putString("printer", "127.0.0.1:${server.localPort}").putString("loaded", "1=#112231,PLA 2=#112232,PLA").commit()
        SliceEngine.pretend = true
        instrumentation.runOnMainSync { SliceJobs.clear(context) }
        val screen = instrumentation.startActivitySync(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "model/3mf")
            .setClass(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        fun <T> field(name: String): T? = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(screen) as T?
        try {
            wait("open") { field<ModelScreen>("model") != null }
            val (project, made, item) = field<MainActivity.Session>("session")!!
            val export = made!!
            lateinit var done: SliceJobs.Done
            fun set(field: String, value: Any) = SliceJobs::class.java.getDeclaredField(field).apply { isAccessible = true }.set(SliceJobs, value)
            // Real sliced layers from an earlier test, when they are staged.
            val paths = File(context.cacheDir, "layers-benchmark.paths").takeIf { it.isFile }
            fun fresh() = instrumentation.runOnMainSync {
                done = SliceJobs.Done(SliceReport(2220.0, 30, 91, setOf(0, 1), 4, listOf(SliceReport.Use(1, 2.9, 0.0, 0.0), SliceReport.Use(2, 3.6, 0.0, 0.0)),
                    1, emptyList(), false, false), gcode, paths, GcodeCheck.Result(emptyList(), sha, 1, 6.0, 300.0),
                    PlatePicture.fit(PlatePicture.draw(project, project.plates[0], project.rows.mapIndexed { i, r -> r.copy(hex = listOf("#FFEB3B", "#E91E63")[i]) }), 480, 480))
                set("input", SliceJobs.Input(export, project, export.selected.plate, 1, export.choice!!))
                set("state", done)
                SliceJobs.changed()
            }
            val panel = screen.window.decorView
            fun button(id: Int) = views(panel).filterIsInstance<Button>().singleOrNull { it.text == context.getString(id) }
            fun tap(id: Int) = instrumentation.runOnMainSync { button(id)!!.performClick() }
            fun shows(text: String) = views(panel).filterIsInstance<TextView>().any { text in it.text }
            fun dialog(text: String) = wait(text) { node { text in (it.text ?: "") } != null }
            fun ok(n: AccessibilityNodeInfo?) = assertTrue(n!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            fun positive() = node { it.className == "android.widget.Button" && it.text?.toString().equals("start print", true) }

            fresh(); instrumentation.waitForIdleSync(); shot("1")
            assertNull(button(R.string.start_print))
            tap(R.string.send_printer)
            wait("upload") { done.sent != null }
            assertEquals(3_000_000, size)
            assertTrue(shows("not started"))
            assertNull(button(R.string.send_printer))
            assertEquals(0, starts())
            shot("2")

            tap(R.string.start_print); dialog("Start this print?")
            assertFalse(positive()!!.isEnabled)
            shot("3")
            ok(node { it.isCheckable })
            wait("enabled") { positive()?.isEnabled == true }
            assertEquals(0, starts())
            ok(positive())
            wait("start") { done.begun?.startsWith("Print started") == true }
            assertEquals(1, starts())
            assertNull(button(R.string.start_print)); assertNull(button(R.string.send_printer))
            shot("4")

            // An empty tool stops everything before the question.
            fresh(); tap(R.string.send_printer); wait("upload") { done.sent != null }
            second = "\"load\":false"
            tap(R.string.start_print); dialog("Tool 2 has no filament.")
            shot("5")
            assertEquals(1, starts())
            ok(node { it.className == "android.widget.Button" && it.text?.toString() == "OK" })

            // No answer to the start: sent once, reported, not offered again.
            second = """"color":"#112232","material":"PLA","load":true"""
            silent = true
            fresh(); instrumentation.waitForIdleSync(); tap(R.string.send_printer); wait("upload") { done.sent != null }
            tap(R.string.start_print); dialog("Start this print?")
            ok(node { it.isCheckable }); wait("enabled") { positive()?.isEnabled == true }; ok(positive())
            wait("unclear") { done.begun?.contains("may be running") == true }
            SystemClock.sleep(1500)
            assertEquals(2, starts())
            assertNull(button(R.string.start_print)); assertNull(button(R.string.send_printer))
            shot("6")
            if (paths != null) {
                instrumentation.runOnMainSync { screen.showLayers() }
                SystemClock.sleep(1500); shot("8")
                instrumentation.runOnMainSync { field<LayerScreen>("layers")!!.view.run { layer = 20; flat = true } }
                shot("9")
            }
            instrumentation.runOnMainSync { screen.goHome() }
            shot("7")
            instrumentation.runOnMainSync { screen.forget(item) }
            wait("forgotten") { field<ModelScreen>("model") == null && screen.recents.list().none { it.id == item.id } }
        } finally {
            server.close()
            SliceEngine.pretend = false
            instrumentation.runOnMainSync { screen.finish(); SliceJobs.clear(context) }
            gcode.delete()
            context.contentResolver.delete(uri, null, null)
            prefs.edit().clear().apply { before.forEach { (k, v) -> if (v is Boolean) putBoolean(k, v) else putString(k, v as String) } }.commit()
        }
    }
}
