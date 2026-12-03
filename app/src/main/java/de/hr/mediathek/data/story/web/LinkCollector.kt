package de.hr.mediathek.data.story.web

import de.hr.mediathek.core.AppScope
import de.hr.mediathek.data.db.StoryDao
import de.hr.mediathek.data.story.web.blogger.BlogProblem
import de.hr.mediathek.data.story.web.blogger.BloggerCollector
import de.hr.mediathek.data.story.web.blogger.BloggerPage
import de.hr.mediathek.data.story.web.sites.Ao3
import de.hr.mediathek.data.story.web.sites.DeviantArt
import de.hr.mediathek.data.story.web.sites.Wattpad
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jsoup.nodes.Document
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton

/** Was für eine Adresse eingetragen wurde; bestimmt, wie gesammelt wird. */
enum class SourceKind(val label: String) {
    STORY("Geschichte"),
    FORUM("Forum"),
    WORDPRESS("WordPress"),
    BLOGGER("Blogger"),
    AO3("AO3"),
    WATTPAD("Wattpad"),
    DEVIANTART("DeviantArt"),
    UNKNOWN("Seite"),
}

/** Ergebnis je eingetragener Adresse. */
data class CollectLine(
    val input: String,
    val site: String,
    val kind: SourceKind,
    val found: Int,
    /** Davon neu (noch nicht in der App und noch nicht in der Liste). */
    val added: Int,
    /** Davon schon in der App (auch Papierkorb bzw. endgültig gelöscht, je nach Einstellung). */
    val known: Int,
    val problem: String? = null,
)

data class CollectState(
    val running: Boolean = false,
    val line: Int = 0,
    val lines: Int = 0,
    val current: String = "",
    val pages: Int = 0,
    val found: Int = 0,
    val waiting: String? = null,
    val results: List<CollectLine> = emptyList(),
    val summary: String? = null,
)

/**
 * Ein Sammler für alle Seiten: erkennt je Zeile, was es ist (Forum-Bereich, WordPress, Blogger, AO3, Wattpad,
 * DeviantArt oder ein einzelner Geschichten-Link) und trägt die gefundenen Links in die Link-Liste ein.
 * Bereits importierte Geschichten werden auf Wunsch gleich hier weggelassen, ohne sie erneut abzurufen.
 * Läuft im App-Bereich weiter, wenn die Seite verlassen wird.
 */
@Singleton
class LinkCollector @Inject constructor(
    private val fetcher: WebStoryFetcher,
    private val store: LinkImportStore,
    private val dao: StoryDao,
) {
    private val _state = MutableStateFlow(CollectState())
    val state: StateFlow<CollectState> = _state
    private var job: Job? = null

    data class Options(val onlyNew: Boolean = true, val skipPurged: Boolean = true)

    fun start(text: String, options: Options) {
        if (job?.isActive == true) return
        val inputs = CollectInputs.parse(text)
        if (inputs.isEmpty()) {
            _state.value = CollectState(summary = "Keine Adresse erkannt. Bitte eine Adresse pro Zeile eintragen.")
            return
        }
        _state.value = CollectState(running = true, lines = inputs.size)
        job = AppScope.launch {
            try {
                val known = if (options.onlyNew) KnownLinks.of(dao.allSourceUrls(options.skipPurged)) else KnownLinks(emptyList())
                val results = ArrayList<CollectLine>()
                for ((i, input) in inputs.withIndex()) {
                    _state.update { it.copy(line = i + 1, current = input, pages = 0, found = 0, waiting = null) }
                    if (i > 0) delay(500)
                    val r = collectOne(input)
                    // In die Liste: nur neue (nicht in der App, nicht schon in der Liste).
                    val draft = store.draft()
                    val inDraft = KnownLinks.of(draft)
                    val fresh = ArrayList<String>()
                    var knownCount = 0
                    for (l in r.links) {
                        when {
                            known.contains(l) -> knownCount++
                            inDraft.contains(l) -> Unit
                            else -> { fresh += l; inDraft.add(l) }
                        }
                    }
                    if (fresh.isNotEmpty()) store.saveDraft(draft + fresh)
                    results += CollectLine(input, r.site, r.kind, r.links.size, fresh.size, knownCount, r.problem)
                    _state.update { it.copy(results = results.toList()) }
                }
                val added = results.sumOf { it.added }
                val knownTotal = results.sumOf { it.known }
                _state.update {
                    it.copy(
                        running = false, current = "", waiting = null,
                        summary = "Fertig: $added neue Links in der Liste" + if (knownTotal > 0) ", $knownTotal schon in der App (weggelassen)." else ".",
                    )
                }
            } catch (e: CancellationException) {
                _state.update { it.copy(running = false, current = "", waiting = null, summary = "Abgebrochen. Bis dahin Gesammeltes steht in der Liste.") }
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(running = false, current = "", waiting = null, summary = "Das hat nicht geklappt: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    fun cancel() { job?.cancel() }

    fun clearResult() { if (job?.isActive != true) _state.value = CollectState() }

    private data class One(val site: String, val kind: SourceKind, val links: List<String>, val problem: String? = null)

    private val progress: (Int, Int) -> Unit = { pages, count -> _state.update { it.copy(pages = pages, found = count) } }

    private suspend fun collectOne(input: String): One {
        val url = try { fetcher.normalize(input) } catch (e: WebFetchException) { return One(input, SourceKind.UNKNOWN, emptyList(), "Keine gültige Adresse") }
        val site = CollectInputs.site(url)
        return try {
            when (val kind = CollectInputs.quickKind(url)) {
                SourceKind.STORY -> One(site, SourceKind.STORY, listOf(url))
                SourceKind.WATTPAD -> One(site, kind, wattpad(url))
                SourceKind.AO3 -> One(site, kind, fetcher.collectThreadLinks(url, progress))
                SourceKind.DEVIANTART -> {
                    val feed = DeviantArt.feedUrl(url) ?: return One(site, kind, emptyList(), "Kein Profil, keine Galerie und kein Werk erkannt")
                    One(site, kind, fetcher.collectPaged(feed, { body, _ -> DeviantArt.parseFeed(body) }, progress))
                }
                SourceKind.BLOGGER -> blogger(url, site)
                else -> generic(url, site)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: WebFetchException) {
            One(site, SourceKind.UNKNOWN, emptyList(), e.message ?: "Fehler beim Laden")
        } catch (e: Exception) {
            One(site, SourceKind.UNKNOWN, emptyList(), e.message ?: e.javaClass.simpleName)
        }
    }

    private suspend fun wattpad(url: String): List<String> {
        val user = Wattpad.user(url)
        val list = Wattpad.listId(url)
        if (user == null && list == null) throw WebFetchException("Wattpad: Profil (/user/…), Leseliste (/list/…) oder Geschichte (/story/…) eintragen.")
        val out = LinkedHashSet<String>()
        var offset = 0
        var pages = 0
        while (pages < 100) {
            val api = if (user != null) Wattpad.userStoriesApi(user, offset) else Wattpad.listStoriesApi(list!!, offset)
            val page = Wattpad.parseStoryPage(fetcher.text(api))
            pages++
            val before = out.size
            out += page.links
            progress(pages, out.size)
            if (!page.hasMore || out.size == before) break
            offset += page.links.size
            delay(700)
        }
        return out.toList()
    }

    private suspend fun blogger(url: String, site: String): One {
        val collector = BloggerCollector(fetch = { fetcher.get(it) }, sleep = { delay(it) })
        val result = collector.collect(listOf(url)) { p ->
            val wait = p.waitingMs?.let { ms -> if (ms >= 60_000) "Blog bremst – warte ${ms / 60_000} min" else "Blog bremst – warte ${ms / 1000} s" }
            _state.update { it.copy(found = p.found, waiting = wait) }
        }
        val b = result.blogs.firstOrNull()
        val problem = when (b?.problem) {
            null -> null
            BlogProblem.INVALID_ADDRESS -> "Keine Webadresse"
            BlogProblem.NOT_BLOGGER -> "Kein Blogger-Blog"
            BlogProblem.PRIVATE -> "Blog nur für eingeladene Leser – geht ohne Anmeldung nicht"
            BlogProblem.NOT_FOUND -> "Blog nicht gefunden (gelöscht?)"
            BlogProblem.TOO_MANY_REQUESTS -> "Blog bremst – später erneut versuchen"
            BlogProblem.NETWORK -> "Keine Verbindung"
        }
        return One(site, SourceKind.BLOGGER, result.links, problem)
    }

    /** Unbekannte Seite: einmal laden und erkennen, ob es eine Übersicht, ein Blogger-Blog oder eine einzelne Geschichte ist. */
    private suspend fun generic(url: String, site: String): One {
        val doc = fetcher.document(url)
        return when (CollectInputs.classify(doc)) {
            PageType.BLOGGER_LIST -> blogger(url, site)
            PageType.STORY -> One(site, SourceKind.STORY, listOf(url))
            PageType.FORUM_LIST -> One(site, SourceKind.FORUM, fetcher.collectThreadLinks(url, progress))
            PageType.BLOG_LIST -> One(site, SourceKind.WORDPRESS, fetcher.collectThreadLinks(url, progress))
            PageType.NOTHING -> {
                val login = PageParser.parse(doc).loginRequired
                One(
                    site, SourceKind.UNKNOWN, emptyList(),
                    if (login) "Die Seite verlangt eine Anmeldung. Bitte zuerst unter „Von Webseite holen“ anmelden."
                    else "Weder Geschichten-Links noch Text erkannt",
                )
            }
        }
    }
}

enum class PageType { STORY, FORUM_LIST, BLOG_LIST, BLOGGER_LIST, NOTHING }

/** Eingaben zerlegen und ohne Netz erkennen (rein, deshalb testbar). */
object CollectInputs {
    /** Eine Adresse pro Zeile; Links in Fließtext werden auch gefunden; „name.blogspot.com“ ohne https geht ebenso. */
    fun parse(text: String): List<String> {
        val out = LinkedHashSet<String>()
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val links = WebStories.extractLinks(line)
            if (links.isNotEmpty()) { out += links; continue }
            val bare = line.trimEnd('.', ',', ';', ')')
            if (' ' !in bare && '.' in bare && !bare.startsWith('.')) out += "https://$bare"
        }
        return out.toList()
    }

    fun site(url: String): String =
        runCatching { URI(url).host?.lowercase()?.removePrefix("www.") }.getOrNull() ?: url

    private val FORUM_THREAD = listOf(
        Regex("""showthread\.php"""),
        Regex("""/threads?/[^/?#]*?[.-]\d+"""),
        Regex("""viewtopic\.php"""),
    )
    private val BLOGGER_POST = Regex("""^/\d{4}/\d{2}/[^/]+\.html$""")

    /** Erkennung allein aus der Adresse; [SourceKind.UNKNOWN] = Seite muss geladen werden. */
    fun quickKind(url: String): SourceKind {
        if (Wattpad.matches(url)) return if (Wattpad.isStory(url)) SourceKind.STORY else SourceKind.WATTPAD
        if (Ao3.matches(url)) return if (Ao3.workId(url) != null) SourceKind.STORY else SourceKind.AO3
        if (DeviantArt.matches(url)) return if (DeviantArt.isArt(url)) SourceKind.STORY else SourceKind.DEVIANTART
        val host = site(url)
        val path = runCatching { URI(url).path.orEmpty() }.getOrDefault("")
        if (".blogspot." in host) return if (BLOGGER_POST.matches(path)) SourceKind.STORY else SourceKind.BLOGGER
        if (FORUM_THREAD.any { it.containsMatchIn(url) }) return SourceKind.STORY
        return SourceKind.UNKNOWN
    }

    /** Erkennung aus der geladenen Seite. */
    fun classify(doc: Document): PageType {
        if (BloggerPage.isBlogger(doc)) {
            return if (BloggerPage.isPostUrl(doc.location())) PageType.STORY else PageType.BLOGGER_LIST
        }
        val page = PageParser.parse(doc)
        if (page.kind == "forum" && page.posts.isNotEmpty()) return PageType.STORY
        val listing = ListingParser.parse(doc, 1)
        val vb = doc.select("a[id^=thread_title_], a[href*=showthread.php]").isNotEmpty()
        if (vb && listing.links.isNotEmpty()) return PageType.FORUM_LIST
        // WordPress & Co.: einzelne Beiträge tragen die Klasse „single“ – dort sind gefundene Links nur „ähnliche Beiträge“.
        val body = doc.body()
        val single = body != null && (body.hasClass("single") || body.hasClass("single-post") || body.hasClass("postid") ||
            body.classNames().any { it.startsWith("postid-") })
        if (!single && listing.links.size >= 2) return PageType.BLOG_LIST
        if (page.posts.isNotEmpty()) return PageType.STORY
        if (listing.links.isNotEmpty()) return PageType.BLOG_LIST
        return PageType.NOTHING
    }
}
