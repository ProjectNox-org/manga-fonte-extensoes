package eu.kanade.tachiyomi.extension.all.yaoime

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class YaoiMeTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `toSChapterList matches pt-BR and pt-br case-insensitively and falls back to list sources`() {
        val payload = """
            {
              "groups": [
                {
                  "label": "Ch. 1",
                  "num": 1.0,
                  "numReal": 1,
                  "createdAt": 1700000000000,
                  "variants": [
                    {"id": 100, "s": 7, "lang": "pt-BR"},
                    {"id": 101, "s": 8, "lang": "pt-br"}
                  ]
                }
              ],
              "sources": {
                "7": "Fallback BR",
                "8": "Fallback br"
              }
            }
        """.trimIndent()

        val dto = json.decodeFromString<ChapterListDto>(payload)
        val chaptersLower = dto.toSChapterList("pt-br", dedupe = false, names = emptyMap())
        assertEquals(2, chaptersLower.size)
        assertEquals(listOf("Fallback BR"), chaptersLower[0].scanlators)
        assertEquals(listOf("Fallback br"), chaptersLower[1].scanlators)

        val chaptersUpper = dto.toSChapterList("pt-BR", dedupe = false, names = mapOf("7" to "Display BR"))
        assertEquals(2, chaptersUpper.size)
        assertEquals(listOf("Display BR"), chaptersUpper[0].scanlators)
        assertEquals(listOf("Fallback br"), chaptersUpper[1].scanlators)
    }

    @Test
    fun `resolveSourceNames returns empty map on reader error for fallback`() = runBlocking {
        val variant = VariantDto(id = 100L, s = 7, lang = "pt-BR")
        val failed = YaoiMe.resolveSourceNames(variant) { _, _ -> throw IOException("403 Forbidden") }
        assertTrue(failed.isEmpty())

        val ok = YaoiMe.resolveSourceNames(variant) { _, _ -> mapOf("7" to "Display BR") }
        assertEquals(mapOf("7" to "Display BR"), ok)
    }
}
