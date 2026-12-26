package eu.kanade.tachiyomi.extension.pt.hqdesexo

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HqDeSexoTest {

    private val baseUrl = "https://www.hqdesexo.com"

    @Test
    fun `empty search ignores recommended fallback cards`() {
        val html = """
            <html>
              <body>
                <h1 class="header-title">zxqv998123notfound - Conteúdo não encontrado</h1>
                <main>
                  <div class="titspace">
                    <h2>Conteúdo não encontrado</h2>
                    <p>O conteúdo pesquisado não existe. Veja algumas sugestões que separamos para você!</p>
                  </div>
                  <ul class="listamaster">
                    <li>
                      <div class="thumb">
                        <a href="https://www.hqdesexo.com/supergirls-secret-trouble.html" title="Supergirl’s Secret Trouble">
                          <div class="shadown"></div>
                        </a>
                        <div class="img">
                          <a href="https://www.hqdesexo.com/supergirls-secret-trouble.html" title="Supergirl’s Secret Trouble">
                            <img src="https://static.hqdesexo.com/_images/supergirls.jpg" alt="Supergirl’s Secret Trouble" />
                          </a>
                        </div>
                        <div class="infothumb">
                          <h3 class="titulo">
                            <a href="https://www.hqdesexo.com/supergirls-secret-trouble.html" title="Supergirl’s Secret Trouble">Supergirl’s Secret Trouble</a>
                          </h3>
                        </div>
                      </div>
                    </li>
                  </ul>
                </main>
              </body>
            </html>
        """.trimIndent()

        val result = parseHqDeSexoListing(Jsoup.parse(html, "$baseUrl/pesquisa/?q=zxqv998123notfound&pg=1"))

        assertTrue(result.mangas.isEmpty())
        assertFalse(result.hasNextPage)
    }

    @Test
    fun `search with results keeps comic cards skips ads and detects pagination`() {
        val html = """
            <html>
              <body>
                <h1 class="header-title">Resultados da pesquisa: familia</h1>
                <main>
                  <div class="titspace">
                    <h2>Resultados da pesquisa: familia</h2>
                    <p>Confira todos os resultados de sua busca logo abaixo</p>
                  </div>
                  <ul class="listamaster">
                    <li>
                      <div class="thumb">
                        <div class="img">
                          <a href="https://www.hqdesexo.com/oh-familia-parte-92.html" title="Oh Família Parte 9.2">
                            <picture class="image">
                              <img src="https://static.hqdesexo.com/_images/oh-familia-parte-92.jpg" alt="Oh Família Parte 9.2" />
                            </picture>
                          </a>
                        </div>
                        <div class="infothumb">
                          <h3 class="titulo">
                            <a href="https://www.hqdesexo.com/oh-familia-parte-92.html" title="Oh Família Parte 9.2">Oh Família Parte 9.2</a>
                          </h3>
                        </div>
                      </div>
                    </li>
                    <li>
                      <div class="thumb">
                        <div class="img">
                          <a href="https://www.hqdesexo.com/anuncio/click/123">
                            <img src="https://static.hqdesexo.com/ads/banner.jpg" alt="Anuncio" />
                          </a>
                        </div>
                        <div class="infothumb">
                          <h3 class="titulo">
                            <a href="https://www.hqdesexo.com/anuncio/click/123">Anúncio</a>
                          </h3>
                        </div>
                      </div>
                    </li>
                  </ul>
                  <ul class="paginacao">
                    <li class="current">1</li>
                    <li><a href="https://www.hqdesexo.com/pesquisa/?q=familia&amp;pg=2">2</a></li>
                  </ul>
                </main>
              </body>
            </html>
        """.trimIndent()

        val result = parseHqDeSexoListing(Jsoup.parse(html, "$baseUrl/pesquisa/?q=familia&pg=1"))

        assertEquals(1, result.mangas.size)
        assertEquals("/oh-familia-parte-92.html", result.mangas[0].url)
        assertEquals("Oh Família Parte 9.2", result.mangas[0].title)
        assertEquals("https://static.hqdesexo.com/_images/oh-familia-parte-92.jpg", result.mangas[0].thumbnailUrl)
        assertTrue(result.hasNextPage)
    }

    @Test
    fun `search matching literal not found phrase keeps actual matches`() {
        val html = """
            <html>
              <body>
                <h1 class="header-title">Resultados da pesquisa: conteudo nao encontrado</h1>
                <main>
                  <div class="titspace">
                    <h2>Resultados da pesquisa: conteudo nao encontrado</h2>
                    <p>Confira todos os resultados de sua busca logo abaixo</p>
                  </div>
                  <ul class="listamaster">
                    <li>
                      <div class="thumb">
                        <div class="img">
                          <a href="https://www.hqdesexo.com/exemplo-encontrado.html" title="Exemplo Encontrado">
                            <img src="https://static.hqdesexo.com/_images/exemplo.jpg" alt="Exemplo Encontrado" />
                          </a>
                        </div>
                        <div class="infothumb">
                          <h3 class="titulo">
                            <a href="https://www.hqdesexo.com/exemplo-encontrado.html" title="Exemplo Encontrado">Exemplo Encontrado</a>
                          </h3>
                        </div>
                      </div>
                    </li>
                  </ul>
                </main>
              </body>
            </html>
        """.trimIndent()

        val result = parseHqDeSexoListing(Jsoup.parse(html, "$baseUrl/pesquisa/?q=Conte%C3%BAdo+n%C3%A3o+encontrado&pg=1"))

        assertEquals(1, result.mangas.size)
        assertEquals("/exemplo-encontrado.html", result.mangas[0].url)
        assertFalse(result.hasNextPage)
    }
}
