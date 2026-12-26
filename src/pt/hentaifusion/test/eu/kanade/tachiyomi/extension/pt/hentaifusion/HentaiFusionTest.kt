package eu.kanade.tachiyomi.extension.pt.hentaifusion

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HentaiFusionTest {

    private val baseUrl = "https://hentaifusion.me"

    @Test
    fun `search with no results ignores recommended cards`() {
        val html = """
            <html><body>
              <div class="container">
                <h2 class="pagina-titulo"><strong>zzxxyyqq99887766</strong> - Nenhum resultado</h2>
                <div class="pagina-texto">Você pode gostar:</div>
                <div class="lista">
                  <ul>
                    <li>
                      <div class="thumb-conteudo">
                        <a href="$baseUrl/recomendado-1/" title="Recomendado 1">
                          <img src="$baseUrl/uploads/rec1.webp">
                          <span class="thumb-titulo">Recomendado 1</span>
                        </a>
                      </div>
                    </li>
                    <li>
                      <div class="thumb-conteudo">
                        <a href="$baseUrl/recomendado-2/" title="Recomendado 2">
                          <img src="$baseUrl/uploads/rec2.webp">
                          <span class="thumb-titulo">Recomendado 2</span>
                        </a>
                      </div>
                    </li>
                  </ul>
                </div>
              </div>
            </body></html>
        """.trimIndent()

        val result = parseHentaiFusionListing(
            Jsoup.parse(html, "$baseUrl/?s=zzxxyyqq99887766"),
            baseUrl,
        )
        assertTrue(result.mangas.isEmpty())
        assertFalse(result.hasNextPage)
    }

    @Test
    fun `search with no results in h1 heading is also ignored case insensitively`() {
        val html = """
            <html><body>
              <h1><strong>termo</strong> - nenhum resultado</h1>
              <div class="lista">
                <ul>
                  <li>
                    <div class="thumb-conteudo">
                      <a href="$baseUrl/sugestao/" title="Sugestão">
                        <img src="$baseUrl/uploads/sug.webp">
                        <span class="thumb-titulo">Sugestão</span>
                      </a>
                    </div>
                  </li>
                </ul>
              </div>
            </body></html>
        """.trimIndent()

        val result = parseHentaiFusionListing(
            Jsoup.parse(html, "$baseUrl/?s=termo"),
            baseUrl,
        )
        assertTrue(result.mangas.isEmpty())
        assertFalse(result.hasNextPage)
    }

    @Test
    fun `search matching query containing nenhum resultado keeps real results`() {
        val html = """
            <html><body>
              <div class="container">
                <h1 class="pagina-titulo">1 - Resultados para: <strong>nenhum resultado</strong></h1>
                <div class="lista">
                  <ul>
                    <li>
                      <div class="thumb-conteudo">
                        <a href="$baseUrl/obra-real/" title="Obra Real">
                          <img data-src="$baseUrl/uploads/obra.webp">
                          <span class="thumb-titulo">Obra Real</span>
                        </a>
                      </div>
                    </li>
                  </ul>
                </div>
                <ul class="paginacao">
                  <li class="next"><a href="$baseUrl/page/2/?s=nenhum+resultado">Próxima</a></li>
                </ul>
              </div>
            </body></html>
        """.trimIndent()

        val result = parseHentaiFusionListing(
            Jsoup.parse(html, "$baseUrl/?s=nenhum+resultado"),
            baseUrl,
        )
        assertEquals(1, result.mangas.size)
        assertEquals("/obra-real/", result.mangas[0].url)
        assertEquals("Obra Real", result.mangas[0].title)
        assertEquals("$baseUrl/uploads/obra.webp", result.mangas[0].thumbnailUrl)
        assertTrue(result.hasNextPage)
    }

    @Test
    fun `listing filters external ad cards and preserves valid entries`() {
        val html = """
            <html><body>
              <h1></h1>
              <div class="lista">
                <ul>
                  <li>
                    <div class="thumb-conteudo">
                      <a href="https://t.me/promo" title="Anúncio">
                        <img src="$baseUrl/uploads/ad.webp">
                      </a>
                    </div>
                  </li>
                  <li>
                    <div class="thumb-conteudo">
                      <a href="$baseUrl/titulo-valido/" title="Título Válido">
                        <img src="$baseUrl/uploads/valido.webp">
                        <span class="thumb-titulo">Título Válido</span>
                      </a>
                    </div>
                  </li>
                </ul>
              </div>
            </body></html>
        """.trimIndent()

        val result = parseHentaiFusionListing(Jsoup.parse(html, "$baseUrl/"), baseUrl)
        assertEquals(1, result.mangas.size)
        assertEquals("/titulo-valido/", result.mangas[0].url)
        assertEquals("Título Válido", result.mangas[0].title)
        assertEquals("$baseUrl/uploads/valido.webp", result.mangas[0].thumbnailUrl)
        assertFalse(result.hasNextPage)
    }
}
