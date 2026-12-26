package eu.kanade.tachiyomi.extension.pt.inkapk

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

class InkapkTest {

    private val baseUrl = "https://inka.noveltraduz.com"
    private val dateFormatter = DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.forLanguageTag("pt-BR"))

    @Test
    fun `chapter date format parses PT-BR month names`() {
        assertEquals(LocalDate.of(2026, 2, 15), LocalDate.parse("fevereiro 15, 2026", dateFormatter))
        assertEquals(LocalDate.of(2026, 3, 5), LocalDate.parse("março 5, 2026", dateFormatter))
    }

    @Test
    fun `archive and search selectors match real Inkapk HTML`() {
        val html = """
            <div class="page-listing-item">
              <div class="row row-eq-height">
                <div class="col-6 col-md-3 badge-pos-1">
                  <div class="page-item-detail manga">
                    <div id="manga-item-2083" class="item-thumb c-image-hover" data-post-id="2083">
                      <a href="$baseUrl/obras/supervisor-access/" title="Supervisor Access">
                        <img src="$baseUrl/wp-content/uploads/2025/05/Screenshot_2-175x238.jpg" class="img-responsive" alt="Screenshot_2" />
                      </a>
                    </div>
                    <div class="item-summary">
                      <div class="post-title font-title">
                        <h3 class="h5">
                          <span class="manga-title-badges custom badge-round 18-completo"><span class="text">+18, COMPLETO</span></span>
                          <a href="$baseUrl/obras/supervisor-access/">Supervisor Access</a>
                        </h3>
                      </div>
                    </div>
                  </div>
                </div>
              </div>
            </div>
        """.trimIndent()
        val doc = Jsoup.parse(html, "$baseUrl/wp-admin/admin-ajax.php")
        val item = doc.selectFirst("div.page-item-detail, .manga__item, .c-tabs-item__content")!!
        val postId = item.selectFirst("[data-post-id]")?.attr("data-post-id")
        val link = item.selectFirst(".post-title a")!!
        assertEquals("2083", postId)
        assertEquals("Supervisor Access", link.text())
        assertEquals("$baseUrl/obras/supervisor-access/", link.attr("abs:href"))
    }

    @Test
    fun `details selectors and shortlink id match real Inkapk HTML`() {
        val html = """
            <html>
              <head>
                <link rel='shortlink' href='$baseUrl/?p=2083' />
              </head>
              <body>
                <h1 class="ink-det-title">Supervisor Access</h1>
                <div class="ink-det-cover">
                  <img src="$baseUrl/wp-content/uploads/2025/05/Screenshot_2-580x1024.jpg" alt="Supervisor Access">
                </div>
                <div class="ink-det-desc-wrap">
                  <p class="ink-det-desc is-clamped" id="ink-det-desc">Hyunwu é um típico funcionário de escritório.</p>
                </div>
                <div class="ink-det-genres">
                  <a href="$baseUrl/obras-genre/adulto/" class="ink-genre-pill">Adulto</a>
                  <a href="$baseUrl/obras-genre/drama/" class="ink-genre-pill">Drama</a>
                </div>
                <span class="lbl">Autor</span><span class="val">Employee workerKim Deokjo, khsPark Soobeom</span>
                <span class="lbl">Arte</span><span class="val">Soobeom</span>
                <span class="lbl">Status</span><span class="val">Completo</span>
              </body>
            </html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "$baseUrl/obras/supervisor-access/")
        val shortlinkId = doc.selectFirst("link[rel=shortlink]")?.attr("href")?.substringAfter("?p=")?.substringBefore('&')
        assertEquals("2083", shortlinkId)
        assertEquals("Supervisor Access", doc.selectFirst(".ink-det-title")?.ownText())
        assertEquals("$baseUrl/wp-content/uploads/2025/05/Screenshot_2-580x1024.jpg", doc.selectFirst(".ink-det-cover img")?.attr("abs:src"))
        assertEquals("Hyunwu é um típico funcionário de escritório.", doc.selectFirst(".ink-det-desc")?.text())
        assertEquals(listOf("Adulto", "Drama"), doc.select(".ink-det-genres .ink-genre-pill").eachText())
        assertEquals("Completo", doc.select(".lbl:contains(Status) + span").lastOrNull()?.text())
        assertEquals(listOf("Employee workerKim Deokjo, khsPark Soobeom"), doc.select(".lbl:contains(Autor) + span").eachText())
        assertEquals(listOf("Soobeom"), doc.select(".lbl:contains(Arte) + span").eachText())
    }

    @Test
    fun `chapter and reader selectors match real Inkapk HTML`() {
        val chaptersHtml = """
            <ul class="main version-chap no-volumn">
              <li class="wp-manga-chapter free-chap">
                <span class="coin free">ON</span>
                <a href="$baseUrl/obras/supervisor-access/capitulo-137-prologo-art-bonus/">
                  Capítulo 137 Prologo Art Bonus.
                </a>
                <span class="chapter-release-date"><i>fevereiro 15, 2026</i></span>
              </li>
            </ul>
        """.trimIndent()
        val chapter = Jsoup.parse(chaptersHtml, "$baseUrl/obras/supervisor-access/ajax/chapters/")
            .selectFirst("li.wp-manga-chapter")!!
        val chapterLink = chapter.selectFirst("a")!!
        assertEquals("Capítulo 137 Prologo Art Bonus.", chapterLink.text())
        assertEquals("$baseUrl/obras/supervisor-access/capitulo-137-prologo-art-bonus/", chapterLink.attr("abs:href"))
        assertEquals("fevereiro 15, 2026", chapter.selectFirst("span.chapter-release-date")?.text())

        val readerHtml = """
            <div class="reading-content">
              <div class="page-break no-gaps">
                <img id="image-0" src=" $baseUrl/wp-content/uploads/WP-manga/data/manga_6821143003330/46fab95cefe5db673158af5151ee0255/01.jpg" class="wp-manga-chapter-img">
              </div>
              <div class="page-break no-gaps">
                <img id="image-1" src=" $baseUrl/wp-content/uploads/WP-manga/data/manga_6821143003330/46fab95cefe5db673158af5151ee0255/02.jpg" class="wp-manga-chapter-img">
              </div>
            </div>
        """.trimIndent()
        val imgs = Jsoup.parse(readerHtml, "$baseUrl/obras/supervisor-access/capitulo-137-prologo-art-bonus/")
            .select("div.page-break img")
            .map { it.attr("abs:src") }
        assertEquals(2, imgs.size)
        assertTrue(imgs[0].startsWith("$baseUrl/wp-content/uploads/WP-manga/"))
        assertTrue(imgs[0].endsWith("/01.jpg"))
        assertTrue(imgs[1].endsWith("/02.jpg"))
    }

    @Test
    fun `filter genre selector extracts obras-genre links from ink-genre-bar`() {
        val html = """
            <div class="ink-genre-bar">
              <a href="$baseUrl/obras-genre/adulto/">Adulto</a>
              <a href="$baseUrl/obras-genre/drama/">Drama</a>
              <a href="$baseUrl/obras-genre/romance/">Romance</a>
            </div>
        """.trimIndent()
        val genres = Jsoup.parse(html, "$baseUrl/obras/")
            .select(".ink-genre-bar")
            .select("a[href*='/obras-genre/']")
            .map { it.text().trim() }
        assertEquals(listOf("Adulto", "Drama", "Romance"), genres)
    }
}
