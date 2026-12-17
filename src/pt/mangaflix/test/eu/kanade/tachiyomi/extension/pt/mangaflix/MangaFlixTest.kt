package eu.kanade.tachiyomi.extension.pt.mangaflix

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaFlixTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parsesAdultFlagsFromDto() {
        val manga = json.decodeFromString<MangaDto>(
            """{"_id":"adult-1","name":"Obra Adulta","is_adult":true,"genres":[{"name":"Adulto"}]}""",
        )
        val regularManga = json.decodeFromString<MangaDto>(
            """{"_id":"regular-1","name":"Obra Regular"}""",
        )
        val adultGenre = json.decodeFromString<GenreItemDto>(
            """{"_id":"genre-1","name":"Adulto","adult":true}""",
        )
        val regularGenre = json.decodeFromString<GenreItemDto>(
            """{"_id":"genre-2","name":"Ação"}""",
        )

        assertTrue(manga.is_adult)
        assertFalse(regularManga.is_adult)
        assertTrue(adultGenre.adult)
        assertFalse(regularGenre.adult)
    }

    @Test
    fun adultPreferenceDefaultsOffAndFiltersWorks() {
        assertFalse(DEFAULT_SHOW_ADULT)
        assertEquals("show_adult_content", PREF_SHOW_ADULT)
        assertFalse(showAdultFromPreference(null))
        assertFalse(shouldIncludeAdultContent(showAdultFromPreference(null), isAdult = true))
        assertTrue(shouldIncludeAdultContent(showAdultFromPreference(null), isAdult = false))

        assertFalse(shouldIncludeAdultContent(showAdultFromPreference(false), isAdult = true))
        assertTrue(showAdultFromPreference(true))
        assertTrue(shouldIncludeAdultContent(showAdultFromPreference(true), isAdult = true))
        assertTrue(shouldIncludeAdultContent(showAdultFromPreference(true), isAdult = false))
    }

    @Test
    fun parsesUnnumberedOneshotChapterSafely() {
        val oneshot = json.decodeFromString<ChapterDto>(
            """{"_id":"chapter-null","name":null,"number":null,"iso_date":null,"owners":[]}""",
        )
        val chapter = oneshot.toSChapter()

        assertEquals(-1F, chapter.chapterNumber)
        assertEquals("Capítulo", chapter.name)
        assertEquals("/br/manga/chapter-null", chapter.url)
    }

    @Test
    fun parsesNamedOneshotAndNumericFallback() {
        val named = json.decodeFromString<ChapterDto>(
            """{"_id":"chapter-named","name":"Oneshot Especial","number":null}""",
        ).toSChapter()
        assertEquals(-1F, named.chapterNumber)
        assertEquals("Oneshot Especial", named.name)

        val numbered = json.decodeFromString<ChapterDto>(
            """{"_id":"chapter-numbered","name":"","number":"5"}""",
        ).toSChapter()
        assertEquals(5F, numbered.chapterNumber)
        assertEquals("Capítulo 5", numbered.name)

        val nonNumeric = json.decodeFromString<ChapterDto>(
            """{"_id":"chapter-extra","name":null,"number":"Extra"}""",
        ).toSChapter()
        assertEquals(-1F, nonNumeric.chapterNumber)
        assertEquals("Capítulo Extra", nonNumeric.name)
    }
}
