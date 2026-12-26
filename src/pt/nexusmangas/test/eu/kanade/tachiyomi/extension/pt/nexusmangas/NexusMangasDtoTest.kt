package eu.kanade.tachiyomi.extension.pt.nexusmangas

import org.junit.Assert.assertEquals
import org.junit.Test

class NexusMangasDtoTest {
    @Test
    fun `toSChapter uses dto number instead of shadowed SChapter number`() {
        val dto = ChapterDto(id = "id1", number = 7.0f, label = "Cap 7", title = "Inicio", publishedAt = null)
        val ch = dto.toSChapter("slug-obra")
        assertEquals("/capitulo/slug-obra/7", ch.url)
        assertEquals("Capítulo 7 - Inicio", ch.name)
        assertEquals(7.0f, ch.chapterNumber, 0.001f)
    }
}
