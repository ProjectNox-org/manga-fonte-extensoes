package eu.kanade.tachiyomi.extension.pt.instahentai

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InstaHentaiTest {

    private val baseUrl = "https://instahentai.com"

    @Test
    fun testExtractProtectorTokenUrlFromRedirectLink() {
        val html = """
            <div class="cap">
              <a href="https://colchoesmarta.com/jump/cmshqr0tv000001mk3584hzlh?a=ler-isekai-manless-capitulo-1/%3Ftoken%3D396405&amp;u=https://instahentai.com/ler/ler-isekai-manless-capitulo-1/" rel="nofollow">
                <noscript><img src="https://instahentai.com/protetor.webp"></noscript>
                <img class="lazyload" id="nolzy" src="data:image/svg+xml,%3Csvg%3E%3C/svg%3E" data-src="https://instahentai.com/protetor.webp">
              </a>
            </div>
        """.trimIndent()

        val result = extractProtectorTokenUrl(Jsoup.parse(html, baseUrl), baseUrl)
        assertEquals("https://instahentai.com/ler/ler-isekai-manless-capitulo-1/?token=396405", result)
    }

    @Test
    fun testExtractProtectorTokenUrlDirectSameHost() {
        val html = """
            <div class="cap">
              <a href="https://instahentai.com/ler/ler-wireless-onahole-capitulo-1/?token=836463">
                <img src="https://instahentai.com/protetor.webp">
              </a>
            </div>
        """.trimIndent()

        val result = extractProtectorTokenUrl(Jsoup.parse(html, baseUrl), baseUrl)
        assertEquals("https://instahentai.com/ler/ler-wireless-onahole-capitulo-1/?token=836463", result)
    }

    @Test
    fun testExtractProtectorTokenUrlRejectsExternalTargetHost() {
        val html = """
            <div class="cap">
              <a href="https://colchoesmarta.com/jump/abc?a=https://evil.example/ler/fake/?token=123">
                <img src="https://instahentai.com/protetor.webp">
              </a>
            </div>
        """.trimIndent()

        assertNull(extractProtectorTokenUrl(Jsoup.parse(html, baseUrl), baseUrl))
    }

    @Test
    fun testExtractProtectorTokenUrlReturnsNullWhenMissing() {
        val html = """
            <div class="cap">
              <img src="https://instahentai.com/protetor.webp">
            </div>
        """.trimIndent()

        assertNull(extractProtectorTokenUrl(Jsoup.parse(html, baseUrl), baseUrl))
    }

    @Test
    fun testParsePageUrlsDeduplicatesAndIgnoresPlaceholders() {
        val html = """
            <div class="cap">
              <img src="https://instahentai.com/protetor.webp">
              <noscript><img alt="Page 1" src="https://cdn.instahentai.com/static/17816/1/01.jpg"></noscript>
              <img class="lazyload" src="data:image/svg+xml,%3Csvg%3E%3C/svg%3E" data-src="https://cdn.instahentai.com/static/17816/1/01.jpg">
              <img class="lazyload" src="data:image/svg+xml,%3Csvg%3E%3C/svg%3E" data-src="https://cdn.instahentai.com/static/17816/1/02.jpg">
              <img class="lazyload" src="data:image/svg+xml,%3Csvg%3E%3C/svg%3E" data-src="//cdn.instahentai.com/static/17816/1/03.webp">
              <img src="https://instahentai.com/wp-content/uploads/2024/08/cover.webp">
            </div>
        """.trimIndent()

        val pages = parsePageUrls(Jsoup.parse(html, baseUrl), baseUrl)
        assertEquals(
            listOf(
                "https://cdn.instahentai.com/static/17816/1/01.jpg",
                "https://cdn.instahentai.com/static/17816/1/02.jpg",
                "https://cdn.instahentai.com/static/17816/1/03.webp",
            ),
            pages,
        )
    }

    @Test
    fun testParseMangasAndHelpers() {
        val html = """
            <article class="item card_item">
              <a href="https://instahentai.com/serie/isekai-manless/" aria-label="Isekai Manless">
                <img src="data:image/svg+xml,%3Csvg%3E%3C/svg%3E" data-src="/wp-content/uploads/2024/08/isekai-manless.webp">
              </a>
            </article>
        """.trimIndent()

        val mangas = parseMangas(Jsoup.parse(html, baseUrl), baseUrl)
        assertEquals(1, mangas.size)
        assertEquals("Isekai Manless", mangas[0].title)
        assertEquals("/serie/isekai-manless/", mangas[0].url)
        assertEquals("https://instahentai.com/wp-content/uploads/2024/08/isekai-manless.webp", mangas[0].thumbnailUrl)
        assertEquals(12.5f, parseChapterNumber("/ler/ler-foo-capitulo-12.5/"), 0.001f)
    }
}
