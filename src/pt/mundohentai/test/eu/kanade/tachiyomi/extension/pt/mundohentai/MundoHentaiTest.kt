package eu.kanade.tachiyomi.extension.pt.mundohentai

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MundoHentaiTest {

    private val baseUrl = "https://mundohentaioficial.com"

    @Test
    fun `parseSearchResultCount reads heading count`() {
        val doc = Jsoup.parse(
            """<html><body><h1 class="pagina-titulo">3340 - Resultados para: <strong>zxqv998123notfound</strong></h1></body></html>""",
            "$baseUrl/?s=zxqv998123notfound",
        )
        assertEquals(3340, parseSearchResultCount(doc))

        val narrow = Jsoup.parse(
            """<html><body><h1 class="pagina-titulo">8 - Resultados para: <strong>naruto</strong></h1></body></html>""",
            "$baseUrl/?s=naruto",
        )
        assertEquals(8, parseSearchResultCount(narrow))

        val empty = Jsoup.parse(
            """<html><body><h1 class="pagina-titulo">3340 - Resultados para: <strong></strong></h1></body></html>""",
            "$baseUrl/?s=",
        )
        assertEquals(3340, parseSearchResultCount(empty))

        val missing = Jsoup.parse("<html><body></body></html>", "$baseUrl/page/2/?s=naruto")
        assertNull(parseSearchResultCount(missing))
    }

    @Test
    fun `isSearchFallback flags unfiltered catalog fallback and preserves valid searches`() {
        assertTrue(isSearchFallback(page = 1, resultCount = 3340, catalogCount = 3340))
        assertTrue(isSearchFallback(page = 2, resultCount = 3340, catalogCount = 3340))
        assertTrue(isSearchFallback(page = 1, resultCount = 0, catalogCount = null))
        assertTrue(isSearchFallback(page = 2, resultCount = null, catalogCount = null))

        // Valid narrow search (even when WordPress puts search-no-results on body)
        assertFalse(isSearchFallback(page = 1, resultCount = 8, catalogCount = null))
        // Valid multi-page search (e.g. "milf" = 648 < 3340)
        assertFalse(isSearchFallback(page = 1, resultCount = 648, catalogCount = 3340))
        assertFalse(isSearchFallback(page = 2, resultCount = 648, catalogCount = 3340))
    }

    @Test
    fun `extractDetailThumbnailUrl prefers cover image and falls back cleanly`() {
        val withCover = Jsoup.parse(
            """
            <html>
              <head><meta property="og:image" content="$baseUrl/og.jpg" /></head>
              <body>
                <div class="post-box">
                  <div class="post-capa">
                    <img src="$baseUrl/wp-content/uploads/2026/12/01-11.jpg" />
                  </div>
                </div>
              </body>
            </html>
            """.trimIndent(),
            "$baseUrl/obra/",
        )
        assertEquals("$baseUrl/wp-content/uploads/2026/12/01-11.jpg", extractDetailThumbnailUrl(withCover, "$baseUrl/thumb.jpg"))

        val withLazyCover = Jsoup.parse(
            """
            <html><body>
              <div class="post-box">
                <div class="post-capa">
                  <img src="data:image/gif;base64,R0lGODlhAQABAAAAACw=" data-src="/wp-content/uploads/lazy.jpg" />
                </div>
              </div>
            </body></html>
            """.trimIndent(),
            "$baseUrl/obra/",
        )
        assertEquals("$baseUrl/wp-content/uploads/lazy.jpg", extractDetailThumbnailUrl(withLazyCover, "$baseUrl/thumb.jpg"))

        val withOgOnly = Jsoup.parse(
            """
            <html>
              <head><meta property="og:image" content="$baseUrl/wp-content/uploads/og-cover.jpg" /></head>
              <body><div class="post-box"><div class="post-capa"></div></div></body>
            </html>
            """.trimIndent(),
            "$baseUrl/obra/",
        )
        assertEquals("$baseUrl/wp-content/uploads/og-cover.jpg", extractDetailThumbnailUrl(withOgOnly, "$baseUrl/thumb.jpg"))

        val empty = Jsoup.parse("<html><body><div class=\"post-box\"></div></body></html>", "$baseUrl/obra/")
        assertEquals("$baseUrl/thumb.jpg", extractDetailThumbnailUrl(empty, "$baseUrl/thumb.jpg"))
    }

    @Test
    fun `extractDetailAuthor ignores login links and preserves real artist links`() {
        val loggedOut = Jsoup.parse(
            """
            <div class="post-box">
              <ul class="post-itens">
                <li><strong>Artista:</strong> <a href="$baseUrl/entrar">Login</a> ou <a href="$baseUrl/cadastro">Registre-se</a> para visualizar.</li>
              </ul>
            </div>
            """.trimIndent(),
            "$baseUrl/obra/",
        )
        assertNull(extractDetailAuthor(loggedOut.select("div.post-box")))

        val loggedIn = Jsoup.parse(
            """
            <div class="post-box">
              <ul class="post-itens">
                <li><strong>Artista:</strong> <a href="$baseUrl/artista/shindol/">ShindoL</a><a href="$baseUrl/artista/guest/">Guest</a></li>
              </ul>
            </div>
            """.trimIndent(),
            "$baseUrl/obra/",
        )
        assertEquals("ShindoL, Guest", extractDetailAuthor(loggedIn.select("div.post-box")))
    }
}
