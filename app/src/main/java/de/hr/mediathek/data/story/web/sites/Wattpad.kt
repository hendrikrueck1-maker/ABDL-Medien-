package de.hr.mediathek.data.story.web.sites

import de.hr.mediathek.data.story.web.PageParser
import de.hr.mediathek.data.story.web.WebDates
import de.hr.mediathek.data.story.web.WebPage
import de.hr.mediathek.data.story.web.WebPost
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLEncoder

/**
 * Wattpad (wattpad.com). Die Seiten selbst werden per JavaScript aufgebaut, deshalb nutzt die App die öffentliche
 * Schnittstelle von Wattpad (dieselbe, die die Webseite verwendet): Geschichte mit Teilen, Text je Teil,
 * Geschichten eines Profils und einer Leseliste.
 */
object Wattpad {
    private const val BASE = "https://www.wattpad.com"
    private val STORY = Regex("""^/story/(\d+)""")
    private val PART = Regex("""^/(\d+)(?:-[^/]*)?/?(?:page/\d+)?$""")
    private val USER = Regex("""^/user/([^/?#]+)""")
    private val LIST = Regex("""^/list/(\d+)""")

    fun matches(url: String): Boolean =
        runCatching { URI(url.trim()).host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") }.getOrNull() == "wattpad.com"

    private fun path(url: String): String = runCatching { URI(url.trim()).path.orEmpty() }.getOrDefault("")

    fun storyId(url: String): String? = if (matches(url)) STORY.find(path(url))?.groupValues?.get(1) else null
    fun partId(url: String): String? = if (matches(url)) PART.find(path(url))?.groupValues?.get(1) else null
    fun user(url: String): String? = if (matches(url)) USER.find(path(url))?.groupValues?.get(1) else null
    fun listId(url: String): String? = if (matches(url)) LIST.find(path(url))?.groupValues?.get(1) else null

    /** Geschichte oder Teil (wird als ganze Geschichte geladen). */
    fun isStory(url: String): Boolean = storyId(url) != null || partId(url) != null

    fun storyUrl(id: String): String = "$BASE/story/$id"

    fun storyApi(id: String): String =
        "$BASE/api/v3/stories/$id?fields=id,title,url,createDate,description,user(name,username),tags,parts(id,title,url,createDate)"

    fun partApi(partId: String): String = "$BASE/api/v3/story_parts/$partId?fields=id,groupId"

    fun partTextApi(partId: String): String = "$BASE/apiv2/?m=storytext&id=$partId"

    private const val PAGE = 100

    fun userStoriesApi(user: String, offset: Int): String =
        "$BASE/api/v3/users/${URLEncoder.encode(user, "UTF-8")}/stories?offset=$offset&limit=$PAGE&fields=stories(id,url),nextUrl,total"

    fun listStoriesApi(listId: String, offset: Int): String =
        "$BASE/api/v3/lists/$listId/stories?offset=$offset&limit=$PAGE&fields=stories(id,url),nextUrl,total"

    /** Seite einer Liste (Profil oder Leseliste): Links der Geschichten und ob es weitergeht. */
    data class StoryPage(val links: List<String>, val hasMore: Boolean, val total: Int?)

    fun parseStoryPage(json: String): StoryPage {
        val o = JSONObject(json)
        val arr = o.optJSONArray("stories")
        val links = ArrayList<String>()
        if (arr != null) for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val id = s.optString("id").ifEmpty { s.opt("id")?.toString().orEmpty() }
            if (id.isNotEmpty()) links += storyUrl(id)
        }
        val next = o.optString("nextUrl").takeIf { it.isNotBlank() && it != "null" }
        return StoryPage(links, next != null && links.isNotEmpty(), o.optInt("total", -1).takeIf { it >= 0 })
    }

    /** Teil → Geschichte. */
    fun groupIdOf(json: String): String? = JSONObject(json).opt("groupId")?.toString()?.takeIf { it.isNotBlank() && it != "null" }

    data class Part(val id: String, val title: String, val createdAt: Long?)

    data class Story(
        val id: String,
        val title: String,
        val author: String?,
        val createdAt: Long?,
        val tags: List<String>,
        val parts: List<Part>,
    )

    fun parseStory(json: String): Story {
        val o = JSONObject(json)
        val parts = ArrayList<Part>()
        o.optJSONArray("parts")?.let { a ->
            for (i in 0 until a.length()) {
                val p = a.optJSONObject(i) ?: continue
                parts += Part(p.opt("id").toString(), p.optString("title").trim(), WebDates.parseMachine(p.optString("createDate"))?.millis)
            }
        }
        val tags = ArrayList<String>()
        o.optJSONArray("tags")?.let { a -> for (i in 0 until a.length()) a.optString(i).trim().takeIf { it.isNotEmpty() }?.let(tags::add) }
        val user = o.optJSONObject("user")
        return Story(
            id = o.opt("id").toString(),
            title = o.optString("title").trim(),
            author = (user?.optString("name")?.takeIf { it.isNotBlank() } ?: user?.optString("username"))?.trim()?.ifEmpty { null },
            createdAt = WebDates.parseMachine(o.optString("createDate"))?.millis,
            tags = tags,
            parts = parts,
        )
    }

    /** Text eines Teils (HTML-Absätze) als Klartext. */
    fun partText(html: String): String = PageParser.plainText(Jsoup.parseBodyFragment(html).body())

    /** Fertige Seite aus Geschichte und Texten (in der Reihenfolge der Teile; leere Teile fallen weg). */
    fun page(story: Story, texts: Map<String, String>): WebPage {
        val posts = story.parts.mapIndexedNotNull { i, p ->
            val text = texts[p.id]?.takeIf { it.isNotBlank() } ?: return@mapIndexedNotNull null
            val date = (p.createdAt ?: if (i == 0) story.createdAt else null)?.let { de.hr.mediathek.data.story.web.WebDate(it) }
            WebPost("wattpad-${p.id}", i + 1, story.author, date, p.title.ifEmpty { null }, text, if (i == 0) story.tags else emptyList())
        }
        return WebPage(story.title.ifEmpty { null }, posts, null, false, "article")
    }
}
