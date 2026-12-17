package eu.kanade.tachiyomi.extension.pt.ascenderscan

import keiyoushi.source.model.SManga
import keiyoushi.utils.tryParse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Instant

class AscenderScanTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parsesObrasListAndBuildsManga() {
        val payload = """
            {
              "result": {
                "data": [
                  {
                    "id": 140,
                    "title": "O Caçador Primordial",
                    "slug": "o-cacador-primordial",
                    "synopsis": "Sinopse de teste\u200B",
                    "genres": "[\"Ação\",\"Fantasia\"]",
                    "coverUrl": "https://pub.example.com/capas/140.jpg",
                    "originalAuthor": "Zogarth",
                    "tipo": "manga",
                    "andamento": "em_andamento",
                    "status": "aprovada"
                  },
                  {
                    "id": 129,
                    "title": "Novel Exemplo",
                    "slug": "novel-exemplo",
                    "tipo": "novel",
                    "andamento": "finalizado"
                  }
                ]
              }
            }
        """.trimIndent()

        val response = json.decodeFromString<MangaListResponse>(payload)
        val items = response.result!!.data
        assertEquals(2, items.size)
        assertTrue(items[0].isSupportedType())
        assertFalse(items[1].isSupportedType())

        val manga = items[0].toSManga()
        assertEquals("/obra/o-cacador-primordial", manga.url)
        assertEquals("O Caçador Primordial", manga.title)
        assertEquals("https://pub.example.com/capas/140.jpg", manga.thumbnailUrl)
        assertEquals("Zogarth", manga.author)
        assertEquals(SManga.Status.ONGOING, manga.status)
        assertEquals("Sinopse de teste", manga.description)
        assertEquals(listOf("Ação", "Fantasia"), manga.genres)
        assertEquals(140, mangaIdFromMemo(manga.memo))
        assertEquals("o-cacador-primordial", slugFromMemo(manga.memo))
        assertFalse(manga.initialized)
    }

    @Test
    fun parsesMangaDetailWithAuthorNameAndGenresArray() {
        val payload = """
            {
              "result": {
                "data": {
                  "id": 16,
                  "title": "O Gênio Quer Ser Comum!",
                  "slug": "o-genio-quer-ser-comum",
                  "synopsis": "Linha 1\nLinha 2",
                  "genres": ["Drama", "Slice of Life"],
                  "coverUrl": "https://pub.example.com/capas/16.jpg",
                  "originalAuthor": "Autor Original",
                  "authorName": "Juep007",
                  "tipo": "manhwa",
                  "andamento": "finalizado",
                  "status": "aprovada"
                }
              }
            }
        """.trimIndent()

        val detail = json.decodeFromString<MangaDetailResponse>(payload).result!!.data!!
        val manga = detail.toSManga(initialized = true)
        assertEquals("/obra/o-genio-quer-ser-comum", manga.url)
        assertEquals("Autor Original", manga.author)
        assertEquals(SManga.Status.COMPLETED, manga.status)
        assertEquals("Linha 1\nLinha 2", manga.description)
        assertEquals(listOf("Drama", "Slice of Life"), manga.genres)
        assertTrue(manga.initialized)
    }

    @Test
    fun parsesChaptersFiltersAndSortsDescending() {
        val payload = """
            {
              "result": {
                "data": [
                  {"id": 1, "obraId": 16, "numero": 1, "title": null, "status": "aprovado", "createdAt": "2026-01-01T00:00:00Z"},
                  {"id": 2, "obraId": 16, "numero": 10.5, "title": "Extra", "status": "aprovado", "createdAt": "2026-02-01T12:00:00Z"},
                  {"id": 3, "obraId": 16, "numero": 2, "title": "Segundo", "status": "aguardando", "createdAt": "2026-01-15T00:00:00Z"},
                  {"id": 4, "obraId": 16, "numero": 3, "title": "Removido", "status": "rejeitado", "createdAt": "2026-01-20T00:00:00Z"}
                ]
              }
            }
        """.trimIndent()

        val chapters = json.decodeFromString<ChaptersResponse>(payload).result!!.data
        val converted = chapters.filter { it.isAvailable() }
            .sortedByDescending { it.numero }
            .map { it.toSChapter("o-genio-quer-ser-comum") }

        assertEquals(listOf("Capítulo 10.5 - Extra", "Capítulo 2 - Segundo", "Capítulo 1"), converted.map { it.name })
        val first = converted.first()
        assertEquals("/obra/o-genio-quer-ser-comum/capitulo/10.5", first.url)
        assertEquals(10.5f, first.chapterNumber)
        assertEquals(Instant.parse("2026-02-01T12:00:00Z").toEpochMilliseconds(), first.dateUpload)
        assertEquals("10.5", first.memo["numero"]!!.jsonPrimitive.content)
        assertEquals("o-genio-quer-ser-comum", first.memo["slug"]!!.jsonPrimitive.content)
        assertEquals(Instant.tryParse(null), 0L)
    }

    @Test
    fun parsesPagesFromJsonStringAndArray() {
        val payload = """
            {
              "result": {
                "data": {
                  "id": 9,
                  "numero": 1,
                  "paginas": "[\"https://pub.example.com/paginas/001.webp\",\"https://pub.example.com/paginas/002.webp\"]"
                }
              }
            }
        """.trimIndent()
        val detail = json.decodeFromString<ChapterDetailResponse>(payload).result!!.data!!
        assertEquals(
            listOf("https://pub.example.com/paginas/001.webp", "https://pub.example.com/paginas/002.webp"),
            detail.pageUrls(),
        )

        assertEquals(
            listOf("https://a.example/1.jpg", "https://a.example/2.jpg"),
            parseStringList(Json.parseToJsonElement("[\"https://a.example/1.jpg\",\"https://a.example/2.jpg\"]")),
        )
        assertTrue(parseStringList(JsonPrimitive("")).isEmpty())
        assertEquals(listOf("not-json"), parseStringList(JsonPrimitive("not-json")))
        assertTrue(parseStringList(null).isEmpty())
    }

    @Test
    fun searchInputAndTrpcUrlEncodeParameters() {
        val input = buildObrasListInput(
            sort = "hot",
            page = 2,
            query = "  caçador  ",
            genre = "Ação",
        )
        assertEquals("hot", input["sort"]!!.jsonPrimitive.content)
        assertEquals("2", input["page"]!!.jsonPrimitive.content)
        assertEquals("24", input["limit"]!!.jsonPrimitive.content)
        assertEquals("false", input["includeAdult"]!!.jsonPrimitive.content)
        assertEquals("caçador", input["search"]!!.jsonPrimitive.content)
        assertEquals("Ação", input["genre"]!!.jsonPrimitive.content)

        val url = buildTrpcUrl("https://ascenderscan.com", "obras.list", input)
        assertEquals("/trpc/obras.list", url.encodedPath)
        val decoded = Json.parseToJsonElement(url.queryParameter("input")!!) as JsonObject
        assertEquals("hot", decoded["sort"]!!.jsonPrimitive.content)

        val emptySearch = buildObrasListInput(sort = "recent", page = 1)
        assertFalse(emptySearch.containsKey("search"))
        assertFalse(emptySearch.containsKey("genre"))

        val chapterInput = buildChapterDetailInput("o-genio-quer-ser-comum", 10.5)
        assertEquals("o-genio-quer-ser-comum", chapterInput["slug"]!!.jsonPrimitive.content)
        assertEquals("10.5", chapterInput["numero"]!!.jsonPrimitive.content)
        val wholeInput = buildChapterDetailInput("slug", 12.0)
        assertEquals("12", wholeInput["numero"]!!.jsonPrimitive.content)
    }

    @Test
    fun formatsUrlsNumbersAndStatuses() {
        assertEquals("/obra/slug/capitulo/1", buildChapterUrl("slug", 1.0))
        assertEquals("/obra/slug/capitulo/70.1", buildChapterUrl("slug", 70.1))
        assertEquals("1", formatNumero(1.0))
        assertEquals("1.5", formatNumero(1.5))
        assertEquals("slug", slugFromMangaUrl("https://ascenderscan.com/obra/slug/"))
        assertEquals("slug", slugFromMangaUrl("/obra/slug/capitulo/2"))
        assertNull(slugFromMangaUrl("https://ascenderscan.com/"))
        assertEquals(70.1, numeroFromChapterUrl("/obra/slug/capitulo/70.1")!!, 0.0001)
        assertNull(numeroFromChapterUrl("/obra/slug"))
        assertEquals("Ação", parseStringList(JsonPrimitive("\"Ação\"")).first())
        assertEquals(listOf("Ação", "Drama"), parseStringList(JsonPrimitive("Ação,Drama")))
        assertEquals("texto", cleanSynopsis("  texto\uFEFF  "))
        assertEquals(SManga.Status.ON_HIATUS, mapStatus("hiato"))
        assertEquals(SManga.Status.CANCELLED, mapStatus("cancelado"))
        assertEquals(SManga.Status.UNKNOWN, mapStatus(null))
    }

    @Test
    fun filtersExposeSortAndGenres() {
        val sort = SortFilter()
        assertEquals("recent", sort.sortKey)
        sort.state = 1
        assertEquals("hot", sort.sortKey)
        sort.state = 2
        assertEquals("most", sort.sortKey)

        val genre = GenreFilter()
        assertEquals("", genre.genreValue)
        genre.state = 2
        assertEquals("Aventura", genre.genreValue)
        assertEquals(2, getFilters().size)
    }

    @Test
    fun chapterDetailInputMatchesTrpcPayload() {
        val input = buildJsonObject {
            put("slug", "o-cacador-primordial")
            put("numero", 12)
        }
        val url = buildTrpcUrl(
            "https://ascenderscan.com",
            "capitulos.bySlugAndNumero",
            input,
        )
        assertEquals("o-cacador-primordial", (Json.parseToJsonElement(url.queryParameter("input")!!) as JsonObject)["slug"]!!.jsonPrimitive.content)
    }
}
