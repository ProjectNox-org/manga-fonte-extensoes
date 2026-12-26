package eu.kanade.tachiyomi.extension.pt.brasilhentai

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrasilHentaiTest {

    private val baseUrl = "https://brasilhentai.com"

    @Test
    fun isTufosAffiliateUrlMatchesOnlyTufosHosts() {
        assertTrue(isTufosAffiliateUrl("https://www.tufos.com.br/curtinhas/os-sacanas-petisco/?utm_source=brasilhentai2026"))
        assertTrue(isTufosAffiliateUrl("https://tufos.com.br/?utm_medium=AfiliadosTufos"))
        assertTrue(isTufosAffiliateUrl("http://WWW.TUFOS.COM.BR/quadrinhos/dona-mama/"))

        assertFalse(isTufosAffiliateUrl("https://brasilhentai.com/tufos-parodia/"))
        assertFalse(isTufosAffiliateUrl("https://faketufos.com.br/promo"))
        assertFalse(isTufosAffiliateUrl("https://tufos.com.br.evil.example/promo"))
        assertFalse(isTufosAffiliateUrl("/pagina-interna/"))
        assertFalse(isTufosAffiliateUrl(""))
    }

    @Test
    fun selectMangaArticlesFiltersTufosAffiliateCardsAndKeepsNormalPosts() {
        val html = """
            <html><body>
              <div class="content-area">
                <article id="post-125245">
                  <div class="blog-item-wrap">
                    <a href="https://brasilhentai.com/papai-noel-negao/" title="Papai Noel Negão"></a>
                    <div class="post-inner-content">
                      <div class="entry-content">
                        <h2>Um presente para a esposa.</h2>
                        <p><a href="https://www.tufos.com.br/curtinhas/os-sacanas-petisco/?utm_source=brasilhentai2026&amp;utm_medium=AfiliadosTufos" target="_blank" rel="noopener"><img src="https://brasilhentai.com/BH/wp-content/uploads/2026/12/noel-negao-bh-2512.jpg" alt="Papai Noel Negão" /></a></p>
                      </div>
                    </div>
                  </div>
                </article>
                <article id="post-125174">
                  <div class="blog-item-wrap">
                    <a href="https://brasilhentai.com/eu-quero-esfregar-contra-a-miyazono-mais-uma-vez/" title="Eu Quero Esfregar Contra A Miyazono Mais Uma Vez"></a>
                    <div class="post-inner-content">
                      <div class="entry-content">
                        <p>Sinopse da obra normal.</p>
                        <p><a href="https://brasilhentai.com/eu-quero-esfregar-contra-a-miyazono-mais-uma-vez/"><img src="https://brasilhentai.com/BH/wp-content/uploads/2026/12/Eu-Quero-CAPA.jpg" alt="Capa" /></a><br />
                        <a href="https://brasilhentai.com/eu-quero-esfregar-contra-a-miyazono-mais-uma-vez/#more-125174" class="more-link">Leia Mais</a></p>
                      </div>
                    </div>
                  </div>
                </article>
                <article id="post-999999">
                  <div class="blog-item-wrap">
                    <a href="https://brasilhentai.com/obra-com-mencao/" title="Obra Com Menção"></a>
                    <div class="post-inner-content">
                      <div class="entry-content">
                        <p>Texto citando <a href="https://www.tufos.com.br/">Tufos</a> mas com capítulo completo.</p>
                        <p><a href="https://brasilhentai.com/obra-com-mencao/#more-999999" class="more-link">Leia Mais</a></p>
                      </div>
                    </div>
                  </div>
                </article>
              </div>
            </body></html>
        """.trimIndent()

        val document = Jsoup.parse(html, baseUrl)
        val kept = selectMangaArticles(document)

        assertEquals(2, kept.size)
        assertEquals("post-125174", kept[0].id())
        assertEquals("post-999999", kept[1].id())
    }

    @Test
    fun selectMangaArticlesKeepsSearchSummaryCardsWithoutEntryContent() {
        val html = """
            <html><body>
              <div class="content-area">
                <article id="post-125174">
                  <div class="blog-item-wrap">
                    <a href="https://brasilhentai.com/eu-quero-esfregar-contra-a-miyazono-mais-uma-vez/" title="Eu Quero Esfregar Contra A Miyazono Mais Uma Vez"></a>
                    <div class="post-inner-content">
                      <div class="entry-summary"><p>Resumo da busca.</p></div>
                    </div>
                  </div>
                </article>
              </div>
            </body></html>
        """.trimIndent()

        val document = Jsoup.parse(html, baseUrl)
        val kept = selectMangaArticles(document)

        assertEquals(1, kept.size)
        assertFalse(isTufosAffiliateCard(kept[0]))
    }

    @Test
    fun detailHelpersDistinguishTufosPromoFromNormalPost() {
        val promoHtml = """
            <html><body>
              <article>
                <h1>Papai Noel Negão</h1>
                <div class="entry-content">
                  <h2>Um presente para a esposa.</h2>
                  <p><a href="//www.tufos.com.br/curtinhas/os-sacanas-petisco/?utm_medium=AfiliadosTufos" target="_blank"><img src="https://brasilhentai.com/BH/wp-content/uploads/2026/12/noel-negao-bh-2512.jpg" /></a></p>
                </div>
              </article>
            </body></html>
        """.trimIndent()

        val promoDoc = Jsoup.parse(promoHtml, baseUrl)
        assertTrue(parsePageUrls(promoDoc).isEmpty())
        assertTrue(isTufosAffiliateDetail(promoDoc))

        val normalHtml = """
            <html><body>
              <article>
                <h1>Eu Quero Esfregar Contra A Miyazono Mais Uma Vez</h1>
                <div class="entry-content">
                  <p>Sinopse.</p>
                  <p><a href="https://brasilhentai.com/eu-quero-esfregar-contra-a-miyazono-mais-uma-vez/"><img src="https://brasilhentai.com/BH/wp-content/uploads/2026/12/Eu-Quero-CAPA.jpg" /></a></p>
                  <p><img src="https://brasilhentai.com/BH/wp-content/uploads/2026/12/Eu-Quero-01.jpg" /></p>
                  <p><img src="/BH/wp-content/uploads/2026/12/Eu-Quero-02.jpg" /></p>
                </div>
              </article>
            </body></html>
        """.trimIndent()

        val normalDoc = Jsoup.parse(normalHtml, baseUrl)
        assertEquals(
            listOf(
                "https://brasilhentai.com/BH/wp-content/uploads/2026/12/Eu-Quero-01.jpg",
                "https://brasilhentai.com/BH/wp-content/uploads/2026/12/Eu-Quero-02.jpg",
            ),
            parsePageUrls(normalDoc),
        )
        assertFalse(isTufosAffiliateDetail(normalDoc))
    }

    @Test
    fun isTufosAffiliateDetailReturnsFalseWhenNormalPostHasPagesAndTufosLink() {
        val html = """
            <html><body>
              <article>
                <div class="entry-content">
                  <p><a href="https://www.tufos.com.br/">Parceiro</a></p>
                  <p><img src="https://brasilhentai.com/BH/wp-content/uploads/2026/12/page-01.jpg" /></p>
                </div>
              </article>
            </body></html>
        """.trimIndent()

        val doc = Jsoup.parse(html, baseUrl)
        assertEquals(1, parsePageUrls(doc).size)
        assertFalse(isTufosAffiliateDetail(doc))
    }
}
