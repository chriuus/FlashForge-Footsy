package org.footsy.app

import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewTreeObserver
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.Inet4Address
import java.net.NetworkInterface

/** Help for using Footsy away from home and on a second phone, and what Footsy is made of. */
internal class MoreSheets(private val host: MainActivity) {
    private val ui get() = host.ui

    fun menu() = ui.list("More", null, listOf(
        Ui.Item("Printer address", host.mine.address ?: "Not connected yet", icon = R.drawable.ic_printer) { host.sheets.address {} },
        Ui.Item("Print alerts", if (host.mine.alerts == true && PrintAlerts.allowed(host)) "On" else "Off", icon = R.drawable.ic_bell) { alerts() },
        Ui.Item("Nozzle wiper", "Clean the nozzle after each purge", icon = R.drawable.ic_wipe) { host.sheets.wiper() },
        Ui.Item("Use it away from home", "Through a private connection", icon = R.drawable.ic_web) { away() },
        Ui.Item("Add another phone", "For someone else at home", icon = R.drawable.ic_plus) { person() },
        Ui.Item("About Footsy", "Version, source code and licenses", icon = R.drawable.ic_more) { about() }))

    private fun alerts() {
        val on = host.mine.alerts == true && PrintAlerts.allowed(host)
        ui.list("Print alerts", "Footsy tells you when a print is done, pauses or stops with a problem, also while it is closed. " +
            "Open Footsy once during a print that you started somewhere else, so it knows about it.\n\nWhile a print runs, a quiet notification shows how far it is.", listOf(
            Ui.Item("On", chosen = on) { if (!on) host.alerts(true) {} },
            Ui.Item("Off", chosen = !on) { if (on || host.mine.alerts == null) host.alerts(false) {} }))
    }

    /** Shows the next missing step. Footsy only looks, the connection itself is made by Tailscale. */
    fun away() {
        val address = host.mine.address
        ui.sheet("Use Footsy away from home", "On your home Wi-Fi you don’t need any of this. Anywhere else, the free Tailscale app gives this phone a private connection to your home.") { close ->
            val steps = ui.column()
            add(steps)
            var answers: Boolean? = null
            fun show() {
                steps.removeAllViews()
                val installed = host.packageManager.getLaunchIntentForPackage(TAILSCALE)
                val on = installed != null && connected()
                steps.add(ui.note(if (installed != null) "Tailscale is on this phone" else "Tailscale is not installed", installed != null))
                if (installed != null) steps.add(ui.note(if (on) "Tailscale is connected" else "Tailscale is switched off", on), 8)
                if (answers != null) steps.add(ui.note(if (answers == true) "Your printer answers" else "Your printer doesn’t answer", answers == true), 8)
                if (on && answers == false) steps.add(ui.text("Check that the printer is on, that the computer at home is awake, and that it shares your home network.", 14, ui.look.soft), 8)
                if (on && answers == true) steps.add(ui.text("To be sure it works outside, turn off Wi-Fi on this phone and check again.", 14, ui.look.soft), 8)
                steps.add(when {
                    installed == null -> ui.button("Get Tailscale", Ui.Kind.MAIN) { store() }
                    !on -> ui.button("Open Tailscale", Ui.Kind.MAIN) { host.startActivity(installed) }
                    address == null -> ui.button("Connect your printer", Ui.Kind.MAIN) { close(); host.sheets.address {} }
                    else -> ui.button(if (answers == null) "Check the connection" else "Check again", Ui.Kind.MAIN) {
                        val wait = ui.wait("Looking for your printer")
                        kotlin.concurrent.thread(name = "printer-check") {
                            val found = runCatching { PrinterLink(address).status() }.isSuccess
                            host.runOnUiThread {
                                if (host.isDestroyed || host.isFinishing) return@runOnUiThread
                                wait.dismiss()
                                answers = found
                                show()
                            }
                        }
                    }
                }, 14)
            }
            show()
            // Back from the store or from Tailscale, the steps may have changed.
            steps.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                private val watch = ViewTreeObserver.OnWindowFocusChangeListener { if (it) show() }
                override fun onViewAttachedToWindow(v: View) = v.viewTreeObserver.addOnWindowFocusChangeListener(watch)
                override fun onViewDetachedFromWindow(v: View) = v.viewTreeObserver.removeOnWindowFocusChangeListener(watch)
            })
            add(ui.text("Once per home, a computer that stays on has to share your home network. Every phone after that only needs Tailscale.", 14, ui.look.soft), 18)
            add(ui.button("How to set up the computer") { open(GUIDE) }, 10)
            add(ui.button("Add another phone") { close(); person() }, 8)
        }
    }

    fun person() {
        val address = host.mine.address
        if (address == null) {
            ui.tell("Connect this phone first", "Then Footsy can show the address that the other phone needs.", "Connect") { host.sheets.address {} }
            return
        }
        ui.sheet("Add another phone", "1.  Install the same Footsy app on it.\n\n2.  On your home Wi-Fi, tap Connect and enter $address\n\n" +
            "3.  For use away from home, invite the person in Tailscale, so they get their own sign-in. They install Tailscale from the invitation and switch it on.\n\n" +
            "Both phones can see and control every print. Skipping a part only works on the phone that sent the print.") { close ->
            add(ui.button("Send these steps", Ui.Kind.MAIN) {
                close()
                val text = "How to set up Footsy\n\n1. Install the Footsy app.\n2. On our home Wi-Fi, open Footsy, tap Connect and enter $address\n" +
                    "3. To use it away from home, open the Tailscale invitation, sign in, install the Tailscale app and switch it on. " +
                    "Then open Footsy, tap the settings button at the top and choose Use it away from home to check it."
                host.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
            }, 6)
            add(ui.button("Invite in Tailscale") { open(USERS) }, 8)
        }
    }

    fun about() {
        val version = host.packageManager.getPackageInfo(host.packageName, 0).versionName
        ui.list("Footsy $version", "© 2026 the Footsy contributors. Free software under the GNU Affero General Public License, version 3 or later. " +
            "It comes with no warranty. You may share and change it under that license.\n\n" +
            "OrcaSlicer does the slicing. Footsy is an independent project and is not affiliated with Flashforge, Bambu Lab, OrcaSlicer or OpenCreator.", listOf(
            Ui.Item("Source code", "github.com/chriuus/FlashForge-Footsy", icon = R.drawable.ic_web) { open(SOURCE) },
            Ui.Item("Licenses", "Footsy and the projects it is built with", icon = R.drawable.ic_layers) { licenses() }))
    }

    private fun licenses() {
        val data = host.assets.open("licenses.json").bufferedReader().use { JsonParser.parseReader(it).asJsonObject }
        ui.list("Licenses", null, data.getAsJsonArray("parts").map { it.asJsonObject }.map { part ->
            Ui.Item(part["name"].asString) { ui.sheet(part["name"].asString, license(data, part)) { close -> add(ui.button("Back") { close(); licenses() }, 8) } } })
    }

    private fun store() {
        runCatching { host.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$TAILSCALE"))) }
            .onFailure { open("https://play.google.com/store/apps/details?id=$TAILSCALE") }
    }
    fun open(page: String) {
        runCatching { host.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page))) }
            .onFailure { ui.tell("No browser found", "Open this page on another device: $page") }
    }

    companion object {
        private const val TAILSCALE = "com.tailscale.ipn"
        private const val SOURCE = "https://github.com/chriuus/FlashForge-Footsy"
        private const val GUIDE = "$SOURCE/blob/main/docs/SETUP.md#4-away-from-home-optional"
        private const val USERS = "https://login.tailscale.com/admin/users"

        fun license(data: JsonObject, part: JsonObject) = part.getAsJsonArray("texts").joinToString("\n\n———\n\n") { data.getAsJsonArray("texts")[it.asInt].asString }

        private fun connected() = runCatching { NetworkInterface.getNetworkInterfaces().toList().any { link ->
            link.isUp && link.inetAddresses.toList().any { it is Inet4Address && tailnet(link.name, it.address) } } }.getOrDefault(false)

        /** Mobile networks use the same address range, so the name has to be that of a private connection. */
        fun tailnet(link: String, address: ByteArray) =
            link.startsWith("tun") && address.size == 4 && address[0].toInt() == 100 && address[1].toInt() and 0xC0 == 0x40
    }
}
