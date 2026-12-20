package eu.kanade.tachiyomi.extension.pt.xxxyaoi

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ReaderDecodersTest {

    @Test fun extractsLazyImageUrlsInPriorityOrderAndFiltersJunk() {
        val html = """
            <!DOCTYPE html><html><body><div class="reading-content">
              <img src="data:image/gif;base64,AAAA" data-src="https://3xyaoi.com/wp-content/uploads/WP-manga/data/1.jpg" data-lazy-src="https://3xyaoi.com/wp-content/uploads/WP-manga/data/lazy1.jpg">
              <img src="//cdn.3xyaoi.com/wp-content/uploads/WP-manga/data/2.jpg">
              <img srcset="https://3xyaoi.com/uploads/small.jpg 400w, https://3xyaoi.com/uploads/large.jpg 1200w" src="/wp-content/uploads/WP-manga/data/small.jpg">
              <img data-src="data:image/gif;base64,AAAA" src="/wp-content/uploads/WP-manga/data/3.jpg">
              <img src="https://3xyaoi.com/wp-content/uploads/logo.png">
              <img src="https://http.cat/403.jpg">
              <img src="https://3xyaoi.com/wp-content/uploads/WP-manga/data/1.jpg">
            </div></body></html>
        """.trimIndent()
        val document = Jsoup.parse(html, "https://3xyaoi.com/bl/obra/cap-1/")
        val urls = extractHtmlPageUrls(document)
        assertEquals(
            listOf(
                "https://3xyaoi.com/wp-content/uploads/WP-manga/data/1.jpg",
                "https://cdn.3xyaoi.com/wp-content/uploads/WP-manga/data/2.jpg",
                "https://3xyaoi.com/uploads/large.jpg",
                "https://3xyaoi.com/wp-content/uploads/WP-manga/data/3.jpg",
            ),
            urls,
        )
    }

    @Test fun extractsEscapedImageUrlsFromInlineScriptsAsLastFallback() {
        val html = """
            <!DOCTYPE html><html><body>
            <script>
              var pages = ["https:\/\/3xyaoi.com\/wp-content\/uploads\/WP-manga\/data\/a.jpg",
                           "https:\/\/3xyaoi.com\/wp-content\/uploads\/warning_app.jpg",
                           "https:\/\/http.cat\/403.jpg"];
            </script>
            </body></html>
        """.trimIndent()
        val document = Jsoup.parse(html, "https://3xyaoi.com/bl/obra/cap-1/")
        assertEquals(
            listOf("https://3xyaoi.com/wp-content/uploads/WP-manga/data/a.jpg"),
            extractHtmlPageUrls(document),
        )
    }

    @Test fun normalizesRelativeProtocolRelativeAndEscapedUrls() {
        assertEquals(
            "https://3xyaoi.com/wp-content/uploads/WP-manga/data/1.jpg",
            normalizePageUrl("/wp-content/uploads/WP-manga/data/1.jpg", "https://3xyaoi.com/bl/a/"),
        )
        assertEquals(
            "https://cdn.3xyaoi.com/img/1.jpg",
            normalizePageUrl("//cdn.3xyaoi.com/img/1.jpg", "https://3xyaoi.com/"),
        )
        assertEquals(
            "https://3xyaoi.com/wp-content/uploads/WP-manga/data/2.jpg",
            normalizePageUrl("""https:\/\/3xyaoi.com\/wp-content\/uploads\/WP-manga\/data\/2.jpg""", "https://3xyaoi.com/"),
        )
        assertNull(normalizePageUrl("data:image/gif;base64,AAAA", "https://3xyaoi.com/"))
        assertNull(normalizePageUrl("javascript:alert(1)", "https://3xyaoi.com/"))
        assertNull(normalizePageUrl("ftp://3xyaoi.com/1.jpg", "https://3xyaoi.com/"))
        assertNull(normalizePageUrl("https://3xyaoi.com/script.js", "https://3xyaoi.com/"))
        assertNull(normalizePageUrl("https://http.cat/403.jpg", "https://3xyaoi.com/"))
    }

    @Test fun detectsCloudflareChallengePagesAndBodies() {
        assertTrue(Jsoup.parse("<title>Just a moment...</title>").isCloudflareChallenge())
        assertTrue(Jsoup.parse("<title>Attention Required! | Cloudflare</title>").isCloudflareWafBlock())
        assertFalse(Jsoup.parse("<title>Attention Required! | Cloudflare</title>").isCloudflareChallenge())
        assertTrue(Jsoup.parse("""<script>window._cf_chl_opt={cvId:"3"};</script>""").isCloudflareChallenge())
        assertFalse(Jsoup.parse("<title>Love Me Like You Owe Me - XXX Yaoi</title>").isCloudflareChallenge())
        assertTrue(isCloudflareChallengeBody("<title>Just a moment...</title>window._cf_chl_opt={};challenge-platform"))
        assertFalse(isCloudflareChallengeBody("<title>Biblioteca - XXX Yaoi</title>"))
    }

    @Test fun decodesReversedBase64ChapterLinks() {
        val url = "https://3xyaoi.com/bl/serie/capitulo-3/"
        val encoded = Base64.getEncoder().encodeToString(url.toByteArray().reversedArray())
        assertEquals(url, decodeReversedBase64(encoded))
    }

    @Test fun readerDecoderFallsBackToHtmlImagesWhenScriptsAreMissing() {
        val document = Jsoup.parse(
            """<div class="reading-content"><img src="placeholder.gif" data-src="https://3xyaoi.com/wp-content/uploads/WP-manga/data/1.jpg"></div>""",
            "https://3xyaoi.com/bl/obra/cap-1/",
        )
        val result = decodeReaderPages(document, "https://3xyaoi.com")
        assertNotNull(result)
        assertEquals("html-fallback", result!!.format)
        assertEquals(listOf("https://3xyaoi.com/wp-content/uploads/WP-manga/data/1.jpg"), result.urls)
    }

    @Test fun refusesToTreatErrorPagesOrPlaceholdersAsPages() {
        val html = """
            <!DOCTYPE html><html><body>
            <div class="reading-content">
              <img src="data:image/gif;base64,AAAA" data-src="https://3xyaoi.com/wp-content/uploads/logo.png">
              <img src="https://http.cat/404.jpg">
            </div>
            </body></html>
        """.trimIndent()
        val document = Jsoup.parse(html, "https://3xyaoi.com/bl/obra/cap-1/")
        assertTrue(extractHtmlPageUrls(document).isEmpty())
        assertNull(decodeReaderPages(document, "https://3xyaoi.com"))
    }
}
