package eu.kanade.tachiyomi.extension.pt.hentaiyaoi

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HentaiYaoiTest {

    private val baseUrl = "https://hentaiyaoi.net"

    @Test
    fun `search with no results ignores recommended cards`() {
        val html = """
            <html><body>
              <div class="container">
                <h2 class="pagina-titulo"><strong>zxqv998123notfound</strong> - Nenhum resultado</h2>
                <div class="pagina-texto">Você pode gostar:</div>
                <div class="lista">
                  <ul>
                    <li>
                      <div class="thumb-conteudo">
                        <a href="$baseUrl/recomendado-1/" title="Recomendado 1">
                          <span class="thumb-imagem">
                            <img src="$baseUrl/wp-content/uploads/2025/07/rec1.jpg">
                          </span>
                          <span class="thumb-titulo">Recomendado 1</span>
                        </a>
                      </div>
                    </li>
                    <li>
                      <div class="thumb-conteudo">
                        <a href="$baseUrl/recomendado-2/" title="Recomendado 2">
                          <span class="thumb-imagem">
                            <img src="$baseUrl/wp-content/uploads/2025/07/rec2.jpg">
                          </span>
                          <span class="thumb-titulo">Recomendado 2</span>
                        </a>
                      </div>
                    </li>
                  </ul>
                </div>
              </div>
            </body></html>
        """.trimIndent()

        val result = parseHentaiYaoiMangaList(
            Jsoup.parse(html, "$baseUrl/?s=zxqv998123notfound"),
            baseUrl,
        )
        assertTrue(result.mangas.isEmpty())
        assertFalse(result.hasNextPage)
    }

    @Test
    fun `search with no results for literal query ignores recommended cards`() {
        val html = """
            <html><body>
              <div class="container">
                <h2 class="pagina-titulo"><strong>nenhum resultado</strong> - Nenhum resultado</h2>
                <div class="pagina-texto">Você pode gostar:</div>
                <div class="lista">
                  <ul>
                    <li>
                      <div class="thumb-conteudo">
                        <a href="$baseUrl/sugestao-1/" title="Sugestão 1">
                          <span class="thumb-imagem">
                            <img src="$baseUrl/wp-content/uploads/2025/12/sug1.jpg">
                          </span>
                          <span class="thumb-titulo">Sugestão 1</span>
                        </a>
                      </div>
                    </li>
                  </ul>
                </div>
              </div>
            </body></html>
        """.trimIndent()

        val result = parseHentaiYaoiMangaList(
            Jsoup.parse(html, "$baseUrl/?s=nenhum+resultado"),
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
                          <span class="thumb-imagem">
                            <img src="$baseUrl/wp-content/uploads/2026/07/obra.jpg">
                          </span>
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

        val result = parseHentaiYaoiMangaList(
            Jsoup.parse(html, "$baseUrl/?s=nenhum+resultado"),
            baseUrl,
        )
        assertEquals(1, result.mangas.size)
        assertEquals("/obra-real/", result.mangas[0].url)
        assertEquals("Obra Real", result.mangas[0].title)
        assertEquals("$baseUrl/wp-content/uploads/2026/07/obra.jpg", result.mangas[0].thumbnailUrl)
        assertTrue(result.hasNextPage)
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
                        <span class="thumb-imagem">
                          <img src="$baseUrl/wp-content/uploads/2026/01/sug.jpg">
                        </span>
                        <span class="thumb-titulo">Sugestão</span>
                      </a>
                    </div>
                  </li>
                </ul>
              </div>
            </body></html>
        """.trimIndent()

        val result = parseHentaiYaoiMangaList(
            Jsoup.parse(html, "$baseUrl/?s=termo"),
            baseUrl,
        )
        assertTrue(result.mangas.isEmpty())
        assertFalse(result.hasNextPage)
    }

    @Test
    fun `listing filters partner site cards and preserves same host entries`() {
        val html = """
            <html><body>
              <h1 class="pagina-titulo"></h1>
              <div class="lista">
                <ul>
                  <li class="rod-native-ad-item">
                    <div class="thumb-conteudo">
                      <a href="https://luxuriagay.com/delivery/click?wg=Mzs7Mw__" title="HQ Oficial">
                        <span class="thumb-imagem">
                          <img src="$baseUrl/wp-content/uploads/2026/12/ad.jpg">
                        </span>
                        <span class="thumb-titulo">HQ Oficial</span>
                      </a>
                    </div>
                  </li>
                  <li>
                    <div class="thumb-conteudo">
                      <a href="$baseUrl/a-etiqueta-do-cla-uchiha/" title="A Etiqueta do Clã Uchiha">
                        <span class="thumb-imagem">
                          <img src="$baseUrl/wp-content/uploads/2026/07/1-5-360x500.jpg">
                        </span>
                        <span class="thumb-titulo">A Etiqueta do Clã Uchiha</span>
                      </a>
                    </div>
                  </li>
                </ul>
              </div>
            </body></html>
        """.trimIndent()

        val result = parseHentaiYaoiMangaList(Jsoup.parse(html, "$baseUrl/"), baseUrl)
        assertEquals(1, result.mangas.size)
        assertEquals("/a-etiqueta-do-cla-uchiha/", result.mangas[0].url)
        assertEquals("A Etiqueta do Clã Uchiha", result.mangas[0].title)
        assertEquals("$baseUrl/wp-content/uploads/2026/07/1-5-360x500.jpg", result.mangas[0].thumbnailUrl)
        assertFalse(result.hasNextPage)
    }

    @Test
    fun `empty category tag page without listing returns empty page`() {
        val html = """
            <html><body>
              <div class="container">
                <h1 class="pagina-titulo"></h1>
                <div class="pagina-texto" id="texto" style="display: none;"></div>
                <p class="text-center">Desculpe, não foi encontrado resultado para seu critério de busca</p>
              </div>
            </body></html>
        """.trimIndent()

        val result = parseHentaiYaoiMangaList(
            Jsoup.parse(html, "$baseUrl/category/hentai/?tag=zxqv998123notfound"),
            baseUrl,
        )
        assertTrue(result.mangas.isEmpty())
        assertFalse(result.hasNextPage)
    }
}
