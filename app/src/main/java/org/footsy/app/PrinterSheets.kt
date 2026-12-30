package org.footsy.app

import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.roundToInt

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

    /** The filament ran out and new filament is in the same tool. */
    fun load() {
        val status = host.watch.status ?: return
        val out = status.runout ?: return over()
        if (out.busy || host.watch.changing) return
        if (!out.refilled) { ui.tell("Tool ${out.head} is still empty", "Push new filament into Tool ${out.head} until it stops. Then come back and tap Load."); return }
        ui.list("Load Tool ${out.head} and continue?", "Use the same kind of filament as before. The printer loads it${heat(out)}, pushes some of it out at the back and continues the print.\n\nKeep your hands out of the printer.", listOf(
            Ui.Item("Load and continue", icon = R.drawable.ic_play) { host.watch.refill(out.head, null, status.file) }, Ui.Item("Not yet", icon = R.drawable.ic_back) {}))
    }
    private fun heat(out: Runout) = out.celsius?.let { " at $it°" }.orEmpty()
    private fun over() { ui.tell("Nothing to load", "The printer doesn’t wait for filament any more.") }

    /** The other tools that can finish the print, for the list and for the card on the home screen. */
    fun others(out: Runout) = ((1..4) - out.head).filter { it in out.filled }.partition { out.refusal(it, mine.spools, host.watch.material) == null }
    fun other(out: Runout, to: Int): Ui.Item {
        val spool = Limits.on(to, mine.spools)
        val file = host.watch.status?.file.orEmpty()
        return Ui.Item("Switch to Tool $to", spool?.title?.ifEmpty { null } ?: "The printer doesn’t say what is loaded", listOf(spool?.hex ?: "#9A9FAA")) {
            ui.list("Continue with Tool $to?", (if (spool?.material.isNullOrBlank()) "The printer doesn’t say what is loaded there. It has to be the same kind of filament as before.\n\n" else "") +
                "Everything that Tool ${out.head} still had to print gets the filament from Tool $to. The printer heats it${out.celsius?.let { " to $it°" }.orEmpty()}, which can take a few minutes, and continues.\n\nKeep your hands out of the printer.", listOf(
                Ui.Item("Switch and continue", icon = R.drawable.ic_play) { host.watch.refill(out.head, to, file) }, Ui.Item("Not yet", icon = R.drawable.ic_back) {}))
        }
    }
    fun switch() {
        val out = host.watch.status?.let { it.runout ?: return over() } ?: return
        if (out.busy || host.watch.changing) return
        val (good, bad) = others(out)
        val why = bad.mapNotNull { out.refusal(it, mine.spools, host.watch.material) }.joinToString("\n")
        if (good.isEmpty()) ui.tell("No other tool fits", why.ifEmpty { "The other tools are empty." } + "\n\nPut new filament into Tool ${out.head} and load it.")
        else ui.list("Continue with another tool", why.ifEmpty { null }, good.map { other(out, it) })
    }

    /** Which plate lies on the printer. It stays that way for the next models. */
    fun plate(family: String, then: () -> Unit) {
        val known = mine.cool(family)
        fun use(cool: Boolean) { mine.coolPlate = cool; then() }
        ui.list("Which build plate is on the printer?", "Footsy remembers this for your next models.", listOfNotNull(
            Ui.Item("Normal plate", "Textured or smooth PEI. The bed heats as usual for your filament.", chosen = !mine.coolPlate) { use(false) },
            Ui.Item("Cool plate", known?.let { "Bed at $it °C for $family" } ?: "Needs less heat. You enter the temperature that is on the plate.", chosen = mine.coolPlate) {
                if (known != null) use(true) else temperature(family) { use(true) } },
            if (known != null) Ui.Item("Change the cool plate’s temperature", icon = R.drawable.ic_settings) { temperature(family) { use(true) } } else null))
    }
    fun temperature(family: String, then: () -> Unit) {
        val range = Limits.cool(family)
        ui.ask("Cool plate for $family", "Type the bed temperature for $family that is printed on your plate, from ${range.first} to ${range.last} °C. If it shows a range, start in the middle.",
            mine.cool(family)?.toString().orEmpty(), "°C", InputType.TYPE_CLASS_NUMBER, 2, "Use it") { text ->
            val celsius = text.toIntOrNull()?.takeIf { it in range }
            if (celsius != null) { mine.cool(family, celsius); then() }
            else if (text.isNotBlank()) ui.tell("That doesn’t work", "For $family, type a temperature from ${range.first} to ${range.last} °C.")
        }
    }

    fun timelapse(then: () -> Unit) {
        fun use(on: Boolean) { mine.timelapse = on; then() }
        ui.list("Timelapse", "The printer’s camera takes a picture at every layer. The print head doesn’t move aside for it. Leave the printer’s light on.\n\n" +
            "The printer makes the video after the print, which can take a few minutes. You find it in Print history.", listOf(
            Ui.Item("On", chosen = mine.timelapse) { use(true) }, Ui.Item("Off", chosen = !mine.timelapse) { use(false) }))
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
                125 -> "Faster. Details and layer bonding can suffer"
                else -> "Often more than the nozzle can melt, so layers may bond worse. Wait for layer 2"
            }, chosen = percent == now) { if (percent != now) host.watch.speed(percent, status.file) } })
    }

    /** The running print. Null when the printer is free. While it is paused nothing can be tuned, so [run] is not called. */
    private fun tune(run: (PrinterStatus, String?) -> Unit) {
        val status = host.watch.status ?: return
        if (host.watch.changing || host.watch.order != null) return
        when (status.state) {
            PrinterStatus.State.NOT_READY -> return
            PrinterStatus.State.PAUSED -> ui.tell("The print is paused", "Resume it first. Then you can change this.")
            PrinterStatus.State.PRINTING -> run(status, status.file)
            else -> run(status, null)
        }
    }

    /** One number with minus and plus. Nothing is sent before the main button. */
    private fun dial(title: String, message: String?, start: Int, range: IntRange, unit: String, step: Int, quick: List<Pair<String, Int>>,
                     word: (Int) -> String, off: (() -> Unit)? = null, done: (Int) -> Unit) = ui.sheet(title, message) { close ->
        var value = start.coerceIn(range)
        var by = step
        val number = ui.text("", 44, ui.look.ink, 800).apply { gravity = Gravity.CENTER; letterSpacing = -.03f; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        val go = ui.button("", Ui.Kind.MAIN) { close(); done(value) }
        lateinit var less: View
        lateinit var more: View
        fun show() {
            number.text = "$value$unit"
            go.text = word(value)
            ui.enable(less, value > range.first)
            ui.enable(more, value < range.last)
        }
        fun set(to: Int) { value = to.coerceIn(range); show() }
        less = ui.round(R.drawable.ic_minus, "Less", under = ui.look.well) { set(value - by) }
        more = ui.round(R.drawable.ic_plus, "More", under = ui.look.well) { set(value + by) }
        add(ui.row().apply {
            addView(less, ui.dp(60), ui.dp(60))
            fill(number)
            addView(more, ui.dp(60), ui.dp(60))
        }, 6)
        if (quick.isNotEmpty()) add(ui.row().apply {
            quick.forEachIndexed { i, (name, to) -> addView(ui.button(name) { set(to) }.apply { setPadding(0, 0, 0, 0); textSize = 15f },
                LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = ui.dp(6) }) }
        }, 14)
        add(ui.text("Each tap changes it by", 13, ui.look.soft), 14)
        val steps = FrameLayout(host)
        fun choose() {
            steps.removeAllViews()
            steps.addView(ui.choices(listOf(1, 5, 10).map { n -> Triple("$n$unit", null) { by = n; choose() } }, listOf(1, 5, 10).indexOf(by)))
        }
        choose()
        add(steps, 6)
        add(go, 16)
        off?.let { run -> add(ui.button("Turn off", Ui.Kind.PLAIN) { close(); run() }, 6) }
        show()
    }

    /** How much filament this print gets. */
    fun flow() = tune { status, file ->
        val now = status.flow
        if (file != null && now != null) dial("Flow", "How much filament comes out, compared with the sliced file. Go up a little for gaps between lines, down for blobs. " +
            "It only counts for this print. In a print with several tools it goes back to 100% at every tool change.",
            now, Limits.FLOW, "%", 5, if (now == 100) emptyList() else listOf("Back to 100%" to 100), { "Set flow to $it%" }) { if (it != now) host.watch.flow(it, file) }
    }

    /** While printing only the nozzle in use can change. The others wait for their turn at the heat that Orca planned. */
    fun nozzle() = tune { status, file ->
        if (file != null) status.nozzles.firstOrNull { it.head == status.head }?.let { nozzle(it, file) }
        else ui.sheet("Nozzles") { close ->
            status.nozzles.forEachIndexed { i, heat -> add(ui.setting("Tool ${heat.head}", degrees(heat)) { close(); nozzle(heat, null) }, if (i == 0) 0 else 8) }
        }
    }
    private fun nozzle(heat: PrinterStatus.Heat, file: String?) {
        val spool = Limits.on(heat.head, mine.spools)
        val off = if (file == null && heat.target > 0) ({ host.watch.heat(heat.head, 0, null) }) else null
        val family = Limits.family(spool)
        if (family == null) {
            val why = "Footsy knows safe temperatures for PLA and PETG. " + (if (spool == null) "This tool is empty." else if (spool.material.isBlank()) "The printer doesn’t say what is loaded here."
                else "This tool has ${spool.title}.") + " Use the printer’s screen instead."
            if (off != null) ui.tell("Tool ${heat.head} is at ${degrees(heat)}", why, "Turn off", off) else ui.tell("Can’t heat Tool ${heat.head} from here", why)
            return
        }
        val range = Limits.nozzle(family)
        dial("Nozzle, Tool ${heat.head}", "Now ${heat.now.roundToInt()}°. " + (if (file == null) "It has ${spool!!.title}. Hot filament can drip out. $IDLE" else
            "Small steps are best. The file can set it again, for example at a tool change.") + " Footsy allows ${range.first} to ${range.last}° for $family.",
            if (heat.target > 0) heat.target.roundToInt() else if (family == "PLA") 220 else 235, range, "°", 5, emptyList(), { "Set nozzle to $it°" }, off) {
            if (it != heat.target.roundToInt()) host.watch.heat(heat.head, it, file) }
    }

    fun bed() = tune { status, file ->
        val heat = status.bed ?: return@tune
        val family = if (file == null) "PETG" else status.head?.let { Limits.family(Limits.on(it, mine.spools)) }
        if (family == null) {
            ui.tell("Can’t change the bed from here", "Footsy knows safe temperatures for PLA and PETG, and the printer doesn’t report one of them for this print. Use the printer’s screen instead.")
            return@tune
        }
        dial("Bed", "Now ${heat.now.roundToInt()}°. " + if (file == null) IDLE else "If the bed gets much cooler, the print can come loose.",
            if (heat.target > 0) heat.target.roundToInt() else 60, Limits.HOLD..Limits.bed(family), "°", 5, emptyList(), { "Set bed to $it°" },
            if (file == null && heat.target > 0) ({ host.watch.heat(null, 0, null) }) else null) { if (it != heat.target.roundToInt()) host.watch.heat(null, it, file) }
    }

    /** All fans, but only part cooling can change. OpenCreator runs the others by temperature and would set them back. */
    fun fans() = tune { status, file ->
        fun say(fan: PrinterStatus.Fan) = (if (fan.percent == 0) "Off" else "${fan.percent}%") + fan.turns?.takeIf { it > 0 }?.let { "  ·  $it rpm" }.orEmpty()
        ui.sheet("Fans") { close ->
            status.fan?.let { fan -> add(ui.setting(fan.name, say(fan)) {
                close()
                dial("Part cooling", if (file == null) null else "The file sets this fan too, on some layers or on every layer. Your change lasts until then.",
                    fan.percent, 0..100, "%", 5, listOf("Off" to 0, "25%" to 25, "50%" to 50, "75%" to 75, "Max" to 100), { if (it == 0) "Turn the fan off" else "Set fan to $it%" }) {
                    if (it != fan.percent) host.watch.fan(it, file) }
            }) }
            val others = status.fans.filter { !it.part }
            if (others.isNotEmpty()) add(ui.text("The printer runs these by itself, to keep its electronics and tools cool.", 14, ui.look.soft), 16)
            others.forEachIndexed { i, fan -> add(ui.row().apply {
                fill(ui.text(fan.name, 15))
                addView(ui.text(say(fan), 15, ui.look.soft))
            }, if (i == 0) 10 else 8) }
        }
    }

    private fun degrees(heat: PrinterStatus.Heat) = "${heat.now.roundToInt()}°" + if (heat.target > 0) " of ${heat.target.roundToInt()}°" else ", off"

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

    /** OpenCreator's wipe after each purge. The printer keeps the setting, so it is read every time. */
    fun wiper() {
        if (mine.address == null) { address(::wiper); return }
        ask("Reading the setting", { it.wipes() }) { on ->
            if (on == null) {
                ui.tell("No nozzle wiper here", "This version of OpenCreator can’t wipe after a purge. Update OpenCreator to use it.")
                return@ask
            }
            ui.list("Nozzle wiper", "After each purge, the printer cools the filament for a moment and wipes the nozzle on a pad beside the purge bucket. " +
                "This happens at the start of a print and after a pause or a new spool, not at every tool change.\n\nThe printer keeps this setting. Files from other apps can override it: in OrcaSlicer’s OpenCreator Send window, check Purge wipe under Print options too.", listOf(
                Ui.Item("On", "Needs a wipe pad beside the purge bucket", chosen = on) { if (!on) fitted() },
                Ui.Item("Off", chosen = !on) { if (on) wipe(false) },
                Ui.Item("The parts you need", "A bucket with a wiper that you can print", icon = R.drawable.ic_cube) { bucket(::wiper) },
                Ui.Item("Wipers for each tool", "They work without a setting", icon = R.drawable.ic_layers) { holders() }))
        }
    }

    /** The printer can't tell whether a pad is there, and where it should be the head comes close to a docked tool. */
    private fun fitted() { ui.list("Is the wiper installed?", "The printer can’t check this. It moves the nozzle to the place where OpenCreator expects the pad. " +
        "Without a pad nothing gets cleaned, and a pad or holder in the wrong place can be hit.\n\n" +
        "Test it once with a cold nozzle before you print. The test moves slowly and doesn’t purge.", listOf(
        Ui.Item("Yes, turn it on", icon = R.drawable.ic_check) { wipe(true) },
        Ui.Item("How to test it", icon = R.drawable.ic_play) { trace() },
        Ui.Item("No, show me the parts", icon = R.drawable.ic_cube) { bucket(::fitted) })) }

    private fun wipe(on: Boolean) = ask(if (on) "Turning the wiper on" else "Turning the wiper off", { it.wipe(on) }) {
        if (on) ui.tell("The wiper is on", "The printer wipes the nozzle after each purge from now on. Watch the first time.", "How to test it") { trace() }
        else ui.tell("The wiper is off", "The printer purges without wiping.") }

    private fun bucket(back: () -> Unit) { ui.list("A bucket with a wiper", "Spam N Rice made this purge bucket for OpenCreator. It comes with a blocking lever and holds a wipe pad of the Bambu Lab A1 or A1 mini, " +
        "which you buy separately. Pick the files for your pad and follow the pictures on the page.\n\nMount it exactly as shown. OpenCreator wipes at a fixed place.", listOf(
        Ui.Item("Open it on MakerWorld", "OpenCreator Creator 5 / 5 Pro Poop Bucket", icon = R.drawable.ic_cube) { host.showShop(BUCKET) },
        Ui.Item("Other parts for OpenCreator", "The project’s own list", icon = R.drawable.ic_web) { host.more.open(MODS) },
        Ui.Item("Back", icon = R.drawable.ic_back) { back() })) }

    /** Footsy never sends these, because they move the head. */
    private fun trace() { ui.list("Test the wiper once", "Do this at the printer, with cold nozzles, an empty plate and nothing printing.\n\n" +
        "1.  Open Fluidd and tap Home All.\n\n2.  Type T0 in its console to pick up a tool.\n\n3.  Type C5_PURGE_WIPE_TRACE and watch. The nozzle has to stay on the pad and touch nothing else.\n\n" +
        "Keep a hand on the emergency stop. If the nozzle misses the pad, turn the wiper off and follow OpenCreator’s guide.", listOf(
        Ui.Item("Open OpenCreator’s guide", icon = R.drawable.ic_web) { host.more.open(WIPING) },
        Ui.Item("Back", icon = R.drawable.ic_back) { wiper() })) }

    private fun holders() { ui.list("Wipers for each tool", "These are small pads on the rests where the four nozzles park. They touch the nozzle whenever its tool comes or goes, " +
        "so there is nothing to turn on or off. OpenCreator has no setting for them.\n\nThey don’t need the wiper at the purge bucket, and that one doesn’t need them.", listOf(
        Ui.Item("Open them on Printables", "Creator 5 / 5 Pro nozzle wipers, suggested by Spam N Rice", icon = R.drawable.ic_web) { host.more.open(PADS) },
        Ui.Item("Back", icon = R.drawable.ic_back) { wiper() })) }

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
        const val BUCKET = "https://makerworld.com/en/models/3756397-opencreator-creator-5-5-pro-poop-bucket"
        const val PADS = "https://www.printables.com/model/1798656-flashforge-creator-5pro-nozzle-wipers"
        const val MODS = "https://opencreatorcfw.github.io/extras/printable-mods/"
        const val WIPING = "https://opencreatorcfw.github.io/cfw/toggle-features/purge-wipe-and-doors/"
        const val IDLE = "Only heat it when someone is near the printer. OpenCreator normally turns the heat off after 10 minutes without a print."
        val MORE = listOf("Red" to "#C12E1F", "Orange" to "#FF6A13", "Green" to "#00AE42", "Blue" to "#0A2989", "Purple" to "#5E43B7", "Gray" to "#8E9089")
    }
}
