package de.hr.mediathek.data.story.web

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import de.hr.mediathek.data.story.web.blogger.HttpResult
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import de.hr.mediathek.data.story.web.sites.Ao3
import de.hr.mediathek.data.story.web.sites.Wattpad
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/** [loginNeeded]: Die Seite zeigt ohne Anmeldung keinen Text; die App bietet dann die Anmeldung an. */
class WebFetchException(message: String, val loginNeeded: Boolean = false) : Exception(message)

/** Lädt eine Seite (bei Foren alle Seiten des Themas) und liefert die Kapitel. Nur für den privaten Gebrauch gedacht. */
@Singleton
class WebStoryFetcher @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
) {

    suspend fun load(rawUrl: String, onPage: (Int) -> Unit = {}): WebThread = withContext(Dispatchers.IO) {
        val norm = normalize(rawUrl)
        if (Wattpad.isStory(norm)) return@withContext loadWattpad(norm, onPage)
        Ao3.workId(norm)?.let { id ->
            // AO3: immer das ganze Werk auf einer Seite; gespeichert wird der einheitliche Werk-Link.
            val page = PageParser.parse(download(Ao3.fullWorkUrl(id)))
            onPage(1)
            if (page.posts.isEmpty()) {
                throw WebFetchException(
                    if (page.loginRequired) "Dieses Werk ist nur für angemeldete Nutzer. Bitte unter „Von Webseite holen“ bei AO3 anmelden."
                    else "Im Werk wurde kein Text erkannt.",
                    loginNeeded = page.loginRequired,
                )
            }
            return@withContext ThreadBuilder.build(Ao3.workUrl(id), listOf(page))
        }
        // Forenlinks auf Seite 3 o. Ä. immer ab Seite 1 laden, damit der erste Verfasser stimmt.
        val start = ThreadBuilder.forumFirstPage(norm)
        val pages = ArrayList<WebPage>()
        val seen = HashSet<String>()
        var next: String? = start
        while (next != null && pages.size < MAX_PAGES && seen.add(next)) {
            coroutineContext.ensureActive()
            val page = PageParser.parse(download(next))
            pages += page
            onPage(pages.size)
            next = page.nextUrl
            if (next != null) delay(PAGE_DELAY_MS)
        }
        val first = pages.first()
        if (pages.all { it.posts.isEmpty() }) {
            throw WebFetchException(
                if (first.loginRequired) "Die Seite verlangt eine Anmeldung. Ohne Anmeldung ist der Text nicht lesbar."
                else "Auf der Seite wurde kein Text erkannt.",
                loginNeeded = first.loginRequired,
            )
        }
        val thread = ThreadBuilder.build(start, pages)
        if (next != null && pages.size >= MAX_PAGES) {
            thread.copy(warnings = thread.warnings + "Nach $MAX_PAGES Seiten gestoppt. Das Thema ist länger.")
        } else {
            thread
        }
    }

    /**
     * Sammelt die Themen-Links eines Forum-Bereichs über alle Seiten. Beginnt immer bei Seite 1.
     * [onProgress] bekommt (gelesene Seiten, gefundene Links).
     */
    suspend fun collectThreadLinks(rawUrl: String, onProgress: (Int, Int) -> Unit = { _, _ -> }): List<String> = withContext(Dispatchers.IO) {
        var next: String? = ListingParser.firstPageUrl(normalize(rawUrl))
        val found = LinkedHashMap<String, String>()
        val seen = HashSet<String>()
        var pages = 0
        var loginNeeded = false
        while (next != null && pages < MAX_LISTING_PAGES && seen.add(next)) {
            coroutineContext.ensureActive()
            val doc = try {
                downloadPatient(next)
            } catch (e: WebFetchException) {
                // Eine Seite hinter der letzten gibt 404: das Gesammelte bleibt erhalten.
                if (pages > 0 && "404" in (e.message ?: "")) break
                throw e
            }
            val listing = ListingParser.parse(doc, pages + 1)
            if (listing.links.isEmpty() && PageParser.parse(doc).loginRequired) loginNeeded = true
            pages++
            for (l in listing.links) found.putIfAbsent(ThreadBuilder.threadKey(l), l)
            onProgress(pages, found.size)
            next = listing.nextUrl
            if (next != null) delay(PAGE_DELAY_MS)
        }
        if (found.isEmpty()) {
            throw WebFetchException(
                if (loginNeeded) "Die Seite verlangt eine Anmeldung. Bitte zuerst unter „Von Webseite holen“ anmelden."
                else "Auf der Seite wurden keine Themen-Links erkannt. Ist es die Übersichtsseite eines Forum-Bereichs?",
                loginNeeded = loginNeeded,
            )
        }
        found.values.toList()
    }

    /** Wattpad: Geschichte samt aller Teile über die Schnittstelle der Seite (die HTML-Seiten brauchen JavaScript). */
    private suspend fun loadWattpad(url: String, onPage: (Int) -> Unit): WebThread {
        val storyId = Wattpad.storyId(url)
            ?: Wattpad.partId(url)?.let { Wattpad.groupIdOf(text(Wattpad.partApi(it))) }
            ?: throw WebFetchException("Wattpad-Link nicht erkannt.")
        val story = Wattpad.parseStory(text(Wattpad.storyApi(storyId)))
        val texts = LinkedHashMap<String, String>()
        story.parts.forEachIndexed { i, part ->
            coroutineContext.ensureActive()
            if (i > 0) delay(PAGE_DELAY_MS)
            texts[part.id] = Wattpad.partText(text(Wattpad.partTextApi(part.id)))
            onPage(i + 1)
        }
        val page = Wattpad.page(story, texts)
        if (page.posts.isEmpty()) {
            throw WebFetchException("Bei Wattpad wurde kein Text gefunden (vielleicht nur für angemeldete Leser).", loginNeeded = true)
        }
        return ThreadBuilder.build(Wattpad.storyUrl(storyId), listOf(page))
    }

    /** Text bzw. JSON einer Adresse; wartet bei 429 wie [downloadPatient]. */
    suspend fun text(url: String): String {
        var waits = listOf(30_000L, 120_000L, 300_000L)
        while (true) {
            val r = get(url)
            when {
                r.code in 200..299 && r.body != null -> return r.body
                r.code == 429 && waits.isNotEmpty() -> { delay(waits.first()); waits = waits.drop(1) }
                r.code == 429 -> throw WebFetchException("Die Seite bremst zu viele Anfragen (429). Später erneut versuchen.")
                r.code == 401 || r.code == 403 -> throw WebFetchException("Die Seite verweigert den Zugriff (${r.code}). Vermutlich ist eine Anmeldung nötig.", loginNeeded = true)
                r.code == 404 -> throw WebFetchException("Seite nicht gefunden (404).")
                r.code == 0 -> throw WebFetchException("Keine Verbindung.")
                else -> throw WebFetchException("Die Seite antwortet mit Fehler ${r.code}.")
            }
        }
    }

    /** Wie [collectThreadLinks], aber für Seiten mit eigenem Leser (z. B. AO3-Übersichten, DeviantArt-Feed). */
    suspend fun collectPaged(
        firstUrl: String,
        parse: (body: String, url: String) -> ListingParser.Listing,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): List<String> = withContext(Dispatchers.IO) {
        var next: String? = firstUrl
        val found = LinkedHashSet<String>()
        val seen = HashSet<String>()
        var pages = 0
        while (next != null && pages < MAX_LISTING_PAGES && seen.add(next)) {
            coroutineContext.ensureActive()
            val listing = parse(text(next), next)
            pages++
            found += listing.links
            onProgress(pages, found.size)
            // Seiten ohne passende Einträge (z. B. nur Bilder) gehören dazu; das Ende ist erreicht, wenn es keine nächste Seite gibt.
            next = listing.nextUrl
            if (next != null) delay(PAGE_DELAY_MS)
        }
        found.toList()
    }

    /** Eine Seite als Dokument laden (für die Erkennung, was ein Link ist). */
    suspend fun document(url: String): Document = withContext(Dispatchers.IO) { downloadPatient(normalize(url)) }

    /**
     * Roher Abruf für den Blogger-Sammler: gleicher User-Agent und Cookies, Weiterleitungen werden verfolgt.
     * Statuscodes werden durchgereicht (429 behandelt der Sammler); code 0 = Netzwerkfehler.
     */
    suspend fun get(url: String): HttpResult = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        val conn = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (e: IOException) {
            return@withContext HttpResult(0, null)
        }
        try {
            conn.instanceFollowRedirects = true
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("User-Agent", userAgent())
            runCatching { android.webkit.CookieManager.getInstance().getCookie(url) }.getOrNull()
                ?.takeIf { it.isNotBlank() }?.let { conn.setRequestProperty("Cookie", it) }
            conn.setRequestProperty("Accept", "application/json,application/atom+xml,application/rss+xml,text/html;q=0.9,*/*;q=0.5")
            conn.setRequestProperty("Accept-Language", "de-DE,de;q=0.9,en;q=0.6")
            val code = conn.responseCode
            val finalUrl = conn.url.toString()
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use { String(readLimited(it), Charsets.UTF_8) }
            HttpResult(code, body, finalUrl)
        } catch (e: WebFetchException) {
            HttpResult(0, null)
        } catch (e: IOException) {
            HttpResult(0, null)
        } finally {
            conn.disconnect()
        }
    }

    /** Wie [download], wartet aber bei „zu viele Anfragen“ (429) 30 s, 2 min und 5 min, bevor es aufgibt. */
    private suspend fun downloadPatient(url: String): Document {
        var waits = listOf(30_000L, 120_000L, 300_000L)
        while (true) {
            try {
                return download(url)
            } catch (e: WebFetchException) {
                if ("(429)" !in (e.message ?: "") || waits.isEmpty()) throw e
                delay(waits.first())
                waits = waits.drop(1)
            }
        }
    }

    private fun userAgent(): String =
        runCatching { android.webkit.WebSettings.getDefaultUserAgent(context) }.getOrDefault(USER_AGENT)

    /** Link bereinigen: https voranstellen, http auf https umstellen; wirft [WebFetchException] bei ungültigem Link. */
    fun normalize(raw: String): String {
        var url = raw.trim()
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) url = "https://$url"
        // Android blockiert unverschlüsselte Verbindungen, fast alle Seiten gehen aber auch über https.
        if (url.startsWith("http://", true)) url = "https://" + url.substring(7)
        try {
            URL(url)
        } catch (e: Exception) {
            throw WebFetchException("Das ist kein gültiger Link.")
        }
        return url
    }

    private fun download(url: String): Document {
        val conn = try {
            (URL(url).openConnection() as HttpURLConnection)
        } catch (e: IOException) {
            throw WebFetchException("Verbindung nicht möglich: ${e.message ?: "unbekannter Fehler"}")
        }
        try {
            conn.instanceFollowRedirects = true
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            // Dieselbe Kennung wie die Anmelde-Ansicht, damit Foren, die die Sitzung daran binden, sie akzeptieren.
            conn.setRequestProperty("User-Agent", userAgent())
            // Anmeldung, die der Nutzer in der eingebauten Ansicht gemacht hat.
            runCatching { android.webkit.CookieManager.getInstance().getCookie(url) }.getOrNull()
                ?.takeIf { it.isNotBlank() }?.let { conn.setRequestProperty("Cookie", it) }
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml;q=0.9,*/*;q=0.5")
            conn.setRequestProperty("Accept-Language", "de-DE,de;q=0.9,en;q=0.6")
            val code = conn.responseCode
            when {
                code == 401 || code == 403 -> throw WebFetchException("Die Seite verweigert den Zugriff ($code). Vermutlich ist eine Anmeldung nötig.", loginNeeded = true)
                code == 404 -> throw WebFetchException("Seite nicht gefunden (404).")
                code == 429 -> throw WebFetchException("Die Seite bremst zu viele Anfragen (429). Später erneut versuchen.")
                code !in 200..299 -> throw WebFetchException("Die Seite antwortet mit Fehler $code.")
            }
            val charset = conn.contentType?.let { Regex("""(?i)charset=["']?([\w-]+)""").find(it)?.groupValues?.get(1) }
            val bytes = conn.inputStream.use { readLimited(it) }
            return Jsoup.parse(ByteArrayInputStream(bytes), charset, conn.url.toString())
        } catch (e: WebFetchException) {
            throw e
        } catch (e: IOException) {
            throw WebFetchException("Seite konnte nicht geladen werden: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            conn.disconnect()
        }
    }

    private fun readLimited(input: java.io.InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(32 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > MAX_BYTES) throw WebFetchException("Die Seite ist größer als 8 MB.")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private companion object {
        const val MAX_PAGES = 60
        const val MAX_LISTING_PAGES = 400
        const val PAGE_DELAY_MS = 700L
        const val MAX_BYTES = 8 * 1024 * 1024
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    }
}
