package eu.kanade.tachiyomi.extension.all.kagane

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KaganeTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `isHtmlContentType matches html case-insensitively and ignores non-html`() {
        assertTrue(Kagane.isHtmlContentType("text/html"))
        assertTrue(Kagane.isHtmlContentType("text/html; charset=utf-8"))
        assertTrue(Kagane.isHtmlContentType("TEXT/HTML; CHARSET=UTF-8"))
        assertTrue(Kagane.isHtmlContentType(" text/html"))
        assertFalse(Kagane.isHtmlContentType("image/webp"))
        assertFalse(Kagane.isHtmlContentType("application/json"))
        assertFalse(Kagane.isHtmlContentType(null))
        assertFalse(Kagane.isHtmlContentType(""))
    }

    @Test
    fun `IntegrityDto parses token and expiration`() {
        val dto = json.decodeFromString<IntegrityDto>("""{"token":"abc123","exp":1900000000}""")
        assertEquals("abc123", dto.token)
        assertEquals(1900000000L, dto.exp)
    }
}
