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
                          val profile: String? = null) {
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
}

/** A problem the user can act on. */
internal open class PrinterProblem(message: String) : IOException(message)

/** The start command went out, but no clear answer came back. The print may be running, so never send it again. */
internal class StartUnclear(message: String) : PrinterProblem(message)

/** The uploaded file is not on the printer any more, or is a different one. */
internal class FileGone(message: String) : PrinterProblem(message)

/** A file on the printer, as the printer described it right after the upload. */
internal data class Sent(val name: String, val size: Long, val modified: Double)

/**
 * The only connection to the printer, OpenCreator through Moonraker. It reads status, uploads a checked file
 * without starting it, and starts exactly that file as a separate step. It sends no G-code, and it has no way
 * to heat, move, configure or delete anything.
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
        val names = result(base, OBJECTS)["objects"]?.takeIf { it.isJsonArray }?.asJsonArray.orEmpty().mapNotNull { it.text() }.toSet()
        if ("AFC" !in names) throw PrinterProblem("The printer answered but did not report its spools. Check that it runs OpenCreator and has finished starting.")
        val lanes = query(base, listOf("AFC"))["AFC"].fields()["lanes"].list().mapNotNull { it.text() }
            .mapNotNull { lane -> listOf("AFC_lane $lane", "AFC_stepper $lane").firstOrNull { it in names } }.take(16)
        if (lanes.isEmpty()) return emptyMap()
        return parse(query(base, lanes))
    }

    /** What the printer is doing right now. */
    fun status(): PrinterStatus = progress(query(locate(), listOf("webhooks", "print_stats", "display_status", "virtual_sdcard",
        "heater_bed", "extruder", "extruder1", "extruder2", "extruder3")))

    /** The time estimate and picture of a file that the printer is working on. */
    fun about(file: String): PrintFile {
        val base = locate()
        val data = result(base, METADATA + encode(file), 404) ?: return PrintFile(file, null, null)
        val path = data["thumbnails"].list().map { it.fields() }.filter { (it["size"].number() ?: 0.0) in 1.0..LIMIT.toDouble() }
            .maxByOrNull { it["width"].number() ?: 0.0 }?.get("relative_path").text()
        val folder = file.substringBeforeLast('/', "")
        val picture = path?.takeIf { p -> p.split('/').none { it.isEmpty() || it == ".." } }?.let { p ->
            runCatching {
                val link = open(base, FILES + (if (folder.isEmpty()) p else "$folder/$p").split('/').joinToString("/", transform = ::encode))
                try { if (link.responseCode == 200) link.inputStream.use { it.limited() } else null } finally { link.disconnect() }
            }.getOrNull()
        }
        return PrintFile(file, data["estimated_time"].number()?.takeIf { it > 0 }, picture)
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

    /** Starts the uploaded file. Only the connection is tried again, the command itself is sent at most once: a lost answer is reported and never repeated. */
    fun start(sent: Sent) {
        requireSame(sent)
        requireIdle()
        val base = locate()
        val body = JsonObject().apply { addProperty("filename", sent.name) }.toString().toByteArray()
        // A body of fixed length keeps Android from silently repeating the request.
        val link = try { connect(base, START) { post("application/json", body.size.toLong()); readTimeout = 60_000 } } catch (_: IOException) {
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
                throw PrinterProblem("The printer refused to start. " + why.orEmpty().filter { !it.isISOControl() }.take(200))
            }
            if (code != 200) throw StartUnclear(UNCLEAR)
        } catch (e: PrinterProblem) { throw e } catch (_: IOException) { throw StartUnclear(UNCLEAR) } finally { link.disconnect() }
    }

    private fun query(base: InetAddress, objects: List<String>) = result(base, QUERY + objects.joinToString("&", transform = ::encode))["status"].fields()

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    /** Plain HTTP is only acceptable on a private network or VPN, so refuse every public address. */
    private fun locate(): InetAddress {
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

    private fun open(base: InetAddress, path: String): HttpURLConnection {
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

    private fun java.io.InputStream.limited(): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16384)
        while (true) {
            val n = read(buffer)
            if (n < 0) return out.toByteArray()
            out.write(buffer, 0, n)
            if (out.size() > LIMIT) throw PrinterProblem("The answer from $address was too large to be a printer status.")
        }
    }

    private fun HttpURLConnection.answer(vararg good: Int): JsonObject {
        val code = responseCode
        if (code == 401 || code == 403) throw PrinterProblem("The printer refused to answer this phone. Add your home network to trusted clients in OpenCreator.")
        if (code !in good) throw PrinterProblem("The printer answered with error $code.")
        val bytes = inputStream.use { it.limited() }
        return runCatching { JsonParser.parseString(bytes.decodeToString()).asJsonObject }.getOrNull()
            ?: throw PrinterProblem("Something answered at $address, but it was not OpenCreator.")
    }

    private fun result(base: InetAddress, path: String): JsonObject = result(base, path, 0)!!

    /** Null when the printer answers with [missing]. */
    private fun result(base: InetAddress, path: String, missing: Int): JsonObject? {
        fun silent() = PrinterProblem("The printer at $address did not answer. Check that it is on and that your phone is on the same network.")
        val link = try { connect(base, path) } catch (_: IOException) { throw silent() }
        try {
            val code = try { link.responseCode } catch (_: IOException) { throw silent() }
            if (code == missing) return null
            return link.answer(200)["result"]?.takeIf { it.isJsonObject }?.asJsonObject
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
        private const val UPLOAD = "/server/files/upload"
        private const val START = "/printer/print/start"
        private const val LIMIT = 1 shl 20
        private const val TRIES = 3
        private val NAME = Regex("Footsy-[A-Za-z0-9-]{1,60}\\.gcode")
        private const val UNCLEAR = "The printer did not confirm the start, so the print may be running. Look at the printer. Footsy will not send the start again."

        internal fun isPrivate(a: InetAddress): Boolean {
            val b = a.address
            fun at(i: Int) = b[i].toInt() and 255
            return a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress ||
                (b.size == 4 && at(0) == 100 && at(1) in 64..127) || // Carrier range that private VPNs use.
                (b.size == 16 && at(0) and 0xFE == 0xFC)
        }

        internal fun progress(status: JsonObject): PrinterStatus {
            val hooks = status["webhooks"].fields()
            val stats = status["print_stats"].fields()
            val info = stats["info"].fields()
            fun heat(name: String) = status[name].fields().let { h ->
                val now = h["temperature"].number() ?: return@let null
                PrinterStatus.Heat(now, h["target"].number() ?: 0.0)
            }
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
                listOf("extruder", "extruder1", "extruder2", "extruder3").mapNotNull(::heat), heat("heater_bed"),
                ((if (ready) stats["message"] else hooks["state_message"]).text().orEmpty()).lineSequence().firstOrNull().orEmpty()
                    .filter { !it.isISOControl() }.take(200))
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
                // Without a map, a lane named after its toolhead feeds that toolhead.
                val tools = map.ifEmpty { listOfNotNull(Regex(".* extruder([0-3])").matchEntire(name)?.groupValues?.get(1)?.toInt()) }
                val spool = Spool(color(lane["color"].text()), plain(lane["material"]), plain(lane["spool_vendor"]))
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
