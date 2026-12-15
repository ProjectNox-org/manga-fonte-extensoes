package eu.kanade.tachiyomi.extension.pt.yomumangas

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class ChapterDtoTest {

    private val dateFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    @Test
    fun mapsChapterNumberNameAndUrlWithoutShadowing() {
        val response = Json.decodeFromString<ChaptersResponse>(
            """{"chapters":[
                {"chapter":"81","title":"Final","uploaded_at":"2026-08-06T21:57:25.045Z"},
                {"chapter":"15.5","title":null,"uploaded_at":"2026-08-06T21:57:25.045Z"}
            ]}""",
        )

        val first = response.chapters[0].toSChapter("4", "zom-100", dateFormat)
        assertEquals(81f, first.chapterNumber, 0f)
        assertEquals("Capítulo 81 - Final", first.name)
        assertEquals("/mangas/4/zom-100/81", first.url)

        val decimal = response.chapters[1].toSChapter("4", "zom-100", dateFormat)
        assertEquals(15.5f, decimal.chapterNumber, 0f)
        assertEquals("Capítulo 15.5", decimal.name)
        assertEquals("/mangas/4/zom-100/15.5", decimal.url)
    }

    @Test
    fun searchResultWithNullCoverStillDecodes() {
        val response = Json.decodeFromString<SearchResponse>(
            """{"mangas":[{"id":1,"slug":"one","title":"One","cover":null}],"pages":1}""",
        )
        val manga = response.mangas.single().toSManga()
        assertEquals("1#one", manga.url)
        assertEquals("One", manga.title)
        assertNull(manga.thumbnailUrl)
    }
}
