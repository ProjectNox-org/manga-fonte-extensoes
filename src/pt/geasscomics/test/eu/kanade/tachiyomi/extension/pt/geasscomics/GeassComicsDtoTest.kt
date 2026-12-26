package eu.kanade.tachiyomi.extension.pt.geasscomics

import org.junit.Assert.assertEquals
import org.junit.Test

class GeassComicsDtoTest {
    @Test
    fun `toSChapter uses dto number instead of shadowed SChapter number`() {
        val dto = ChapterDto(number = 12.0, title = "O Despertar", releasedAt = null)
        val ch = dto.toSChapter("minha-obra")
        assertEquals("minha-obra/12", ch.url)
        assertEquals("Capítulo 12 - O Despertar", ch.name)
        assertEquals(12.0f, ch.chapterNumber, 0.001f)
    }

    @Test
    fun `toSChapter avoids duplicate chapter label`() {
        val dto = ChapterDto(number = 3.5, title = "Capítulo 3.5", releasedAt = null)
        val ch = dto.toSChapter("obra-x")
        assertEquals("obra-x/3.5", ch.url)
        assertEquals("Capítulo 3.5", ch.name)
    }
}
