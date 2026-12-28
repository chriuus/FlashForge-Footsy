package org.footsy.app

import android.text.InputType

/** Questions about the printer and its spools, for the home and the model screen. */
internal class PrinterSheets(private val host: MainActivity) {
    private val ui get() = host.ui
    private val mine get() = host.mine

    fun address(then: () -> Unit) {
        ui.ask("Connect your printer", "Enter the address you use to open Fluidd or Mainsail. Footsy reads the printer’s status, spools and camera. " +
            "It sends files and orders only after you tap for them. The address stays on this phone.",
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

    /** Asks before anything is sent, because a wrong tap can ruin a print. */
    fun order(what: Order) {
        val file = host.watch.status?.takeIf { it.state in what.from }?.file ?: return
        fun sheet(title: String, message: String, yes: String, icon: Int, no: String) = ui.list(title, message, listOf(
            Ui.Item(yes, icon = icon) { host.watch.tell(what, file) }, Ui.Item(no, icon = R.drawable.ic_back) {}))
        when (what) {
            Order.PAUSE -> sheet("Pause this print?", "You can resume it here or on the printer.", "Pause the print", R.drawable.ic_pause, "Keep printing")
            Order.RESUME -> sheet("Resume this print?", "Check that nothing is in the way of the nozzle.", "Resume the print", R.drawable.ic_play, "Stay paused")
            Order.CANCEL -> sheet("Cancel this print?", "You can’t continue it afterwards. The printer stops and turns its heaters off.",
                "Cancel the print", R.drawable.ic_stop, "Don’t cancel")
        }
    }

    /** How fast this print runs, in steps that the printer handles well. */
    fun speed() {
        val status = host.watch.status?.takeIf { it.state == PrinterStatus.State.PRINTING } ?: return
        val now = status.speed ?: return
        ui.list("Print speed", "It changes after the moves the printer has already planned, and only for this print. " +
            "In a print with several tools the speed goes back to 100% at every tool change, because Orca writes that into the file.",
            PrinterLink.SPEEDS.map { percent -> Ui.Item("$percent%", when (percent) {
                50 -> "Half speed, for a difficult spot"
                75 -> "Slower and quieter"
                100 -> "As sliced"
                110 -> "A little faster"
                else -> "Faster. Details and layer bonding can suffer"
            }, chosen = percent == now) { if (percent != now) host.watch.speed(percent, status.file) } })
    }

    /** Whether the running print has parts that can be left out. */
    val skippable get() = host.watch.status?.takeIf { it.state == PrinterStatus.State.PRINTING }
        ?.let { mine.record(it.file) }?.let { it.parts.size > 1 } == true

    /** Runs [work] with the printer behind a waiting message, then [done] on the screen. */
    private fun <T> ask(message: String, work: (PrinterLink) -> T, done: (T) -> Unit) {
        val address = mine.address ?: return
        val wait = ui.wait(message)
        kotlin.concurrent.thread(name = "printer-parts") {
            val result = runCatching { work(PrinterLink(address)) }
            host.runOnUiThread {
                if (host.isDestroyed || host.isFinishing) return@runOnUiThread
                wait.dismiss()
                result.onSuccess(done).onFailure { ui.tell("That didn’t work", (it as? PrinterProblem)?.message ?: "The printer did not answer.") }
            }
        }
    }

    /** Every part of the running print. A part that failed can be left out, so the others can finish. */
    fun parts() {
        val record = host.watch.status?.let { mine.record(it.file) } ?: return
        ask("Looking at the parts", { it.parts() }) { now ->
            val titles = record.titles
            val found = record.parts.map { name -> now.parts.firstOrNull { it.name == PrintParts.key(name) } }
            if (now.file != record.sent.name || found.any { it == null }) {
                ui.tell("Can’t skip parts of this print", "The printer reports other parts than this file has.")
                return@ask
            }
            val fixed = record.fixed.map(PrintParts::key)
            ui.sheet("Skip a part", "Tap the part that failed. The printer leaves it as it is and finishes the others.") { close ->
                fun pick(i: Int) {
                    close()
                    val why = now.refusal(record.parts[i], record)
                    if (why != null) {
                        ui.tell("Part ${i + 1} can’t be skipped", why, "Back") { parts() }
                        return
                    }
                    ui.list("Skip part ${i + 1}?", "${titles[i]} stays unfinished. You can’t undo this.", listOf(
                        Ui.Item("Skip this part", icon = R.drawable.ic_skip) {
                            ask("Telling the printer", { it.skip(record.parts[i], record) }) {
                                ui.tell("Part ${i + 1} is skipped", "The printer goes on with the other parts. It may finish what it was just doing.") } },
                        Ui.Item("Keep printing it", icon = R.drawable.ic_back) {}))
                }
                add(PartsView(ui, found.map { PartsView.Item(it!!, it.name in now.skipped, it.name == now.now) }, ::pick))
                found.forEachIndexed { i, part -> add(ui.item(Ui.Item("${i + 1}.  ${titles[i]}", when (part!!.name) {
                    in now.skipped -> "Skipped"
                    in fixed -> "Can’t be skipped, the printer changes tools here"
                    now.now -> "Being printed now"
                    else -> null
                }) { pick(i) }, {}), if (i == 0) 10 else 0) }
            }
        }
    }

    /** The AI check has seen the same problem several times. */
    fun alarm() { ui.list("Your print may have failed", "The AI check on your printer sees a problem. Have a look before you decide.", listOfNotNull(
        Ui.Item("Look at the camera", icon = R.drawable.ic_camera) { host.showCamera() },
        if (skippable) Ui.Item("Skip the part that failed", icon = R.drawable.ic_skip) { parts() } else null,
        if (host.watch.status?.state == PrinterStatus.State.PRINTING) Ui.Item("Pause the print", icon = R.drawable.ic_pause) { order(Order.PAUSE) } else null,
        Ui.Item("It looks fine", icon = R.drawable.ic_check) {})) }

    /** What the AI check does. Its settings stay on its own page. */
    fun ai() {
        val ai = host.watch.ai ?: return
        ui.sheet("AI check", listOfNotNull(
            if (ai.error.isNotEmpty()) "It reports a problem: ${ai.error}" else null,
            ai.score?.let { "Chance of a problem at the last look: ${Math.round(it * 100)}%. It counts as a warning from ${Math.round(ai.warnAt * 100)}%." },
            if (ai.pauses) "It pauses the print by itself when it is sure enough." else "It warns you, but does not pause the print by itself.",
            "Alerts to your phone come from the Creator 5 AI plugin, for example through ntfy. They work without Footsy.").joinToString("\n\n")) { close ->
            addView(ui.button("Open its page", Ui.Kind.QUIET, R.drawable.ic_web) {
                close()
                mine.address?.let { runCatching { host.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(PrinterLink(it).aiPage))) } }
            })
        }
    }

    /** What is loaded now. [export] adds the filament settings that fit the open model. */
    fun spools(export: CreatorExport?, changed: () -> Unit) {
        fun again() { changed(); spools(export, changed) }
        val here = mine.spools
        val known = mine.address
        val family = export?.slots?.firstOrNull()?.material
        val items = mutableListOf<Ui.Item>()
        for (tool in mine.order) {
            val spool = here[tool]
            val settings = if (spool != null && family != null && spool.suits(family) && export.filaments.all.isNotEmpty())
                export.filaments.of(spool, family)?.name ?: Filaments.base(family) else null
            items.add(Ui.Item(mine.name(tool), listOfNotNull(when {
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
        val moved = mine.heads.filter { it.key != it.value }.toSortedMap().entries.joinToString(", ") { (tool, head) -> "T${tool - 1} to Tool $head" }
        ui.list("Spools on your printer", listOfNotNull(
            if (MyPrinter.readAt == 0L) null else "Read at ${android.text.format.DateFormat.getTimeFormat(host).format(java.util.Date(MyPrinter.readAt))}",
            if (moved.isEmpty()) null else "The tool map on your printer sends $moved. Footsy follows it, so your colors stay right."
        ).joinToString("\n").ifEmpty { null }, items)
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
        if (spool != null) items.add(Ui.Item("${mine.name(tool)} is empty", icon = R.drawable.ic_close) { save(null) })
        ui.list("What is on ${mine.name(tool)}?", "Only changes what Footsy remembers. Reading the printer again replaces it.", items)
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
        ui.ask("Color of the spool on ${mine.name(tool)}", "The code is often printed on the spool or its product page, for example #0086D6.",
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
