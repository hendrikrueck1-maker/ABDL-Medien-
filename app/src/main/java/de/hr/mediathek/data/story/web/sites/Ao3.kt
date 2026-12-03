package de.hr.mediathek.data.story.web.sites

import de.hr.mediathek.data.story.web.ListingParser
import de.hr.mediathek.data.story.web.PageParser
import de.hr.mediathek.data.story.web.WebDates
import de.hr.mediathek.data.story.web.WebPage
import de.hr.mediathek.data.story.web.WebPost
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI

/**
 * Archive of Our Own (archiveofourown.org).
 *
 * Ein Werk wird immer als Ganzes geladen (`?view_full_work=true`), damit alle Kapitel auf einer Seite stehen;
 * `view_adult=true` überspringt die Altershinweis-Seite. Werke „nur für angemeldete Nutzer“ brauchen die Anmeldung
 * in der eingebauten Ansicht (Cookies werden mitgeschickt).
 */
object Ao3 {
    private val HOSTS = setOf("archiveofourown.org", "ao3.org")
    private val WORK = Regex("""^/(?:collections/[^/]+/)?works/(\d+)(?:/chapters/\d+)?/?$""")

    fun matches(url: String): Boolean = host(url)?.let { it in HOSTS } == true

    private fun host(url: String): String? =
        runCatching { URI(url.trim()).host?.lowercase()?.removePrefix("www.") }.getOrNull()

    /** Werk-Nummer aus einem Werk- oder Kapitel-Link, sonst null (dann ist es eine Übersicht). */
    fun workId(url: String): String? {
        if (!matches(url)) return null
        val path = runCatching { URI(url.trim()).path }.getOrNull() ?: return null
        return WORK.find(path)?.groupValues?.get(1)
    }

    /** Einheitlicher Link eines Werks (ohne Kapitel, ohne Parameter). */
    fun workUrl(id: String): String = "https://archiveofourown.org/works/$id"

    /** Ladeadresse: das ganze Werk auf einer Seite, ohne Altershinweis. */
    fun fullWorkUrl(id: String): String = workUrl(id) + "?view_full_work=true&view_adult=true"

    fun isAo3Page(doc: Document): Boolean =
        matches(doc.location()) || doc.selectFirst("#workskin") != null && doc.selectFirst("meta[name=keywords][content*=archive]") != null

    // ------------------------------------------------------------------ Übersicht

    /** Übersichtsseite (Autor, Serie, Schlagwort, Suche, Lesezeichen, Sammlung): Werk-Links und nächste Seite. */
    fun listing(doc: Document): ListingParser.Listing {
        val links = LinkedHashMap<String, String>()
        for (a in doc.select("li.blurb h4.heading a[href], li.work h4.heading a[href], li.bookmark h4.heading a[href]")) {
            val id = workId(a.absUrl("href")) ?: continue
            links.putIfAbsent(id, workUrl(id))
        }
        val next = doc.selectFirst("ol.pagination li.next a[href], a[rel=next][href]")?.absUrl("href")?.ifEmpty { null }
        return ListingParser.Listing(links.values.toList(), next)
    }

    // ------------------------------------------------------------------ Werk

    /** Liest ein ganzes Werk: ein Beitrag je Kapitel (ein Kapitel = ein Beitrag bei Einzelwerken). */
    fun work(doc: Document): WebPage? {
        val skin = doc.selectFirst("#workskin") ?: return if (looksRestricted(doc)) WebPage(null, emptyList(), null, true, "article") else null
        val title = skin.selectFirst("h2.title.heading")?.text()?.trim()?.ifEmpty { null }
        val author = skin.select("h3.byline a[rel=author]").joinToString(", ") { it.text().trim() }.ifEmpty { null }
        val published = doc.selectFirst("dl.stats dd.published")?.text()?.let { WebDates.parseMachine(it.trim()) }
        val tags = doc.select("dd.freeform.tags a.tag, dd.character.tags a.tag").map { it.text().trim() }.filter { it.isNotEmpty() }.distinct()

        val chapters = skin.select("#chapters > div.chapter")
        val posts = ArrayList<WebPost>()
        if (chapters.isEmpty()) {
            val body = skin.selectFirst("#chapters div.userstuff") ?: return null
            val text = chapterText(body)
            if (text.isNotBlank()) posts += WebPost("ao3-1", 1, author, published, null, text, tags)
        } else {
            chapters.forEachIndexed { i, ch ->
                val body = ch.selectFirst("div.userstuff[role=article], div.userstuff.module, div.userstuff") ?: return@forEachIndexed
                val text = chapterText(body)
                if (text.isBlank()) return@forEachIndexed
                val chTitle = ch.selectFirst(".chapter.preface h3.title, h3.title")?.text()?.trim()?.ifEmpty { null }
                val id = ch.id().ifEmpty { "chapter-${i + 1}" }
                // Datum nur beim ersten Kapitel bekannt (Veröffentlichung des Werks).
                posts += WebPost("ao3-$id", i + 1, author, if (i == 0) published else null, chTitle, text, if (i == 0) tags else emptyList())
            }
        }
        return WebPage(title, posts, null, posts.isEmpty() && looksRestricted(doc), "article")
    }

    private fun chapterText(body: Element): String {
        val copy = body.clone()
        copy.select("h3.landmark, .landmark").remove()
        return PageParser.plainText(copy)
    }

    private fun looksRestricted(doc: Document): Boolean {
        val text = doc.body()?.text().orEmpty()
        return doc.location().contains("/users/login") || doc.selectFirst("#loginform, form#new_user") != null &&
            Regex("(?i)only available to registered users|log in").containsMatchIn(text)
    }
}
