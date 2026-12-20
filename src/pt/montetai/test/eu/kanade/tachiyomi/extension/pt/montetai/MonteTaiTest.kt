package eu.kanade.tachiyomi.extension.pt.montetai

import keiyoushi.source.model.SManga
import keiyoushi.utils.getStringOrNull
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MonteTaiTest {

    private fun fixture(name: String): String = File("test/fixtures/$name").readText()

    private val baseUrl = "https://montetaiscanlator.xyz"

    @Test fun parsesCatalogCardsPaginationAndFiltersFromRealHtml() {
        val document = Jsoup.parse(fixture("catalog.html"), "$baseUrl/obras/")
        val result = parseCatalogDocument(document)
        assertNotNull(result)
        result!!
        assertEquals(2, result.mangas.size)
        assertEquals("Fui Confundido com um Gênio Monstruoso", result.mangas[0].title)
        assertEquals("/obra/fui-confundido-com-um-genio-monstruoso/", result.mangas[0].url)
        assertEquals(SManga.Status.ONGOING, result.mangas[0].status)
        assertTrue(result.mangas[0].thumbnailUrl!!.startsWith("https://cdn.montetaiscanlator.xyz/monte-tai/media/3962/cover-"))
        assertEquals("Despertando o Trovão Roxo no Início", result.mangas[1].title)
        assertTrue(result.hasNextPage)
        assertEquals(1 to 14, parsePaginationInfo(document))

        val genres = parseGenres(document)
        assertTrue(genres.any { it.slug == "academia" })
        assertTrue(genres.none { it.slug.isBlank() })
    }

    @Test fun parsesEmptySearchWithoutSilentCatalogFailure() {
        val document = Jsoup.parse(fixture("empty_search.html"), "$baseUrl/obras/?s=zzzzqqqq")
        val result = parseCatalogDocument(document)
        assertNotNull(result)
        result!!
        assertTrue(result.mangas.isEmpty())
        assertFalse(result.hasNextPage)
        assertNull(siteProblem(document))
    }

    @Test fun parsesDetailsAndChaptersFromRealPostMaintenanceHtml() {
        val document = Jsoup.parse(
            fixture("details.html"),
            "$baseUrl/obra/fui-confundido-com-um-genio-monstruoso/",
        )
        val manga = parseMangaDetails(document)
        assertEquals("/obra/fui-confundido-com-um-genio-monstruoso/", manga.url)
        assertEquals("Fui Confundido com um Gênio Monstruoso", manga.title)
        assertEquals(SManga.Status.ONGOING, manga.status)
        assertTrue(manga.thumbnailUrl!!.contains("/monte-tai/media/3962/cover-"))
        assertTrue(manga.description.orEmpty().contains("Kang Woojin"))
        assertEquals("/obra/fui-confundido-com-um-genio-monstruoso/", manga.memo.getStringOrNull("path"))
        assertEquals("3962", manga.memo.getStringOrNull("id"))
        assertEquals(1 to 3, parsePaginationInfo(document))

        val chapters = parseChapterPage(document, manga.url)
        assertEquals(2, chapters.size)
        assertEquals("Capitulo 124", chapters[0].name)
        assertEquals(124f, chapters[0].chapterNumber)
        assertEquals("/obra/fui-confundido-com-um-genio-monstruoso/capitulo-124/", chapters[0].url)
        assertEquals(parseSiteDate("2026-12-19T23:39:17+00:00"), chapters[0].dateUpload)
        assertEquals("Capitulo 123", chapters[1].name)
        assertEquals(123f, chapters[1].chapterNumber)
        assertTrue(chapters[1].dateUpload > 0)
    }

    @Test fun parsesContinuationChapterPage() {
        val document = Jsoup.parse(
            fixture("chapters_page2.html"),
            "$baseUrl/obra/fui-confundido-com-um-genio-monstruoso/?mt_chapter_page=2",
        )
        assertEquals(2 to 3, parsePaginationInfo(document))
        val chapters = parseChapterPage(document, "/obra/fui-confundido-com-um-genio-monstruoso/")
        assertEquals(listOf("Capitulo 64", "Capitulo 63"), chapters.map { it.name })
        assertEquals(listOf(64f, 63f), chapters.map { it.chapterNumber })
    }

    @Test fun parsesReaderPagesAndPrioritizesLazyImageAttributes() {
        val realDocument = Jsoup.parse(
            fixture("chapter.html"),
            "$baseUrl/obra/fui-confundido-com-um-genio-monstruoso/capitulo-124/",
        )
        val realPages = parseReaderPages(realDocument)
        assertEquals(
            listOf(
                "https://cdn.montetaiscanlator.xyz/manga/mediocretoons/fui-confundido-com-um-genio-monstruoso/124-mediocretoons-619671/001.webp",
                "https://cdn.montetaiscanlator.xyz/manga/mediocretoons/fui-confundido-com-um-genio-monstruoso/124-mediocretoons-619671/002.webp",
            ),
            realPages,
        )

        val lazyDocument = Jsoup.parse(
            """
            <div class="mtv-reader-pages">
              <figure class="mtv-page"><img src="data:image/gif;base64,AAAA" data-src="https://cdn.montetaiscanlator.xyz/manga/1.webp"></figure>
              <figure class="mtv-page"><img srcset="https://cdn.montetaiscanlator.xyz/manga/small.webp 400w, https://cdn.montetaiscanlator.xyz/manga/large.webp 1200w" src="https://cdn.montetaiscanlator.xyz/manga/small.webp"></figure>
              <figure class="mtv-page"><img data-original="//cdn.montetaiscanlator.xyz/manga/2.webp" src="https://cdn.montetaiscanlator.xyz/manga/placeholder.webp"></figure>
              <figure class="mtv-page"><img src="https://cdn.montetaiscanlator.xyz/manga/logo.png"></figure>
            </div>
            """.trimIndent(),
            "$baseUrl/obra/fui-confundido-com-um-genio-monstruoso/capitulo-124/",
        )
        assertEquals(
            listOf(
                "https://cdn.montetaiscanlator.xyz/manga/1.webp",
                "https://cdn.montetaiscanlator.xyz/manga/large.webp",
                "https://cdn.montetaiscanlator.xyz/manga/2.webp",
            ),
            parseReaderPages(lazyDocument),
        )
    }

    @Test fun normalizesUrlsWorkPathsNumbersStatusAndDates() {
        val context = "$baseUrl/obras/"
        assertEquals(
            "https://cdn.montetaiscanlator.xyz/manga/1.webp",
            normalizeImageUrl("//cdn.montetaiscanlator.xyz/manga/1.webp", context),
        )
        assertEquals(
            "https://cdn.montetaiscanlator.xyz/manga/2.webp",
            normalizeImageUrl("""https:\/\/cdn.montetaiscanlator.xyz\/manga\/2.webp""", context),
        )
        assertEquals(
            "$baseUrl/wp-content/uploads/3.webp",
            normalizeImageUrl("/wp-content/uploads/3.webp", context),
        )
        assertNull(normalizeImageUrl("data:image/gif;base64,AAAA", context))
        assertNull(normalizeImageUrl("https://cdn.montetaiscanlator.xyz/manga/placeholder.webp", context))
        assertNull(normalizeImageUrl("https://cdn.montetaiscanlator.xyz/manga/logo.png", context))
        assertNull(normalizeImageUrl("https://cdn.montetaiscanlator.xyz/manga/script.js", context))

        assertEquals("/obra/fui-confundido/", normalizeWorkPath("/manga/fui-confundido/"))
        assertEquals("/obra/fui-confundido/", normalizeWorkPath("/obra/fui-confundido/"))
        assertNull(normalizeWorkPath("/manga/"))
        assertNull(normalizeWorkPath("/qualquer/coisa/"))

        assertEquals(124f, parseChapterNumber("Capitulo 124", "capitulo-124"))
        assertEquals(25.5f, parseChapterNumber("Capitulo 25,5", "capitulo-25-5"))
        assertEquals(-1f, parseChapterNumber("Extra", "extra"))

        assertEquals(SManga.Status.ONGOING, statusFromText("Em andamento"))
        assertEquals(SManga.Status.COMPLETED, statusFromText("Concluída"))
        assertEquals(SManga.Status.ON_HIATUS, statusFromText("Em pausa"))
        assertEquals(SManga.Status.CANCELLED, statusFromText("Cancelada"))

        assertTrue(parseSiteDate("2026-12-19T23:39:17+00:00") > parseSiteDate("2026-12-13T17:01:19+00:00"))
        assertTrue(parseSiteDate("19/12/2026") > 0)
        assertEquals(0L, parseSiteDate(""))
    }

    @Test fun detectsCloudflareMaintenanceAndRefusesBrokenLayout() {
        val challenge = Jsoup.parse("<title>Just a moment...</title><script>window._cf_chl_opt={};</script>")
        assertTrue(isCloudflareChallenge(challenge))
        assertNotNull(siteProblem(challenge))

        val maintenance = Jsoup.parse("<title>Em manutenção</title><body>Estamos em manutenção, voltamos em breve.</body>")
        assertTrue(isMaintenancePage(maintenance))
        assertNotNull(siteProblem(maintenance))

        val broken = Jsoup.parse("<html><body><p>Site residual</p></body></html>")
        assertNull(parseCatalogDocument(broken))
        assertNull(siteProblem(broken))
        assertNull(parseCatalogDocument(Jsoup.parse("<title>Biblioteca nova</title>")))
    }
}
