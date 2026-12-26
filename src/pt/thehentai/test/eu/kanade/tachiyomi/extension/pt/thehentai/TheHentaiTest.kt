package eu.kanade.tachiyomi.extension.pt.thehentai

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TheHentaiTest {

    private val baseUrl = "https://thehentai.net"

    @Test
    fun `search with zero results ignores suggested posts`() {
        val html = """
            <html><body>
              <h2 id="age_title"></h2>
              <h2>Mostrando 0 resultados para "zxqv998123notfound"</h2>
              <h3>Não encontramos nada. Mas confira nossas mais recentes atrações:</h3>
              <div id="posts_list">
                <div class="gridPosts">
                  <div class="img_cage">
                    <a href="/christmas-present-for-mother/">
                      <img src="/uploads/img/2026/12/christmas-present-for-mother-hentai-pt-br-01-300x400.jpg">
                    </a>
                  </div>
                  <div>
                    <h3><a href="/christmas-present-for-mother/">Christmas Present For Mother</a></h3>
                  </div>
                </div>
                <div class="gridPosts">
                  <div class="img_cage">
                    <a href="/jinkies-side-effects/">
                      <img src="/uploads/img/2026/12/jinkies-side-effects-hentai-pt-br-20-300x400.jpg">
                    </a>
                  </div>
                  <div>
                    <h3><a href="/jinkies-side-effects/">Jinkies, Side Effects!</a></h3>
                  </div>
                </div>
              </div>
              <div class="pagination">
                <ul>
                  <li><a href="/?s=zxqv998123notfound"> &lt; </a></li>
                  <li><a href="/?s=zxqv998123notfound"> &gt; </a></li>
                </ul>
              </div>
            </body></html>
        """.trimIndent()

        val result = parseTheHentaiMangaList(Jsoup.parse(html, "$baseUrl/?s=zxqv998123notfound"), baseUrl)
        assertTrue(result.mangas.isEmpty())
        assertFalse(result.hasNextPage)
    }

    @Test
    fun `search with matches keeps results and pagination`() {
        val html = """
            <html><body>
              <h2 id="age_title"></h2>
              <h2>Mostrando 398 resultados para "milf"</h2>
              <div id="posts_list">
                <div class="gridPosts">
                  <div class="img_cage">
                    <a href="/lisa-milf-on-vacation/">
                      <img data-src="/uploads/img/2025/06/lisa-milf-on-vacation-hentai-pt-br-01-300x400.jpg">
                    </a>
                  </div>
                  <div>
                    <h3><a href="/lisa-milf-on-vacation/">Lisa: Milf On Vacation...</a></h3>
                  </div>
                </div>
                <div class="gridPosts">
                  <div class="img_cage">
                    <a href="/ranni-s-covenant-by-hoorpy/">
                      <img src="/uploads/img/2026/12/ranni-s-covenant-by-hoorpy-hentai-pt-br-01-300x400.jpg">
                    </a>
                  </div>
                  <div>
                    <h3><a href="/ranni-s-covenant-by-hoorpy/">Ranni&#039;s Covenant</a></h3>
                  </div>
                </div>
              </div>
              <div class="pagination">
                <ul>
                  <li><a href="/?s=milf"> &lt; </a></li>
                  <li><a href="/page/2/?s=milf"> &gt; </a></li>
                </ul>
              </div>
            </body></html>
        """.trimIndent()

        val result = parseTheHentaiMangaList(Jsoup.parse(html, "$baseUrl/?s=milf"), baseUrl)
        assertEquals(2, result.mangas.size)
        assertEquals("Lisa: Milf On Vacation...", result.mangas[0].title)
        assertEquals("/lisa-milf-on-vacation/", result.mangas[0].url)
        assertEquals(
            "$baseUrl/uploads/img/2025/06/lisa-milf-on-vacation-hentai-pt-br-01-300x400.jpg",
            result.mangas[0].thumbnailUrl,
        )
        assertEquals("Ranni's Covenant", result.mangas[1].title)
        assertTrue(result.hasNextPage)
    }

    @Test
    fun `popular list filters ad links and duplicate urls`() {
        val html = """
            <html><body>
              <h2 id="age_title"></h2>
              <div id="posts_list">
                <div class="gridPosts">
                  <div class="img_cage">
                    <a href="https://track.datacorex9.com/ad?creative=th_nat_6">
                      <img src="/ad.jpg">
                    </a>
                  </div>
                  <div>
                    <h3><a href="https://track.datacorex9.com/ad?creative=th_nat_6">Create your AI Slut</a></h3>
                  </div>
                </div>
                <div class="gridPosts">
                  <div class="img_cage">
                    <a href="/monster-girl-academy-2/">
                      <img src="/uploads/img/2024/03/monster-girl-academy-part-2-hentai-pt-br-01-300x400.jpg">
                    </a>
                  </div>
                  <div>
                    <h3><a href="/monster-girl-academy-2/">Monster Girl Academy 2</a></h3>
                  </div>
                </div>
                <div class="gridPosts">
                  <div class="img_cage">
                    <a href="/monster-girl-academy-2/">
                      <img src="/uploads/img/2024/03/monster-girl-academy-part-2-hentai-pt-br-01-300x400.jpg">
                    </a>
                  </div>
                  <div>
                    <h3><a href="/monster-girl-academy-2/">Monster Girl Academy 2</a></h3>
                  </div>
                </div>
              </div>
            </body></html>
        """.trimIndent()

        val result = parseTheHentaiMangaList(Jsoup.parse(html, "$baseUrl/"), baseUrl)
        assertEquals(1, result.mangas.size)
        assertEquals("Monster Girl Academy 2", result.mangas[0].title)
        assertEquals("/monster-girl-academy-2/", result.mangas[0].url)
        assertFalse(result.hasNextPage)
    }

    @Test
    fun `zero results check is case insensitive`() {
        val html = """
            <html><body>
              <h2>MOSTRANDO 0 RESULTADOS PARA "inexistente"</h2>
              <div class="gridPosts">
                <div><h3><a href="/suggested/">Suggested Post</a></h3></div>
              </div>
            </body></html>
        """.trimIndent()

        val result = parseTheHentaiMangaList(Jsoup.parse(html, "$baseUrl/?s=inexistente"), baseUrl)
        assertTrue(result.mangas.isEmpty())
        assertFalse(result.hasNextPage)
    }
}
