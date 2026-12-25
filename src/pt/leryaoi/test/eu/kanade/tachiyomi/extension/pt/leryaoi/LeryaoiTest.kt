package eu.kanade.tachiyomi.extension.pt.leryaoi

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

class LeryaoiTest {

    private val dateFormatter = DateTimeFormatter.ofPattern("d 'de' MMMM 'de' yyyy", Locale.forLanguageTag("pt-BR"))

    @Test
    fun `chapter date format parses single and double digit PT-BR dates`() {
        assertEquals(LocalDate.of(2026, 12, 9), LocalDate.parse("9 de dezembro de 2026", dateFormatter))
        assertEquals(LocalDate.of(2026, 1, 25), LocalDate.parse("25 de janeiro de 2026", dateFormatter))
    }

    @Test
    fun `status selector targets Concluido instead of Lancamento`() {
        val html = """
            <html><body>
              <div class="post-content_item">
                <div class="summary-heading"><h5>Lançamento</h5></div>
                <div class="summary-content">2025</div>
              </div>
              <div class="post-status">
                <div class="post-content_item">
                  <div class="summary-heading"><h5>Status</h5></div>
                  <div class="summary-content">Concluído</div>
                </div>
              </div>
            </body></html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "https://leryaoi.net/bl/a-poisoning-love/")
        val status = doc.selectFirst("div.post-status .summary-heading:contains(Status) + .summary-content")?.text()?.trim()
        assertEquals("Concluído", status)
    }

    @Test
    fun `archive and search selectors match real Leryaoi HTML`() {
        val popHtml = """
            <div class="page-item-detail manga">
              <div id="manga-item-480" class="item-thumb c-image-hover" data-post-id="480">
                <a href="https://leryaoi.net/bl/amor-a-venda/" title="Amor à Venda">
                  <img src="https://leryaoi.net/wp-content/uploads/2026/12/ler-amor-a-venda-yaoi-online-360x480.webp">
                </a>
              </div>
              <div class="post-title"><h3 class="h5"><a href="https://leryaoi.net/bl/amor-a-venda/">Amor à Venda</a></h3></div>
            </div>
        """.trimIndent()
        val popDoc = Jsoup.parse(popHtml, "https://leryaoi.net/bl/?m_orderby=views")
        val popItem = popDoc.selectFirst("div.page-item-detail, .manga__item, .c-tabs-item__content")!!
        assertEquals("Amor à Venda", popItem.selectFirst(".post-title a")?.text())
        assertEquals("https://leryaoi.net/bl/amor-a-venda/", popItem.selectFirst(".post-title a")?.attr("abs:href"))

        val searchHtml = """
            <div class="row c-tabs-item__content">
              <div class="tab-thumb c-image-hover">
                <a href="https://leryaoi.net/bl/trocando-carinhos/" title="Trocando Carinhos">
                  <img src="https://leryaoi.net/wp-content/uploads/2026/12/cover-193x278.webp">
                </a>
              </div>
              <div class="tab-summary">
                <div class="post-title"><h3 class="h4"><a href="https://leryaoi.net/bl/trocando-carinhos/">Trocando Carinhos</a></h3></div>
              </div>
            </div>
        """.trimIndent()
        val searchDoc = Jsoup.parse(searchHtml, "https://leryaoi.net/?s=amor&post_type=wp-manga")
        val searchItem = searchDoc.selectFirst("div.page-item-detail, .manga__item, .c-tabs-item__content")!!
        assertEquals("Trocando Carinhos", searchItem.selectFirst(".post-title a")?.text())
    }

    @Test
    fun `reader selector extracts cdn webp chapter images`() {
        val html = """
            <div class="reading-content">
              <div class="page-break no-gaps">
                <img id="image-0" src="https://cdn.leryaoi.net/chapters/manga_6b170b7ae0c63/97f0bc119f98a23f0921a738c7992b7d/001.webp" class="wp-manga-chapter-img">
              </div>
              <div class="page-break no-gaps">
                <img id="image-1" src="https://cdn.leryaoi.net/chapters/manga_6b170b7ae0c63/97f0bc119f98a23f0921a738c7992b7d/002.webp" class="wp-manga-chapter-img">
              </div>
            </div>
        """.trimIndent()
        val imgs = Jsoup.parse(html, "https://leryaoi.net/bl/a-poisoning-love/capitulo-05/")
            .select("div.page-break img")
            .map { it.attr("abs:src") }
        assertEquals(2, imgs.size)
        assertTrue(imgs[0].endsWith("/001.webp"))
        assertTrue(imgs[1].endsWith("/002.webp"))
    }

    @Test
    fun `filter genre selector extracts genero links from header and footer`() {
        val html = """
            <html><body>
              <header><nav><a href="https://leryaoi.net/genero/manhwa-yaoi/">Manhwa Yaoi</a></nav></header>
              <footer><ul class="ly-footer__links"><li><a href="https://leryaoi.net/genero/romance/">Romance</a></li></ul></footer>
            </body></html>
        """.trimIndent()
        val genres = Jsoup.parse(html, "https://leryaoi.net/bl/")
            .select("header, footer")
            .select("a[href*='/genero/']")
            .map { it.text().trim() }
        assertEquals(listOf("Manhwa Yaoi", "Romance"), genres)
    }
}
