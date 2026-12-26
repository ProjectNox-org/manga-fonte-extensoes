package eu.kanade.tachiyomi.extension.pt.nhentaibr

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NhentaiBRTest {

    @Test
    fun `pageUrl builds single slash paths without page query`() {
        assertEquals("https://nhentai.net.br/popular/", NhentaiBR.pageUrl("https://nhentai.net.br/popular/", 1))
        assertEquals("https://nhentai.net.br/popular/page/2/", NhentaiBR.pageUrl("https://nhentai.net.br/popular/", 2))
        assertEquals("https://nhentai.net.br/ultimos/page/3/", NhentaiBR.pageUrl("https://nhentai.net.br/ultimos/", 3))
        assertFalse(NhentaiBR.pageUrl("https://nhentai.net.br/popular/", 4).contains("?page="))
        assertFalse(NhentaiBR.pageUrl("https://nhentai.net.br/popular/", 4).contains("//page/"))
    }

    @Test
    fun `searchUrl avoids unnecessary page 1 segment`() {
        assertEquals("https://nhentai.net.br/?s=naruto", NhentaiBR.searchUrl("https://nhentai.net.br", 1, "naruto").toString())
        assertEquals("https://nhentai.net.br/page/2/?s=naruto", NhentaiBR.searchUrl("https://nhentai.net.br", 2, "naruto").toString())
    }

    @Test
    fun `parseMangas excludes ads, deduplicates, and reads next page`() {
        val html = """
            <html><body>
            <div class="lista"><ul>
              <li><div class="thumb-conteudo"><a href="https://filmeshentai.com/delivery/click?id=1">
                <span class="thumb-imagem"><img class="wp-post-image" src="https://ads/1.jpg"></span>
                <span class="thumb-titulo">AD</span>
              </a></div></li>
              <li><div class="thumb-conteudo"><a href="https://nhentai.net.br/obra-a/">
                <span class="thumb-imagem"><img class="wp-post-image" data-src="https://nhentai.net.br/wp-content/uploads/a-300x400.jpg"></span>
                <span class="thumb-titulo">Obra A</span>
              </a></div></li>
              <li><div class="thumb-conteudo"><a href="https://nhentai.net.br/obra-a/">
                <span class="thumb-imagem"><img class="wp-post-image" src="https://nhentai.net.br/wp-content/uploads/a.jpg"></span>
                <span class="thumb-titulo">Obra A Dup</span>
              </a></div></li>
              <li><div class="thumb-conteudo"><a href="https://nhentai.net.br/obra-b/">
                <span class="thumb-imagem"><img class="wp-post-image" src="https://nhentai.net.br/wp-content/uploads/b.webp"></span>
                <span class="thumb-titulo">Obra B</span>
              </a></div></li>
            </ul></div>
            <ul class="paginacao"><li class="next"><a href="https://nhentai.net.br/popular/page/2/">»</a></li></ul>
            </body></html>
        """.trimIndent()
        val page = NhentaiBR.parseMangas(Jsoup.parse(html, "https://nhentai.net.br/popular/"), "https://nhentai.net.br")
        assertTrue(page.hasNextPage)
        assertEquals(listOf("/obra-a/", "/obra-b/"), page.mangas.map { it.url })
        assertEquals("https://nhentai.net.br/wp-content/uploads/a.jpg", page.mangas.first().thumbnailUrl)
    }

    @Test
    fun `parseMangas sets hasNextPage false when pager ends`() {
        val html = """
            <html><body>
            <div class="lista"><ul>
              <li><div class="thumb-conteudo"><a href="https://nhentai.net.br/obra-z/">
                <span class="thumb-imagem"><img class="wp-post-image" src="https://nhentai.net.br/z.jpg"></span>
                <span class="thumb-titulo">Obra Z</span>
              </a></div></li>
            </ul></div>
            <ul class="paginacao"></ul>
            </body></html>
        """.trimIndent()
        val page = NhentaiBR.parseMangas(Jsoup.parse(html, "https://nhentai.net.br/popular/page/523/"), "https://nhentai.net.br")
        assertFalse(page.hasNextPage)
        assertEquals(1, page.mangas.size)
    }

    @Test
    fun `isCatalogFallback detects empty search fallback without rejecting taxonomy matches`() {
        val baseUrl = "https://nhentai.net.br"
        val baselineDoc = Jsoup.parse(
            """
            <html><body class="search search-results wp-theme-tema-a43_6">
            <h1 class="pagina-titulo">8909 - Resultados para: <strong></strong></h1>
            <div class="lista"><ul>
              <li><div class="thumb-conteudo"><a href="https://nhentai.net.br/obra-1/">
                <span class="thumb-imagem"><img class="wp-post-image" src="https://nhentai.net.br/1.jpg"></span>
                <span class="thumb-titulo">Obra 1</span>
              </a></div></li>
              <li><div class="thumb-conteudo"><a href="https://nhentai.net.br/obra-2/">
                <span class="thumb-imagem"><img class="wp-post-image" src="https://nhentai.net.br/2.jpg"></span>
                <span class="thumb-titulo">Obra 2</span>
              </a></div></li>
            </ul></div>
            </body></html>
            """.trimIndent(),
            "$baseUrl/?s=",
        )
        val baseline = NhentaiBR.parseCatalogBaseline(baselineDoc, NhentaiBR.parseMangas(baselineDoc, baseUrl))
        assertEquals(8909, baseline.count)
        assertFalse(NhentaiBR.isSearchNoResults(baselineDoc))

        val fallbackDoc = Jsoup.parse(
            """
            <html><body class="search search-no-results wp-theme-tema-a43_6">
            <h1 class="pagina-titulo">8909 - Resultados para: <strong>zxqv998123notfound</strong></h1>
            <div class="lista"><ul>
              <li><div class="thumb-conteudo"><a href="https://nhentai.net.br/obra-1/">
                <span class="thumb-imagem"><img class="wp-post-image" src="https://nhentai.net.br/1.jpg"></span>
                <span class="thumb-titulo">Obra 1</span>
              </a></div></li>
              <li><div class="thumb-conteudo"><a href="https://nhentai.net.br/obra-2/">
                <span class="thumb-imagem"><img class="wp-post-image" src="https://nhentai.net.br/2.jpg"></span>
                <span class="thumb-titulo">Obra 2</span>
              </a></div></li>
            </ul></div>
            </body></html>
            """.trimIndent(),
            "$baseUrl/?s=zxqv998123notfound",
        )
        val fallbackPage = NhentaiBR.parseMangas(fallbackDoc, baseUrl)
        assertTrue(NhentaiBR.isSearchNoResults(fallbackDoc))
        assertTrue(NhentaiBR.isCatalogFallback(NhentaiBR.parseResultCount(fallbackDoc), fallbackPage, 1, baseline))
        assertTrue(NhentaiBR.isCatalogFallback(NhentaiBR.parseResultCount(fallbackDoc), fallbackPage, 2, baseline))

        val taxonomyDoc = Jsoup.parse(
            """
            <html><body class="search search-no-results wp-theme-tema-a43_6">
            <h1 class="pagina-titulo">17 - Resultados para: <strong>colorido</strong></h1>
            <div class="lista"><ul>
              <li><div class="thumb-conteudo"><a href="https://nhentai.net.br/obra-colorida/">
                <span class="thumb-imagem"><img class="wp-post-image" src="https://nhentai.net.br/c.jpg"></span>
                <span class="thumb-titulo">Sex no Yoshuu</span>
              </a></div></li>
            </ul></div>
            </body></html>
            """.trimIndent(),
            "$baseUrl/?s=colorido",
        )
        val taxonomyPage = NhentaiBR.parseMangas(taxonomyDoc, baseUrl)
        assertTrue(NhentaiBR.isSearchNoResults(taxonomyDoc))
        assertFalse(NhentaiBR.isCatalogFallback(NhentaiBR.parseResultCount(taxonomyDoc), taxonomyPage, 1, baseline))

        assertFalse(NhentaiBR.isCatalogFallback(null, fallbackPage, 1, baseline))
        assertFalse(NhentaiBR.isCatalogFallback(8909, NhentaiBR.parseMangas(taxonomyDoc, baseUrl), 1, baseline))
    }

    @Test
    fun `parseResultCount handles formatted integers and missing headers`() {
        assertEquals(
            8909,
            NhentaiBR.parseResultCount(Jsoup.parse("""<h1 class="pagina-titulo">8.909 - Resultados para: <strong>abc</strong></h1>""")),
        )
        assertEquals(
            null,
            NhentaiBR.parseResultCount(Jsoup.parse("""<h1 class="pagina-titulo">Sem contagem</h1>""")),
        )
    }
}
