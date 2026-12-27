package eu.kanade.tachiyomi.extension.pt.manhastro

import keiyoushi.source.model.SManga
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ManhastroTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun toSMangaPreservesCoverUrlWithoutScheme() {
        val payload = """
            {
                "success": true,
                "data": [
                    {
                        "manga_id": 66442,
                        "titulo": "High-Martial World",
                        "titulo_brasil": "",
                        "descricao": "Sinopse de teste",
                        "imagem": "temp2.manhastro.com/manga_6a3ce09fc35dc/cover/2vy36fc8es/cover.jpg",
                        "generos": ["Ação", "Artes Marciais"],
                        "status": "on-going"
                    },
                    {
                        "manga_id": 22054,
                        "titulo": "Dimensional Mercenary",
                        "titulo_brasil": "Mercenário Dimensional",
                        "descricao": "Desc EN",
                        "descricao_brasil": "Desc PT",
                        "imagem": "capa.manhastro.net/wp-content/uploads/2023/12/20195420/thumbnail-22054.jpg",
                        "generos": ["Fantasia"],
                        "status": "end"
                    }
                ]
            }
        """.trimIndent()

        val mangas = json.decodeFromString<ApiResponse<List<MangaDto>>>(payload).data.map { it.toSManga() }

        assertEquals(2, mangas.size)
        assertEquals("/manga/66442", mangas[0].url)
        assertEquals("High-Martial World", mangas[0].title)
        assertEquals("Sinopse de teste", mangas[0].description)
        assertEquals("Ação, Artes Marciais", mangas[0].genre)
        assertEquals(
            "https://temp2.manhastro.com/manga_6a3ce09fc35dc/cover/2vy36fc8es/cover.jpg",
            mangas[0].thumbnailUrl,
        )
        assertEquals(SManga.Status.ONGOING, mangas[0].status)

        assertEquals("/manga/22054", mangas[1].url)
        assertEquals("Mercenário Dimensional", mangas[1].title)
        assertEquals("Desc PT", mangas[1].description)
        assertEquals(
            "https://capa.manhastro.net/wp-content/uploads/2023/12/20195420/thumbnail-22054.jpg",
            mangas[1].thumbnailUrl,
        )
        assertEquals(SManga.Status.COMPLETED, mangas[1].status)
    }

    @Test
    fun toSMangaPreservesFullUrlAndNullCover() {
        val withFullUrl = MangaDto(
            mangaId = 1,
            titulo = "Original",
            tituloBrasil = "Traduzido",
            imagem = "https://temp3.manhastro.com/manga_abc/cover/xyz/cover.webp",
            status = "other",
        ).toSManga(useEnglishTitle = true)

        assertEquals("Original", withFullUrl.title)
        assertEquals("https://temp3.manhastro.com/manga_abc/cover/xyz/cover.webp", withFullUrl.thumbnailUrl)
        assertEquals(SManga.Status.UNKNOWN, withFullUrl.status)

        val withoutCover = MangaDto(
            mangaId = 2,
            titulo = "Sem Capa",
            imagem = null,
        ).toSManga()

        assertNull(withoutCover.thumbnailUrl)
    }
}
