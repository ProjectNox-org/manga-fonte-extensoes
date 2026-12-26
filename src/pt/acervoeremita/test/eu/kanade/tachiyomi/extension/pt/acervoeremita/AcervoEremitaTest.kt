package eu.kanade.tachiyomi.extension.pt.acervoeremita

import keiyoushi.source.model.SManga
import keiyoushi.utils.extractNextJsRsc
import keiyoushi.utils.string
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton

class AcervoEremitaTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    init {
        runCatching { Injekt.addSingleton<Json>(json) }
    }

    @Test
    fun testExtractWorkSlug() {
        assertEquals(
            "o-arquimago-retorna-apos-4000-anos",
            extractWorkSlug("https://acervoeremita.com/work/o-arquimago-retorna-apos-4000-anos".toHttpUrl()),
        )
        assertEquals(
            "o-arquimago-retorna-apos-4000-anos",
            extractWorkSlug("https://acervoeremita.com/work/o-arquimago-retorna-apos-4000-anos/".toHttpUrl()),
        )
        assertEquals(
            "o-arquimago-retorna-apos-4000-anos",
            extractWorkSlug("https://acervoeremita.com/work/o-arquimago-retorna-apos-4000-anos/read?chapter=285.0&page=1".toHttpUrl()),
        )
        assertNull(extractWorkSlug("https://acervoeremita.com/work/".toHttpUrl()))
        assertNull(extractWorkSlug("https://acervoeremita.com/explore?page=1".toHttpUrl()))
    }

    @Test
    fun testPageableMangasRscExtraction() {
        val rscPayload = """
            1:["$", "div", null, {"data":{"query":{"q":null,"categories":[],"excludedCategories":[],"sort":"relevance","dir":"desc","page":1},"categories":[{"categoryId":1,"name":"Ação","slug":"acao"}],"works":[{"title":"O Arquimago retorna após 4000 anos","slug":"o-arquimago-retorna-apos-4000-anos","coverUrl":"https://assets.acervoeremita.com/thumb/o-arquimago-retorna-apos-4000-anos.webp","categoryNames":["Ação","Apocalipse","Artes Marciais"],"lastChapterNumber":285},{"title":"Nanotecnologia Marcial","slug":"nanotecnologia-marcial","coverUrl":null}],"pagination":{"currentPage":1,"totalPages":189,"hasPrev":false,"hasNext":true,"totalItems":2264,"pageSize":12}}}]
        """.trimIndent()

        val pageable = rscPayload.extractNextJsRsc<PageableMangas>()
        assertNotNull(pageable)
        assertTrue(pageable!!.pagination.hasNext)
        assertNull(pageable.pagination.nextCursor)
        assertEquals(2, pageable.works.size)

        val first = pageable.works[0].toSManga()
        assertEquals("o-arquimago-retorna-apos-4000-anos", first.url)
        assertEquals("O Arquimago retorna após 4000 anos", first.title)
        assertEquals("https://assets.acervoeremita.com/thumb/o-arquimago-retorna-apos-4000-anos.webp", first.thumbnailUrl)
        assertEquals("Ação, Apocalipse, Artes Marciais", first.genre)
        assertEquals("o-arquimago-retorna-apos-4000-anos", first.memo["slug"]!!.string)

        val second = pageable.works[1].toSManga()
        assertEquals("nanotecnologia-marcial", second.url)
        assertNull(second.thumbnailUrl)
        assertEquals("", second.genre)
    }

    @Test
    fun testEmptySearchRscExtraction() {
        val rscPayload = """
            1:["$", "div", null, {"data":{"query":{"q":"zxqv998123notfound","categories":[],"excludedCategories":[],"sort":"relevance","dir":"desc","page":1},"categories":[],"works":[],"pagination":{"currentPage":1,"totalPages":1,"hasPrev":false,"hasNext":false,"totalItems":0,"pageSize":12}}}]
        """.trimIndent()

        val pageable = rscPayload.extractNextJsRsc<PageableMangas>()
        assertNotNull(pageable)
        assertTrue(pageable!!.works.isEmpty())
        assertFalse(pageable.pagination.hasNext)
    }

    @Test
    fun testPageableChaptersDeserializationAndLegacyMemoCompatibility() {
        val pageJson = """
            {
              "chapters": [
                {
                  "chapterId": 380542,
                  "chapterNumber": "285.00",
                  "name": "Capítulo 285",
                  "pageCount": 30,
                  "releasedAt": "2026-11-30T02:20:31.000Z"
                },
                {
                  "chapterId": 364473,
                  "chapterNumber": "40.50",
                  "name": "Capítulo 40",
                  "pageCount": 81,
                  "releasedAt": "2026-03-26T22:05:03.646Z"
                }
              ],
              "pagination": {
                "hasMore": true,
                "nextCursor": "40.50"
              }
            }
        """.trimIndent()

        val dto = json.decodeFromString<PageableChapters>(pageJson)
        assertTrue(dto.pagination.hasNext)
        assertEquals("40.50", dto.pagination.nextCursor)
        assertEquals(2, dto.chapters.size)

        val legacyManga = SManga.create().apply {
            url = "99999"
            title = "O Arquimago retorna após 4000 anos"
            memo = buildJsonObject {
                put("slug", "o-arquimago-retorna-apos-4000-anos")
            }
        }

        val ch1 = dto.chapters[0].toSChapter(legacyManga)
        assertEquals("380542", ch1.url)
        assertEquals("Capítulo 285", ch1.name)
        assertEquals(285.0f, ch1.chapterNumber, 0.001f)
        assertEquals("o-arquimago-retorna-apos-4000-anos", ch1.memo["slug"]!!.string)
        assertTrue(ch1.dateUpload > 0L)

        val ch2 = dto.chapters[1].toSChapter(legacyManga)
        assertEquals("364473", ch2.url)
        assertEquals(40.5f, ch2.chapterNumber, 0.001f)

        val terminalJson = """{"chapters":[],"pagination":{"hasMore":false,"nextCursor":null}}"""
        val terminal = json.decodeFromString<PageableChapters>(terminalJson)
        assertFalse(terminal.pagination.hasNext)
        assertNull(terminal.pagination.nextCursor)
    }
}
