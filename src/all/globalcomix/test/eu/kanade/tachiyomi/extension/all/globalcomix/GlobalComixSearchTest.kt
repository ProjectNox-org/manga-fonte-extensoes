package eu.kanade.tachiyomi.extension.all.globalcomix

import eu.kanade.tachiyomi.extension.all.globalcomix.dto.SearchQueryResponseDto
import keiyoushi.utils.stringOrNull
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GlobalComixSearchTest {

    private val json = Json {
        isLenient = true
        ignoreUnknownKeys = true
    }

    @Test
    fun testBuildSearchUrlUsesSearchQueryEndpoint() {
        val url = GlobalComix.buildSearchUrl(extLang = "br", page = 2, query = "medalha")

        assertEquals("https", url.scheme)
        assertEquals("api.globalcomix.com", url.host)
        assertEquals("/v1/search/query", url.encodedPath)
        assertEquals("series", url.queryParameter("context"))
        assertEquals("br", url.queryParameter("lang_id[]"))
        assertEquals("2", url.queryParameter("p"))
        assertEquals("24", url.queryParameter("perpage"))
        assertEquals("relevance", url.queryParameter("sort"))
        assertEquals("medalha", url.queryParameter("q"))
    }

    @Test
    fun testBuildSearchUrlPreservesOtherLanguages() {
        val enUrl = GlobalComix.buildSearchUrl(extLang = "en", page = 1, query = "batman")
        val jpUrl = GlobalComix.buildSearchUrl(extLang = "jp", page = 3, query = "dragon")

        assertEquals("en", enUrl.queryParameter("lang_id[]"))
        assertEquals("jp", jpUrl.queryParameter("lang_id[]"))
        assertEquals("3", jpUrl.queryParameter("p"))
    }

    @Test
    fun testParseSearchPagePtBrSingleHit() {
        val raw = """
            {
              "meta": { "code": 200, "query_id": 84809543 },
              "payload": {
                "results": {
                  "semantic": false,
                  "display_order": ["series", "releases", "creators"],
                  "series": {
                    "total": 1,
                    "items": [
                      {
                        "id": 2664,
                        "name": "Medalha Zero",
                        "slug": "zero-medal",
                        "url": "/c/zero-medal",
                        "cover_image_url": "https://globalcomix.com/img/processed/comic-cover/small.webp",
                        "cover_full_url": "https://globalcomix.com/img/processed/comic-cover/large.webp",
                        "artist_name": "Zero Medal Comics"
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()

        val dto = json.decodeFromString(SearchQueryResponseDto.serializer(), raw)
        val page = GlobalComix.parseSearchPage(dto, page = 1)

        assertFalse(page.hasNextPage)
        assertEquals(1, page.mangas.size)

        val manga = page.mangas.first()
        assertEquals("2664", manga.url)
        assertEquals("Medalha Zero", manga.title)
        assertEquals("Zero Medal Comics", manga.author)
        assertEquals("https://globalcomix.com/img/processed/comic-cover/large.webp", manga.thumbnailUrl)
        assertEquals("zero-medal", manga.memo["slug"]?.stringOrNull)
        assertFalse(manga.initialized)
    }

    @Test
    fun testParseSearchPageEmptyResultsForUnknownQuery() {
        val raw = """
            {
              "payload": {
                "results": {
                  "semantic": false,
                  "series": {
                    "total": 0,
                    "items": []
                  }
                }
              }
            }
        """.trimIndent()

        val dto = json.decodeFromString(SearchQueryResponseDto.serializer(), raw)
        val page = GlobalComix.parseSearchPage(dto, page = 1)

        assertTrue(page.mangas.isEmpty())
        assertFalse(page.hasNextPage)
    }

    @Test
    fun testParseSearchPagePaginationAndNullFallbacks() {
        val raw = """
            {
              "payload": {
                "results": {
                  "semantic": false,
                  "series": {
                    "total": 155,
                    "items": [
                      {
                        "id": 19363,
                        "name": "Apollyon",
                        "slug": null,
                        "cover_image_url": "https://globalcomix.com/img/processed/comic-cover/small.webp",
                        "cover_full_url": null,
                        "artist_name": null
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()

        val dto = json.decodeFromString(SearchQueryResponseDto.serializer(), raw)
        val page1 = GlobalComix.parseSearchPage(dto, page = 1, pageSize = 24)
        val page7 = GlobalComix.parseSearchPage(dto, page = 7, pageSize = 24)

        assertTrue(page1.hasNextPage)
        assertFalse(page7.hasNextPage)

        val manga = page1.mangas.first()
        assertEquals("https://globalcomix.com/img/processed/comic-cover/small.webp", manga.thumbnailUrl)
        assertNull(manga.author)
        assertNull(manga.memo["slug"]?.stringOrNull)
    }

    @Test
    fun testParseSearchPageMissingSeriesReturnsEmpty() {
        val dto = json.decodeFromString(SearchQueryResponseDto.serializer(), "{}")
        val page = GlobalComix.parseSearchPage(dto, page = 1)

        assertTrue(page.mangas.isEmpty())
        assertFalse(page.hasNextPage)
    }
}
