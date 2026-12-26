package eu.kanade.tachiyomi.extension.all.ahrigallery

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AhriGalleryTest {

    private val json = Json {
        ignoreUnknownKeys = true
    }

    @Test
    fun testPackIncludesPortugueseLanguageTag() {
        val comic = json.decodeFromString<ComicData>(
            """
            {
              "title": "Pack",
              "title_jp": null,
              "num_fav": "1749",
              "score": "4.5",
              "turnout": "10",
              "post_date": "2024-03-15 23:29:00",
              "imgs": [{}],
              "tags": [
                {"type": "language", "name": "portuguese"},
                {"type": "female", "name": "sole female"}
              ],
              "category": [{"name": "Doujinshi"}],
              "language": [{"name": "Japanese"}]
            }
            """.trimIndent(),
        )

        assertEquals(listOf("Japanese", "Portuguese"), comic.languageNames)
    }

    @Test
    fun testDeduplicatesRepeatedLanguages() {
        val comic = json.decodeFromString<ComicData>(
            """
            {
              "title": "yaoi collection DDUGYU",
              "title_jp": null,
              "num_fav": "1502",
              "score": "4.0",
              "turnout": "5",
              "post_date": "2025-10-28 18:04:00",
              "imgs": [{}],
              "tags": [{"type": "language", "name": "portuguese"}],
              "category": [{"name": "Manga"}],
              "language": [
                {"name": "Japanese"},
                {"name": "Portuguese"},
                {"name": "Portuguese"}
              ]
            }
            """.trimIndent(),
        )

        assertEquals(listOf("Japanese", "Portuguese"), comic.languageNames)
    }

    @Test
    fun testPortugueseTranslatedSkipsRedundantTags() {
        val comic = json.decodeFromString<ComicData>(
            """
            {
              "title": "Gf mia",
              "title_jp": null,
              "num_fav": "5",
              "score": null,
              "turnout": "0",
              "post_date": "2026-12-22 10:38:00",
              "imgs": [{}],
              "tags": [
                {"type": "language", "name": "translated"},
                {"type": "language", "name": "portuguese"}
              ],
              "category": [{"name": "Doujinshi"}],
              "language": [{"name": "Portuguese TR"}]
            }
            """.trimIndent(),
        )

        assertEquals(listOf("Portuguese TR"), comic.languageNames)
    }

    @Test
    fun testSingleAndEmptyLanguages() {
        val single = json.decodeFromString<ComicData>(
            """
            {
              "title": "Sample",
              "title_jp": null,
              "num_fav": "1",
              "score": null,
              "turnout": "0",
              "post_date": "2026-01-01 00:00:00",
              "imgs": [],
              "tags": [{"type": "language", "name": "japanese"}],
              "category": [],
              "language": [{"name": "Japanese"}]
            }
            """.trimIndent(),
        )
        assertEquals(listOf("Japanese"), single.languageNames)

        val empty = json.decodeFromString<ComicData>(
            """
            {
              "title": "Untagged",
              "title_jp": null,
              "num_fav": "0",
              "score": null,
              "turnout": "0",
              "post_date": "2026-01-01 00:00:00",
              "imgs": [],
              "tags": [],
              "category": [],
              "language": []
            }
            """.trimIndent(),
        )
        assertTrue(empty.languageNames.isEmpty())
    }

    @Test
    fun testFiltersDefaults() {
        val category = CategoryFilter()
        assertEquals("0", category.selected)

        val sort = SortFilter()
        assertEquals("default" to "DESC", sort.selected)
    }
}
