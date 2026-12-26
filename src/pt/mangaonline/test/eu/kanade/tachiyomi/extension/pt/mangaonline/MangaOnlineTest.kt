package eu.kanade.tachiyomi.extension.pt.mangaonline

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class MangaOnlineTest {

    private val baseUrl = "https://mangabr.blog"

    @Test
    fun parsesModernArchiveAndLatestCardsWithPagination() {
        val html = """
            <html><body>
              <article class="manga-card-modern">
                <div class="manga-card-modern-inner">
                  <a href="$baseUrl/manga/streamer-apos-a-reencarnacao/" class="manga-cover-link">
                    <div class="manga-cover-modern">
                      <img src="$baseUrl/wp-content/uploads/slimeread-turbo/1247/0/1.webp" alt="" />
                    </div>
                  </a>
                  <div class="manga-info-modern">
                    <h3 class="manga-title-modern">
                      <a href="$baseUrl/manga/streamer-apos-a-reencarnacao/">Streamer Após a Reencarnação</a>
                    </h3>
                  </div>
                </div>
              </article>
              <article class="manga-card-modern">
                <div class="manga-card-modern-inner">
                  <a href="$baseUrl/manga/regressao-absoluta/" class="manga-cover-link">
                    <div class="manga-cover-modern">
                      <img data-src="$baseUrl/wp-content/uploads/slimeread-turbo/1201/0/1.jpg" alt="" />
                    </div>
                  </a>
                  <div class="manga-info-modern">
                    <h3 class="manga-title-modern">
                      <a href="$baseUrl/manga/regressao-absoluta/">Regressão Absoluta</a>
                    </h3>
                  </div>
                </div>
              </article>
              <div class="pagination-container">
                <span aria-current="page" class="page-numbers current">1</span>
                <a class="page-numbers" href="$baseUrl/page/2/?atualizacoes=1">2</a>
                <a class="next page-numbers" href="$baseUrl/page/2/?atualizacoes=1">Next</a>
              </div>
            </body></html>
        """.trimIndent()

        val doc = Jsoup.parse(html, baseUrl)
        val popularCards = doc.select(POPULAR_CARD_SELECTOR).mapNotNull(::parseMangaCard)
        val latestCards = doc.select(LATEST_CARD_SELECTOR).mapNotNull(::parseMangaCard)

        assertEquals(2, popularCards.size)
        assertEquals(2, latestCards.size)
        assertEquals("Streamer Após a Reencarnação", popularCards[0].title)
        assertEquals("$baseUrl/manga/streamer-apos-a-reencarnacao/", popularCards[0].url)
        assertEquals("$baseUrl/wp-content/uploads/slimeread-turbo/1247/0/1.webp", popularCards[0].thumbnailUrl)
        assertEquals("$baseUrl/wp-content/uploads/slimeread-turbo/1201/0/1.jpg", latestCards[1].thumbnailUrl)
        assertNotNull(doc.selectFirst(POPULAR_NEXT_SELECTOR))
        assertNotNull(doc.selectFirst(LATEST_NEXT_SELECTOR))
    }

    @Test
    fun parsesSearchCardsAndEmptyResults() {
        val searchHtml = """
            <html><body>
              <div class="manga-grid search-results-grid">
                <div class="manga-card">
                  <a href="$baseUrl/manga/solo-farming-in-the-tower/" class="manga-card-link">
                    <div class="manga-card-image">
                      <img src="$baseUrl/wp-content/uploads/slimeread-turbo/1255/0/1.jpg" class="manga-cover-img" alt="" />
                    </div>
                    <div class="manga-card-content">
                      <h3 class="manga-card-title">Solo Farming In The Tower</h3>
                    </div>
                  </a>
                </div>
              </div>
              <div class="pagination">
                <span aria-current="page" class="page-numbers current">1</span>
                <a class="next page-numbers" href="$baseUrl/page/2/?s=solo">Next</a>
              </div>
            </body></html>
        """.trimIndent()
        val searchDoc = Jsoup.parse(searchHtml, baseUrl)
        val cards = searchDoc.select(SEARCH_CARD_SELECTOR).mapNotNull(::parseMangaCard)

        assertEquals(1, cards.size)
        assertEquals("Solo Farming In The Tower", cards[0].title)
        assertEquals("$baseUrl/manga/solo-farming-in-the-tower/", cards[0].url)
        assertNotNull(searchDoc.selectFirst(SEARCH_NEXT_SELECTOR))

        val emptyDoc = Jsoup.parse(
            """<html><body><div class="manga-grid search-results-grid"></div><div class="pagination"></div></body></html>""",
            baseUrl,
        )
        assertTrue(emptyDoc.select(SEARCH_CARD_SELECTOR).isEmpty())
        assertFalse(emptyDoc.selectFirst(SEARCH_NEXT_SELECTOR) != null)
    }

    @Test
    fun parsesDetailsGenresAndChaptersSkippingInvalidItems() {
        val html = """
            <html><body>
              <h1 class="manga-title">
                <div class="manga-language-flag"><img src="https://flagcdn.com/48x36/br.png" alt="br"></div>
                Regressão Absoluta
              </h1>
              <div class="manga-tags">
                <span class="manga-tag">101</span>
                <span class="manga-tag">5347</span>
                <span class="manga-tag">Ação</span>
                <span class="manga-tag">Artes Marciais</span>
                <span class="manga-tag">Ação</span>
                <span class="manga-tag">Murim</span>
              </div>
              <div class="chapters-container list-mode">
                <ul class="chapters-list">
                  <li class="chapter-item">
                    <div class="chapter-details">
                      <a href="$baseUrl/capitulo/regressao-absoluta-capitulo-132/" class="chapter-link">
                        <span class="chapter-number"> Capítulo 132 </span>
                      </a>
                      <span class="chapter-date">há 2 semanas</span>
                    </div>
                  </li>
                  <li class="chapter-item">
                    <div class="chapter-details"><span>Sem link</span></div>
                  </li>
                </ul>
              </div>
            </body></html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "$baseUrl/manga/regressao-absoluta/")

        assertEquals("Regressão Absoluta", parseMangaTitle(doc, "Fallback"))
        assertEquals("Ação, Artes Marciais, Murim", parseMangaGenres(doc))

        val chapters = parseChapterItems(doc)
        assertEquals(1, chapters.size)
        assertEquals("Capítulo 132", chapters[0].name)
        assertEquals("$baseUrl/capitulo/regressao-absoluta-capitulo-132/", chapters[0].url)
        assertEquals("há 2 semanas", chapters[0].dateText)
    }

    @Test
    fun parsesReaderImagesAndRelativeDates() {
        val readerHtml = """
            <html><body>
              <div class="chapter-images">
                <div class="chapter-image-container" id="page-1" data-page="1">
                  <img src="$baseUrl/wp-content/uploads/slimeread-chapters/21452/imgi_1.webp" alt="Página 1" class="chapter-image" loading="lazy">
                </div>
                <div class="chapter-image-container" id="page-2" data-page="2">
                  <img data-src="$baseUrl/wp-content/uploads/slimeread-chapters/21452/imgi_2.webp" alt="Página 2" class="chapter-image" loading="lazy">
                </div>
              </div>
            </body></html>
        """.trimIndent()
        val readerDoc = Jsoup.parse(readerHtml, "$baseUrl/capitulo/streamer-apos-a-reencarnacao-capitulo-73/")

        assertEquals(
            listOf(
                "$baseUrl/wp-content/uploads/slimeread-chapters/21452/imgi_1.webp",
                "$baseUrl/wp-content/uploads/slimeread-chapters/21452/imgi_2.webp",
            ),
            parsePageImageUrls(readerDoc),
        )
        assertTrue(parsePageImageUrls(Jsoup.parse("<html><body><div class=\"chapter-images\"></div></body></html>", baseUrl)).isEmpty())

        val baseTime = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 26, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val expectedTwoHoursAgo = (baseTime.clone() as Calendar).apply { add(Calendar.HOUR, -2) }.timeInMillis
        val expectedTwoWeeksAgo = (baseTime.clone() as Calendar).apply { add(Calendar.WEEK_OF_YEAR, -2) }.timeInMillis
        assertEquals(expectedTwoHoursAgo, parseRelativeDateMs("Há 2 horas", baseTime))
        assertEquals(expectedTwoWeeksAgo, parseRelativeDateMs("há 2 semanas", baseTime))
        assertEquals(0L, parseRelativeDateMs("14/11/2026", baseTime))
    }
}
