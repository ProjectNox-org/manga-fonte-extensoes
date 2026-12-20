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
}
