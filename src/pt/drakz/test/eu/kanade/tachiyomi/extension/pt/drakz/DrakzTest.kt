package eu.kanade.tachiyomi.extension.pt.drakz

import keiyoushi.source.model.SManga
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class DrakzTest {

    private val json = Json {
        ignoreUnknownKeys = true
    }

    @Test
    fun parsesChapterDtoUsingChapterNumberColumn() {
        val payload = """
            [
              {
                "id": 4179738,
                "manhwa_id": "1382",
                "chapter_number": 69,
                "title": "Capítulo 69",
                "created_at": "2026-11-06T22:29:52.155846+00:00"
              },
              {
                "chapter_number": 35.1,
                "title": "",
                "created_at": null
              }
            ]
        """.trimIndent()

        val chapters = json.decodeFromString<List<ChapterDto>>(payload)
            .map { it.toSChapter("1382") }

        assertEquals(2, chapters.size)

        val first = chapters[0]
        assertEquals("1382/69", first.url)
        assertEquals("Capítulo 69", first.name)
        assertEquals(69f, first.chapterNumber)
        assertEquals(Instant.parse("2026-11-06T22:29:52.155846+00:00").toEpochMilli(), first.dateUpload)

        val second = chapters[1]
        assertEquals("1382/35.1", second.url)
        assertEquals("Capítulo 35.1", second.name)
        assertEquals(35.1f, second.chapterNumber)
        assertEquals(0L, second.dateUpload)
    }

    @Test
    fun parsesWorkPageSummaryAndSignedUrlDtos() {
        val workPayload = """
            {
              "id": "1382",
              "title": "Subindo de Nível Sozinho",
              "cover_url": "manhwa-covers/1382/cover.jpg",
              "author": "Autor",
              "genres": ["Ação", "Fantasia"],
              "rating": 9.5,
              "status": "Em andamento",
              "synopsis": "Sinopse de teste"
            }
        """.trimIndent()

        val manga = json.decodeFromString<WorkDto>(workPayload).toSManga("https://example.com/cover.jpg")
        assertEquals("1382", manga.url)
        assertEquals("Subindo de Nível Sozinho", manga.title)
        assertEquals("https://example.com/cover.jpg", manga.thumbnailUrl)
        assertEquals("Autor", manga.author)
        assertEquals("Ação, Fantasia", manga.genre)
        assertEquals("Sinopse de teste", manga.description)
        assertEquals(SManga.Status.ONGOING, manga.status)

        val workWithoutSignedCover = json.decodeFromString<WorkDto>(workPayload).toSManga()
        assertNull(workWithoutSignedCover.thumbnailUrl)

        val pagePayload = """
            {
              "page_number": 1,
              "image_url": "chapter-pages/1382/69/1.webp"
            }
        """.trimIndent()
        val page = json.decodeFromString<PageDto>(pagePayload)
        assertEquals(1, page.pageNumber)
        assertEquals("1382/69/1.webp", page.storagePath)

        val summaryPayload = """
            {
              "manhwa_id": "1382",
              "latest_dates": [
                "2026-11-07T09:40:30.106+00:00",
                "2026-11-07T09:40:30.253+00:00"
              ]
            }
        """.trimIndent()
        val summary = json.decodeFromString<ChapterSummaryDto>(summaryPayload)
        assertEquals("1382", summary.manhwaId)
        assertEquals("2026-11-07T09:40:30.253+00:00", summary.latestDate)

        val signedPayload = """
            {
              "error": null,
              "path": "1382/69/1.webp",
              "signedURL": "/object/sign/chapter-pages/1382/69/1.webp?token=abc"
            }
        """.trimIndent()
        val signed = json.decodeFromString<SignedUrlDto>(signedPayload)
        assertEquals("1382/69/1.webp", signed.path)
        assertEquals("/object/sign/chapter-pages/1382/69/1.webp?token=abc", signed.signedUrl)
    }
}
