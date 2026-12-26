package eu.kanade.tachiyomi.extension.pt.horahentai

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HoraHentaiTest {

    private val baseUrl = "https://horahentai.com"

    @Test
    fun `search with zero results ignores recommended fallback cards`() {
        val html = """
            <html><body>
              <div class="container">
                <div class="busca-sem-resultados">
                  <h1 class="pagina-titulo">
                    <i class="fa fa-search"></i> 0 resultados
                  </h1>
                  <div class="pagina-texto">
                    Nenhum resultado encontrado para: <strong>zzzxxyyqq998877</strong>
                  </div>
                  <h2 class="titulo-sugestoes">Você pode gostar:</h2>
                </div>
                <div class="lista">
                  <ul>
                    <li class="novo-card-item">
                      <div class="novo-card-container">
                        <a
                          href="https://horahentai.com/24-de-dezembro-em-um-hotel-de-negocios/"
                          title="24 de Dezembro em Um Hotel de Negócios"
                          class="novo-card-link-img"
                        >
                          <span class="thumb-imagem">
                            <img
                              width="360"
                              height="500"
                              src="https://horahentai.com/wp-content/uploads/2026/07/1-25-1-360x500.jpg"
                              alt="24 de Dezembro em Um Hotel de Negócios"
                            />
                          </span>
                        </a>
                      </div>
                    </li>
                  </ul>
                </div>
              </div>
            </body></html>
        """.trimIndent()

        val result = parseHoraHentaiListing(Jsoup.parse(html, "$baseUrl/?s=zzzxxyyqq998877"))
        assertTrue(result.mangas.isEmpty())
        assertFalse(result.hasNextPage)
    }

    @Test
    fun `search with real results keeps cards and pagination`() {
        val html = """
            <html><body>
              <h1 class="pagina-titulo"> 366 - Resultados para: <strong>amor</strong> </h1>
              <div class="lista">
                <ul>
                  <li class="novo-card-item">
                    <a
                      href="https://horahentai.com/o-segredo-pervertido-do-hokage/"
                      title="O Segredo Pervertido do Hokage"
                      class="novo-card-link-img"
                    >
                      <img src="https://horahentai.com/wp-content/uploads/2026/07/hokage-360x500.jpg" />
                    </a>
                  </li>
                  <li class="novo-card-item">
                    <a href="/tradicoes-familiares/" title="Tradições Familiares" class="novo-card-link-img">
                      <img src="/wp-content/uploads/2026/07/tradicoes-360x500.jpg" />
                    </a>
                  </li>
                </ul>
              </div>
              <ul class="paginacao">
                <li class="next"><a href="https://horahentai.com/page/2/?s=amor">Próxima</a></li>
              </ul>
            </body></html>
        """.trimIndent()

        val result = parseHoraHentaiListing(Jsoup.parse(html, "$baseUrl/?s=amor"))
        assertEquals(2, result.mangas.size)
        assertEquals("/o-segredo-pervertido-do-hokage/", result.mangas[0].url)
        assertEquals("O Segredo Pervertido do Hokage", result.mangas[0].title)
        assertEquals("https://horahentai.com/wp-content/uploads/2026/07/hokage-360x500.jpg", result.mangas[0].thumbnailUrl)
        assertEquals("/tradicoes-familiares/", result.mangas[1].url)
        assertEquals("https://horahentai.com/wp-content/uploads/2026/07/tradicoes-360x500.jpg", result.mangas[1].thumbnailUrl)
        assertTrue(result.hasNextPage)
    }

    @Test
    fun `search matching literal zero resultados keeps actual matches`() {
        val html = """
            <html><body>
              <h1 class="pagina-titulo"> 3 - Resultados para: <strong>0 resultados</strong> </h1>
              <div class="lista">
                <ul>
                  <li class="novo-card-item">
                    <a href="https://horahentai.com/exemplo/" title="Exemplo" class="novo-card-link-img">
                      <img src="https://horahentai.com/wp-content/uploads/2026/07/exemplo-360x500.jpg" />
                    </a>
                  </li>
                </ul>
              </div>
            </body></html>
        """.trimIndent()

        val result = parseHoraHentaiListing(Jsoup.parse(html, "$baseUrl/?s=0+resultados"))
        assertEquals(1, result.mangas.size)
        assertEquals("/exemplo/", result.mangas[0].url)
        assertFalse(result.hasNextPage)
    }

    @Test
    fun `zero results heading alone returns empty even without wrapper`() {
        val html = """
            <html><body>
              <h1 class="pagina-titulo"> 0 Resultados </h1>
              <div class="lista">
                <ul>
                  <li class="novo-card-item">
                    <a href="https://horahentai.com/sugerido/" title="Sugerido" class="novo-card-link-img">
                      <img src="https://horahentai.com/sugerido.jpg" />
                    </a>
                  </li>
                </ul>
              </div>
            </body></html>
        """.trimIndent()

        val result = parseHoraHentaiListing(Jsoup.parse(html, "$baseUrl/?s=inexistente"))
        assertTrue(result.mangas.isEmpty())
        assertFalse(result.hasNextPage)
    }

    @Test
    fun `popular listing without empty marker keeps cards and pagination`() {
        val html = """
            <html><body>
              <h1 class="pagina-titulo">Últimos Comics</h1>
              <div class="lista">
                <ul>
                  <li class="novo-card-item">
                    <a href="https://horahentai.com/obra-popular/" title="Obra Popular" class="novo-card-link-img">
                      <img src="https://horahentai.com/popular.jpg" />
                    </a>
                  </li>
                </ul>
              </div>
              <ul class="paginacao">
                <li class="next"><a href="https://horahentai.com/popular/page/2/">Próxima</a></li>
              </ul>
            </body></html>
        """.trimIndent()

        val result = parseHoraHentaiListing(Jsoup.parse(html, "$baseUrl/popular/"))
        assertEquals(1, result.mangas.size)
        assertEquals("/obra-popular/", result.mangas[0].url)
        assertTrue(result.hasNextPage)
    }
}
