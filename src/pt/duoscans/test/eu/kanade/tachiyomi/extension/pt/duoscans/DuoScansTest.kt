package eu.kanade.tachiyomi.extension.pt.duoscans

import eu.kanade.tachiyomi.multisrc.zeistmanga.ZeistMangaDto
import kotlinx.serialization.json.Json
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DuoScansTest {

    private val json = Json { ignoreUnknownKeys = true }
    private val baseUrl = "https://duoscanlators.blogspot.com"

    @Test
    fun normalizeSeriesFeedUrlRemovesChapterSegmentOnlyOnce() {
        val raw = "$baseUrl/feeds/posts/default/-/Chapter/The%20House%20Without%20Time?alt=json"
        assertEquals(
            "$baseUrl/feeds/posts/default/-/The%20House%20Without%20Time?alt=json",
            DuoScans.normalizeSeriesFeedUrl(raw, "Chapter"),
        )

        val alreadyNormalized = "$baseUrl/feeds/posts/default/-/The%20House%20Without%20Time?alt=json"
        assertEquals(
            alreadyNormalized,
            DuoScans.normalizeSeriesFeedUrl(alreadyNormalized, "Chapter"),
        )
    }

    @Test
    fun isDuoScansChapterEntryIncludesProjectChaptersAndExcludesSeriesPosts() {
        assertTrue(DuoScans.isDuoScansChapterEntry(listOf("Chapter", "The House Without Time")))
        assertTrue(DuoScans.isDuoScansChapterEntry(listOf("Project", "The House Without Time")))
        assertTrue(DuoScans.isDuoScansChapterEntry(listOf("Chapter", "Wail of a Dragons Rage")))

        assertFalse(
            DuoScans.isDuoScansChapterEntry(
                listOf("Action", "Ongoing", "Project", "Series", "The House Without Time", "Webtoon"),
            ),
        )
        assertFalse(
            DuoScans.isDuoScansChapterEntry(
                listOf("Action", "Fantasy", "Manhwa", "Ongoing", "Series", "Wail of a Dragons Rage"),
            ),
        )
        assertFalse(DuoScans.isDuoScansChapterEntry(emptyList()))
    }

    @Test
    fun chapterFeedJsonFiltersProjectAndChapterEntriesCleanly() {
        val feedJson = """
            {
              "feed": {
                "openSearch${'$'}totalResults": {"${'$'}t": "3"},
                "entry": [
                  {
                    "title": {"${'$'}t": "Ch 31"},
                    "published": {"${'$'}t": "2025-03-01T10:00:00.000-08:00"},
                    "category": [{"term": "Chapter"}, {"term": "The House Without Time"}],
                    "link": [{"rel": "alternate", "href": "$baseUrl/2025/03/ch-31.html"}]
                  },
                  {
                    "title": {"${'$'}t": "Ch 15"},
                    "published": {"${'$'}t": "2024-11-10T10:00:00.000-08:00"},
                    "category": [{"term": "Project"}, {"term": "The House Without Time"}],
                    "link": [{"rel": "alternate", "href": "$baseUrl/2024/11/ch-15.html"}]
                  },
                  {
                    "title": {"${'$'}t": "The House Without Time"},
                    "published": {"${'$'}t": "2024-10-01T10:00:00.000-08:00"},
                    "category": [{"term": "Series"}, {"term": "Project"}, {"term": "The House Without Time"}],
                    "link": [{"rel": "alternate", "href": "$baseUrl/2024/10/the-house-without-time.html"}]
                  }
                ]
              }
            }
        """.trimIndent()

        val dto = json.decodeFromString<ZeistMangaDto>(feedJson)
        val chapters = dto.feed!!.entry.orEmpty()
            .filter { DuoScans.isDuoScansChapterEntry(it.category.orEmpty().map { cat -> cat.term }) }
            .map { it.toSChapter(baseUrl) }

        assertEquals(listOf("Ch 31", "Ch 15"), chapters.map { it.name })
        assertEquals(listOf("/2025/03/ch-31.html", "/2024/11/ch-15.html"), chapters.map { it.url })
    }

    @Test
    fun zeistMangaDefaultDetailSelectorsMatchRealDuoScansMarkup() {
        val html = """
            <div class='grid gtc-235fr max-w mra mla mtn150 relative gg-15'>
              <div class='a1'>
                <figure><a href='$baseUrl/2024/10/the-house-without-time.html'><img alt='The House Without Time' src='https://blogger.googleusercontent.com/img/b/test/w600/Logo.jpg'/></a></figure>
                <aside>
                  <div class='y6x11p'>Status <span class='dt'><a data='Ongoing' rel='tag'>Ongoing</a></span></div>
                  <div class='y6x11p'>Type <span class='dt'><a data='Webtoon' rel='tag'>Webtoon</a></span></div>
                  <div id='extra-target'></div>
                </aside>
              </div>
              <article class='oh a2'>
                <header><h1>The House Without Time</h1><p></p></header>
                <div class='mt-15'>
                  <a rel='tag'>Action</a>
                  <a rel='tag'>Adventure</a>
                </div>
                <div id='syn-target'></div>
                <div class='post'>
                  <div class='p-13'>
                    <p id='synopsis'>"Em uma noite, uma jovem serva chamada Liebe foge."</p>
                    <div id='extra-info'>
                      <div class='y6x11p'>Chapter <span class='dt'>00</span></div>
                      <div class='y6x11p'>Author <span class='dt'>HEGO</span></div>
                    </div>
                  </div>
                </div>
              </article>
            </div>
        """.trimIndent()

        val profile = Jsoup.parse(html, "$baseUrl/2024/10/the-house-without-time.html").selectFirst(".grid.gtc-235fr")!!
        assertEquals("https://blogger.googleusercontent.com/img/b/test/w600/Logo.jpg", profile.selectFirst("img")!!.attr("abs:src"))
        assertEquals("\"Em uma noite, uma jovem serva chamada Liebe foge.\"", profile.select("#synopsis").text())
        assertEquals("Action, Adventure", profile.select("div.mt-15 > a[rel=tag]").joinToString { it.text() })

        val infoMap = profile.select(".y6x11p").associate { el ->
            el.ownText().trim() to el.select("span.dt").text().trim()
        }
        assertEquals("Ongoing", infoMap["Status"])
        assertEquals("HEGO", infoMap["Author"])
    }
}
