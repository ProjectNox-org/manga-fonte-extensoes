package eu.kanade.tachiyomi.extension.pt.tankouhentai

import eu.kanade.tachiyomi.multisrc.madara.MadaraNoAjax
import keiyoushi.annotation.Source
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

class TankouHentaiTest {

    @Test
    fun extendsMadaraNoAjax() {
        assertEquals(MadaraNoAjax::class.java, TankouHentai::class.java.superclass)
    }

    @Test
    fun parsesPopularAndLatestArchiveCardsWithPagination() {
        val html = """
            <html><body>
                <div class="page-item-detail manga">
                    <div id="manga-item-894" class="item-thumb c-image-hover" data-post-id="894">
                        <a href="https://tankouhentai.com/manga/rankou-de-wakarou/" title="Rankou de Wakarou!">
                            <img src="https://tankouhentai.com/wp-content/uploads/2023/02/capa-rankou-de-wakarou-175x238.jpg" />
                        </a>
                    </div>
                    <div class="item-summary">
                        <div class="post-title font-title">
                            <h3 class="h5"><a href="https://tankouhentai.com/manga/rankou-de-wakarou/">Rankou de Wakarou!</a></h3>
                        </div>
                    </div>
                </div>
                <div class="nav-previous float-left">
                    <a href="https://tankouhentai.com/manga/page/2/?m_orderby=views">Mais Antigos</a>
                </div>
            </body></html>
        """.trimIndent()
        val doc = Jsoup.parse(html, BASE_URL)
        val items = doc.select(ARCHIVE_SELECTOR)
        assertEquals(1, items.size)

        val link = items[0].selectFirst(".post-title a")!!
        assertEquals("Rankou de Wakarou!", link.text())
        assertEquals("/manga/rankou-de-wakarou/", link.attr("abs:href").toHttpUrl().encodedPath)
        assertNotNull(doc.selectFirst(NEXT_PAGE_SELECTOR))
    }

    @Test
    fun parsesSearchCardsWithoutPostIdAndRespectsPagination() {
        val html = """
            <html><body>
                <div class="row c-tabs-item__content">
                    <div class="col-4 col-md-2">
                        <div class="tab-thumb c-image-hover">
                            <a href="https://tankouhentai.com/manga/kinjo-tsuma-mida-life/" title="Kinjo Tsuma Mida Life">
                                <img src="https://tankouhentai.com/wp-content/uploads/2026/12/Kinjo-Tsuma-Mida-Life-hentai-193x278.jpg" />
                            </a>
                        </div>
                    </div>
                    <div class="col-8 col-md-10">
                        <div class="tab-summary">
                            <div class="post-title">
                                <h3 class="h4"><a href="https://tankouhentai.com/manga/kinjo-tsuma-mida-life/">Kinjo Tsuma Mida Life</a></h3>
                            </div>
                        </div>
                    </div>
                </div>
                <div class="nav-previous float-left">
                    <a href="https://tankouhentai.com/page/2/?s=a&amp;post_type=wp-manga">Mais Antigos</a>
                </div>
            </body></html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "$BASE_URL/?s=a&post_type=wp-manga")
        val items = doc.select(ARCHIVE_SELECTOR)
        assertEquals(1, items.size)
        assertTrue(items[0].select("[data-post-id]").isEmpty())

        val link = items[0].selectFirst(".post-title a")!!
        assertEquals("Kinjo Tsuma Mida Life", link.text())
        assertEquals("/manga/kinjo-tsuma-mida-life/", link.attr("abs:href").toHttpUrl().encodedPath)
        assertEquals(
            "https://tankouhentai.com/wp-content/uploads/2026/12/Kinjo-Tsuma-Mida-Life-hentai-193x278.jpg",
            items[0].selectFirst("img")!!.attr("abs:src"),
        )
        assertNotNull(doc.selectFirst(NEXT_PAGE_SELECTOR))
    }

    @Test
    fun emptySearchProducesZeroItemsAndNoNextPage() {
        val doc = Jsoup.parse("<html><body><p>Sem resultados.</p></body></html>", "$BASE_URL/?s=notfound&post_type=wp-manga")
        assertTrue(doc.select(ARCHIVE_SELECTOR).isEmpty())
        assertFalse(doc.selectFirst(NEXT_PAGE_SELECTOR) != null)
    }

    @Test
    fun parsesChapterListAndSingleDigitPtBrDatesAndReaderImages() {
        val chaptersDoc = Jsoup.parse(
            """
            <ul class="main version-chap">
                <li class="wp-manga-chapter">
                    <a href="https://tankouhentai.com/manga/rankou-de-wakarou/capitulo-06/">Capítulo 06</a>
                    <span class="chapter-release-date"><i>1 de março de 2023</i></span>
                </li>
            </ul>
            """.trimIndent(),
            "$BASE_URL/manga/rankou-de-wakarou/",
        )
        val chapters = chaptersDoc.select("li.wp-manga-chapter")
        assertEquals(1, chapters.size)
        assertEquals(
            "capitulo-06",
            chapters[0].selectFirst("a")!!.attr("abs:href").toHttpUrl().encodedPath.trimEnd('/').substringAfterLast('/'),
        )
        val dateText = chapters[0].selectFirst("span.chapter-release-date")!!.text()
        val formatter = DateTimeFormatter.ofPattern("d 'de' MMMM 'de' yyyy", Locale.forLanguageTag("pt-BR"))
        assertEquals(LocalDate.of(2023, 3, 1), LocalDate.parse(dateText, formatter))
        assertEquals(LocalDate.of(2026, 12, 15), LocalDate.parse("15 de dezembro de 2026", formatter))

        val readerDoc = Jsoup.parse(
            """
            <div class="reading-content">
                <div class="page-break no-gaps">
                    <img id="image-0" src=" https://tankouhentai.com/wp-content/uploads/WP-manga/data/manga_1/ch/Pg_168.webp" class="wp-manga-chapter-img">
                </div>
            </div>
            """.trimIndent(),
            "$BASE_URL/manga/rankou-de-wakarou/capitulo-06/",
        )
        val pages = readerDoc.select(PAGE_LIST_SELECTOR).mapNotNull { it.selectFirst("img")?.attr("abs:src") }
        assertEquals(1, pages.size)
        assertEquals("https://tankouhentai.com/wp-content/uploads/WP-manga/data/manga_1/ch/Pg_168.webp", pages[0])
    }

    companion object {
        private const val BASE_URL = "https://tankouhentai.com"
        private const val ARCHIVE_SELECTOR = "div.page-item-detail, .manga__item, .c-tabs-item__content"
        private const val NEXT_PAGE_SELECTOR = "div.nav-previous, a.nextpostslink, #navigation-ajax"
        private const val PAGE_LIST_SELECTOR = "div.page-break, li.blocks-gallery-item, .reading-content .text-left:not(:has(.blocks-gallery-item))"
    }
}
