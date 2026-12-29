@file:Suppress("DEPRECATION")
package org.footsy.app

import android.content.Intent
import android.os.SystemClock
import android.test.InstrumentationTestCase
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.CookieManager
import android.webkit.WebView
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/** Clicks download links in a pretend MakerWorld page. The files come from a server inside this test. Emulator only. */
class ShopScreenTest : InstrumentationTestCase() {
    /** "host/path" to the cookies that came with it. */
    private val seen = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String?>>())
    private val files = "https://makerworld.bblmw.com"
    private lateinit var server: ServerSocket
    private lateinit var screen: MainActivity
    private val model = ByteArrayOutputStream().also { out -> ZipOutputStream(out).use { zip ->
        fun entry(path: String, value: String) { zip.putNextEntry(ZipEntry(path)); zip.write(value.toByteArray()); zip.closeEntry() }
        entry("Metadata/project_settings.config", """{"filament_type":["PLA"],"filament_colour":["#112231"],"layer_height":"0.2","test":"${System.nanoTime()}"}""")
        entry("3D/3dmodel.model", "<model><resources><object id=\"1\"><mesh><vertices><vertex x=\"100\" y=\"100\" z=\"0\"/><vertex x=\"120\" y=\"100\" z=\"0\"/><vertex x=\"100\" y=\"120\" z=\"0\"/><vertex x=\"100\" y=\"100\" z=\"20\"/></vertices>" +
            "<triangles><triangle v1=\"0\" v2=\"2\" v3=\"1\"/><triangle v1=\"0\" v2=\"1\" v3=\"3\"/><triangle v1=\"1\" v2=\"2\" v3=\"3\"/><triangle v1=\"2\" v2=\"0\" v3=\"3\"/></triangles></mesh></object></resources><build><item objectid=\"1\"/></build></model>")
        entry("Metadata/model_settings.config", "<config><object id=\"1\"><metadata key=\"extruder\" value=\"1\"/></object><plate><metadata key=\"plater_id\" value=\"1\"/><model_instance><metadata key=\"object_id\" value=\"1\"/><metadata key=\"instance_id\" value=\"0\"/><metadata key=\"identify_id\" value=\"11\"/></model_instance></plate></config>")
    } }.toByteArray()

    private fun serve() = thread(isDaemon = true) {
        while (true) {
            val socket = runCatching { server.accept() }.getOrNull() ?: break
            thread(isDaemon = true) { runCatching { socket.use {
                val reader = it.getInputStream().bufferedReader()
                val path = reader.readLine().split(' ')[1].drop(1)
                var cookie: String? = null
                while (true) { val h = reader.readLine(); if (h.isNullOrEmpty()) break; if (h.startsWith("Cookie:", true)) cookie = h.substringAfter(':').trim() }
                seen.add(path to cookie)
                val out = it.getOutputStream()
                fun say(code: Int, type: String, body: ByteArray, size: Int = body.size, more: String = "") =
                    out.write("HTTP/1.1 $code X\r\nConnection: close\r\nContent-Type: $type\r\nContent-Length: $size\r\n$more\r\n".toByteArray() + body)
                when (path.substringAfter('/').substringBefore('?')) {
                    "1101226.3mf", "real.3mf" -> say(200, "application/octet-stream", model)
                    "later.3mf" -> { Thread.sleep(1500); say(200, "application/octet-stream", model) }
                    "moved.3mf" -> say(302, "text/plain", ByteArray(0), more = "Location: https://other.example/real.3mf\r\n")
                    "plain.3mf" -> say(302, "text/plain", ByteArray(0), more = "Location: http://other.example/real.3mf\r\n")
                    "login.3mf" -> say(200, "text/html", "<html>Sign in".toByteArray())
                    "text.3mf" -> say(200, "text/plain", "solid".toByteArray())
                    "short.3mf" -> say(200, "application/zip", model.copyOf(200), model.size)
                    "huge.3mf" -> say(200, "application/zip", "PK".toByteArray(), 200 shl 20)
                    "slow.3mf" -> { say(200, "application/zip", model.copyOf(200), model.size); out.flush(); Thread.sleep(20_000) }
                    else -> say(403, "text/plain", ByteArray(0))
                }
            } } }
        }
    }

    private fun <T> field(name: String): T? = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(screen) as T?
    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())
    private fun shows(text: String) = views(screen.window.decorView).any { it is TextView && it.isShown && text in it.text }
    private val web get() = views(screen.window.decorView).filterIsInstance<WebView>().single()
    private fun node(match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        fun find(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? = n?.let { if (match(it)) it else (0 until it.childCount).firstNotNullOfOrNull { i -> find(it.getChild(i)) } }
        return find(instrumentation.uiAutomation.rootInActiveWindow)
    }
    private fun wait(what: String, ok: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 10_000
        while (!ok()) { check(SystemClock.uptimeMillis() < end) { "Timed out: $what, $seen" }; SystemClock.sleep(50) }
        instrumentation.waitForIdleSync()
    }
    private fun main(run: () -> Unit) = instrumentation.runOnMainSync(run)
    private fun back() {
        main { screen.leave() }
        var title: String? = null
        wait("back") { main { title = web.title }; title.orEmpty().startsWith("Mini") }
    }
    private fun page() {
        var title: String? = null
        main { web.stopLoading(); web.loadDataWithBaseURL("https://makerworld.com/en/models/1", "<title>Mini Bag Clip - Free 3D Print Model - MakerWorld</title><body>Pretend", "text/html", "UTF-8", "https://makerworld.com/en/models/1") }
        wait("page") { main { title = web.title.takeIf { web.progress == 100 } }; title.orEmpty().startsWith("Mini") }
    }
    /** What the site's own download button does. */
    private fun click(url: String, name: String? = "") = main { web.evaluateJavascript("(()=>{const a=document.createElement('a');a.href='$url';" +
        (if (name == null) "" else "a.download='$name';") + "document.body.appendChild(a);a.click();a.remove()})()", null) }
    private fun told(text: String) {
        wait(text) { node { text in (it.text ?: "") } != null }
        assertTrue(node { it.className == "android.widget.Button" && it.text?.toString() == "OK" }!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        wait("closed") { node { text in (it.text ?: "") } == null }
        assertNull(screen.download)
    }

    fun testDownloadsOpenOnThePlate() {
        if (android.os.Build.HARDWARE !in setOf("ranchu", "goldfish")) return
        server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        serve()
        val (connect, cookies) = ShopDownload.connect to CookieManager.getInstance()
        ShopDownload.connect = { URL("http://127.0.0.1:${server.localPort}/${it.host}${it.file}").openConnection() as HttpURLConnection }
        cookies.setCookie("https://makerworld.com/", "footsytest=site; Max-Age=120")
        cookies.setCookie("$files/", "footsytest=files; Max-Age=120")
        screen = instrumentation.startActivitySync(Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val before = screen.recents.list().map { it.id }.toSet()
        try {
            main { screen.showShop() }
            page()
            fun opened(name: String) {
                wait("open $name") { field<ModelScreen>("model") != null && field<ShopDownload>("download") == null }
                val item = field<MainActivity.Session>("session")!!.item
                assertEquals(name, item.name)
                assertTrue(item.file.readBytes().contentEquals(model))
                assertFalse(shows("Pretend"))
            }
            // From MakerWorld's file server. A number is no name, so the page's title is used.
            click("$files/1101226.3mf?at=1&key=a%2Bb")
            opened("Mini Bag Clip")
            val (path, sent) = seen.single()
            assertEquals("makerworld.bblmw.com/1101226.3mf?at=1&key=a%2Bb", path)
            assertEquals("footsytest=files", sent)

            // Back from the model leads to the page it came from.
            back()

            // The other tab and back shows the same page, without loading it again.
            val same = web
            fun tab(name: String) = main { views(screen.window.decorView).single { it.isShown && it.contentDescription == name }.performClick() }
            tab("Device")
            assertTrue(shows("Open a model"))
            tab("MakerWorld")
            assertSame(same, web)
            assertTrue(web.isShown)

            // A download that ends on the other tab doesn't cover the printer. It opens on the way back.
            click("$files/later.3mf")
            wait("later") { shows("Getting") }
            tab("Device")
            wait("arrived") { screen.download?.result != null }
            SystemClock.sleep(300)
            assertTrue(shows("Open a model"))
            tab("MakerWorld")
            opened("later")
            back()

            // The link for desktop slicers, and a file that moved to another server.
            seen.clear()
            click("bambustudio://open?file=" + java.net.URLEncoder.encode("$files/moved.3mf?k=1&name=Green_frog.3mf", "UTF-8"), null)
            wait("second") { seen.size == 2 }
            opened("Green frog")
            assertEquals(listOf("makerworld.bblmw.com/moved.3mf?k=1" to "footsytest=files", "other.example/real.3mf" to null), seen.toList())
            back()

            // Everything that can go wrong leaves the page open and says why.
            val models = screen.recents.list().map { it.id }
            for ((file, why) in listOf("none.3mf" to "didn’t allow", "login.3mf" to "web page instead", "text.3mf" to "isn’t a 3MF", "short.3mf" to "",
                "huge.3mf" to "larger than 128", "plain.3mf" to "isn’t secure", "parts.zip" to "only has the shape")) {
                click("$files/$file")
                told(why.ifEmpty { "again" })
            }
            assertTrue(seen.none { "parts.zip" in it.first })

            click("$files/slow.3mf")
            wait("card") { shows("Getting") }
            main { views(screen.window.decorView).filterIsInstance<TextView>().single { it.isShown && it.text == "Cancel" }.performClick() }
            wait("canceled") { !shows("Getting") && screen.download == null }
            assertEquals(models, screen.recents.list().map { it.id })

            // Links that lead elsewhere.
            click("bambulab://bbl/design/model/detail?design_id=1", null)
            told("small arrow")
            assertTrue(shows("makerworld.com"))
        } finally {
            ShopDownload.connect = connect
            server.close()
            for (url in listOf("https://makerworld.com/", "$files/")) cookies.setCookie(url, "footsytest=; Max-Age=0")
            main { screen.showDevice() }
            screen.recents.list().filter { it.id !in before }.forEach { it.remove() }
            screen.finish()
        }
    }
}
