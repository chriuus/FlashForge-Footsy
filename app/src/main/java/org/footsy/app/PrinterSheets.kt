package org.footsy.app

import android.text.InputType

/** Questions about the printer and its spools, for the home and the model screen. */
internal class PrinterSheets(private val host: MainActivity) {
    private val ui get() = host.ui
    private val mine get() = host.mine

    fun address(then: () -> Unit) {
        ui.ask("Connect your printer", "Enter the address you use to open Fluidd or Mainsail. Footsy reads the printer’s status and spools. " +
            "It sends a file only when you tap Send to printer. The address stays on this phone.",
            mine.address.orEmpty(), "192.168.1.50", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, 200, "Connect") { read(it, then) }
    }

    /** Read the loaded spools now. Only sends status requests. */
    fun read(address: String, then: () -> Unit) {
        val wait = ui.wait("Looking for your printer")
        kotlin.concurrent.thread(name = "printer-read") {
            val result = runCatching { val link = PrinterLink(address); link.address to link.spools() }
            host.runOnUiThread {
                if (host.isDestroyed || host.isFinishing) return@runOnUiThread
                wait.dismiss()
                result.onSuccess { (clean, spools) ->
                    val other = clean != mine.address
                    mine.remember(spools)
                    mine.remember(clean)
                    if (other) host.watch.again()
                    then()
                }.onFailure {
                    ui.tell("Couldn’t reach your printer", (it as? PrinterProblem)?.message ?: "Couldn’t read the printer.", "Change the address") { address(then) }
                }
            }
        }
    }

    /** What is loaded now. [export] adds the filament settings that fit the open model. */
    fun spools(export: CreatorExport?, changed: () -> Unit) {
        fun again() { changed(); spools(export, changed) }
        val here = mine.spools
        val known = mine.address
        val family = export?.slots?.firstOrNull()?.material
        val items = mutableListOf<Ui.Item>()
        for (tool in 1..4) {
            val spool = here[tool]
            val settings = if (spool != null && family != null && spool.suits(family) && export.filaments.all.isNotEmpty())
                export.filaments.of(spool, family)?.name ?: Filaments.base(family) else null
            items.add(Ui.Item("Tool $tool", listOfNotNull(when {
                spool == null -> if (MyPrinter.readAt > 0) "Empty" else "Not set"
                else -> spool.title.ifEmpty { "Loaded" } + if (spool.hex == null) ", color not set" else ""
            }, settings?.takeIf { it != spool?.title }?.let { "Prints with $it" }).joinToString("\n"),
                listOf(spool?.hex ?: "#9A9FAA").takeIf { spool != null }.orEmpty()) { tool(tool, export, family, ::again) })
        }
        items.add(if (known == null) Ui.Item("Connect my printer", icon = R.drawable.ic_printer) { address(::again) }
            else Ui.Item("Read the spools again", icon = R.drawable.ic_redo) { read(known, ::again) })
        if (known != null) {
            items.add(Ui.Item("Change the address", known, icon = R.drawable.ic_settings) { address(::again) })
            items.add(Ui.Item("Forget this printer", icon = R.drawable.ic_close) { mine.forget(); host.watch.again(); changed() })
        }
        ui.list("Spools on your printer", if (MyPrinter.readAt == 0L) null else
            "Read at ${android.text.format.DateFormat.getTimeFormat(host).format(java.util.Date(MyPrinter.readAt))}", items)
    }

    private fun tool(tool: Int, export: CreatorExport?, family: String?, again: () -> Unit) {
        val here = mine.spools
        fun save(spool: Spool?) {
            mine.spools = if (spool == null) here - tool else here + (tool to spool)
            MyPrinter.readAt = 0
            again()
        }
        fun painted(hex: String) = (here[tool] ?: Spool(null)).copy(hex = hex)
        val items = mutableListOf<Ui.Item>()
        val spool = here[tool]
        if (spool != null && export != null && family != null && export.filaments.all.isNotEmpty() && spool.suits(family))
            items.add(Ui.Item("Filament settings", export.filaments.of(spool, family)?.name ?: Filaments.base(family), icon = R.drawable.ic_settings) {
                profile(export, spool, family) { save(it) } })
        for ((name, hex) in ToolChoice.BASICS + MORE) items.add(Ui.Item(name, hexes = listOf(hex), chosen = spool?.hex == hex) { save(painted(hex)) })
        items.add(Ui.Item("Enter a color code", icon = R.drawable.ic_palette) { color(tool, spool?.hex) { save(painted(it)) } })
        if (spool != null) items.add(Ui.Item("Tool $tool is empty", icon = R.drawable.ic_close) { save(null) })
        ui.list("What is on Tool $tool?", "Only changes what Footsy remembers. Reading the printer again replaces it.", items)
    }

    /** The printer knows brand and type, but not every type has a profile, and some have several. */
    private fun profile(export: CreatorExport, spool: Spool, family: String, done: (Spool) -> Unit) {
        val own = export.filaments.of(spool.copy(profile = null), family)
        val list = listOf(Triple("Automatic", own?.name ?: Filaments.base(family), null as String?), Triple(Filaments.base(family), null, "")) +
            export.filaments.offer(spool, family).map { Triple(it.name, null, it.name) }
        ui.list("Filament settings", "For ${spool.title.ifEmpty { family }}. They set temperature, flow and fan.",
            list.map { (title, detail, value) -> Ui.Item(title, detail, chosen = spool.profile == value) { done(spool.copy(profile = value)) } })
    }

    fun color(tool: Int, current: String?, done: (String) -> Unit) {
        ui.ask("Color of the spool on Tool $tool", "The code is often printed on the spool or its product page, for example #0086D6.",
            current?.take(7) ?: "#", "#0086D6", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS, 7, "Use this color") {
            val hex = "#" + it.trim().removePrefix("#")
            if (Regex("#[0-9A-Fa-f]{6}").matches(hex)) done(hex.uppercase(java.util.Locale.ROOT))
            else ui.tell("That isn’t a color code", "Use six digits or letters A to F after the #.", "Try again") { color(tool, current, done) }
        }
    }

    private companion object {
        val MORE = listOf("Red" to "#C12E1F", "Orange" to "#FF6A13", "Green" to "#00AE42", "Blue" to "#0A2989", "Purple" to "#5E43B7", "Gray" to "#8E9089")
    }
}
