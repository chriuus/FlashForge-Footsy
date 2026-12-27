package org.footsy.app

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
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
internal class PrinterProblem(message: String) : IOException(message)

/**
 * Reads the loaded spools from OpenCreator through Moonraker. This class can only send GET requests to the
 * two status paths below. It cannot upload, start, heat, move or change anything on the printer.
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

    private fun query(base: InetAddress, objects: List<String>) = result(base, QUERY + objects.joinToString("&") {
        URLEncoder.encode(it, "UTF-8").replace("+", "%20") })["status"].fields()

    /** Plain HTTP is only acceptable on a private network or VPN, so refuse every public address. */
    private fun locate(): InetAddress {
        val found = try { InetAddress.getAllByName(host) } catch (_: IOException) {
            throw PrinterProblem("Couldn’t find $host. Check the address and that your phone is on the same network as the printer.")
        }
        if (!found.all(::isPrivate)) throw PrinterProblem("Footsy only connects to a printer on your own network. $host is a public address.")
        return found.firstOrNull { it !is Inet6Address } ?: found.first()
    }

    private fun result(base: InetAddress, path: String): JsonObject {
        val name = base.hostAddress!!.let { if (base is Inet6Address) "[$it]" else it }
        val link = URL("http://$name:$port$path").openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
        try {
            link.requestMethod = "GET"
            link.instanceFollowRedirects = false
            link.useCaches = false
            link.connectTimeout = 4000
            link.readTimeout = 6000
            val code = try { link.responseCode } catch (_: IOException) {
                throw PrinterProblem("The printer at $address did not answer. Check that it is on and that your phone is on the same network.")
            }
            if (code == 401 || code == 403) throw PrinterProblem("The printer refused to answer this phone. Add your home network to trusted clients in OpenCreator.")
            if (code != 200) throw PrinterProblem("The printer answered with error $code.")
            val bytes = link.inputStream.use { stream ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(16384)
                while (true) {
                    val n = stream.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > LIMIT) throw PrinterProblem("The answer from $address was too large to be a printer status.")
                }
                out.toByteArray()
            }
            return runCatching { JsonParser.parseString(bytes.decodeToString()).asJsonObject["result"].asJsonObject }.getOrNull()
                ?: throw PrinterProblem("Something answered at $address, but it was not OpenCreator.")
        } catch (e: PrinterProblem) { throw e } catch (_: IOException) {
            throw PrinterProblem("The connection to the printer was interrupted. Try again.")
        } finally { link.disconnect() }
    }

    companion object {
        private const val OBJECTS = "/printer/objects/list"
        private const val QUERY = "/printer/objects/query?"
        private const val LIMIT = 1 shl 20

        internal fun isPrivate(a: InetAddress): Boolean {
            val b = a.address
            fun at(i: Int) = b[i].toInt() and 255
            return a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress ||
                (b.size == 4 && at(0) == 100 && at(1) in 64..127) || // Carrier range that private VPNs use.
                (b.size == 16 && at(0) and 0xFE == 0xFC)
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
        private fun JsonElement?.text() = this?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        private fun JsonArray?.orEmpty(): Iterable<JsonElement> = this ?: emptyList()
    }
}
