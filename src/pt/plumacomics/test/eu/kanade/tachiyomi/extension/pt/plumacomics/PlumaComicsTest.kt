package eu.kanade.tachiyomi.extension.pt.plumacomics

import keiyoushi.source.model.SManga
import keiyoushi.utils.string
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.Headers
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlumaComicsTest {

    private val baseUrl = "https://plumacomics.cloud"
    private val json = Json {
        ignoreUnknownKeys = true
    }

    @Test
    fun imageRequestSetsRefererAndPreservesHeaders() {
        val imageUrl = "https://cdn.orionmanhuas.com/chapters/logando-10-000-anos-no-futuro/cap-378/001.jpg?expires=1798330457&sig=abc"
        val userAgent = "Mozilla/5.0 Test"
        val requestWithoutReferer = buildPlumaImageRequest(
            imageUrl = imageUrl,
            baseUrl = baseUrl,
            baseHeaders = Headers.Builder().set("User-Agent", userAgent).build(),
        )

        assertEquals(imageUrl, requestWithoutReferer.url.toString())
        assertEquals("https://plumacomics.cloud/", requestWithoutReferer.header("Referer"))
        assertEquals(userAgent, requestWithoutReferer.header("User-Agent"))

        val requestWithForeignReferer = buildPlumaImageRequest(
            imageUrl = imageUrl,
            baseUrl = "$baseUrl/",
            baseHeaders = Headers.Builder().set("Referer", "https://example.com/").build(),
        )

        assertEquals("https://plumacomics.cloud/", requestWithForeignReferer.header("Referer"))
    }

    @Test
    fun mangasDtoDeserializesAndMapsToSManga() {
        val payload = """
            {
              "series": [
                {
                  "id": 706,
                  "title": "Logando 10.000 Anos No Futuro",
                  "slug": "logando-10-000-anos-no-futuro",
                  "status": "ongoing",
                  "coverPath": "/covers/logando-10-000-anos-no-futuro.webp"
                },
                {
                  "id": 670,
                  "title": "Todos Saúdam o Líder da Seita",
                  "slug": "todos-saudam-o-lider-da-seita",
                  "status": "completed",
                  "coverPath": null
                }
              ],
              "page": 1,
              "totalPages": 25
            }
        """.trimIndent()

        val dto = json.decodeFromString<Mangas>(payload)
        assertEquals(1, dto.page)
        assertEquals(25, dto.totalPages)
        assertEquals(2, dto.series.size)

        val first = dto.series[0].toSManga(baseUrl)
        assertEquals("Logando 10.000 Anos No Futuro", first.title)
        assertEquals("$baseUrl/api/cover/covers/logando-10-000-anos-no-futuro.webp", first.thumbnailUrl)
        assertEquals(SManga.Status.ONGOING, first.status)
        assertEquals("706", first.url)
        assertEquals("logando-10-000-anos-no-futuro", first.memo["slug"]!!.string)

        val second = dto.series[1].toSManga(baseUrl)
        assertEquals(SManga.Status.COMPLETED, second.status)
        assertEquals(null, second.thumbnailUrl)
    }

    @Test
    fun chapterListDeserializesAndMapsToSChapter() {
        val payload = """
            {
              "chapters": [
                {
                  "id": 99139,
                  "number": 378,
                  "title": null,
                  "isVipOnly": false,
                  "publishedAt": "2026-12-24T14:26:26.512Z"
                },
                {
                  "id": 99140,
                  "number": 379,
                  "title": "Capítulo Especial",
                  "isVipOnly": true,
                  "publishedAt": null
                }
              ]
            }
        """.trimIndent()

        val dto = json.decodeFromString<ChapterList>(payload)
        assertEquals(2, dto.chapters.size)

        val free = dto.chapters[0].toSChapter()
        assertEquals("Capítulo 378", free.name)
        assertEquals(378f, free.chapterNumber, 0f)
        assertEquals("99139", free.url)
        assertTrue(free.dateUpload > 0L)

        val vip = dto.chapters[1].toSChapter()
        assertEquals("🔒 Capítulo Especial", vip.name)
        assertEquals(379f, vip.chapterNumber, 0f)
        assertEquals("99140", vip.url)
        assertEquals(0L, vip.dateUpload)
    }

    @Test
    fun pagesListAndSeriesDtoDeserialize() {
        val pagesPayload = """
            {
              "pages": [
                {
                  "i": 1,
                  "u": "https://cdn.orionmanhuas.com/chapters/logando/cap-378/001.jpg?expires=1798330457&sig=abc"
                }
              ]
            }
        """.trimIndent()

        val pages = json.decodeFromString<PagesList>(pagesPayload).pages
        assertEquals(1, pages.size)
        assertEquals(1, pages[0].i)
        assertTrue(pages[0].u.startsWith("https://cdn.orionmanhuas.com/"))

        val series = json.decodeFromString<Series>("""{"seriesId": 706, "seriesSlug": "logando-10-000-anos-no-futuro"}""")
        assertEquals(706L, series.seriesId)
        assertEquals("logando-10-000-anos-no-futuro", series.seriesSlug)
    }

    @Test
    fun detailSelectorsExtractMetaTitleAndDescription() {
        val html = """
            <html>
              <head>
                <meta property="og:title" content="Logando 10.000 Anos No Futuro | Pluma Comics"/>
              </head>
              <body>
                <img src="/api/img/covers/logando-10-000-anos-no-futuro.webp" class="h-full w-full object-cover"/>
                <p class="whitespace-pre-line text-[15px] leading-relaxed text-fg-muted line-clamp-4">Sinopse da obra.</p>
                <a href="/obras?genre=acao">Ação</a>
                <a href="/obras?genre=fantasia">Fantasia</a>
              </body>
            </html>
        """.trimIndent()

        val document = Jsoup.parse(html, baseUrl)
        val title = document.selectFirst("meta[property*=title]")
            ?.attr("content")
            ?.substringBeforeLast("|")
            ?.trim()
            ?.takeIf(String::isNotEmpty)
        val thumbnailUrl = document.selectFirst("img.object-cover")?.absUrl("src")
        val description = document.selectFirst("p.whitespace-pre-line, div p.text-neutral-300.text-sm")?.text()
        val genres = document.select("a[href*='?genre=']").joinToString { it.text() }

        assertEquals("Logando 10.000 Anos No Futuro", title)
        assertNotNull(thumbnailUrl)
        assertEquals("$baseUrl/api/img/covers/logando-10-000-anos-no-futuro.webp", thumbnailUrl)
        assertEquals("Sinopse da obra.", description)
        assertEquals("Ação, Fantasia", genres)
    }
}
