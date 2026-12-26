package eu.kanade.tachiyomi.extension.pt.animexnovel

import keiyoushi.source.model.SManga
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimeXNovelTest {

    private val baseUrl = "https://www.animexnovel.com"

    @Test
    fun testParseLatestMangaListOnlySelectsUltimosMangasSection() {
        val html = """
            <div class="axn-section-wrapper">
              <div class="axn-section-header">
                <h2 class="widget-title">Últimos Lançamentos</h2>
                <a href="/lancamentos" class="axn-view-all">VER TUDO →</a>
              </div>
              <div class="axn-piz-container">
                <div class="axn-piz-card">
                  <div class="axn-piz-thumb">
                    <a href="$baseUrl/light-novel/ignore-lancamento/">
                      <img src="/wp-content/uploads/ignore.webp" alt="Ignore">
                    </a>
                  </div>
                  <div class="axn-piz-meta">
                    <h3 class="axn-piz-title"><a href="$baseUrl/light-novel/ignore-lancamento/">Ignore Lançamento</a></h3>
                  </div>
                </div>
              </div>
            </div>
            <div class="axn-section-wrapper">
              <div class="axn-section-header">
                <h2 class="widget-title">Últimos Mangás</h2>
                <a href="/mangas" class="axn-view-all">VER TUDO →</a>
              </div>
              <div class="axn-piz-container" style="--d-cols: 4; --thumb-w: 160px;">
                <div class="axn-piz-card">
                  <div class="axn-piz-thumb">
                    <a href="$baseUrl/manga/mushoku-tensei-isekai-ittara-honki-dasu/">
                      <img src="/wp-content/uploads/2026/05/mushoku.webp" alt="Mushoku">
                    </a>
                  </div>
                  <div class="axn-piz-meta">
                    <h3 class="axn-piz-title"><a href="$baseUrl/manga/mushoku-tensei-isekai-ittara-honki-dasu/">Mushoku Tensei</a></h3>
                  </div>
                </div>
                <div class="axn-piz-card">
                  <div class="axn-piz-thumb">
                    <a href="$baseUrl/manhua/as-100-maldicoes-da-casa-illeston/">
                      <img src="/wp-content/uploads/2026/05/illeston.webp" alt="Illeston">
                    </a>
                  </div>
                  <div class="axn-piz-meta">
                    <h3 class="axn-piz-title"><a href="$baseUrl/manhua/as-100-maldicoes-da-casa-illeston/">As 100 Maldições da Casa Illeston</a></h3>
                  </div>
                </div>
              </div>
            </div>
            <div class="axn-section-wrapper">
              <div class="axn-section-header">
                <h2 class="widget-title">Últimas Light Novels</h2>
                <a href="/light-novels" class="axn-view-all">VER TUDO →</a>
              </div>
              <div class="axn-piz-container">
                <div class="axn-piz-card">
                  <div class="axn-piz-thumb">
                    <a href="$baseUrl/light-novel/grimgar/">
                      <img src="/wp-content/uploads/grimgar.webp" alt="Grimgar">
                    </a>
                  </div>
                  <div class="axn-piz-meta">
                    <h3 class="axn-piz-title"><a href="$baseUrl/light-novel/grimgar/">Hai to Gensou no Grimgar</a></h3>
                  </div>
                </div>
              </div>
            </div>
        """.trimIndent()

        val mangas = parseLatestMangaList(Jsoup.parse(html, baseUrl))

        assertEquals(2, mangas.size)
        assertEquals("Mushoku Tensei", mangas[0].title)
        assertEquals("/manga/mushoku-tensei-isekai-ittara-honki-dasu/", mangas[0].url)
        assertEquals("$baseUrl/wp-content/uploads/2026/05/mushoku.webp", mangas[0].thumbnailUrl)
        assertEquals("As 100 Maldições da Casa Illeston", mangas[1].title)
        assertEquals("/manhua/as-100-maldicoes-da-casa-illeston/", mangas[1].url)
    }

    @Test
    fun testParseMangaDetailsWpBlockAccordionAndListMetadata() {
        val url = "$baseUrl/manhua/as-100-maldicoes-da-casa-illeston/"
        val html = """
            <html>
              <head>
                <meta property="og:image" content="http://www.animexnovel.com/wp-content/uploads/2025/11/illeston.png" />
              </head>
              <body>
                <h1 class="entry-title">As 100 Maldições da Casa Illeston</h1>
                <script type="application/ld+json" id="axn-data">
                  {
                    "@context": "https://schema.org",
                    "@type": "CreativeWorkSeries",
                    "creativeWorkStatus": "Ongoing"
                  }
                </script>
                <div class="wp-block-media-text">
                  <figure class="wp-block-media-text__media">
                    <img src="$baseUrl/wp-content/uploads/2025/11/illeston.png" />
                  </figure>
                  <div class="wp-block-media-text__content">
                    <ul class="wp-block-list">
                      <li>Tipo: Web Comic | Manhwa</li>
                      <li>Autora: Tinta</li>
                      <li>Arte: Seolbum Kim</li>
                      <li>Gênero: Drama, Fantasia, Isekai, Mistério, Romance, Sobrenatural, Shoujo</li>
                    </ul>
                    <div class="wp-block-accordion">
                      <div class="wp-block-accordion-item">
                        <h3 class="wp-block-accordion-heading">
                          <button type="button" class="wp-block-accordion-heading__toggle">
                            <span class="wp-block-accordion-heading__toggle-title">Sinopse:</span>
                            <span class="wp-block-accordion-heading__toggle-icon">+</span>
                          </button>
                        </h3>
                        <div class="wp-block-accordion-panel">
                          <p class="wp-block-paragraph"></p>
                          <p class="wp-block-paragraph">Parágrafo um.</p>
                          <p class="wp-block-paragraph">Parágrafo dois.</p>
                          <p class="wp-block-paragraph">Parágrafo três.</p>
                          <p class="wp-block-paragraph">Parágrafo quatro.</p>
                        </div>
                      </div>
                    </div>
                  </div>
                </div>
              </body>
            </html>
        """.trimIndent()

        val manga = parseMangaDetails(Jsoup.parse(html, baseUrl), url)

        assertEquals("As 100 Maldições da Casa Illeston", manga.title)
        assertEquals("/manhua/as-100-maldicoes-da-casa-illeston/", manga.url)
        assertEquals("$baseUrl/wp-content/uploads/2025/11/illeston.png", manga.thumbnailUrl)
        assertEquals("Tinta", manga.author)
        assertEquals("Seolbum Kim", manga.artist)
        assertEquals("Drama, Fantasia, Isekai, Mistério, Romance, Sobrenatural, Shoujo", manga.genre)
        assertEquals("Parágrafo um.\n\nParágrafo dois.\n\nParágrafo três.\n\nParágrafo quatro.", manga.description)
        assertEquals(SManga.Status.ONGOING, manga.status)
    }

    @Test
    fun testParseMangaDetailsEbAccordionAndColonVariant() {
        val url = "$baseUrl/manga/mushoku-tensei-isekai-ittara-honki-dasu/"
        val ebHtml = """
            <html><body>
              <h1>Mushoku Tensei</h1>
              <div class="wp-block-media-text__content">
                <ul class="wp-block-list">
                  <li>Autor: Rifujin na Magott</li>
                  <li>Arte: Fujikawa Yuka</li>
                  <li>Gênero: Aventura, Fantasia, Isekai</li>
                </ul>
                <div class="eb-accordion-wrapper">
                  <div class="eb-accordion-title-wrapper">
                    <h3 class="eb-accordion-title">Ler Sinopse</h3>
                  </div>
                  <div class="eb-accordion-content-wrapper">
                    <div class="eb-accordion-content">
                      <p class="wp-block-paragraph">Linha 1.</p>
                      <p class="wp-block-paragraph">Linha 2.</p>
                    </div>
                  </div>
                </div>
              </div>
            </body></html>
        """.trimIndent()

        val ebManga = parseMangaDetails(Jsoup.parse(ebHtml, baseUrl), url)
        assertEquals("Rifujin na Magott", ebManga.author)
        assertEquals("Fujikawa Yuka", ebManga.artist)
        assertEquals("Aventura, Fantasia, Isekai", ebManga.genre)
        assertEquals("Linha 1.\n\nLinha 2.", ebManga.description)

        val inlineHtml = """
            <html><body>
              <h1>Hazure Skill</h1>
              <div class="wp-block-media-text__content">
                <ul class="wp-block-list">
                  <li>Autor: Kijima Ryuuta</li>
                  <li>Gênero: Aventura, Romance</li>
                </ul>
                <p class="wp-block-paragraph"><strong>Sinopse:</strong> Início da história.</p>
                <p class="wp-block-paragraph">Continuação da história.</p>
              </div>
            </body></html>
        """.trimIndent()

        val inlineManga = parseMangaDetails(Jsoup.parse(inlineHtml, baseUrl), "$baseUrl/manga/hazure-skill/")
        assertEquals("Início da história.\n\nContinuação da história.", inlineManga.description)
        assertEquals("Aventura, Romance", inlineManga.genre)
    }

    @Test
    fun testParseMangaDetailsLegacyMetaItempropFallback() {
        val url = "$baseUrl/manga/legacy/"
        val html = """
            <html>
              <head>
                <meta itemprop="image" content="$baseUrl/legacy.webp" />
                <meta itemprop="genre" content="Ação, Drama" />
                <meta itemprop="description" content="Descrição meta." />
                <meta itemprop="creativeWorkStatus" content="completed" />
              </head>
              <body>
                <h1>Legacy</h1>
              </body>
            </html>
        """.trimIndent()

        val manga = parseMangaDetails(Jsoup.parse(html, baseUrl), url)
        assertEquals("$baseUrl/legacy.webp", manga.thumbnailUrl)
        assertEquals("Ação, Drama", manga.genre)
        assertEquals("Descrição meta.", manga.description)
        assertEquals(SManga.Status.COMPLETED, manga.status)
    }

    @Test
    fun testNormalizeSearchQuery() {
        assertEquals("Maldicoes", normalizeSearchQuery("Maldições"))
        assertEquals("Maldicoes", normalizeSearchQuery("Maldic\u0327o\u0303es"))
        assertEquals("Acao Misterio Ceu", normalizeSearchQuery("  Ação Mistério Céu  "))
        assertEquals("일레스톤", normalizeSearchQuery("일레스톤"))
        assertEquals("がちゃ", normalizeSearchQuery("がちゃ"))
    }

    @Test
    fun testShouldFetchNextChapterPageCapsUnboundedPagination() {
        assertTrue(shouldFetchNextChapterPage(page = 1, maxPages = 100, totalPages = 2, rawCount = 100))
        assertFalse(shouldFetchNextChapterPage(page = 2, maxPages = 100, totalPages = 2, rawCount = 28))
        assertTrue(shouldFetchNextChapterPage(page = 1, maxPages = 100, totalPages = null, rawCount = 100))
        assertFalse(shouldFetchNextChapterPage(page = 100, maxPages = 100, totalPages = null, rawCount = 100))
        assertFalse(shouldFetchNextChapterPage(page = 1, maxPages = 100, totalPages = null, rawCount = 0))
    }
}
