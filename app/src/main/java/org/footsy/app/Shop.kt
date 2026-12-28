package org.footsy.app

import java.net.URI
import java.net.URLDecoder

/** Which addresses belong to MakerWorld, and what its download links mean. Knows nothing about the user's account. */
internal object Shop {
    const val HOME = "https://makerworld.com/"
    /** MakerWorld, and Bambu Lab where people sign in to it. */
    private val OWN = listOf("makerworld.com", "makerworld.com.cn", "bambulab.com", "bambulab.cn", "appleid.apple.com")
    /** The page that only offers Bambu Handy. */
    private val HANDY = Regex("^https://[^/]*makerworld[.]com[^/]*/([a-z-]+/)?open-app/?$", RegexOption.IGNORE_CASE)
    /** They refuse to sign people in inside other apps. */
    private val REFUSING = listOf("accounts.google.com", "facebook.com")

    sealed interface Go
    object Stay : Go
    /** Another website, for the normal browser. */
    object Outside : Go
    /** Google or Facebook, which only work in the normal browser. */
    object SignIn : Go
    /** A link into another app, such as Bambu Handy. */
    object App : Go
    object Nowhere : Go
    /** A model file. MakerWorld keeps them on a separate server. */
    data class File(val url: String, val name: String?) : Go

    fun go(url: String): Go {
        val scheme = url.substringBefore(':', "").lowercase()
        return when (scheme) {
            // The way desktop slicers get a file from the website.
            "bambustudio", "bambustudioopen", "bambusuite", "orcaslicer" -> slicer(url) ?: App
            "https" -> when (val host = host(url)) {
                null -> Nowhere
                else -> if (host within OWN) (if (HANDY.containsMatchIn(url.substringBefore('?'))) App else Stay) else if (host within REFUSING) SignIn
                    else if (ending(url) in FILES) File(url, null) else Outside
            }
            "http" -> if (host(url)?.within(OWN) == true) Stay else Nowhere
            "about" -> Stay
            "", "file", "content", "javascript", "data", "blob" -> Nowhere
            else -> App
        }
    }

    private infix fun String.within(list: List<String>) = list.any { this == it || endsWith(".$it") }
    fun host(url: String) = runCatching { URI(url.substringBefore('?').substringBefore('#')).host?.lowercase() }.getOrNull()

    private fun decode(text: String) = runCatching { URLDecoder.decode(text, "UTF-8") }.getOrNull()
    private fun slicer(url: String): File? {
        // bambustudio://open?file=<address>, or bambustudioopen://<address>. MakerWorld puts "&name=" at the end of the address.
        val rest = url.substringAfter("://", "")
        val fields = rest.substringAfter('?', "").split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
        val at = if (rest.startsWith("http")) rest else fields["file"] ?: return null
        val whole = (if (at.startsWith("https://")) at else decode(at)) ?: return null
        val file = whole.substringBeforeLast("&name=")
        val name = if (file != whole) whole.substringAfterLast("&name=") else fields["name"]?.let(::decode)
        return if (file.startsWith("https://") && host(file) != null) File(file, name?.ifBlank { null }) else null
    }

    /** The file name in a Content-Disposition header. */
    fun named(header: String?): String? {
        if (header.isNullOrBlank()) return null
        Regex("filename\\*\\s*=\\s*[^']*'[^']*'([^;]+)", RegexOption.IGNORE_CASE).find(header)?.let { decode(it.groupValues[1].trim().replace("+", "%2B")) }?.let { return it }
        return Regex("filename\\s*=\\s*(?:\"([^\"]*)\"|([^;]+))", RegexOption.IGNORE_CASE).find(header)
            ?.let { m -> m.groupValues[1].ifEmpty { m.groupValues[2].trim() } }?.ifBlank { null }?.let { if ('%' in it) decode(it.replace("+", "%2B")) ?: it else it }
    }

    /** The best title for a download: its own name, unless that is only a number or a code. Then the title of the page. */
    fun title(name: String?, url: String, page: String?): String {
        val plain = name ?: url.substringBefore('?').substringBefore('#').substringAfterLast('/').let { decode(it.replace("+", "%2B")) ?: it }
        val word = Recents.clean(plain)
        val code = Regex("[0-9a-fA-F-]{12,}|[0-9_ -]+").matches(word) || word == "Model" || word.lowercase() in setOf("download", "f3mf", "file")
        val shown = page?.split(" - ", " | ")?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() && !it.equals("MakerWorld", true) && !it.startsWith("http") }
        return if (code && shown != null) Recents.clean(shown) else word
    }

    /** MakerWorld also offers plain shapes, without colors, plates or settings. */
    fun shapeOnly(name: String?, url: String) = (name?.let(::ending) ?: ending(url)) in SHAPES
    private val SHAPES = setOf("stl", "zip", "step", "stp", "obj", "rar", "7z", "f3d", "scad", "pdf")
    private val FILES = SHAPES + "3mf"
    private fun ending(url: String) = url.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('.', "").lowercase()
}
