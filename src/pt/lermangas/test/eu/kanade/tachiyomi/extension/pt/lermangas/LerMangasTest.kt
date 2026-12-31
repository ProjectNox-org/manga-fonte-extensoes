package eu.kanade.tachiyomi.extension.pt.lermangas

import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import kotlinx.serialization.json.Json
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LerMangasTest {

    private val baseUrl = "https://lermangas.net"
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    @Test
    fun testParseCatalogPage_PopularAndPagination() {
        val html = """
            <html><body>
              <div>
                <article>
                  <a href="/obra/obra-exemplo-um">
                    <img src="/api/media/covers/obra-exemplo-um.webp?v=hd3" alt="Obra Exemplo Um" />
                    <span>MANHWA</span>
                  </a>
                  <div>
                    <a href="/obra/obra-exemplo-um">Obra Exemplo Um</a>
                  </div>
                </article>
                <article>
                  <a href="/obra/obra-exemplo-um">
                    <img src="/api/media/covers/obra-exemplo-um.webp?v=hd3" alt="Obra Exemplo Um" />
                  </a>
                  <a href="/obra/obra-exemplo-um">Obra Exemplo Um</a>
                </article>
                <article>
                  <a href="/obra/obra-exemplo-dois">
                    <img src="https://lermangas.net/api/media/covers/obra-exemplo-dois.jpg" alt="Obra Exemplo Dois" />
                    <span>MANGA</span>
                  </a>
                  <a href="/obra/obra-exemplo-dois">Obra Exemplo Dois</a>
                </article>
              </div>
              <div>
                <span>Página 1 / 5</span>
                <a href="/catalogo?ordem=popular&amp;pagina=2">Próxima →</a>
              </div>
            </body></html>
        """.trimIndent()

        val page = parseCatalogPage(Jsoup.parse(html), baseUrl, currentPage = 1)
        assertEquals(2, page.mangas.size)
        assertTrue(page.hasNextPage)
        assertEquals("/obra/obra-exemplo-um", page.mangas[0].url)
        assertEquals("Obra Exemplo Um", page.mangas[0].title)
        assertEquals("$baseUrl/api/media/covers/obra-exemplo-um.webp?v=hd3", page.mangas[0].thumbnailUrl)
        assertEquals("/obra/obra-exemplo-dois", page.mangas[1].url)
        assertEquals("$baseUrl/api/media/covers/obra-exemplo-dois.jpg", page.mangas[1].thumbnailUrl)
    }

    @Test
    fun testParseCatalogPage_LastPageStopsPagination() {
        val html = """
            <html><body>
              <article>
                <a href="/obra/obra-final"><img src="/api/media/covers/obra-final.webp" alt="Obra Final" /></a>
                <a href="/obra/obra-final">Obra Final</a>
              </article>
              <div><span>Página 5 / 5</span></div>
            </body></html>
        """.trimIndent()

        val page = parseCatalogPage(Jsoup.parse(html), baseUrl, currentPage = 5)
        assertEquals(1, page.mangas.size)
        assertFalse(page.hasNextPage)
    }

    @Test
    fun testParseCatalogPage_EmptyStopsPagination() {
        val html = "<html><body><p>Nenhuma obra corresponde aos filtros.</p></body></html>"
        val page = parseCatalogPage(Jsoup.parse(html), baseUrl, currentPage = 1)
        assertTrue(page.mangas.isEmpty())
        assertFalse(page.hasNextPage)
    }

    @Test
    fun testParseSearchResults_FiltersAndEmpty() {
        val raw = """
            {
              "results": [
                {
                  "slug": "serie-acao-manhwa",
                  "title": "Série Ação Manhwa",
                  "type": "MANHWA",
                  "status": "ONGOING",
                  "coverUrl": "/api/media/covers/serie-acao-manhwa.webp?v=hd3",
                  "ratingAvg": 4.5,
                  "contentRating": "SFW",
                  "genres": ["Ação", "Fantasia"]
                },
                {
                  "slug": "serie-romance-manga",
                  "title": "Série Romance Mangá",
                  "type": "MANGA",
                  "status": "COMPLETED",
                  "coverUrl": "/api/media/covers/serie-romance-manga.jpg",
                  "ratingAvg": 4.9,
                  "contentRating": "SFW",
                  "genres": ["Romance", "Comédia"]
                },
                {
                  "slug": "serie-restrita",
                  "title": "Série Restrita",
                  "type": "MANGA",
                  "status": "ONGOING",
                  "coverUrl": "/api/media/covers/serie-restrita.jpg",
                  "ratingAvg": 4.0,
                  "contentRating": "NSFW",
                  "genres": ["Ação"]
                }
              ]
            }
        """.trimIndent()

        val all = parseSearchResults(raw, baseUrl, json = json)
        assertEquals(2, all.mangas.size)
        assertFalse(all.hasNextPage)
        assertEquals(SManga.Status.ONGOING, all.mangas[0].status)
        assertEquals(90, all.mangas[0].rating?.score)

        val onlyActionManhwa = parseSearchResults(
            rawJson = raw,
            baseUrl = baseUrl,
            typeFilter = "MANHWA",
            includeGenre = "acao",
            json = json,
        )
        assertEquals(listOf("/obra/serie-acao-manhwa"), onlyActionManhwa.mangas.map { it.url })

        val excludeAction = parseSearchResults(
            rawJson = raw,
            baseUrl = baseUrl,
            excludeGenre = "acao",
            order = "nota",
            json = json,
        )
        assertEquals(listOf("/obra/serie-romance-manga"), excludeAction.mangas.map { it.url })

        val empty = parseSearchResults("""{"results":[]}""", baseUrl, json = json)
        assertTrue(empty.mangas.isEmpty())
        assertFalse(empty.hasNextPage)
    }

    @Test
    fun testBuildCatalogUrl_AppliesFilters() {
        val url = buildCatalogUrl(
            baseUrl = baseUrl,
            page = 2,
            order = "nota",
            type = "MANGA",
            includeGenre = "acao",
            excludeGenre = "terror",
            query = "a",
        )
        assertEquals(
            "https://lermangas.net/catalogo?q=a&tipo=MANGA&genero=acao&excluir=terror&ordem=nota&pagina=2",
            url,
        )
    }

    @Test
    fun testParseObraDetails_AndChaptersFromRsc() {
        val rscJson = """
            18:["$","div",null,{"seriesId":"id1","seriesSlug":"obra-teste","seriesTitle":"Obra Teste","seriesStatus":"ONGOING","chapters":[{"id":"c2","number":10.5,"title":"Extra","slug":"cap-10-5","status":"PUBLISHED","publishedAt":"${'$'}D2026-12-25T12:00:00.000Z","earlyAccessUntil":null,"views":120},{"id":"c1","number":1,"title":"","slug":"capitulo-1","status":"PUBLISHED","publishedAt":"${'$'}D2026-12-20T12:00:00.000Z","earlyAccessUntil":null,"views":45},{"id":"c1dup","number":1,"title":"","slug":"capitulo-1","status":"PUBLISHED","publishedAt":"${'$'}D2026-12-20T12:00:00.000Z"},{"id":"cdraft","number":11,"title":"Rascunho","slug":"capitulo-11","status":"DRAFT","publishedAt":null}]}]
        """.trimIndent().replace("\"", "\\\"")

        val html = """
            <html>
              <head>
                <script type="application/ld+json">
                  {
                    "@context": "https://schema.org",
                    "@graph": [
                      {
                        "@type": "ComicSeries",
                        "name": "Obra Teste",
                        "alternateName": "Test Work • Obra Teste",
                        "description": "Sinopse de exemplo para teste unitário.",
                        "image": "https://lermangas.net/api/media/covers/obra-teste.webp?v=hd3",
                        "genre": ["Ação", "Fantasia"],
                        "aggregateRating": {"ratingValue": 4.6, "bestRating": 5, "ratingCount": 30}
                      }
                    ]
                  }
                </script>
              </head>
              <body>
                <h1>Obra Teste</h1>
                <div>
                  <div><span>Autor</span><strong>Autor Sintético</strong></div>
                  <div><span>Arte</span><strong>Estúdio Sintético</strong></div>
                  <div><span>Leitura</span><strong>Webtoon Vertical</strong></div>
                </div>
                <script>self.__next_f.push([1,"$rscJson"])</script>
              </body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html)
        val manga = parseObraDetails(doc, "obra-teste", baseUrl, json)
        assertEquals("/obra/obra-teste", manga.url)
        assertEquals("Obra Teste", manga.title)
        assertEquals(listOf("Test Work"), manga.altTitles)
        assertEquals("Autor Sintético", manga.author)
        assertEquals("Estúdio Sintético", manga.artist)
        assertEquals("Sinopse de exemplo para teste unitário.", manga.description)
        assertEquals(listOf("Ação", "Fantasia"), manga.genres)
        assertEquals(SManga.Status.ONGOING, manga.status)
        assertEquals(SManga.ReadingMode.LongStrip, manga.readingMode)
        assertEquals(92, manga.rating?.score)
        assertEquals(30, manga.rating?.votes)

        val chapters = parseObraChapters(doc, "obra-teste", baseUrl, nowMs = 1_700_000_000_000L)
        assertEquals(2, chapters.size)
        assertEquals("/ler/obra-teste/cap-10-5", chapters[0].url)
        assertEquals("Extra", chapters[0].name)
        assertEquals(10.5, chapters[0].number)
        assertTrue(chapters[0].dateUpload > chapters[1].dateUpload)
        assertEquals("/ler/obra-teste/capitulo-1", chapters[1].url)
        assertEquals("Cap. 1", chapters[1].name)
        assertEquals(SChapter.ContentAccess.Open, chapters[0].contentAccess)
    }

    @Test
    fun testParseObraChapters_DomFallback() {
        val html = """
            <html><body>
              <a href="/ler/obra-dom/capitulo-1"><p>Capítulo 1</p></a>
              <a href="/ler/obra-dom/capitulo-2"><p>Capítulo 2</p></a>
              <a href="/ler/obra-dom/capitulo-2"><p>Capítulo 2</p></a>
            </body></html>
        """.trimIndent()

        val chapters = parseObraChapters(Jsoup.parse(html), "obra-dom", baseUrl)
        assertEquals(2, chapters.size)
        assertEquals("/ler/obra-dom/capitulo-2", chapters[0].url)
        assertEquals("Cap. 2", chapters[0].name)
        assertEquals("/ler/obra-dom/capitulo-1", chapters[1].url)
    }

    @Test
    fun testParseReaderPages_PrefersHdFromRsc() {
        val rscJson = """
            5:["$","div",null,{"series":{"slug":"obra-x","readingDirection":"VERTICAL"},"initialPages":[{"index":1,"urlMobile":"/api/media/cbz-mob/abc/2.webp","urlHd":"/api/media/cbz/abc/2.webp"},{"index":0,"urlMobile":"/api/media/cbz-mob/abc/1.webp","urlHd":"/api/media/cbz/abc/1.webp"},{"index":2,"urlMobile":"/api/media/cbz-mob/abc/3.webp","urlHd":""}]}]
        """.trimIndent().replace("\"", "\\\"")

        val html = """<html><body><script>self.__next_f.push([1,"$rscJson"])</script></body></html>"""
        val pages = parseReaderPages(Jsoup.parse(html), baseUrl)
        assertEquals(3, pages.size)
        assertEquals("$baseUrl/api/media/cbz/abc/1.webp", pages[0].imageUrl)
        assertEquals("$baseUrl/api/media/cbz/abc/2.webp", pages[1].imageUrl)
        assertEquals("$baseUrl/api/media/cbz/abc/3.webp", pages[2].imageUrl)
    }

    @Test
    fun testParseReaderPages_DomFallbackUpgradesMobileAndSkipsCovers() {
        val html = """
            <html><body>
              <img src="/api/media/covers/obra-x.webp" />
              <img src="/api/media/banners/obra-x.webp" />
              <img src="/api/media/cbz-mob/xyz/01.webp" />
              <img src="/api/media/cbz-mob/xyz/02.webp" />
            </body></html>
        """.trimIndent()

        val pages = parseReaderPages(Jsoup.parse(html), baseUrl)
        assertEquals(2, pages.size)
        assertEquals("$baseUrl/api/media/cbz/xyz/01.webp", pages[0].imageUrl)
        assertEquals("$baseUrl/api/media/cbz/xyz/02.webp", pages[1].imageUrl)
    }

    @Test
    fun testRateLimitSkipsMediaAndNextAssets() {
        assertTrue(shouldRateLimitLerMangas("https://lermangas.net/catalogo".toHttpUrl(), baseUrl))
        assertTrue(shouldRateLimitLerMangas("https://lermangas.net/api/search?q=solo".toHttpUrl(), baseUrl))
        assertFalse(shouldRateLimitLerMangas("https://lermangas.net/api/media/covers/a.webp".toHttpUrl(), baseUrl))
        assertFalse(shouldRateLimitLerMangas("https://lermangas.net/api/media/cbz/a/1.webp".toHttpUrl(), baseUrl))
        assertFalse(shouldRateLimitLerMangas("https://lermangas.net/_next/static/chunk.js".toHttpUrl(), baseUrl))
        assertFalse(shouldRateLimitLerMangas("https://cdn.example.com/a.webp".toHttpUrl(), baseUrl))
    }

    @Test
    fun testBuildImageRequestHeaders() {
        val req = buildLerMangasImageRequest(
            imageUrl = "https://lermangas.net/api/media/covers/a.webp",
            baseUrl = baseUrl,
            baseHeaders = Headers.headersOf("User-Agent", "TestUA"),
        )
        assertEquals("https://lermangas.net/", req.header("Referer"))
        assertEquals("https://lermangas.net", req.header("Origin"))
        assertEquals("TestUA", req.header("User-Agent"))
    }

    @Test
    fun testHelpers_StatusDatesFilters() {
        assertEquals(SManga.Status.COMPLETED, parseLerMangasStatus("COMPLETED"))
        assertEquals(SManga.Status.ON_HIATUS, parseLerMangasStatus("HIATUS"))
        assertEquals(SManga.Status.CANCELLED, parseLerMangasStatus("CANCELLED"))
        assertEquals(SManga.Status.DROPPED, parseLerMangasStatus("DROPPED"))
        assertEquals(SManga.Status.UNKNOWN, parseLerMangasStatus(null))

        val ts = parseLerMangasIsoDate("${'$'}D2026-12-24T14:13:44.112Z")
        assertTrue(ts > 0L)
        assertEquals(0L, parseLerMangasIsoDate("invalido"))
        assertNull(normalizeLerMangasAssetUrl("", baseUrl))
        assertNotNull(buildLerMangasFilterList())
        assertEquals(4, buildLerMangasFilterList().size)
    }
}
