package eu.kanade.tachiyomi.extension.pt.xxxyaoi

import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.Base64

class XXXYaoiRegressionTest {

    private fun fixture(name: String): String = File("test/fixtures/$name").readText()

    private fun testChapter(url: String, memo: JsonObject = buildJsonObject {}): SChapter =
        SChapter(url = url, name = "Cap", chapterNumber = 1f, dateUpload = 0L, memo = memo)

    @Test fun resolvesMemoAndLegacyChapterUrls() {
        val withMemo = testChapter(
            url = "cap-01",
            memo = buildJsonObject { put("mangaPath", "/bl/minha-obra/") },
        )
        assertEquals(
            "https://3xyaoi.com/bl/minha-obra/cap-01/",
            resolveChapterUrl("https://3xyaoi.com", withMemo),
        )

        val legacyPath = testChapter(url = "/bl/minha-obra/cap-01/")
        assertEquals(
            "https://3xyaoi.com/bl/minha-obra/cap-01/",
            resolveChapterUrl("https://3xyaoi.com/", legacyPath),
        )

        val legacyAbsolute = testChapter(url = "https://3xyaoi.com/bl/minha-obra/cap-01/")
        assertEquals(
            "https://3xyaoi.com/bl/minha-obra/cap-01/",
            resolveChapterUrl("https://3xyaoi.com", legacyAbsolute),
        )

        val missingMemo = testChapter(url = "cap-01")
        assertThrows(IOException::class.java) {
            resolveChapterUrl("https://3xyaoi.com", missingMemo)
        }
    }

    @Test fun mergesSiteHeadersIntoImageRequest() {
        val request = buildImageRequest(
            Page(0, "https://3xyaoi.com/bl/obra/cap-1/#%7B%7D", "https://3xyaoi.com/WP-manga/data/1.webp"),
            "UA",
            mapOf("X-Custom-Token" to "abc123"),
        )
        assertEquals("abc123", request.header("X-Custom-Token"))
        assertEquals("image/*", request.header("Accept"))
        assertEquals("https://3xyaoi.com/bl/obra/cap-1/", request.header("Referer"))
    }

    @Test fun parsesCurrentEncryptedChapterRows() {
        val document = Jsoup.parse(
            fixture("series-current.html"),
            "https://3xyaoi.com/bl/love-me-like-you-owe-me/",
        )
        val chapters = parseChapters(document)
        assertEquals(1, chapters.size)
        val chapter = chapters.first()
        assertEquals("capitulo-20", chapter.url)
        assertEquals("Capítulo 20", chapter.name)
        assertEquals(20f, chapter.chapterNumber)
        assertEquals(listOf("Polar Scan"), chapter.scanlators)
        assertTrue(chapter.dateUpload > 0)
        assertNull(chapter.thumbnail)
        assertEquals("/bl/love-me-like-you-owe-me/", chapter.memo["mangaPath"]?.let { (it as kotlinx.serialization.json.JsonPrimitive).content })
    }

    @Test fun parsesLegacyPlainAndReversedChapterRows() {
        val absolute = "https://3xyaoi.com/bl/serie/capitulo-2/"
        val encoded = Base64.getEncoder().encodeToString(absolute.toByteArray().reversedArray())
        val html = """
            <!DOCTYPE html><html><body>
            <ul>
              <li><a href="/bl/serie/capitulo-1/"><header><span>Capítulo 1</span></header><time>11/12/2026</time></a></li>
              <li><a href="#cap" data-old="$encoded"><header><span>Capítulo 2</span></header></a></li>
            </ul>
            <div class="xyaoi-prop-row"><span class="xyaoi-prop-label">SCAN</span><span class="xyaoi-prop-value">Polar Scan</span></div>
            </body></html>
        """.trimIndent()
        val document = Jsoup.parse(html, "https://3xyaoi.com/bl/serie/")
        val chapters = parseChapters(document)
        assertEquals(listOf("capitulo-1", "capitulo-2"), chapters.map { it.url })
        assertEquals(listOf("Capítulo 1", "Capítulo 2"), chapters.map { it.name })
        assertEquals(listOf(1f, 2f), chapters.map { it.chapterNumber })
    }

    @Test fun parsesChapterNumbersWithoutInvalidDefaults() {
        assertEquals(41f, parseChapterNumber("Capítulo 41 Side 07 Fim", "capitulo-41-side-07-fim"))
        assertEquals(20f, parseChapterNumber("Capítulo 20", "capitulo-20"))
        assertEquals(7.5f, parseChapterNumber("Capítulo 7,5", "capitulo-7-5"))
        assertEquals(-1f, parseChapterNumber("Extra", "extra"))
    }

    @Test fun parsesCatalogCardsWithLazyCoversAndStatus() {
        val html = """
            <!DOCTYPE html><html><body><div id="xyaoi-cards-container">
              <div class="xyaoi-card">
                <a href="https://3xyaoi.com/bl/ballerino/" class="xyaoi-card-thumb-link">
                  <img src="/wp-content/uploads/placeholder.gif" data-src="https://3xyaoi.com/wp-content/uploads/2026/10/011-2-350x476.jpg" alt="Ballerino">
                  <span class="xyaoi-badge-status status-hiatus">Em Hiatus</span>
                </a>
              </div>
              <div class="xyaoi-card">
                <a href="https://3xyaoi.com/bl/incomplete-combustion/" class="xyaoi-card-thumb-link">
                  <img src="data:image/gif;base64,AAAA" data-lazy-src="//3xyaoi.com/wp-content/uploads/2025/05/tall.webp" alt="Incomplete Combustion">
                  <span class="xyaoi-badge-status status-ongoing">Em Andamento</span>
                </a>
              </div>
            </div></body></html>
        """.trimIndent()
        val document = Jsoup.parse(html, "https://3xyaoi.com/biblioteca/")
        val cards = parseCatalogCards(document)
        assertEquals(2, cards.size)
        assertEquals("/bl/ballerino/", cards[0].url)
        assertEquals("Ballerino", cards[0].title)
        assertEquals("https://3xyaoi.com/wp-content/uploads/2026/10/011-2.jpg", cards[0].thumbnailUrl)
        assertEquals(keiyoushi.source.model.SManga.Status.ON_HIATUS, cards[0].status)
        assertEquals("/bl/incomplete-combustion/", cards[1].url)
        assertEquals("https://3xyaoi.com/wp-content/uploads/2025/05/tall.webp", cards[1].thumbnailUrl)
        assertEquals(keiyoushi.source.model.SManga.Status.ONGOING, cards[1].status)
    }

    @Test fun parsesCurrentVaultReaderFixture() {
        val document = Jsoup.parse(
            fixture("reader-vault.html"),
            "https://3xyaoi.com/bl/love-me-like-you-owe-me/capitulo-1/",
        )
        val result = decodeReaderPages(document, "https://3xyaoi.com")
        assertNotNull(result)
        result!!
        assertEquals("vault-structural", result.format)
        assertEquals(37, result.urls.size)
        assertEquals("0x4AAAAAAGPJBDLMpl2XEwG_", result.siteKey)
        assertEquals(mapOf("X-XY-R" to "rc359bf86fc"), result.headers)
        assertTrue(result.urls.all { IMAGE_PATH in it })
        assertTrue(result.urls.none { "warning_app" in it || "decoy" in it || "http.cat" in it })
        assertTrue(result.urls.distinct().size == result.urls.size)
        assertTrue(result.urls.first().contains("/2989-Sem-T"))
        assertTrue(result.urls.last().contains("/3025-Sem-T"))
    }

    @Test fun parsesLegacyAndCurrentLibraryConfig() {
        val current = decodeLibraryConfig(
            Jsoup.parse(fixture("library-current.html"), "https://3xyaoi.com/biblioteca/"),
        )
        assertNotNull(current)
        current!!
        assertEquals("p_89aaac68", current.tokenName)
        assertEquals("p_96c44bb3", current.tokenValue)
        assertEquals("p_5ba99b90", current.checksumName)
        assertEquals(39, current.pageFactor)
        assertEquals(27, current.searchFactor)
        assertEquals(50, current.statusFactor)
        assertEquals(24, current.genreFactor)
        assertEquals(6850, current.checksumBase)
        assertEquals("p_431324c2", current.cookieName)
        assertEquals("p_44d1de59", current.cookieValue)
        assertEquals(6928, current.checksum(2, "", "", ""))

        val legacyJson = """{"f0":"tok","f1":"val","f2":"sum","n3":2,"n4":3,"n5":4,"n6":5,"n7":10,"c8":"ck","c9":"cv"}"""
        val legacyValue = "v3~" + Base64.getEncoder().encodeToString(legacyJson.toByteArray()).reversed()
        val legacy = decodeLibraryConfig(
            Jsoup.parse(
                """<div id="xyaoi-cards-container" data-xy-v3="$legacyValue"></div>""",
                "https://3xyaoi.com/biblioteca/",
            ),
        )
        assertNotNull(legacy)
        legacy!!
        assertEquals("tok", legacy.tokenName)
        assertEquals("cv", legacy.cookieValue)
        assertEquals(10 + 1 * 2, legacy.checksum(1, "", "", ""))
    }

    @Test fun encodesReaderImagesMetadataRoundTrip() {
        val meta = ReaderImages("site-key", mapOf("X-XY-R" to "token"))
        val json = encodeReaderImages(meta)
        val chapter = "https://3xyaoi.com/bl/obra/cap-1/".toHttpUrl()
        val pageUrl = chapter.newBuilder().fragment(json).build().toString()
        val decoded = decodeReaderImages(pageUrl.toHttpUrl().fragment)
        assertEquals(meta.siteKey, decoded?.siteKey)
        assertEquals(meta.headers, decoded?.headers)
        assertNull(decodeReaderImages(null))
    }

    @Test fun rejectsBrokenLayoutsWithDescriptiveErrors() {
        val document = Jsoup.parse("<html><body><p>Página de erro</p></body></html>", "https://3xyaoi.com/")
        assertNull(decodeReaderPages(document, "https://3xyaoi.com"))
        assertFalse(document.isCloudflareChallenge())
    }
}
