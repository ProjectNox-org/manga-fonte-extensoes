package eu.kanade.tachiyomi.extension.pt.randomscan

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LuraToonTest {

    private val json = Json {
        ignoreUnknownKeys = true
    }

    @Test
    fun testMainPageDeserializesPopularAndLatest() {
        val payload = """
            {
              "slides": [
                {
                  "title": "Banner",
                  "slug": "banner",
                  "is_adult": false
                }
              ],
              "top_10": [
                {
                  "id": 50315,
                  "title": "Imperador Demoníaco",
                  "capa": "/media/images/Imperador_Demoniaco_CAPA.format-webp.width-1000.webp",
                  "slug": "imperador-mágico",
                  "tipo": "Manhua",
                  "is_adult": false
                },
                {
                  "id": 99999,
                  "title": "Obra Adulta",
                  "capa": "/media/images/adulta.webp",
                  "slug": "obra-adulta",
                  "tipo": "Manhwa",
                  "is_adult": true
                }
              ],
              "lancamentos": [
                {
                  "id": 50257,
                  "title": "O Herói Lendário",
                  "capa": "/media/images/heroi.webp",
                  "slug": "o-herói-lendário",
                  "is_adult": false,
                  "caps": [
                    { "date": "2026-12-26T20:12:07.756Z", "num": 119.0, "slug": "119" }
                  ]
                }
              ],
              "novidades": [
                {
                  "id": 156316,
                  "title": "Retorno do Professor das Runas",
                  "capa": "/media/images/runas.webp",
                  "slug": "retorno-do-professor-das-runas",
                  "tipo": "Manhwa",
                  "is_adult": false
                }
              ]
            }
        """.trimIndent()

        val page = json.decodeFromString<MainPage>(payload)
        assertEquals(2, page.popular.size)
        assertEquals("Imperador Demoníaco", page.popular[0].title)
        assertEquals("imperador-mágico", page.popular[0].slug)
        assertEquals("/media/images/Imperador_Demoniaco_CAPA.format-webp.width-1000.webp", page.popular[0].capa)
        assertFalse(page.popular[0].isAdult)
        assertTrue(page.popular[1].isAdult)

        assertEquals(1, page.latest.size)
        assertEquals("O Herói Lendário", page.latest[0].title)
        assertEquals("o-herói-lendário", page.latest[0].slug)
        assertFalse(page.latest[0].isAdult)
    }

    @Test
    fun testMainPageDefaultsWhenListsMissing() {
        val page = json.decodeFromString<MainPage>("{}")
        assertTrue(page.popular.isEmpty())
        assertTrue(page.latest.isEmpty())
    }

    @Test
    fun testMangaDtoAcceptsTituloAlias() {
        val payload = """
            {
              "obras": [
                {
                  "titulo": "Obra Alias",
                  "capa": "/media/images/alias.webp",
                  "slug": "obra-alias",
                  "is_adult": false
                }
              ]
            }
        """.trimIndent()

        val response = json.decodeFromString<SearchResponse>(payload)
        assertEquals(1, response.obras.size)
        assertEquals("Obra Alias", response.obras[0].title)
        assertEquals("obra-alias", response.obras[0].slug)
    }

    @Test
    fun testMangaDetailDeserialization() {
        val payload = """
            {
              "id": 50315,
              "capa": "/media/images/Imperador_Demoniaco_CAPA.format-webp.width-1000.webp",
              "titulo": "Imperador Demoníaco",
              "alternativo": null,
              "autor": "Ye Xiao",
              "artista": "Wuer Manhua",
              "estudio": "Kuaikan manhua",
              "status": "Em Lançamento",
              "sinopse": "Sinopse de teste.",
              "ano": 2019,
              "rank": 1,
              "dia": "Não Definido",
              "tipo": "Manhua",
              "is_adult": false,
              "generos": [
                { "id": 1, "name": "Ação" },
                { "id": 7, "name": "Artes Marciais" }
              ],
              "caps": [
                { "num": 1.0, "data": "2024-12-30T18:47:25.787Z", "slug": "01", "id": 50319, "novel": false },
                { "num": 1.5, "data": null, "slug": "01-5", "id": 50320, "novel": false }
              ]
            }
        """.trimIndent()

        val detail = json.decodeFromString<MangaDetail>(payload)
        assertEquals(2, detail.caps.size)
        assertEquals(1.0, detail.caps[0].num, 0.0)
        assertEquals(1.5, detail.caps[1].num, 0.0)
    }
}
