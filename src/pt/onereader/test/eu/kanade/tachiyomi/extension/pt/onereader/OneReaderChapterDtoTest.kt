package eu.kanade.tachiyomi.extension.pt.onereader

import org.junit.Assert.assertEquals
import org.junit.Test

class OneReaderChapterDtoTest {
    @Test
    fun `toSChapter uses dto number instead of shadowed SChapter number`() {
        val dto = ChapterDto(id = "abc", number = 42.0, title = null, postedAt = null)
        val ch = dto.toSChapter("obra-teste")
        assertEquals("obra-teste/42", ch.url)
        assertEquals("Capítulo 42", ch.name)
        assertEquals(42.0f, ch.chapterNumber, 0.001f)
    }
}
