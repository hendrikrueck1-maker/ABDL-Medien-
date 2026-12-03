package de.hr.mediathek.data.story.web.sites

import de.hr.mediathek.data.story.web.CollectInputs
import de.hr.mediathek.data.story.web.KnownLinks
import de.hr.mediathek.data.story.web.LinkKeys
import de.hr.mediathek.data.story.web.PageParser
import de.hr.mediathek.data.story.web.PageType
import de.hr.mediathek.data.story.web.SourceKind
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Neutrale Testdaten (Platzhaltertexte, erfundene Namen). */
class SitesTest {

    // ---------------------------------------------------------------- AO3

    @Test fun ao3_urls() {
        assertEquals("123", Ao3.workId("https://archiveofourown.org/works/123"))
        assertEquals("123", Ao3.workId("https://archiveofourown.org/works/123/chapters/456#workskin"))
        assertEquals("123", Ao3.workId("http://www.archiveofourown.org/collections/abc/works/123?view_adult=true"))
        assertNull(Ao3.workId("https://archiveofourown.org/users/autor/works"))
        assertNull(Ao3.workId("https://archiveofourown.org/works?commit=Sort"))
        assertEquals("https://archiveofourown.org/works/123?view_full_work=true&view_adult=true", Ao3.fullWorkUrl("123"))
    }

    @Test fun ao3_listing() {
        val html = """<html><body><ol class="work index group">
            <li id="work_11" class="work blurb group" role="article"><div class="header module"><h4 class="heading">
              <a href="/works/11">Erstes Werk</a> by <a rel="author" href="/users/a/pseuds/a">a</a></h4></div></li>
            <li id="work_22" class="work blurb group" role="article"><div class="header module"><h4 class="heading">
              <a href="/works/22">Zweites</a> by <a rel="author" href="/users/b/pseuds/b">b</a></h4></div></li>
            <li id="work_11b" class="bookmark blurb group"><h4 class="heading"><a href="/works/11/chapters/9">Doppelt</a></h4></li>
            </ol><ol class="pagination actions"><li class="next" title="next"><a rel="next" href="/users/a/works?page=2">Next</a></li></ol></body></html>"""
        val l = Ao3.listing(Jsoup.parse(html, "https://archiveofourown.org/users/a/works"))
        assertEquals(listOf("https://archiveofourown.org/works/11", "https://archiveofourown.org/works/22"), l.links)
        assertEquals("https://archiveofourown.org/users/a/works?page=2", l.nextUrl)
    }

    @Test fun ao3_multi_chapter_work() {
        val html = """<html><body>
            <div id="main"><div class="userstuff">Hinweis der Seite – gehört nicht zum Werk.</div>
            <dl class="stats"><dd class="published">2020-05-12</dd></dl>
            <dd class="freeform tags"><a class="tag">Schlagwort A</a></dd>
            <div id="workskin"><div class="preface group"><h2 class="title heading"> Testwerk </h2>
              <h3 class="byline heading"><a rel="author" href="/users/x/pseuds/x">Verfasser</a></h3></div>
              <div id="chapters" role="article">
                <div class="chapter" id="chapter-1"><div class="chapter preface group"><h3 class="title"><a href="#">Chapter 1</a>: Anfang</h3></div>
                  <div class="userstuff module" role="article"><h3 class="landmark heading" id="work">Chapter Text</h3><p>Absatz eins.</p><p>Absatz zwei.</p></div></div>
                <div class="chapter" id="chapter-2"><div class="chapter preface group"><h3 class="title"><a href="#">Chapter 2</a></h3></div>
                  <div class="userstuff module" role="article"><h3 class="landmark heading">Chapter Text</h3><p>Zweites Kapitel.</p></div></div>
              </div></div></div></body></html>"""
        val doc = Jsoup.parse(html, "https://archiveofourown.org/works/5?view_full_work=true&view_adult=true")
        val page = PageParser.parse(doc)
        assertEquals("Testwerk", page.threadTitle)
        assertEquals(2, page.posts.size)
        assertEquals("Absatz eins.\n\nAbsatz zwei.", page.posts[0].text)
        assertEquals("Chapter 1: Anfang", page.posts[0].title)
        assertEquals("Verfasser", page.posts[0].author)
        assertNotNull(page.posts[0].date)
        assertEquals(listOf("Schlagwort A"), page.posts[0].tags)
        assertEquals("Zweites Kapitel.", page.posts[1].text)
        assertEquals("article", page.kind)
    }

    @Test fun ao3_single_chapter_work() {
        val html = """<html><body><div id="workskin"><h2 class="title heading">Kurz</h2>
            <div id="chapters" role="article"><h3 class="landmark heading" id="work">Work Text:</h3><div class="userstuff"><p>Nur ein Kapitel.</p></div></div>
            </div></body></html>"""
        val page = Ao3.work(Jsoup.parse(html, "https://archiveofourown.org/works/6"))!!
        assertEquals(1, page.posts.size)
        assertEquals("Nur ein Kapitel.", page.posts[0].text)
    }

    @Test fun ao3_restricted_needs_login() {
        val html = """<html><body><form id="new_user" action="/users/login"></form><p>This work is only available to registered users of the Archive.</p></body></html>"""
        val page = PageParser.parse(Jsoup.parse(html, "https://archiveofourown.org/users/login?restricted=true"))
        assertTrue(page.posts.isEmpty())
        assertTrue(page.loginRequired)
    }

    // ---------------------------------------------------------------- Wattpad

    @Test fun wattpad_urls() {
        assertEquals("150", Wattpad.storyId("https://www.wattpad.com/story/150-titel"))
        assertEquals("584", Wattpad.partId("https://www.wattpad.com/584-titel-teil-eins"))
        assertEquals("584", Wattpad.partId("https://www.wattpad.com/584-titel-teil-eins/page/2"))
        assertEquals("leser", Wattpad.user("https://www.wattpad.com/user/leser"))
        assertEquals("77", Wattpad.listId("https://www.wattpad.com/list/77-meine-liste"))
        assertTrue(Wattpad.isStory("https://m.wattpad.com/story/150"))
        assertFalse(Wattpad.isStory("https://www.wattpad.com/user/leser"))
    }

    @Test fun wattpad_story_and_parts() {
        val json = """{"id":"150","title":"Testgeschichte","createDate":"2018-06-04T14:40:34Z","user":{"name":"Verfasser","username":"v"},
            "tags":["eins","zwei"],"parts":[{"id":1001,"title":"Kapitel Eins","createDate":"2018-06-05T06:18:12Z"},{"id":1002,"title":"Kapitel Zwei"}]}"""
        val s = Wattpad.parseStory(json)
        assertEquals("Testgeschichte", s.title)
        assertEquals("Verfasser", s.author)
        assertEquals(listOf("1001", "1002"), s.parts.map { it.id })
        val text = Wattpad.partText("""<p data-p-id="a">Erster Absatz.</p><p data-p-id="b"><br></p><p data-p-id="c">Zweiter Absatz.</p>""")
        assertEquals("Erster Absatz.\n\nZweiter Absatz.", text)
        val page = Wattpad.page(s, mapOf("1001" to text, "1002" to ""))
        assertEquals(1, page.posts.size)
        assertEquals("Kapitel Eins", page.posts[0].title)
        assertEquals(listOf("eins", "zwei"), page.posts[0].tags)
        assertEquals("150", Wattpad.groupIdOf("""{"id":1001,"groupId":"150"}"""))
    }

    @Test fun wattpad_story_list_page() {
        val p = Wattpad.parseStoryPage("""{"stories":[{"id":"1","url":"x"},{"id":"2"}],"nextUrl":"https://www.wattpad.com/api/v3/users/a/stories?offset=2","total":5}""")
        assertEquals(listOf("https://www.wattpad.com/story/1", "https://www.wattpad.com/story/2"), p.links)
        assertTrue(p.hasMore)
        val last = Wattpad.parseStoryPage("""{"stories":[{"id":"3"}],"total":3}""")
        assertFalse(last.hasMore)
    }

    // ---------------------------------------------------------------- DeviantArt

    @Test fun deviantart_urls_and_feed() {
        assertEquals("1410756637", DeviantArt.artId("https://www.deviantart.com/autor/art/Ein-Titel-1410756637"))
        assertNull(DeviantArt.artId("https://www.deviantart.com/autor/gallery"))
        assertEquals(
            "https://backend.deviantart.com/rss.xml?type=deviation&q=gallery%3Aautor",
            DeviantArt.feedUrl("https://www.deviantart.com/autor"),
        )
        assertEquals(
            "https://backend.deviantart.com/rss.xml?type=deviation&q=gallery%3Aautor%2F12345",
            DeviantArt.feedUrl("https://www.deviantart.com/autor/gallery/12345/geschichten"),
        )
        assertEquals(
            "https://backend.deviantart.com/rss.xml?type=deviation&q=favby%3Aautor",
            DeviantArt.feedUrl("https://www.deviantart.com/autor/favourites"),
        )
        assertNull(DeviantArt.feedUrl("https://www.deviantart.com/search?q=x"))
    }

    @Test fun deviantart_feed_keeps_only_literature() {
        val xml = """<?xml version="1.0"?><rss xmlns:media="http://search.yahoo.com/mrss/" xmlns:atom="http://www.w3.org/2005/Atom"><channel>
            <atom:link rel="next" href="https://backend.deviantart.com/rss.xml?type=deviation&amp;q=gallery%3Aautor&amp;offset=60" />
            <item><title>Bild</title><link>https://www.deviantart.com/autor/art/Bild-1</link><media:content url="x" medium="image" /></item>
            <item><title>Text</title><link>https://www.deviantart.com/autor/art/Text-2</link><media:content url="y" medium="document" /></item>
            </channel></rss>"""
        val l = DeviantArt.parseFeed(xml)
        assertEquals(listOf("https://www.deviantart.com/autor/art/Text-2"), l.links)
        assertEquals("https://backend.deviantart.com/rss.xml?type=deviation&q=gallery%3Aautor&offset=60", l.nextUrl)
    }

    @Test fun deviantart_work_from_initial_state() {
        val markup = """{"version":"1","document":{"type":"doc","content":[
            {"type":"paragraph","content":[{"type":"text","text":"Erster Absatz."}]},
            {"type":"paragraph"},
            {"type":"paragraph","content":[{"type":"text","text":"Zeile eins"},{"type":"hardBreak"},{"type":"text","text":"Zeile zwei"}]},
            {"type":"horizontalRule"},
            {"type":"paragraph","content":[{"type":"text","text":"Ende."}]}]}}"""
        val state = """{"@@entities":{"user":{"9":{"username":"Verfasser"}},"deviation":{"2":{"deviationId":2,"type":"literature","title":"Text",
            "publishedTime":"2026-11-18T12:01:07-0800","isMature":false,"author":9,"textContent":{"excerpt":"x","html":{"type":"tiptap","markup":${quote(markup)}}}}},
            "deviationExtended":{"2":{"tags":[{"name":"wort"}]}}}}"""
        val js = quote(state)
        val html = "<html><head><script>window.__INITIAL_STATE__ = JSON.parse($js);</script></head><body></body></html>"
        val page = PageParser.parse(Jsoup.parse(html, "https://www.deviantart.com/verfasser/art/Text-2"))
        assertEquals("Text", page.threadTitle)
        assertEquals(1, page.posts.size)
        assertEquals("Erster Absatz.\n\nZeile eins\nZeile zwei\n\n* * *\n\nEnde.", page.posts[0].text)
        assertEquals("Verfasser", page.posts[0].author)
        assertEquals(listOf("wort"), page.posts[0].tags)
        assertNotNull(page.posts[0].date)
    }

    @Test fun deviantart_draft_and_time() {
        assertEquals("A\n\nB", DeviantArt.textOf("draft", """{"blocks":[{"text":"A"},{"text":"B"}],"entityMap":{}}"""))
        assertNotNull(DeviantArt.parseTime("2026-11-18T12:01:07-0800"))
        assertEquals(DeviantArt.parseTime("2026-11-18T12:01:07-08:00"), DeviantArt.parseTime("2026-11-18T12:01:07-0800"))
        assertEquals("a\"b\\c/d'é", DeviantArt.unescapeJs("""a\"b\\c\/d\'é"""))
    }

    /** Wie JSON.stringify: Zeichenkette mit Anführungszeichen und Maskierung. */
    private fun quote(s: String): String = org.json.JSONObject.quote(s)

    // ---------------------------------------------------------------- Erkennung

    @Test fun inputs_one_per_line_and_bare_hosts() {
        val text = "https://a.example/forum/\n\n  name.blogspot.com  \nText mit Link https://b.example/x und mehr\nkein link"
        assertEquals(listOf("https://a.example/forum/", "https://name.blogspot.com", "https://b.example/x"), CollectInputs.parse(text))
    }

    @Test fun quick_kind() {
        assertEquals(SourceKind.STORY, CollectInputs.quickKind("https://archiveofourown.org/works/1"))
        assertEquals(SourceKind.AO3, CollectInputs.quickKind("https://archiveofourown.org/tags/Original%20Work/works"))
        assertEquals(SourceKind.WATTPAD, CollectInputs.quickKind("https://www.wattpad.com/user/x"))
        assertEquals(SourceKind.STORY, CollectInputs.quickKind("https://www.wattpad.com/story/1-x"))
        assertEquals(SourceKind.DEVIANTART, CollectInputs.quickKind("https://www.deviantart.com/x/gallery"))
        assertEquals(SourceKind.BLOGGER, CollectInputs.quickKind("https://x.blogspot.com/"))
        assertEquals(SourceKind.STORY, CollectInputs.quickKind("https://x.blogspot.com/2014/05/teil.html"))
        assertEquals(SourceKind.STORY, CollectInputs.quickKind("https://forum.example/showthread.php?t=55"))
        assertEquals(SourceKind.UNKNOWN, CollectInputs.quickKind("https://blog.example/category/geschichten/"))
    }

    @Test fun classify_wordpress_single_post_and_listing() {
        val single = """<html><body class="post-template-default single single-post postid-5"><article><h1>Titel</h1>
            <div class="entry-content">${"<p>Text eines Beitrags, lang genug für einen Artikel. </p>".repeat(10)}</div></article>
            <section class="related"><article><h3 class="entry-title"><a href="https://blog.example/andere/">A</a></h3></article>
            <article><h3 class="entry-title"><a href="https://blog.example/noch-eine/">B</a></h3></article></section></body></html>"""
        assertEquals(PageType.STORY, CollectInputs.classify(Jsoup.parse(single, "https://blog.example/titel/")))
        val list = """<html><body class="archive category"><article><h2 class="entry-title"><a href="https://blog.example/eins/">1</a></h2></article>
            <article><h2 class="entry-title"><a href="https://blog.example/zwei/">2</a></h2></article></body></html>"""
        assertEquals(PageType.BLOG_LIST, CollectInputs.classify(Jsoup.parse(list, "https://blog.example/category/x/")))
    }

    @Test fun link_keys_ignore_spelling() {
        assertEquals(LinkKeys.key("https://archiveofourown.org/works/9"), LinkKeys.key("http://www.archiveofourown.org/works/9/chapters/3"))
        assertEquals(LinkKeys.key("https://x.blogspot.com/2014/05/a.html"), LinkKeys.key("http://x.blogspot.de/2014/05/a.html?m=1"))
        assertEquals(
            LinkKeys.key("https://forum.example/showthread.php?t=55"),
            LinkKeys.key("https://www.forum.example/showthread.php?t=55&page=3"),
        )
        val known = KnownLinks.of(listOf("https://www.wattpad.com/story/150"))
        assertTrue(known.contains("https://www.wattpad.com/story/150-titel"))
        assertFalse(known.contains("https://www.wattpad.com/story/151"))
    }
}
