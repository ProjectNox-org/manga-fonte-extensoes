package eu.kanade.tachiyomi.extension.all.luscious

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LusciousTest {

    private val json = Json {
        ignoreUnknownKeys = true
    }

    @Test
    fun testToLusLangPreservesPortugueseAndOtherLanguages() {
        assertEquals(FILTER_VALUE_IGNORE, toLusLang("all"))
        assertEquals("1", toLusLang("en"))
        assertEquals("2", toLusLang("ja"))
        assertEquals("3", toLusLang("es"))
        assertEquals("4", toLusLang("it"))
        assertEquals("5", toLusLang("de"))
        assertEquals("6", toLusLang("fr"))
        assertEquals("8", toLusLang("zh"))
        assertEquals("9", toLusLang("ko"))
        assertEquals(PORTUGUESE_LANG_ID, toLusLang("pt-BR"))
        assertEquals("100", toLusLang("pt-BR"))
        assertEquals("101", toLusLang("th"))
        assertEquals("99", toLusLang("other"))
    }

    @Test
    fun testPortugueseFiltersDefaultToMangaAlbumType() {
        val popularFilters = getSortFilters(POPULAR_DEFAULT_SORT_STATE, toLusLang("pt-BR"))
        val latestFilters = getSortFilters(LATEST_DEFAULT_SORT_STATE, toLusLang("pt-BR"))

        val popularAlbumType = popularFilters.filterIsInstance<AlbumTypeSelectFilter>().single()
        val latestAlbumType = latestFilters.filterIsInstance<AlbumTypeSelectFilter>().single()
        assertEquals("manga", popularAlbumType.selected)
        assertEquals("manga", latestAlbumType.selected)
        assertEquals(Filter("album_type", "manga").name, popularAlbumType.toJsonObject("album_type").name)
        assertEquals("manga", popularAlbumType.toJsonObject("album_type").value)

        val languageGroup = popularFilters.filterIsInstance<LanguageGroupFilter>().single()
        assertFalse(languageGroup.state.any { it.value == PORTUGUESE_LANG_ID })
    }

    @Test
    fun testOtherLanguagesKeepAllAlbumTypeDefault() {
        listOf("all", "en", "ja", "es", "it", "de", "fr", "zh", "ko", "other", "th").forEach { lang ->
            val filters = getSortFilters(POPULAR_DEFAULT_SORT_STATE, toLusLang(lang))
            val albumType = filters.filterIsInstance<AlbumTypeSelectFilter>().single()
            assertEquals("Expected All default for $lang", FILTER_VALUE_IGNORE, albumType.selected)
        }
    }

    @Test
    fun testPortugueseAlbumListDtoDeserialization() {
        val payload = """
            {
              "album": {
                "list": {
                  "info": {
                    "page": 2,
                    "has_next_page": true,
                    "total_items": 1000
                  },
                  "items": [
                    {
                      "url": "/albums/stardew-valley-hq-porno-robin_518698/",
                      "title": "Stardew Valley HQ Pornô Robin",
                      "cover": {
                        "url": "https://ah-img.luscious.net/sample.avif",
                        "width": 315,
                        "height": 420
                      },
                      "language": {
                        "id": "100",
                        "title": "Portuguese / Português",
                        "url": "/languages/portuguese-language_100/?type=album"
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val parsed = json.decodeFromString<AlbumListData>(payload)
        assertTrue(parsed.album.list.info.hasNextPage)
        assertEquals(1, parsed.album.list.items.size)
        assertEquals("/albums/stardew-valley-hq-porno-robin_518698/", parsed.album.list.items.first().url)
    }
}
