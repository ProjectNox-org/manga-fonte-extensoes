package eu.kanade.tachiyomi.extension.pt.gomangas

import org.junit.Assert.assertEquals
import org.junit.Test

class GoMangasChapterDtoShadowTest {
    @Test
    fun `toSChapter uses dto number fallback when numberLabel is null`() {
        val dto = GoMangasChapterDto(id = 1L, slug = "cap-15", number = 15.0, numberLabel = null, title = null)
        val ch = dto.toSChapter()
        assertEquals("Cap. 15", ch.name)
        assertEquals("/ler/cap-15", ch.url)
        assertEquals(15.0f, ch.chapterNumber, 0.001f)
    }
}
