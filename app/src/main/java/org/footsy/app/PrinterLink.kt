package org.footsy.app

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/** One loaded spool. [hex] is missing when the printer has filament but no color for it. */
internal data class Spool(val hex: String?, val material: String = "", val brand: String = "",
                          /** Name of a filament profile picked by hand. Empty stands for the generic one. */
                          val profile: String? = null,
                          /** The toolhead it sits on, 1 to 4, when the printer says so. Its tool map can differ from that. */
                          val head: Int? = null) {
    val title get() = "$brand $material".trim()
    /** The same filament as far as the printer can tell, so a profile picked by hand still fits. */
    fun like(other: Spool?) = other != null && hex == other.hex && material == other.material && brand == other.brand

    /** An unknown material counts as a match, because the printer often does not know it. */
    fun suits(family: String): Boolean {
        val own = material.trim().uppercase(Locale.ROOT)
        if (own.isEmpty()) return true
        // Filled filament needs its own temperatures, so PLA-CF is not PLA.
        val filled = { s: String -> Regex("[^A-Z](CF|GF)").containsMatchIn(s) }
        return own.takeWhile { it in 'A'..'Z' } == family.takeWhile { it in 'A'..'Z' } && filled(own) == filled(family)
    }

    companion object {
        /**
         * The number that people see for each tool. Inside Footsy tool 1 is T0, because sliced files need that. OpenCreator
         * can point T0 at another toolhead, so on the screen a tool has the number of the toolhead that really prints.
         */
        fun heads(spools: Map<Int, Spool>): Map<Int, Int> {
            val known = spools.mapNotNull { (tool, spool) -> spool.head?.let { tool to it } }.toMap()
            if (known.values.toSet().size != known.size) return (1..4).associateWith { it }
            val free = ((1..4) - known.values.toSet()).toMutableList()
            val rest = (1..4) - known.keys
            val own = rest.filter { free.remove(it) }
            return known + own.associateWith { it } + (rest - own.toSet()).zip(free)
        }
    }
}

/** A problem the user can act on. */
internal open class PrinterProblem(message: String) : IOException(message)

/** The start command went out, but no clear answer came back. The print may be running, so never send it again. */
internal class StartUnclear(message: String) : PrinterProblem(message)

/** The uploaded file is not on the printer any more, or is a different one. */
internal class FileGone(message: String) : PrinterProblem(message)

/** A file on the printer, as the printer described it right after the upload. */
internal data class Sent(val name: String, val size: Long, val modified: Double)

/** What the user can tell a running print to do. The printer’s own macros carry it out. */
internal enum class Order(val path: String, val from: Set<PrinterStatus.State>, val done: Set<PrinterStatus.State>) {
    PAUSE("/printer/print/pause", setOf(PrinterStatus.State.PRINTING), setOf(PrinterStatus.State.PAUSED)),
    RESUME("/printer/print/resume", setOf(PrinterStatus.State.PAUSED), setOf(PrinterStatus.State.PRINTING)),
    CANCEL("/printer/print/cancel", setOf(PrinterStatus.State.PRINTING, PrinterStatus.State.PAUSED),
        setOf(PrinterStatus.State.CANCELED, PrinterStatus.State.IDLE))
}

/** A camera that the printer lists. Several addresses can lead to it, best first. */
internal data class Camera(val streams: List<String>, val stills: List<String>, val flipX: Boolean = false,
                           val flipY: Boolean = false, val turn: Int = 0) {
    /** The address that worked last, so the others don’t cost time again. */
    @Volatile var good: String? = null
    fun next(all: List<String>) = all.sortedByDescending { it == good }
}

/** What the Creator 5 AI plugin says about the running print. [score] is its strongest suspicion, from 0 to 1. */
internal data class AiStatus(val printing: Boolean, val raised: Boolean, val doubt: Boolean, val score: Double?, val warnAt: Double,
                             val pauses: Boolean, val error: String)

/**
 * The only connection to the printer, OpenCreator through Moonraker. It reads status, history and camera, uploads a checked
 * file without starting it, starts exactly that file as a separate step, and pauses, resumes or cancels a print that
 * the user sees. The only G-code it can send is one line at a time for that: leave out a part, set speed, flow, heat or part
 * fan, switch the light or the wipe after a purge, or go on after filament ran out. It has no way to write moves, configure or delete anything.
 */
internal class PrinterLink(address: String) {
    private val host: String
    private val port: Int

    init {
        val text = address.trim().removePrefix("http://").trimEnd('/')
        val match = Regex("([A-Za-z0-9](?:[A-Za-z0-9.-]{0,251}[A-Za-z0-9])?)(?::([0-9]{1,5}))?").matchEntire(text)
            ?: throw PrinterProblem("Enter the printer’s address, for example 192.168.1.50.")
        host = match.groupValues[1]
        port = match.groupValues[2].ifEmpty { "7125" }.toInt()
        if (port !in 1..65535) throw PrinterProblem("The port after the : is not valid.")
    }

    /** What to store. The usual port is left out. */
    val address get() = if (port == 7125) host else "$host:$port"

    /** Loaded spools by tool number, 1 to 4. A tool that is missing is empty. */
    fun spools(): Map<Int, Spool> {
        val base = locate()
        val names = objects(base)
        if ("AFC" !in names) throw PrinterProblem("The printer answered but did not report its spools. Check that it runs OpenCreator and has finished starting.")
        val lanes = query(base, listOf("AFC"))["AFC"].fields()["lanes"].list().mapNotNull { it.text() }
            .mapNotNull { lane -> listOf("AFC_lane $lane", "AFC_stepper $lane").firstOrNull { it in names } }.take(16)
        if (lanes.isEmpty()) return emptyMap()
        return parse(query(base, lanes))
    }

    private fun objects(base: InetAddress) = result(base, OBJECTS)["objects"]?.takeIf { it.isJsonArray }?.asJsonArray.orEmpty().mapNotNull { it.text() }.toSet()

    /** What the printer is doing right now. */
    fun status(): PrinterStatus = progress(query(locate(), listOf("webhooks", "print_stats", "display_status", "virtual_sdcard",
        BED) + HEADS + listOf("toolhead", "gcode_move", LIGHT) + FANS.keys + RUNOUT))

    /** The time estimate and picture of a file that the printer is working on. */
    fun about(file: String, picture: Boolean = true): PrintFile {
        val base = locate()
        val data = result(base, METADATA + encode(file), 404) ?: return PrintFile(file, null, null)
        val path = data["thumbnails"].list().map { it.fields() }.filter { (it["size"].number() ?: 0.0) in 1.0..LIMIT.toDouble() }
            .maxByOrNull { it["width"].number() ?: 0.0 }?.get("relative_path").text()
        return PrintFile(file, data["estimated_time"].number()?.takeIf { it > 0 }, path?.takeIf { picture }?.let { picture(file, it) }, Runout.material(data["filament_type"].text()))
    }

    /** The picture inside [file], at the place that the printer named for it. */
    fun picture(file: String, path: String): ByteArray? {
        if (path.split('/').any { it.isEmpty() || it == ".." }) return null
        val folder = file.substringBeforeLast('/', "")
        return runCatching {
            val link = open(locate(), FILES + files(if (folder.isEmpty()) path else "$folder/$path"))
            try { if (link.responseCode == 200) link.inputStream.use { it.limited() } else null } finally { link.disconnect() }
        }.getOrNull()
    }
    private fun files(path: String) = path.split('/').joinToString("/", transform = ::encode)

    /** The last prints, newest first. Null when the printer keeps no history. */
    fun history(): List<PastPrint>? = result(locate(), HISTORY, 404, HISTORY_SIZE)?.let(::history)

    /** Reads one of Footsy's files back, to check it again before another print. Changes nothing on the printer. */
    fun fetch(sent: Sent, to: File, stopped: () -> Boolean = { false }, progress: (Int) -> Unit = {}) {
        requireSame(sent)
        download(FILES + files(sent.name), sent.size, to, PrinterProblem("The connection was interrupted while Footsy read the file. Nothing was started. Try again."), stopped, progress)
    }

    /** The finished timelapses. Empty when the printer makes none. */
    fun videos(): List<Video> = result(locate(), "/server/files/directory?path=timelapse", 400)?.get("files").list().map { it.fields() }.mapNotNull { file ->
        val name = file["filename"].text()?.takeIf { it.endsWith(".mp4") && '/' !in it } ?: return@mapNotNull null
        Video(name, file["size"].number()?.toLong()?.takeIf { it > 0 } ?: return@mapNotNull null, file["modified"].number() ?: return@mapNotNull null)
    }
    fun fetch(video: Video, to: File, stopped: () -> Boolean, progress: (Int) -> Unit) =
        download("/server/files/timelapse/" + encode(video.file), video.size, to, PrinterProblem("The connection was interrupted while Footsy loaded the video. Try again."), stopped, progress)

    /**
     * Whether the printer takes the pictures that a file with a timelapse asks for. Refuses when it would also park the
     * head for each of them: that is a pause and a trip to the edge of the machine at every layer.
     */
    fun timelapse(): Boolean {
        val status = query(locate(), listOf(FRAMES, "gcode_macro HYPERLAPSE"))
        val macro = status[FRAMES].fields()
        val parks = macro["park"].fields()["enable"]?.takeIf { it.isJsonPrimitive }?.asString
            ?: throw PrinterProblem("This printer has no timelapse. Turn Timelapse off in Footsy and slice again.")
        if (parks != "false") throw PrinterProblem("The printer is set to park its head for every timelapse picture. Footsy doesn’t start prints with that. " +
            "Turn “Park Toolhead” off in Fluidd’s timelapse settings, or turn Timelapse off in Footsy and slice again.")
        return macro["enable"].flag() && !status["gcode_macro HYPERLAPSE"].fields()["run"].flag()
    }

    private fun download(path: String, size: Long, to: File, broken: PrinterProblem, stopped: () -> Boolean, progress: (Int) -> Unit) {
        val link = try { connect(locate(), path) { setRequestProperty("Accept-Encoding", "identity") } } catch (_: IOException) { throw broken }
        try {
            if (link.responseCode != 200) throw FileGone("The printer did not hand over this file.")
            var done = 0L
            var shown = -1
            link.inputStream.use { input -> to.outputStream().use { out ->
                val buffer = ByteArray(65536)
                while (done <= size && !stopped()) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    done += n
                    val now = (done * 100 / size.coerceAtLeast(1)).toInt()
                    if (now != shown) { shown = now; progress(now) }
                }
            } }
            if (done != size) throw broken
        } catch (e: PrinterProblem) { throw e } catch (_: IOException) { throw broken } finally { link.disconnect() }
    }

    /** Refuses unless the printer says that it is ready and idle. Anything unknown counts as not ready. */
    fun requireIdle() {
        val status = query(locate(), listOf("webhooks", "print_stats", "idle_timeout"))
        fun state(name: String) = status[name].fields()["state"].text()
        if (state("webhooks") != "ready") throw PrinterProblem("The printer is not ready. Check its screen for a message.")
        when (state("print_stats")) {
            "standby", "complete", "cancelled", "error" -> Unit
            "printing" -> throw PrinterProblem("The printer is printing. Wait until it is finished.")
            "paused" -> throw PrinterProblem("A print is paused. Finish or cancel it on the printer first.")
            else -> throw PrinterProblem("The printer did not say whether it is free.")
        }
        if (state("idle_timeout") !in setOf("Idle", "Ready")) throw PrinterProblem("The printer is busy with something else. Wait until it is finished.")
    }

    /**
     * Uploads one sliced file and never starts it. [sha] belongs to the bytes that passed the safety check.
     * The printer compares it with what arrived and refuses anything else.
     */
    fun upload(name: String, gcode: File, sha: String, progress: (Int) -> Unit = {}): Sent {
        require(NAME.matches(name) && Regex("[0-9a-f]{64}").matches(sha))
        requireIdle()
        val base = locate()
        val size = gcode.length()
        val mark = "footsy-" + java.util.UUID.randomUUID()
        val head = (listOf("root" to "gcodes", "print" to "false", "checksum" to sha).joinToString("") { (key, value) ->
            "--$mark\r\nContent-Disposition: form-data; name=\"$key\"\r\n\r\n$value\r\n" } +
            "--$mark\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$name\"\r\n" +
            "Content-Type: application/octet-stream\r\n\r\n").toByteArray()
        val tail = "\r\n--$mark--\r\n".toByteArray()
        val link = connect(base, UPLOAD) {
            post("multipart/form-data; boundary=$mark", head.size + size + tail.size)
            readTimeout = 180_000 // The printer reads the whole file before it answers.
        }
        val answer = try {
            try {
                link.outputStream.use { out ->
                    out.write(head)
                    gcode.inputStream().use { input ->
                        val buffer = ByteArray(65536)
                        var sent = 0L
                        var shown = -1
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            sent += n
                            val now = (sent * 100 / size.coerceAtLeast(1)).toInt()
                            if (now != shown) { shown = now; progress(now) }
                        }
                    }
                    out.write(tail)
                }
                link.responseCode
            } catch (_: IOException) { throw PrinterProblem("The upload was interrupted. Nothing was started. Try again.") }
            if (link.responseCode == 422) throw PrinterProblem("The file was damaged on the way, so the printer refused it. Try again.")
            if (link.responseCode == 413) throw PrinterProblem("The printer says this file is too large.")
            link.answer(200, 201)
        } catch (e: PrinterProblem) { throw e } catch (_: IOException) {
            throw PrinterProblem("The connection was interrupted after the upload. Nothing was started. Try again.")
        } finally { link.disconnect() }
        // Moonraker answers this one without the usual "result" around it.
        val body = answer["result"].fields().takeIf { it.has("item") } ?: answer
        if (body["print_started"].flag() || body["print_queued"].flag())
            throw StartUnclear("The printer reports that it started or queued this file, although Footsy did not ask for it. Look at the printer now.")
        val item = body["item"].fields()
        val sent = Sent(item["path"].text().orEmpty(), item["size"].number()?.toLong() ?: -1, item["modified"].number() ?: 0.0)
        if (sent.name != name || sent.size != size) throw PrinterProblem("The printer did not confirm the upload. Nothing was started. Try again.")
        return sent
    }

    /** Refuses when the uploaded file is gone or is not the same any more. */
    fun requireSame(sent: Sent) {
        val now = result(locate(), METADATA + encode(sent.name), 404)
            ?: throw FileGone("The file is no longer on the printer. Send it again.")
        if (now["size"].number()?.toLong() != sent.size || kotlin.math.abs((now["modified"].number() ?: 0.0) - sent.modified) > 1)
            throw FileGone("The file on the printer has changed. Send it again.")
    }

    /** Starts the uploaded file. Only the connection is tried again, the command itself is sent at most once: a lost answer is reported and never repeated. [timelapse] belongs to a file that asks for pictures. */
    fun start(sent: Sent, timelapse: Boolean = false) {
        requireSame(sent)
        if (timelapse) timelapse()
        requireIdle()
        val base = locate()
        // Klipper keeps a changed speed and flow after a print. A new one starts as it was sliced.
        val old = progress(query(base, listOf("gcode_move")))
        for ((now, line, what) in listOf(Triple(old.speed, "M220 S100", "speed"), Triple(old.flow, "M221 S100", "flow")))
            if ((now ?: 100) != 100) try { script(line, "") } catch (_: PrinterProblem) {
                throw PrinterProblem("The printer is still set to another $what and did not change it back to 100%. Nothing was started. Try again.")
            }
        command(base, START, JsonObject().apply { addProperty("filename", sent.name) }.toString(), "The printer refused to start.", UNCLEAR)
    }

    /**
     * Pauses, resumes or cancels the print of [file]. Refuses when the printer meanwhile does something else, so an old
     * screen can never stop another print. The answer comes when the printer’s macro has finished.
     */
    fun order(order: Order, file: String) {
        fun now() = progress(query(locate(), listOf("webhooks", "print_stats", "idle_timeout")))
        val before = now()
        if (before.state !in order.from || before.file != file) throw PrinterProblem("The printer is doing something else now, so nothing was sent. Look at its status again.")
        try {
            command(locate(), order.path, "{}", "The printer refused.", "The printer did not confirm this. Look at the printer. Footsy did not send it twice.")
        } catch (e: StartUnclear) {
            // Slow macros can outlast the connection. What the printer reports counts.
            if (runCatching { now() }.getOrNull()?.state !in order.done) throw e
        }
    }

    /** The parts of the running print. */
    fun parts(): PrintParts = parts(query(locate(), listOf("webhooks", "print_stats", "exclude_object")))

    /**
     * Leaves out the rest of one part, with the command that Fluidd and the printer's own screen use. There is no way back.
     * The answer comes when the printer gets to it, which can take a while when it waits for a temperature.
     */
    fun skip(name: String, record: PrintParts.Record) {
        require(PrintParts.NAME.matches(name) && name in record.parts)
        requireSame(record.sent)
        parts().refusal(name, record)?.let { throw PrinterProblem("$it Nothing was sent.") }
        val done = { PrintParts.key(name) in parts().skipped }
        val unclear = "The printer did not confirm this yet. Look at the list of parts again in a moment."
        try { script("EXCLUDE_OBJECT NAME=" + PrintParts.key(name), unclear) } catch (e: StartUnclear) {
            if (!runCatching(done).getOrDefault(false)) throw e
            return
        }
        if (!done()) throw PrinterProblem(unclear)
    }

    /**
     * Sets the speed of the print of [file], as the printer's own screen does. Not while it is paused, because resuming
     * brings the old speed back, and not before the first layer, because the start sequence should run as it was written.
     */
    fun speed(percent: Int, file: String) {
        require(percent in SPEEDS)
        if (progress(printing(file, listOf("gcode_move"))).speed == null) no("The printer does not report its speed.")
        send("M220 S$percent", "speed") { progress(query(locate(), listOf("gcode_move"))).speed == percent }
    }

    /** Sets how much filament the print of [file] gets, in percent of the sliced amount. The same rules as for the speed. */
    fun flow(percent: Int, file: String) {
        require(percent in Limits.FLOW)
        if (progress(printing(file, listOf("gcode_move"))).flow == null) no("The printer does not report its flow.")
        send("M221 S$percent", "flow") { progress(query(locate(), listOf("gcode_move"))).flow == percent }
    }

    /**
     * Sets the target of the nozzle on [head], 1 to 4, or of the bed when [head] is null. It never waits for the temperature.
     * During the print of [file] only the tool in use can change, only within the limits of its filament and never to zero:
     * OpenCreator would push filament through a cold nozzle. Without a print, [file] is null and zero switches the heater off.
     */
    fun heat(head: Int?, celsius: Int, file: String?) {
        require(head == null || head in 1..HEADS.size)
        val heater = if (head == null) BED else HEADS[head - 1]
        val place = if (head == null) "the bed" else "this nozzle"
        val tool = if (file == null) { free(celsius == 0); head } else {
            val raw = printing(file, listOf("toolhead", CHANGER))
            val now = progress(raw).head ?: no("The printer does not say which tool it uses.")
            if (raw[CHANGER].fields()["busy"].flag()) no("The printer is changing tools. Try again in a moment.")
            if (head != null && head != now) no("The printer uses another tool now.")
            now
        }
        if (celsius != 0 || file != null) {
            val family = tool?.let { Limits.family(Limits.on(it, spools()))
                ?: no("Footsy knows safe temperatures for PLA and PETG only, and the printer does not report one of them on Tool $it. Use the printer’s screen.") }
            val range = when {
                head != null -> Limits.nozzle(family!!)
                else -> Limits.HOLD..Limits.bed(family ?: "PETG")
            }
            if (celsius !in range) no("Footsy sets $place to ${range.first} to ${range.last} °C${family?.let { " for $it" }.orEmpty()}.")
        }
        if (query(locate(), listOf(heater))[heater].fields()["target"].number() == null) no("The printer does not report $place.")
        send("SET_HEATER_TEMPERATURE HEATER=$heater TARGET=$celsius", "temperature") {
            query(locate(), listOf(heater))[heater].fields()["target"].number() == celsius.toDouble() }
    }

    /** Sets the part cooling fan. All other fans belong to OpenCreator, which runs them by temperature. */
    fun fan(percent: Int, file: String?) {
        require(percent in 0..100)
        if (file == null) free(percent == 0) else printing(file, emptyList())
        fun now() = progress(query(locate(), listOf(PART_FAN))).fan?.percent
        if (now() == null) no("The printer does not report this fan.")
        send("SET_FAN_SPEED FAN=${PART_FAN.substringAfter(' ')} SPEED=${percent / 100.0}", "fan speed") { now() == percent }
    }

    /**
     * Goes on with the print of [file] after the filament on [out], 1 to 4, ran out: with new filament there, or with the
     * tool [to]. Both are OpenCreator's own macros, the ones behind the buttons on the printer's screen. They heat, purge, change
     * the tool and go on by themselves. That can take longer than an answer may, so then the status counts.
     */
    fun refill(out: Int, to: Int?, file: String) {
        require(out in 1..HEADS.size && (to == null || to in 1..HEADS.size && to != out))
        fun now() = progress(query(locate(), listOf("webhooks", "print_stats") + HEADS + RUNOUT))
        val before = now()
        val wait = before.runout
        if (before.file != file || wait == null || wait.head != out) no("The printer doesn’t wait for filament in Tool $out any more.")
        if (wait.busy) no("The printer is busy with it. Wait a moment.")
        if (wait.celsius == null || wait.celsius !in PRINTS) no("The printer doesn’t say how hot this print was. Use the printer’s screen.")
        if (to == null) { if (!wait.refilled) no("The printer doesn’t feel filament in Tool $out yet. Push it in until it stops.") }
        else wait.refusal(to, spools(), about(file, false).material)?.let { no(it) }
        val macro = if (to == null) "_OC_RUNOUT_LOAD_CONTINUE" else "_OC_RUNOUT_SWITCH"
        // Klipper answers an unknown command as if all were well.
        if ("gcode_macro $macro" !in objects(locate())) no("This version of OpenCreator can’t do this from here. Use the printer’s screen.")
        val unclear = "The printer did not confirm this yet. Look at the printer. Footsy did not send it twice."
        val sure = try { script(if (to == null) macro else "$macro TO=${to - 1}", unclear); true } catch (_: StartUnclear) { false }
        repeat(5) {
            val after = runCatching { now() }.getOrNull()
            if (after != null && after.file == file && (after.state == PrinterStatus.State.PRINTING || !sure && after.runout?.busy == true)) return
            Thread.sleep(LOOK)
        }
        throw PrinterProblem(if (sure) "The printer did not continue the print. Look at its screen." else unclear)
    }

    private fun no(why: String): Nothing = throw PrinterProblem("$why Nothing was sent.")

    /** The status with [more] in it. Refuses unless [file] is being printed, past its start and not paused. */
    private fun printing(file: String, more: List<String>): JsonObject {
        val raw = query(locate(), listOf("webhooks", "print_stats") + more)
        val now = progress(raw)
        if (now.file != file) no("The printer is printing something else now.")
        if (now.state == PrinterStatus.State.PAUSED) no("Resume the print first. This can only be changed while the printer is printing.")
        if (now.state != PrinterStatus.State.PRINTING) no("The printer is not printing now.")
        if (!now.under) no("The first layer has not started yet. Try again in a moment.")
        return raw
    }

    /** Refuses while something prints. Switching [off] is fine when the printer is only busy, because heat should never have to wait. */
    private fun free(off: Boolean) {
        if (!off) return requireIdle()
        val state = progress(query(locate(), listOf("webhooks", "print_stats"))).state
        if (state == PrinterStatus.State.NOT_READY) no("The printer is not ready.")
        if (state == PrinterStatus.State.PRINTING || state == PrinterStatus.State.PAUSED) no("A print is running now.")
    }

    /** One line, sent once. When the answer is lost, [done] tells whether it arrived. */
    private fun send(line: String, what: String, done: () -> Boolean) {
        try { script(line, "The printer did not confirm the new $what. Look at it again in a moment. Footsy did not send it twice.") } catch (e: StartUnclear) {
            if (!runCatching(done).getOrDefault(false)) throw e
        }
    }

    /** Switches the chamber light. Nothing else hangs on it, so this also works between prints. */
    fun light(on: Boolean) {
        fun now() = progress(query(locate(), listOf(LIGHT))).light
        if (now() == null) throw PrinterProblem("The printer does not report a chamber light. Nothing was sent.")
        // Without SYNC=0 Klipper would count this as a move and stay awake for it.
        try { script("SET_LED LED=chamber_led WHITE=${if (on) 1 else 0} SYNC=0", "The printer did not confirm this yet. While it heats up or gets ready, it switches the light later.") } catch (e: StartUnclear) {
            if (runCatching { now() }.getOrNull() != on) throw e
        }
    }

    /** Whether the printer wipes the nozzle on a pad after each purge. Null when this version of OpenCreator can't. */
    fun wipes(): Boolean? = query(locate(), listOf(WIPE))[WIPE].fields()["value"].number()?.let { it > 0 }

    /**
     * Turns OpenCreator's own wipe after each purge on or off, for all prints from now on. It moves nothing by itself. Turning it on
     * needs an idle printer. Turning it off works at any time, because a pad that came loose should never have to wait.
     * OpenCreator refuses to turn it on when the saved place of the pad is out of reach, and its reason is passed on.
     */
    fun wipe(on: Boolean) {
        if (wipes() == null) no("This version of OpenCreator can’t wipe after a purge. Update OpenCreator first.")
        if (on) requireIdle()
        val unclear = "The printer did not confirm this yet. Look at it again in a moment. Footsy did not send it twice."
        try { script("SET_PIN PIN=purge_wipe VALUE=${if (on) 1 else 0}", unclear) } catch (e: StartUnclear) {
            if (runCatching { wipes() }.getOrNull() != on) throw e
            return
        }
        if (wipes() != on) throw PrinterProblem("The printer did not change this. Look at its screen for a message.")
    }

    /** Sends one of the few lines of G-code in this class. */
    private fun script(line: String, unclear: String) =
        command(locate(), SCRIPT, JsonObject().apply { addProperty("script", line) }.toString(), "The printer refused.", unclear)

    /** The first camera that is switched on. Null when the printer lists none. */
    fun camera(): Camera? = camera(result(locate(), CAMERAS)["webcams"].list().map { it.fields() }, host)

    /** One picture from the camera. */
    fun still(camera: Camera): ByteArray {
        for (address in camera.next(camera.stills)) media(address) { link ->
            if (link.contentType.orEmpty().startsWith("image/")) return link.inputStream.use { it.limited(PICTURE) }.also { camera.good = address }
        }
        throw PrinterProblem("The camera did not answer.")
    }

    /** Pictures as they come, until [frame] returns false. False when the camera has no stream that Footsy can read. */
    fun stream(camera: Camera, frame: (ByteArray) -> Boolean): Boolean {
        for (address in camera.next(camera.streams)) media(address) { link ->
            if (!link.contentType.orEmpty().startsWith("multipart/")) return@media
            val input = link.inputStream.buffered(1 shl 16)
            while (true) {
                val size = part(input)
                if (size !in 1..PICTURE) return@media
                val bytes = ByteArray(size)
                var at = 0
                while (at < size) { val n = input.read(bytes, at, size - at); if (n < 0) return true; at += n }
                camera.good = address
                if (!frame(bytes)) return true
            }
        }
        return false
    }

    /** Runs [read] on an answer from a camera address. An address that does not answer is passed over. */
    private inline fun media(address: String, read: (HttpURLConnection) -> Unit) {
        try {
            val url = URL(address)
            val link = open(locate(url.host), url.file, if (url.port < 0) 80 else url.port)
            link.setRequestProperty("Accept-Encoding", "identity") // Compressed video would arrive in bursts.
            try { if (link.responseCode == 200) read(link) } finally { link.disconnect() }
        } catch (_: IOException) { }
    }

    /** What the Creator 5 AI plugin on this printer says. Null when it is not there. Only ever reads its status. */
    fun ai(): AiStatus? {
        val link = open(locate(), "/api/status", AI_PORT)
        return try {
            if (link.responseCode != 200) null else ai(JsonParser.parseString(link.inputStream.use { it.limited() }.decodeToString()).fields())
        } catch (_: IOException) { null } catch (_: com.google.gson.JsonParseException) { null } finally { link.disconnect() }
    }
    val aiPage get() = "http://$host:$AI_PORT/"

    /** Sends one command. Only the connection is tried again. A lost answer is reported and never repeated. */
    private fun command(base: InetAddress, path: String, text: String, refused: String, unclear: String) {
        val body = text.toByteArray()
        // A body of fixed length keeps Android from silently repeating the request.
        val link = try { connect(base, path) { post("application/json", body.size.toLong()); readTimeout = 60_000 } } catch (_: IOException) {
            throw PrinterProblem("The printer at $address did not answer.")
        }
        try {
            val out = try { link.outputStream } catch (_: IOException) {
                throw PrinterProblem("The printer at $address did not answer.")
            }
            out.use { it.write(body) }
            val code = link.responseCode
            if (code in 400..499) {
                val why = runCatching { JsonParser.parseString(link.errorStream.use { it.limited() }.decodeToString()).asJsonObject["error"].fields()["message"].text() }.getOrNull()
                throw PrinterProblem("$refused " + why.orEmpty().filter { !it.isISOControl() }.take(200))
            }
            if (code != 200) throw StartUnclear(unclear)
        } catch (e: PrinterProblem) { throw e } catch (_: IOException) { throw StartUnclear(unclear) } finally { link.disconnect() }
    }

    private fun query(base: InetAddress, objects: List<String>) = result(base, QUERY + objects.joinToString("&", transform = ::encode))["status"].fields()

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    /** Plain HTTP is only acceptable on a private network or VPN, so refuse every public address. */
    private fun locate(host: String = this.host): InetAddress {
        val found = try { InetAddress.getAllByName(host) } catch (_: IOException) {
            throw PrinterProblem("Couldn’t find $host. Check the address and that your phone is on the same network as the printer.")
        }
        if (!found.all(::isPrivate)) throw PrinterProblem("Footsy only connects to a printer on your own network. $host is a public address.")
        return found.firstOrNull { it !is Inet6Address } ?: found.first()
    }

    /**
     * Opens the connection and tries again when the printer does not pick up, because a single lost packet is enough for
     * that. A request only counts once its body or its whole head has arrived, and nothing of a body is written here.
     */
    private fun connect(base: InetAddress, path: String, prepare: HttpURLConnection.() -> Unit = {}): HttpURLConnection {
        var left = TRIES
        while (true) {
            val link = open(base, path)
            try {
                link.prepare()
                link.connect()
                return link
            } catch (e: IOException) {
                link.disconnect()
                if (--left == 0) throw e
                Thread.sleep(300)
            }
        }
    }

    private fun open(base: InetAddress, path: String, port: Int = this.port): HttpURLConnection {
        val name = base.hostAddress!!.let { if (base is Inet6Address) "[$it]" else it }
        return (URL("http://$name:$port$path").openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 3000
            readTimeout = 6000
            setRequestProperty("Connection", "close")
        }
    }

    private fun HttpURLConnection.post(type: String, size: Long) {
        requestMethod = "POST"
        doOutput = true
        setRequestProperty("Content-Type", type)
        setFixedLengthStreamingMode(size)
    }

    private fun java.io.InputStream.limited(most: Int = LIMIT): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16384)
        while (true) {
            val n = read(buffer)
            if (n < 0) return out.toByteArray()
            out.write(buffer, 0, n)
            if (out.size() > most) throw PrinterProblem("The answer from $address was too large to be a printer status.")
        }
    }

    private fun HttpURLConnection.answer(vararg good: Int, most: Int = LIMIT): JsonObject {
        val code = responseCode
        if (code == 401 || code == 403) throw PrinterProblem("The printer refused to answer this phone. Add your home network to trusted clients in OpenCreator.")
        if (code !in good) throw PrinterProblem("The printer answered with error $code.")
        val bytes = inputStream.use { it.limited(most) }
        return runCatching { JsonParser.parseString(bytes.decodeToString()).asJsonObject }.getOrNull()
            ?: throw PrinterProblem("Something answered at $address, but it was not OpenCreator.")
    }

    private fun result(base: InetAddress, path: String): JsonObject = result(base, path, 0)!!

    /** Null when the printer answers with [missing]. */
    private fun result(base: InetAddress, path: String, missing: Int, most: Int = LIMIT): JsonObject? {
        fun silent() = PrinterProblem("The printer at $address did not answer. Check that it is on and that your phone is on the same network.")
        val link = try { connect(base, path) } catch (_: IOException) { throw silent() }
        try {
            val code = try { link.responseCode } catch (_: IOException) { throw silent() }
            if (code == missing) return null
            return link.answer(200, most = most)["result"]?.takeIf { it.isJsonObject }?.asJsonObject
                ?: throw PrinterProblem("Something answered at $address, but it was not OpenCreator.")
        } catch (e: PrinterProblem) { throw e } catch (_: IOException) {
            throw PrinterProblem("The connection to the printer was interrupted. Try again.")
        } finally { link.disconnect() }
    }

    companion object {
        private const val OBJECTS = "/printer/objects/list"
        private const val QUERY = "/printer/objects/query?"
        private const val METADATA = "/server/files/metadata?filename="
        private const val FILES = "/server/files/gcodes/"
        private const val HISTORY = "/server/history/list?limit=50&order=desc"
        private const val HISTORY_SIZE = 4 shl 20
        private const val UPLOAD = "/server/files/upload"
        private const val START = "/printer/print/start"
        private const val SCRIPT = "/printer/gcode/script"
        /** The name in OpenCreator's configuration. */
        private const val LIGHT = "led chamber_led"
        private const val BED = "heater_bed"
        /** A setting that OpenCreator keeps. It looks like an output, but no wire hangs on it. */
        private const val WIPE = "output_pin purge_wipe"
        private val HEADS = listOf("extruder", "extruder1", "extruder2", "extruder3")
        private const val FRAMES = "gcode_macro " + Extras.FRAME
        private const val CHANGER = "creator5_toolchanger"
        /** What a runout leaves behind: how the print was paused, which tool it was and what the filament switches feel. */
        private val RUNOUT = listOf("pause_resume", "idle_timeout", "gcode_macro RESUME", "gcode_macro C5_FILAMENT_RUNOUT", CHANGER) +
            (0..3).map { "filament_switch_sensor extruder${it}_tool_start" } + "filament_switch_sensor extruder_tool_start"
        /** The limits of OpenCreator's own loading macros. */
        private val PRINTS = 150..320
        /** Milliseconds between two looks after an order. */
        internal var LOOK = 1000L
        private const val PART_FAN = "fan_generic fanM106"
        /** Names as on the printer's screen, but with toolheads counted from 1. The chamber fans exist on the Pro only. */
        private val FANS = linkedMapOf(PART_FAN to "Part cooling", "fan_generic heat_ctl_fan" to "Heat control", "fan_generic pcb_fan" to "Mainboard",
            "fan_generic chamber_fan" to "Chamber exhaust", "fan_generic chamber_loop_fan" to "Chamber recirculation", "fan_generic chamber_cool_fan" to "Chamber cooling",
            "heater_fan heat_fan" to "Heatbreak 1", "heater_fan heat_fan1" to "Heatbreak 2", "heater_fan heat_fan2" to "Heatbreak 3", "heater_fan heat_fan3" to "Heatbreak 4")
        /** Speeds to choose from, in percent. The upper end stays moderate: Klipper would accept anything. */
        val SPEEDS = listOf(50, 75, 100, 110, 125, 150)
        private const val CAMERAS = "/server/webcams/list"
        private const val AI_PORT = 7180
        private const val LIMIT = 1 shl 20
        private const val PICTURE = 8 shl 20
        private const val TRIES = 3
        private val NAME = Regex("Footsy-[A-Za-z0-9_-]{1,80}\\.gcode")
        private const val UNCLEAR = "The printer did not confirm the start, so the print may be running. Look at the printer. Footsy will not send the start again."

        internal fun isPrivate(a: InetAddress): Boolean {
            val b = a.address
            fun at(i: Int) = b[i].toInt() and 255
            return a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress ||
                (b.size == 4 && at(0) == 100 && at(1) in 64..127) || // Carrier range that private VPNs use.
                (b.size == 16 && at(0) and 0xFE == 0xFC)
        }

        /** Relative addresses belong to the printer’s web page. OpenCreator’s own camera server is the last resort. */
        internal fun camera(list: List<JsonObject>, host: String): Camera? {
            val found = list.firstOrNull { it["enabled"]?.takeIf { v -> v.isJsonPrimitive }?.asString != "false" } ?: return null
            fun addresses(key: String, action: String): List<String> {
                val raw = found[key].text().orEmpty().trim()
                val own = when {
                    raw.startsWith("/") && !raw.startsWith("//") -> "http://$host$raw"
                    raw.startsWith("http://") -> raw.replace(Regex("^http://(localhost|127\\.0\\.0\\.1)(?=[:/]|$)"), "http://$host")
                    else -> null
                }
                return listOfNotNull(own, "http://$host:8080/?action=$action").distinct()
            }
            return Camera(addresses("stream_url", "stream"), addresses("snapshot_url", "snapshot"), found["flip_horizontal"].flag(),
                found["flip_vertical"].flag(), found["rotation"].number()?.toInt()?.takeIf { it in setOf(90, 180, 270) } ?: 0)
        }

        internal fun history(o: JsonObject): List<PastPrint> = o["jobs"].list().map { it.fields() }.mapNotNull { job ->
            val file = job["filename"].text()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val about = job["metadata"].fields()
            val size = about["size"].number()?.toLong()
            val modified = about["modified"].number()
            val weights = about["filament_weights"].list().map { it.number() ?: 0.0 }
            val colors = about["filament_colors"].list().map { color(it.text()) }
            PastPrint(job["job_id"].text().orEmpty(), file, when (job["status"].text()) {
                "in_progress" -> PastPrint.Result.RUNNING
                "completed" -> PastPrint.Result.FINISHED
                "cancelled" -> PastPrint.Result.CANCELED
                else -> PastPrint.Result.FAILED
            }, job["start_time"].number() ?: 0.0, job["print_duration"].number() ?: 0.0,
                if (job["exists"].flag() && size != null && modified != null) Sent(file, size, modified) else null,
                about["estimated_time"].number()?.takeIf { it > 0 }, about["filament_weight_total"].number()?.takeIf { it > 0 },
                about["filament_type"].text().orEmpty().split(';').map { it.trim().trim('"') }.filter { it.isNotEmpty() }.distinct().joinToString(", ").take(40),
                // Mixed colors have a place in this list too, but no filament of their own.
                (if (weights.size == colors.size) colors.filterIndexed { i, _ -> weights[i] > 0 } else colors.take(4)).filterNotNull(),
                about["thumbnails"].list().map { it.fields() }.filter { (it["size"].number() ?: 0.0) in 1.0..LIMIT.toDouble() }
                    .maxByOrNull { it["width"].number() ?: 0.0 }?.get("relative_path").text())
        }

        internal fun ai(o: JsonObject): AiStatus? {
            if (!o.has("labels") || !o.has("printing")) return null
            val labels = o["labels"].list().map { it.fields() }
            return AiStatus(o["printing"].flag(), o["raised"].flag(), (o["hits"].number() ?: 0.0) > 0,
                labels.filter { it["alert"].flag() }.ifEmpty { labels }.mapNotNull { it["score"].number() }.maxOrNull()?.coerceIn(0.0, 1.0),
                o["warn_at"].number()?.coerceIn(0.0, 1.0) ?: .6, o["pause"].flag(), o["error"].text().orEmpty().filter { !it.isISOControl() }.take(200))
        }

        /** Reads the header of the next picture in a stream and returns its size, or -1. */
        private fun part(input: java.io.InputStream): Int {
            var size = -1
            repeat(60) {
                val line = StringBuilder()
                while (true) {
                    val c = input.read()
                    if (c < 0 || line.length > 400) return -1
                    if (c == 10) break
                    if (c != 13) line.append(c.toChar())
                }
                if (line.isEmpty()) { if (size >= 0) return size }
                else if (line.startsWith("Content-Length:", true)) size = line.substring(15).trim().toIntOrNull() ?: return -1
            }
            return -1
        }

        internal fun progress(status: JsonObject): PrinterStatus {
            val hooks = status["webhooks"].fields()
            val stats = status["print_stats"].fields()
            val info = stats["info"].fields()
            fun heat(name: String, head: Int) = status[name].fields().let { h ->
                val now = h["temperature"].number() ?: return@let null
                PrinterStatus.Heat(now, h["target"].number() ?: 0.0, head)
            }
            fun factor(name: String) = status["gcode_move"].fields()[name].number()?.takeIf { it in .01..100.0 }?.let { Math.round(it * 100).toInt() }
            val ready = hooks["state"].text() == "ready"
            val state = if (!ready) PrinterStatus.State.NOT_READY else when (stats["state"].text()) {
                "printing" -> PrinterStatus.State.PRINTING
                "paused" -> PrinterStatus.State.PAUSED
                "complete" -> PrinterStatus.State.FINISHED
                "cancelled" -> PrinterStatus.State.CANCELED
                "error" -> PrinterStatus.State.FAILED
                "standby" -> PrinterStatus.State.IDLE
                else -> PrinterStatus.State.NOT_READY
            }
            val done = status["display_status"].fields()["progress"].number()?.takeIf { it > 0 }
                ?: status["virtual_sdcard"].fields()["progress"].number() ?: 0.0
            return PrinterStatus(state, stats["filename"].text().orEmpty(), done.coerceIn(0.0, 1.0),
                stats["print_duration"].number() ?: 0.0, info["current_layer"].number()?.toInt(), info["total_layer"].number()?.toInt()?.takeIf { it > 0 },
                HEADS.mapIndexedNotNull { i, name -> heat(name, i + 1) }, heat(BED, 0),
                ((if (ready) stats["message"] else hooks["state_message"]).text().orEmpty()).lineSequence().firstOrNull().orEmpty()
                    .filter { !it.isISOControl() }.take(200),
                factor("speed_factor"),
                status[LIGHT].fields()["color_data"].list().firstOrNull().list().map { it.number() }.takeIf { it.size == 4 && null !in it }?.any { it!! > 0 },
                factor("extrude_factor"), HEADS.indexOf(status["toolhead"].fields()["extruder"].text()).takeIf { it >= 0 }?.plus(1),
                FANS.mapNotNull { (key, name) -> status[key].fields().let { fan -> fan["speed"].number()?.let {
                    PrinterStatus.Fan(name, Math.round(it.coerceIn(0.0, 1.0) * 100).toInt(), fan["rpm"].number()?.let { r -> Math.round(r).toInt() }, key == PART_FAN) } } },
                if (state == PrinterStatus.State.PAUSED) runout(status) else null)
        }

        /** OpenCreator pauses with the reason "runout" and then parks the tool. The macro that asks what to do keeps the details. */
        private fun runout(status: JsonObject): Runout? {
            // Without this a tool change on the way to another spool looks like a pause, with the reason of an older one.
            if (!status["pause_resume"].fields()["is_paused"].flag()) return null
            val pause = status["gcode_macro RESUME"].fields()["state"].fields()
            if (pause["reason"].text() != "runout") return null
            val tool = pause["tool"].number()?.toInt()?.takeIf { it in HEADS.indices } ?: return null
            val asks = status["gcode_macro C5_FILAMENT_RUNOUT"].fields().takeIf { it["tool"].number()?.toInt() == tool }
            val changer = status[CHANGER].fields()
            val temps = pause["temps"].list().map { it.number() ?: 0.0 }
            // Before a switch the other nozzle heats up, and nothing moves meanwhile.
            val heating = HEADS.withIndex().any { (i, name) -> status[name].fields().let { h ->
                val target = h["target"].number() ?: 0.0
                target > (temps.getOrNull(i) ?: 0.0) + 1 && (h["temperature"].number() ?: 0.0) < target - 2 } }
            val busy = asks == null || heating || changer["busy"].flag() || status["idle_timeout"].fields()["state"].text() == "Printing"
            // Somebody took the tool off. Resuming then fails with an explanation from the printer.
            if (!busy && asks?.get("docked").number() != 1.0 && changer["active_tool"].number()?.toInt() != tool) return null
            return Runout(tool + 1, asks?.get("temp").number()?.takeIf { it > 0 }?.let { Math.round(it).toInt() }, busy, HEADS.indices.filter { i ->
                listOfNotNull("extruder$i", "extruder".takeIf { i == 0 }).any { status["filament_switch_sensor ${it}_tool_start"].fields()["filament_detected"].flag() } }.map { it + 1 }.toSet())
        }

        internal fun parts(status: JsonObject): PrintParts {
            val now = progress(status)
            val all = status["exclude_object"].fields()
            fun point(e: JsonElement?) = e.list().map { it.number() }.let { p ->
                if (p.size == 2 && p.all { it != null && it in -1000.0..1000.0 }) p[0]!!.toFloat() to p[1]!!.toFloat() else null }
            val list = all["objects"].list().map { it.fields() }.mapNotNull { o ->
                val name = o["name"].text()?.takeIf(PrintParts.NAME::matches) ?: return@mapNotNull null
                val outline = o["polygon"].list().take(2000).mapNotNull(::point)
                val center = point(o["center"]) ?: if (outline.isEmpty()) return@mapNotNull null
                    else outline.map { it.first }.average().toFloat() to outline.map { it.second }.average().toFloat()
                PrintParts.Part(PrintParts.key(name), center, outline)
            }
            return PrintParts(now.state, now.file, now.layer ?: 0, list,
                all["excluded_objects"].list().mapNotNull { it.text() }.map(PrintParts::key).toSet(), all["current_object"].text()?.let(PrintParts::key))
        }

        /** Tool numbers come from the lane map, because that decides which spool T0 to T3 print with. */
        internal fun parse(status: JsonObject): Map<Int, Spool> {
            val found = sortedMapOf<Int, Spool>()
            for ((name, raw) in status.entrySet()) {
                val lane = raw.fields()
                val filled = listOf("prep", "load", "tool_loaded").any { lane[it]?.takeIf { v -> v.isJsonPrimitive }?.asString == "true" }
                if (!filled) continue
                val map = lane["map"].list().mapNotNull { it.text() }.flatMap { it.split(',') }.mapNotNull {
                    Regex("T([0-3])").matchEntire(it.trim())?.groupValues?.get(1)?.toInt() }
                // Without a filament changer, OpenCreator names each lane after its toolhead.
                val head = Regex(".* extruder([0-3])").matchEntire(name)?.groupValues?.get(1)?.toInt()
                val tools = map.ifEmpty { listOfNotNull(head) }
                val spool = Spool(color(lane["color"].text()), plain(lane["material"]), plain(lane["spool_vendor"]), head = head?.plus(1))
                for (tool in tools) found.putIfAbsent(tool + 1, spool)
            }
            return found
        }

        private fun plain(raw: JsonElement?) = raw.text().orEmpty().filter { it.isLetterOrDigit() || it in " +-/." }.trim().take(24)

        internal fun color(raw: String?): String? {
            val digits = raw.orEmpty().trim().removePrefix("#").removePrefix("0x").removePrefix("0X")
            return if (Regex("[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?").matches(digits)) "#" + digits.take(6).uppercase(Locale.ROOT) else null
        }

        private fun JsonElement?.fields() = this?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
        private fun JsonElement?.list(): List<JsonElement> = when {
            this == null || isJsonNull -> emptyList()
            isJsonArray -> asJsonArray.toList()
            else -> listOf(this)
        }
        private fun JsonElement?.flag() = this?.takeIf { it.isJsonPrimitive }?.asString == "true"
        private fun JsonElement?.number() = this?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble
        private fun JsonElement?.text() = this?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        private fun JsonArray?.orEmpty(): Iterable<JsonElement> = this ?: emptyList()
    }
}
