package de.hr.mediathek.data.story.web.sites

import de.hr.mediathek.data.story.web.ListingParser
import de.hr.mediathek.data.story.web.PageParser
import de.hr.mediathek.data.story.web.WebDate
import de.hr.mediathek.data.story.web.WebDates
import de.hr.mediathek.data.story.web.WebPage
import de.hr.mediathek.data.story.web.WebPost
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import java.net.URI
import java.net.URLEncoder

/**
 * DeviantArt (Literatur).
 *
 * - Einzelne Werke (`/name/art/titel-123`): Text steckt als JSON im Startzustand der Seite (Tiptap, Draft.js oder HTML).
 * - Galerie bzw. Favoriten eines Profils: über den öffentlichen RSS-Feed von DeviantArt; nur Literatur (medium="document").
 * Werke „nur für Erwachsene“ brauchen die Anmeldung in der eingebauten Ansicht.
 */
object DeviantArt {
    private val ART = Regex("""^/([^/]+)/art/[^/]*?-?(\d+)/?$""")
    private val PROFILE = Regex("""^/([^/?#]+)(?:/(gallery|favourites)(?:/(\d+|all|scraps))?)?""")
    private val RESERVED = setOf("search", "tag", "topic", "daily-deviations", "watch", "notifications", "settings", "about", "shop", "core-membership", "_napi", "_puppy")

    fun matches(url: String): Boolean = host(url)?.let { it == "deviantart.com" || it.endsWith(".deviantart.com") } == true

    private fun host(url: String): String? = runCatching { URI(url.trim()).host?.lowercase()?.removePrefix("www.") }.getOrNull()
    private fun path(url: String): String = runCatching { URI(url.trim()).path.orEmpty() }.getOrDefault("")

    /** Nummer eines Werks, sonst null. */
    fun artId(url: String): String? = if (matches(url)) ART.find(path(url))?.groupValues?.get(2) else null

    fun isArt(url: String): Boolean = artId(url) != null

    /** RSS-Adresse für Galerie, Ordner oder Favoriten eines Profils; null, wenn der Link kein Profil ist. */
    fun feedUrl(url: String): String? {
        if (!matches(url) || isArt(url)) return null
        // Alte Form: name.deviantart.com
        val h = host(url).orEmpty()
        val p = path(url)
        val (user, kind, folder) = if (h != "deviantart.com" && h.endsWith(".deviantart.com")) {
            Triple(h.removeSuffix(".deviantart.com"), "gallery", null)
        } else {
            val m = PROFILE.find(p) ?: return null
            val u = m.groupValues[1]
            if (u.lowercase() in RESERVED) return null
            Triple(u, m.groupValues[2].ifEmpty { "gallery" }, m.groupValues[3].takeIf { it.isNotEmpty() && it.all(Char::isDigit) })
        }
        val q = when (kind) {
            "favourites" -> "favby:$user" + (folder?.let { "/$it" } ?: "")
            else -> "gallery:$user" + (folder?.let { "/$it" } ?: "")
        }
        return "https://backend.deviantart.com/rss.xml?type=deviation&q=" + URLEncoder.encode(q, "UTF-8")
    }

    /** Eine Seite des RSS-Feeds: nur Literatur-Links und die nächste Seite. */
    fun parseFeed(xml: String): ListingParser.Listing {
        val doc = Jsoup.parse(xml, "", Parser.xmlParser())
        val links = LinkedHashMap<String, String>()
        for (item in doc.select("item")) {
            val media = item.children().filter { it.tagName() == "media:content" }
            val literature = media.any { it.attr("medium") == "document" }
            if (!literature) continue
            val link = item.children().firstOrNull { it.tagName() == "link" }?.text()?.trim().orEmpty()
            val id = artId(link) ?: continue
            links.putIfAbsent(id, link)
        }
        val next = doc.select("atom|link, link").firstOrNull { it.attr("rel") == "next" && it.attr("href").isNotBlank() }?.attr("href")
        return ListingParser.Listing(links.values.toList(), next)
    }

    // ------------------------------------------------------------------ Werk

    fun isDeviantArtPage(doc: Document): Boolean = matches(doc.location())

    /** Werk lesen. null = kein Literatur-Text gefunden (dann greift der allgemeine Artikel-Leser). */
    fun work(doc: Document): WebPage? {
        val state = initialState(doc) ?: return null
        val ents = state.optJSONObject("@@entities") ?: return null
        val devs = ents.optJSONObject("deviation") ?: return null
        val wanted = artId(doc.location())
        val dev = (wanted?.let { devs.optJSONObject(it) }) ?: devs.keys().asSequence().mapNotNull { devs.optJSONObject(it) }
            .firstOrNull { it.optJSONObject("textContent") != null } ?: return null
        val content = dev.optJSONObject("textContent")?.optJSONObject("html")
        val text = content?.let { textOf(it.optString("type"), it.optString("markup")) }.orEmpty()
        val mature = dev.optBoolean("isMature")
        if (text.isBlank()) {
            // Bei Werken für Erwachsene fehlt der Text ohne Anmeldung.
            return WebPage(dev.optString("title").ifEmpty { null }, emptyList(), null, mature, "article")
        }
        val authorId = dev.opt("author")?.toString()
        val author = authorId?.let { ents.optJSONObject("user")?.optJSONObject(it)?.optString("username") }?.ifEmpty { null }
        val date = parseTime(dev.optString("publishedTime"))?.let { WebDate(it) }
        val tags = ents.optJSONObject("deviationExtended")?.optJSONObject(dev.opt("deviationId")?.toString() ?: "")
            ?.optJSONArray("tags")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("name")?.takeIf { n -> n.isNotBlank() } } }
            .orEmpty()
        val post = WebPost("da-${dev.opt("deviationId")}", 1, author, date, null, text, tags)
        return WebPage(dev.optString("title").trim().ifEmpty { null }, listOf(post), null, false, "article")
    }

    /** „2026-11-18T12:01:07-0800“ (ohne Doppelpunkt in der Zeitzone) oder ISO. */
    fun parseTime(s: String?): Long? {
        val t = s?.trim().orEmpty()
        if (t.isEmpty()) return null
        val fixed = Regex("""([+-]\d{2})(\d{2})$""").replace(t) { "${it.groupValues[1]}:${it.groupValues[2]}" }
        return WebDates.parseMachine(fixed)?.millis
    }

    /** Startzustand der Seite: `window.__INITIAL_STATE__ = JSON.parse("…")`. */
    fun initialState(doc: Document): JSONObject? {
        val marker = "__INITIAL_STATE__ = JSON.parse(\""
        for (script in doc.select("script")) {
            val data = script.data()
            val i = data.indexOf(marker)
            if (i < 0) continue
            val start = i + marker.length
            val end = endOfJsString(data, start)
            if (end < 0) continue
            return runCatching { JSONObject(unescapeJs(data.substring(start, end))) }.getOrNull()
        }
        return null
    }

    /** Position des schließenden Anführungszeichens einer JS-Zeichenkette (mit Rückstrich-Maskierung). */
    private fun endOfJsString(s: String, from: Int): Int {
        var i = from
        while (i < s.length) {
            when (s[i]) {
                '\\' -> i += 2
                '"' -> return i
                else -> i++
            }
        }
        return -1
    }

    fun unescapeJs(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '\\' || i + 1 >= s.length) { sb.append(c); i++; continue }
            when (val n = s[i + 1]) {
                'n' -> { sb.append('\n'); i += 2 }
                't' -> { sb.append('\t'); i += 2 }
                'r' -> { sb.append('\r'); i += 2 }
                'b' -> { sb.append('\b'); i += 2 }
                'f' -> { sb.append('\u000C'); i += 2 }
                'u' -> {
                    val hex = s.substring(i + 2, minOf(i + 6, s.length))
                    val v = hex.toIntOrNull(16)
                    if (v != null && hex.length == 4) { sb.append(v.toChar()); i += 6 } else { sb.append(n); i += 2 }
                }
                'x' -> {
                    val hex = s.substring(i + 2, minOf(i + 4, s.length))
                    val v = hex.toIntOrNull(16)
                    if (v != null && hex.length == 2) { sb.append(v.toChar()); i += 4 } else { sb.append(n); i += 2 }
                }
                else -> { sb.append(n); i += 2 }
            }
        }
        return sb.toString()
    }

    /** Text aus den Formaten des DeviantArt-Editors. */
    fun textOf(type: String, markup: String): String {
        if (markup.isBlank()) return ""
        return when (type) {
            "tiptap" -> runCatching { tiptap(JSONObject(markup).optJSONObject("document") ?: JSONObject(markup)) }.getOrDefault("")
            "draft" -> runCatching { draft(JSONObject(markup)) }.getOrDefault("")
            else -> PageParser.plainText(Jsoup.parseBodyFragment(markup).body())
        }.lines().joinToString("\n") { it.trimEnd() }.replace(Regex("\n{3,}"), "\n\n").trim()
    }

    private val BLOCK_TYPES = setOf("paragraph", "heading", "blockquote", "listItem", "bulletList", "orderedList", "codeBlock")

    private fun tiptap(node: JSONObject): String {
        val sb = StringBuilder()
        fun walk(n: JSONObject) {
            when (n.optString("type")) {
                "text" -> sb.append(n.optString("text"))
                "hardBreak" -> sb.append('\n')
                "horizontalRule" -> sb.append("\n\n* * *\n\n")
                else -> {
                    val block = n.optString("type") in BLOCK_TYPES
                    val children: JSONArray? = n.optJSONArray("content")
                    if (children != null) for (i in 0 until children.length()) children.optJSONObject(i)?.let(::walk)
                    if (block) sb.append("\n\n")
                }
            }
        }
        walk(node)
        return sb.toString()
    }

    private fun draft(o: JSONObject): String {
        val blocks = o.optJSONArray("blocks") ?: return ""
        return (0 until blocks.length()).mapNotNull { blocks.optJSONObject(it)?.optString("text") }.joinToString("\n\n")
    }
}
