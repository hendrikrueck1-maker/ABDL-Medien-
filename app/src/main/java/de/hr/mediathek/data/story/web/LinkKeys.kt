package de.hr.mediathek.data.story.web

import de.hr.mediathek.data.story.web.sites.Ao3
import de.hr.mediathek.data.story.web.sites.DeviantArt
import de.hr.mediathek.data.story.web.sites.Wattpad
import java.net.URI

/**
 * Einheitliche Kennung eines Geschichten-Links, unabhängig von Schreibweise (http/https, www., Seite 3 eines Themas,
 * Kapitel-Link statt Werk, ?m=1 …). Damit erkennt die App beim Sammeln, was schon importiert ist.
 */
object LinkKeys {
    fun key(raw: String): String? {
        var url = raw.trim()
        if (url.isEmpty()) return null
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) url = "https://$url"
        if (url.startsWith("http://", true)) url = "https://" + url.substring(7)
        Ao3.workId(url)?.let { return "ao3:$it" }
        Wattpad.storyId(url)?.let { return "wattpad:$it" }
        Wattpad.partId(url)?.let { return "wattpad-part:$it" }
        DeviantArt.artId(url)?.let { return "da:$it" }
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return null
        val blogHost = if (".blogspot." in host) host.substringBefore(".blogspot.") + ".blogspot.com" else host
        // Blogger-Beiträge haben keinen bedeutsamen Abfrageteil (?m=1 = Handyansicht).
        if (blogHost.endsWith(".blogspot.com")) return blogHost + "|" + uri.rawPath.orEmpty().trimEnd('/')
        val first = ThreadBuilder.forumFirstPage(ListingParser.cleanLink(url))
        return blogHost + "|" + ThreadBuilder.threadKey(first)
    }
}

/** Bekannte Links aus der Datenbank, für „nur neue Geschichten“. */
class KnownLinks(keys: Collection<String>) {
    private val set = HashSet(keys)
    fun contains(url: String): Boolean = LinkKeys.key(url)?.let { it in set } == true
    fun add(url: String) { LinkKeys.key(url)?.let(set::add) }
    val size: Int get() = set.size

    companion object {
        fun of(urls: Collection<String>): KnownLinks = KnownLinks(urls.mapNotNull { LinkKeys.key(it) })
    }
}
