package eu.kanade.tachiyomi.extension.pt.hentaihome

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HentaiHomeTest {

    private val baseUrl = "https://www.hentaihome.net"
    private val baseHost = "www.hentaihome.net"

    @Test
    fun `internalPostPathOrNull filters sticky external and game promo posts`() {
        val sticky = setOf("/polemico-fuder-a-dona-maria-ou-guardar-pau/")

        assertEquals(
            "/toga-vs-midoriya-para-adulto/",
            internalPostPathOrNull("$baseUrl/toga-vs-midoriya-para-adulto/", baseHost, sticky),
        )
        assertEquals(
            "/o-jogo-sexual-de-bart/",
            internalPostPathOrNull("$baseUrl/o-jogo-sexual-de-bart/", baseHost, sticky),
        )
        assertNull(internalPostPathOrNull("$baseUrl/toga-vs-midoriya-para-adulto/", baseHost, isSticky = true))
        assertNull(internalPostPathOrNull("$baseUrl/polemico-fuder-a-dona-maria-ou-guardar-pau/", baseHost, sticky))
        assertNull(internalPostPathOrNull("$baseUrl/game-da-familia-sacana-comer-o-cu-da-empregada/", baseHost, sticky))
        assertNull(internalPostPathOrNull("$baseUrl/um-final-de-semana-bem-sacana-hq-game/", baseHost, sticky))
        assertNull(internalPostPathOrNull("https://www.pontogay.com/?utm_source=hentaihome", baseHost, sticky))
        assertNull(internalPostPathOrNull("$baseUrl/", baseHost, sticky))
        assertNull(internalPostPathOrNull("not-a-url", baseHost, sticky))
    }

    @Test
    fun `parseHentaiHomeListing removes sticky promo and external items`() {
        val html = """
            <html><body>
              <ul class="videos">
                <li>
                  <div class="video-conteudo">
                    <div class="thumb-conteudo">
                      <a href="$baseUrl/game-da-familia-sacana-comer-o-cu-da-empregada/" title="Game da Família Sacana!">
                        <img src="https://img.hentaihome.net/wp-content/uploads/2026/08/post34.jpg">
                      </a>
                    </div>
                    <a class="titulo" href="$baseUrl/game-da-familia-sacana-comer-o-cu-da-empregada/"><h2>Game da Família Sacana!</h2></a>
                  </div>
                </li>
                <li>
                  <div class="video-conteudo">
                    <div class="thumb-conteudo">
                      <a href="$baseUrl/polemico-fuder-a-dona-maria-ou-guardar-pau/" title="Polêmico! Fuder a Dona Maria?">
                        <img src="https://img.hentaihome.net/wp-content/uploads/2026/03/post35.jpg">
                      </a>
                    </div>
                    <a class="titulo" href="$baseUrl/polemico-fuder-a-dona-maria-ou-guardar-pau/"><h2>Polêmico! Fuder a Dona Maria?</h2></a>
                  </div>
                </li>
                <li>
                  <div class="video-conteudo">
                    <div class="thumb-conteudo">
                      <a href="https://www.pontogay.com/?ref=hentaihome" title="Externo">
                        <img src="https://img.hentaihome.net/ext.jpg">
                      </a>
                    </div>
                    <a class="titulo" href="https://www.pontogay.com/?ref=hentaihome"><h2>Externo</h2></a>
                  </div>
                </li>
                <li>
                  <div class="video-conteudo">
                    <div class="thumb-conteudo">
                      <a href="$baseUrl/toga-vs-midoriya-para-adulto/" title="Toga vs. Midoriya para adulto">
                        <img src="https://img.hentaihome.net/wp-content/uploads/2026/12/toga-246x308.webp">
                      </a>
                    </div>
                    <a class="titulo" href="$baseUrl/toga-vs-midoriya-para-adulto/"><h2>Toga vs. Midoriya para adulto</h2></a>
                  </div>
                </li>
                <li>
                  <div class="video-conteudo">
                    <div class="thumb-conteudo">
                      <a href="$baseUrl/semeando-a-putaria/" title="Semeando a putaria">
                        <img src="" data-src="https://img.hentaihome.net/wp-content/uploads/2026/12/semeando.jpg">
                      </a>
                    </div>
                    <a class="titulo" href="$baseUrl/semeando-a-putaria/"><h2>Semeando a putaria</h2></a>
                  </div>
                </li>
              </ul>
              <ul class="paginacao"><li class="next"><a href="$baseUrl/page/2/">Próxima</a></li></ul>
            </body></html>
        """.trimIndent()

        val stickyPaths = setOf("/polemico-fuder-a-dona-maria-ou-guardar-pau/")
        val page = parseHentaiHomeListing(Jsoup.parse(html, "$baseUrl/"), baseHost, stickyPaths)

        assertEquals(2, page.mangas.size)
        assertTrue(page.hasNextPage)
        assertEquals("/toga-vs-midoriya-para-adulto/", page.mangas[0].url)
        assertEquals("Toga vs. Midoriya para adulto", page.mangas[0].title)
        assertEquals("https://img.hentaihome.net/wp-content/uploads/2026/12/toga-246x308.webp", page.mangas[0].thumbnailUrl)
        assertEquals("/semeando-a-putaria/", page.mangas[1].url)
        assertEquals("https://img.hentaihome.net/wp-content/uploads/2026/12/semeando.jpg", page.mangas[1].thumbnailUrl)
    }

    @Test
    fun `parseWpJsonPosts and extractStickyPaths filter non-gallery promos`() {
        val raw = """
            [
              {
                "id": 175452,
                "sticky": true,
                "link": "https://www.hentaihome.net/game-da-familia-sacana-comer-o-cu-da-empregada/",
                "title": {"rendered": "Game da Família Sacana!"}
              },
              {
                "id": 75115,
                "sticky": true,
                "link": "https://www.hentaihome.net/polemico-fuder-a-dona-maria-ou-guardar-pau/",
                "title": {"rendered": "Polêmico! Fuder a Dona Maria?"}
              },
              {
                "id": 190237,
                "sticky": false,
                "link": "https://www.hentaihome.net/um-final-de-semana-bem-sacana-hq-game/",
                "title": {"rendered": "Um Final de semana bem Sacana &#8211; HQ Game"}
              },
              {
                "id": 209967,
                "sticky": false,
                "link": "https://www.pontogay.com/?utm_source=hentaihomenetpostbro",
                "title": {"rendered": "Caindo de boca no amigo hétero"}
              },
              {
                "id": 220537,
                "sticky": false,
                "link": "https://www.hentaihome.net/toga-vs-midoriya-para-adulto/",
                "title": {"rendered": "Toga vs. Midoriya &amp; Uraraka"},
                "yoast_head_json": {
                  "og_image": [
                    {"url": "https://img.hentaihome.net/wp-content/uploads/2026/12/Toga-vs.-Midoriya-para-adulto-1.webp"}
                  ]
                }
              }
            ]
        """.trimIndent()

        val posts = Json.decodeFromString<List<JsonObject>>(raw)
        val sticky = extractStickyPaths(posts.take(2), baseHost)
        assertEquals(
            setOf(
                "/game-da-familia-sacana-comer-o-cu-da-empregada/",
                "/polemico-fuder-a-dona-maria-ou-guardar-pau/",
            ),
            sticky,
        )

        val page = parseWpJsonPosts(posts, baseHost, totalPages = 5, page = 1)
        assertEquals(1, page.mangas.size)
        assertTrue(page.hasNextPage)
        assertEquals("/toga-vs-midoriya-para-adulto/", page.mangas[0].url)
        assertEquals("Toga vs. Midoriya & Uraraka", page.mangas[0].title)
        assertEquals(
            "https://img.hentaihome.net/wp-content/uploads/2026/12/Toga-vs.-Midoriya-para-adulto-1.webp",
            page.mangas[0].thumbnailUrl,
        )

        val lastPage = parseWpJsonPosts(posts, baseHost, totalPages = 5, page = 5)
        assertFalse(lastPage.hasNextPage)
    }

    @Test
    fun `hasPostContent and extractPageUrls distinguish real galleries from Tufos promos`() {
        val promoDoc = Jsoup.parse(
            """
            <html><body>
              <h1>O Sacana é Você!</h1>
              <div class="box-video-1"><a class="fancybox" href="https://webassets.tufos.com.br/ad.jpg"></a></div>
            </body></html>
            """.trimIndent(),
            "https://www.tufos.com.br/games/o-sacana-e-voce/",
        )
        assertFalse(hasPostContent(promoDoc))
        assertTrue(extractPageUrls(promoDoc).isEmpty())

        val fancyboxDoc = Jsoup.parse(
            """
            <html><body>
              <div class="post-conteudo">
                <h1>Toga vs. Midoriya para adulto</h1>
                <div class="fotos">
                  <div class="foto"><a rel="gallery" class="fancybox" href="https://img.hentaihome.net/1.webp"></a></div>
                  <div class="foto"><a rel="gallery" class="fancybox" href="https://img.hentaihome.net/2.webp"></a></div>
                </div>
              </div>
            </body></html>
            """.trimIndent(),
            "$baseUrl/toga-vs-midoriya-para-adulto/",
        )
        assertTrue(hasPostContent(fancyboxDoc))
        assertEquals(
            listOf("https://img.hentaihome.net/1.webp", "https://img.hentaihome.net/2.webp"),
            extractPageUrls(fancyboxDoc),
        )

        val galleryDoc = Jsoup.parse(
            """
            <html><body>
              <div class="post-conteudo">
                <div class="gallery">
                  <div class="gallery-item"><img src="https://img.hentaihome.net/g1.jpg"></div>
                  <div class="gallery-item"><img src="" data-src="https://img.hentaihome.net/g2.jpg"></div>
                </div>
              </div>
            </body></html>
            """.trimIndent(),
            "$baseUrl/carinho-no-pau-machucado/",
        )
        assertTrue(hasPostContent(galleryDoc))
        assertEquals(
            listOf("https://img.hentaihome.net/g1.jpg", "https://img.hentaihome.net/g2.jpg"),
            extractPageUrls(galleryDoc),
        )
    }

    @Test
    fun `parseHentaiHomeListing reports hasNextPage false without next link`() {
        val html = """<html><body><ul class="videos"></ul></body></html>"""
        val page = parseHentaiHomeListing(Jsoup.parse(html, "$baseUrl/"), baseHost)
        assertTrue(page.mangas.isEmpty())
        assertFalse(page.hasNextPage)
    }
}
