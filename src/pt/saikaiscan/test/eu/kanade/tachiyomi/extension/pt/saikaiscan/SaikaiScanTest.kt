package eu.kanade.tachiyomi.extension.pt.saikaiscan

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SaikaiScanTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `buildReleaseUrl includes all reader query parameters required by nginx`() {
        val url = SaikaiScan.buildReleaseUrl("https://api.housesaikai.net", "26819")
        assertEquals("/api/releases/26819", url.encodedPath)
        assertEquals("1", url.queryParameter("reading"))
        assertEquals("1", url.queryParameter("pageview"))
        assertEquals("2", url.queryParameter("format"))
        assertEquals(
            "story.separators.releases,story.separatorType,editors,translators,revisors,checkers,releaseImages",
            url.queryParameter("relationships"),
        )
        assertEquals("1", url.queryParameter("cache"))
    }

    @Test
    fun `ReleaseResult parses reader response with nested story and release_images`() {
        val payload = """
            {
              "data": {
                "id": 26819,
                "title": "Renascimento",
                "chapter": "1",
                "slug": "capitulo-01-renascimento",
                "is_active": 1,
                "published_at": "2017-12-01T13:36:38.000000Z",
                "story": {"id": 80, "slug": "contos-de-demonios-e-deuses", "separators": []},
                "release_images": [
                  {"id": 16610, "image": "media/manhuas/tdg/cap-01/01.webp", "order": 1},
                  {"id": 16611, "image": "media/manhuas/tdg/cap-01/02.webp", "order": 2}
                ]
              }
            }
        """.trimIndent()
        val parsed = json.decodeFromString<ReleaseResult>(payload)
        val images = parsed.data?.releaseImages.orEmpty()
        assertEquals(2, images.size)
        assertEquals("media/manhuas/tdg/cap-01/01.webp", images[0].image)
        assertEquals("media/manhuas/tdg/cap-01/02.webp", images[1].image)
    }

    @Test
    fun `buildSearchUrl omits empty or blank q parameter and keeps non-blank query`() {
        val emptyQuery = SaikaiScan.buildSearchUrl("https://api.housesaikai.net", 1, "")
        assertNull(emptyQuery.queryParameter("q"))

        val blankQuery = SaikaiScan.buildSearchUrl("https://api.housesaikai.net", 1, "   ")
        assertNull(blankQuery.queryParameter("q"))

        val nonBlankQuery = SaikaiScan.buildSearchUrl("https://api.housesaikai.net", 2, "demons")
        assertEquals("demons", nonBlankQuery.queryParameter("q"))
        assertEquals("2", nonBlankQuery.queryParameter("page"))
    }

    @Test
    fun `PaginatedStories allows empty or missing data without crashing`() {
        val empty = json.decodeFromString<PaginatedStories>("""{"data":[]}""")
        assertNull(empty.data?.firstOrNull())

        val missing = json.decodeFromString<PaginatedStories>("""{}""")
        assertNull(missing.data?.firstOrNull())
    }
}
