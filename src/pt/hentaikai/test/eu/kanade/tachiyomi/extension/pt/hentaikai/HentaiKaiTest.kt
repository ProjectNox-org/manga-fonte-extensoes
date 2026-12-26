package eu.kanade.tachiyomi.extension.pt.hentaikai

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HentaiKaiTest {

    @Test
    fun testExtractImageUrlPriorityAndDataUriRejection() {
        val lazy = Jsoup.parse(
            """
            <img
              src="data:image/svg+xml,%3Csvg%3E%3C/svg%3E"
              data-lazy-src="https://hentaikai.com/lazy.webp"
              data-src="https://hentaikai.com/ds.webp">
            """.trimIndent(),
        ).selectFirst("img")!!
        assertEquals("https://hentaikai.com/lazy.webp", extractImageUrl(lazy))

        val dataSrc = Jsoup.parse(
            """<img src="data:image/svg+xml,%3Csvg%3E%3C/svg%3E" data-src="https://hentaikai.com/ds.webp">""",
        ).selectFirst("img")!!
        assertEquals("https://hentaikai.com/ds.webp", extractImageUrl(dataSrc))

        val plainSrc = Jsoup.parse(
            """<img src="https://hentaikai.com/plain.webp">""",
        ).selectFirst("img")!!
        assertEquals("https://hentaikai.com/plain.webp", extractImageUrl(plainSrc))

        val placeholderOnly = Jsoup.parse(
            """<img src="data:image/svg+xml,%3Csvg%3E%3C/svg%3E">""",
        ).selectFirst("img")!!
        assertNull(extractImageUrl(placeholderOnly))
    }

    @Test
    fun testParsePageUrlsGalleryPostIgnoresRecommended() {
        val doc = Jsoup.parse(
            """
            <main class="main">
              <div class="area-post-single">
                <div class="area-info-post-single">
                  <div class="box-serie-post">
                    <img src="data:image/svg+xml,%3Csvg%3E%3C/svg%3E" data-lazy-src="https://hentaikai.com/cover.webp">
                  </div>
                  <div class="info-post-photos">
                    <ul>
                      <li><a href="#g"><img class="lazy" data-src="https://hentaikai.com/01.webp"></a></li>
                      <li><a href="#g"><img class="lazy" data-src="https://hentaikai.com/02.webp"></a></li>
                      <li><a href="#g"><img class="lazy" data-src="https://hentaikai.com/02.webp"></a></li>
                    </ul>
                  </div>
                </div>
                <div class="recommended-posts">
                  <article class="card-serie">
                    <img src="data:image/svg+xml,%3Csvg%3E%3C/svg%3E" data-lazy-src="https://hentaikai.com/rec.webp">
                  </article>
                </div>
              </div>
            </main>
            """.trimIndent(),
        )

        assertEquals(
            listOf("https://hentaikai.com/01.webp", "https://hentaikai.com/02.webp"),
            parsePageUrls(doc),
        )
        assertEquals("https://hentaikai.com/cover.webp", extractThumbnailUrl(doc))
    }

    @Test
    fun testParsePageUrlsAdvertiserPostLazyAndNoscript() {
        val doc = Jsoup.parse(
            """
            <main class="main">
              <div class="area-post-single">
                <div class="area-info-post-single-advertiser">
                  <div class="sinopse-info">
                    <p>Sinopse<br>
                      <a href="https://pervcomix.com/click">
                        <img src="https://hentaikai.com/wp-content/uploads/2026/12/Capa-10.webp" alt="PervComix">
                      </a>
                      <a href="https://pervcomix.com/click">
                        <img
                          src="data:image/svg+xml,%3Csvg%3E%3C/svg%3E"
                          data-lazy-src="https://hentaikai.com/wp-content/uploads/2026/12/Pagina-01-11.webp">
                        <noscript><img src="https://hentaikai.com/wp-content/uploads/2026/12/Pagina-01-11.webp"></noscript>
                      </a>
                      <a href="https://pervcomix.com/click">
                        <img
                          src="data:image/svg+xml,%3Csvg%3E%3C/svg%3E"
                          data-lazy-src="https://hentaikai.com/wp-content/uploads/2026/12/Pagina-02-11.webp">
                      </a>
                    </p>
                  </div>
                </div>
                <div class="recommended-posts">
                  <article class="card-serie">
                    <img src="data:image/svg+xml,%3Csvg%3E%3C/svg%3E" data-lazy-src="https://hentaikai.com/rec.webp">
                  </article>
                </div>
              </div>
            </main>
            """.trimIndent(),
        )

        assertEquals(
            listOf(
                "https://hentaikai.com/wp-content/uploads/2026/12/Capa-10.webp",
                "https://hentaikai.com/wp-content/uploads/2026/12/Pagina-01-11.webp",
                "https://hentaikai.com/wp-content/uploads/2026/12/Pagina-02-11.webp",
            ),
            parsePageUrls(doc),
        )
        assertEquals(
            "https://hentaikai.com/wp-content/uploads/2026/12/Capa-10.webp",
            extractThumbnailUrl(doc),
        )
    }

    @Test
    fun testParsePageUrlsAnimePostReturnsEmpty() {
        val doc = Jsoup.parse(
            """
            <main class="main">
              <div class="area-post-single">
                <div class="area-info-post-single">
                  <div class="box-serie-post">
                    <img src="https://hentaikai.com/anime-cover.jpg">
                  </div>
                  <div class="list-posts-ep">
                    <img src="data:image/svg+xml,%3Csvg%3E%3C/svg%3E" data-lazy-src="https://hentaikai.com/ep1.jpg">
                  </div>
                </div>
                <div class="recommended-posts">
                  <img src="data:image/svg+xml,%3Csvg%3E%3C/svg%3E" data-lazy-src="https://hentaikai.com/rec.webp">
                </div>
              </div>
            </main>
            """.trimIndent(),
        )

        assertTrue(parsePageUrls(doc).isEmpty())
        assertEquals("https://hentaikai.com/anime-cover.jpg", extractThumbnailUrl(doc))
    }

    @Test
    fun testIsNoSearchResults() {
        val missDoc = Jsoup.parse(
            """
            <main class="main">
              <h2 class="text-pag"><strong>zzznonexistent99999xyz</strong> - Nenhum resultado</h2>
              <div class="text-pag">Sugestões de Leitura:</div>
              <article class="card-serie"><a href="https://hentaikai.com/sug/"><div class="box-info-serie"></div></a></article>
            </main>
            """.trimIndent(),
        )
        val hitDoc = Jsoup.parse(
            """
            <main class="main">
              <div class="filtro-botoes">
                <header class="title-section"><h4>88 - Resultados para: <span>naruto</span></h4></header>
              </div>
              <article class="card-serie"><a href="https://hentaikai.com/konoha/"><div class="box-info-serie"></div></a></article>
            </main>
            """.trimIndent(),
        )

        assertTrue(isNoSearchResults(missDoc, "zzznonexistent99999xyz"))
        assertFalse(isNoSearchResults(missDoc, ""))
        assertFalse(isNoSearchResults(hitDoc, "naruto"))
    }
}
