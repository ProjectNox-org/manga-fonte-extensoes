package eu.kanade.tachiyomi.extension.pt.mightyscan

import keiyoushi.source.model.SManga
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MightyScanTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `ObraDto maps real sanitized catalog fixture with credits, rating and details`() {
        val fixture = """
            [
              {
                "id": 1,
                "titulo": "After a Meal",
                "capa_url": "https://www.image2url.com/r2/default/images/1790125384444-3c11524e-4ead-443d-b311-a1d54185429f.webp",
                "autor": "Suma",
                "artista": "Suma",
                "scan": "Mighty",
                "classificacao": "16+",
                "status": "Em Andamento",
                "tipo": "Manhwa",
                "tags": ["Yaoi", "Drama", "Romance"],
                "sinopse": "Changdeok vê um estudante em frente ao seu restaurante.",
                "nota": 5.0,
                "total_votos": 8,
                "dia_lancamento": "Sem Dia Fixo",
                "ultimo_capitulo": "36",
                "views": 374,
                "tipo_publicacao": "propria",
                "updated_at": "2026-12-21T16:32:49.514688+00:00"
              },
              {
                "id": 114,
                "titulo": "Fresh Meat Bowl",
                "capa_url": "https://comix.li/images/covers/2e/4e/cover.jpg",
                "autor": "-",
                "artista": "-",
                "scan": "Lilith Scan",
                "classificacao": "18+",
                "status": "Hiatus",
                "tipo": "Manhwa",
                "tags": ["Drama", "Adulto"],
                "sinopse": "Sinopse de teste.",
                "nota": 0.0,
                "total_votos": 0,
                "tipo_publicacao": "hospedada"
              }
            ]
        """.trimIndent()

        val items = json.decodeFromString<List<ObraDto>>(fixture)
        val first = items[0].toSManga(includeDetails = true)
        assertEquals("/obra/1", first.url)
        assertEquals("After a Meal", first.title)
        assertEquals("Suma", first.author)
        assertEquals("Suma", first.artist)
        assertEquals(SManga.Status.ONGOING, first.status)
        assertEquals(SManga.ContentRating.Mature, first.contentRating)
        assertEquals(listOf("Manhwa", "Yaoi", "Drama", "Romance"), first.genres)
        assertTrue(first.description!!.contains("Nota: 5.0 / 5.0 (8 votos)"))
        assertTrue(first.description!!.contains("Scan: Mighty"))
        assertEquals(SManga.ReadingMode.LongStrip, first.readingMode)

        val second = items[1].toSManga(includeDetails = true)
        assertNull(second.author)
        assertNull(second.artist)
        assertEquals(SManga.Status.ON_HIATUS, second.status)
        assertEquals(SManga.ContentRating.Adults, second.contentRating)
        assertTrue(second.description!!.contains("Publicação: Hospedada"))
    }

    @Test
    fun `buildChapterList orders multi-season chapters descending and parses complex numbers`() {
        val fixture = """
            [
              {"id": 104, "obra_id": 1, "numero": "01", "temporada": "1", "created_at": "2026-09-24T01:50:15.961771+00:00"},
              {"id": 1240, "obra_id": 1, "numero": "35", "temporada": "2", "created_at": "2026-12-11T20:24:51.971975+00:00"},
              {"id": 1568, "obra_id": 1, "numero": "36", "temporada": "2", "created_at": "2026-12-21T16:32:38.567385+00:00"},
              {"id": 1568, "obra_id": 1, "numero": "36", "temporada": "2", "created_at": "2026-12-21T16:32:38.567385+00:00"},
              {"id": 1600, "obra_id": 1, "numero": "Side 8", "temporada": "Side Story", "created_at": "2026-12-21T17:00:00Z"}
            ]
        """.trimIndent()

        val chapters = buildChapterList(json.decodeFromString<List<CapituloDto>>(fixture))
        assertEquals(4, chapters.size)
        assertEquals(listOf("/capitulo/1600", "/capitulo/1568", "/capitulo/1240", "/capitulo/104"), chapters.map { it.url })
        assertEquals("Side Story • Side 8", chapters[0].name)
        assertEquals(8f, chapters[0].chapterNumber)
        assertEquals("T2 • Cap. 36", chapters[1].name)
        assertEquals(36f, chapters[1].chapterNumber)
        assertEquals("T1 • Cap. 01", chapters[3].name)
        assertTrue(chapters[1].dateUpload > chapters[2].dateUpload)
    }

    @Test
    fun `parseChapterNumber handles prefixed and descriptive chapter titles`() {
        assertEquals(38f, parseChapterNumber("38 - Para deixar com o coração pesado"))
        assertEquals(36f, parseChapterNumber("Capítulo 36 - Fim da 1ª temporada"))
        assertEquals(8f, parseChapterNumber("Side 8"))
        assertEquals(12.5f, parseChapterNumber("12,5"))
        assertNull(parseChapterNumber("Prólogo"))
    }

    @Test
    fun `parsePagesList handles JSON array, stringified JSON, relative storage paths and skips junk`() {
        val arrayFixture = """
            {
              "id": 1568,
              "paginas": [
                "https://pub-85ccfd11d71e4fe5a91c01d782cdbe19.r2.dev/1797870724080-pdf_001.jpg",
                "  ",
                ".",
                "pasta/002.webp"
              ]
            }
        """.trimIndent()
        val cap1 = json.decodeFromString<CapituloDto>(arrayFixture)
        val pages1 = parsePagesList(cap1.paginas, json)
        assertEquals(
            listOf(
                "https://pub-85ccfd11d71e4fe5a91c01d782cdbe19.r2.dev/1797870724080-pdf_001.jpg",
                "https://ejamsifdqfaajwysaore.supabase.co/storage/v1/object/public/paginas/pasta/002.webp",
            ),
            pages1,
        )

        val stringFixture = """
            {
              "id": 1567,
              "paginas": "[\"https://pub-85ccfd11d71e4fe5a91c01d782cdbe19.r2.dev/001.jpg\",\"https://iili.io/abc.jpg\"]"
            }
        """.trimIndent()
        val cap2 = json.decodeFromString<CapituloDto>(stringFixture)
        val pages2 = parsePagesList(cap2.paginas, json)
        assertEquals(2, pages2.size)
        assertEquals("https://iili.io/abc.jpg", pages2[1])
    }

    @Test
    fun `buildCatalogUrl constructs PostgREST pagination, search and filter parameters`() {
        val popularDefault = MightyScan.buildCatalogUrl(page = 2, order = "views.desc,id.desc", query = "")!!
        assertEquals("24", popularDefault.queryParameter("limit"))
        assertEquals("24", popularDefault.queryParameter("offset"))
        assertEquals("views.desc,id.desc", popularDefault.queryParameter("order"))
        assertEquals(listOf("neq.18+"), popularDefault.queryParameterValues("classificacao"))

        val popularAll = MightyScan.buildCatalogUrl(
            page = 2,
            order = "views.desc,id.desc",
            query = "",
            showNsfw = true,
        )!!
        assertTrue(popularAll.queryParameterValues("classificacao").isEmpty())

        val search = MightyScan.buildCatalogUrl(
            page = 1,
            order = "updated_at.desc,id.desc",
            query = "After, (Meal)*",
            statusFilter = "Em Andamento",
            ratingFilter = "18+",
            publicationFilter = "propria",
            tagFilter = "Yaoi",
            showNsfw = true,
        )!!
        assertEquals("(titulo.ilike.*After Meal*,autor.ilike.*After Meal*,artista.ilike.*After Meal*)", search.queryParameter("or"))
        assertEquals("eq.Em Andamento", search.queryParameter("status"))
        assertEquals(listOf("eq.18+"), search.queryParameterValues("classificacao"))
        assertEquals("eq.propria", search.queryParameter("tipo_publicacao"))
        assertEquals("cs.{\"Yaoi\"}", search.queryParameter("tags"))
    }

    @Test
    fun `buildCatalogUrl respects showNsfw preference across popular, latest and search without duplicate params`() {
        assertFalse(MightyScan.DEFAULT_SHOW_NSFW)

        val popularOff = MightyScan.buildCatalogUrl(
            page = 1,
            order = "views.desc,id.desc",
            query = "",
            showNsfw = false,
        )!!
        assertEquals(listOf("neq.18+"), popularOff.queryParameterValues("classificacao"))
        assertEquals("24", popularOff.queryParameter("limit"))
        assertEquals("0", popularOff.queryParameter("offset"))

        val latestOff = MightyScan.buildCatalogUrl(
            page = 2,
            order = "updated_at.desc,id.desc",
            query = "",
            showNsfw = false,
        )!!
        assertEquals(listOf("neq.18+"), latestOff.queryParameterValues("classificacao"))
        assertEquals("24", latestOff.queryParameter("offset"))

        val searchOff = MightyScan.buildCatalogUrl(
            page = 1,
            order = "views.desc,id.desc",
            query = "After",
            showNsfw = false,
        )!!
        assertEquals(
            "(titulo.ilike.*After*,autor.ilike.*After*,artista.ilike.*After*)",
            searchOff.queryParameter("or"),
        )
        assertEquals(listOf("neq.18+"), searchOff.queryParameterValues("classificacao"))

        val search16Off = MightyScan.buildCatalogUrl(
            page = 1,
            order = "views.desc,id.desc",
            query = "",
            ratingFilter = "16+",
            showNsfw = false,
        )!!
        assertEquals(listOf("eq.16+"), search16Off.queryParameterValues("classificacao"))

        val searchTeenOff = MightyScan.buildCatalogUrl(
            page = 1,
            order = "views.desc,id.desc",
            query = "",
            ratingFilter = "-18",
            showNsfw = false,
        )!!
        assertEquals(listOf("eq.-18"), searchTeenOff.queryParameterValues("classificacao"))

        val search18Off = MightyScan.buildCatalogUrl(
            page = 1,
            order = "views.desc,id.desc",
            query = "",
            ratingFilter = "18+",
            showNsfw = false,
        )
        assertNull(search18Off)

        val filterOn = RatingFilter(includeAdult = true)
        assertEquals(listOf("Todas", "18+", "16+", "-18"), filterOn.values.toList())
        val filterOff = RatingFilter(includeAdult = false)
        assertEquals(listOf("Todas", "16+", "-18"), filterOff.values.toList())
    }

    @Test
    fun `parseContentRangeTotal and id parsers handle edge cases`() {
        assertEquals(96, parseContentRangeTotal("0-23/96"))
        assertNull(parseContentRangeTotal("0-23/*"))
        assertEquals(1L, parseObraId("/obra/1"))
        assertEquals(1568L, parseChapterId("/capitulo/1568"))
        assertNotNull(normalizeMediaUrl("//cdn.example.com/a.jpg", "https://mighty-scan.pages.dev"))
        assertEquals("https://cdn.example.com/a.jpg", normalizeMediaUrl("//cdn.example.com/a.jpg", "https://mighty-scan.pages.dev"))
        assertEquals(SManga.Status.COMPLETED, parseStatus("Concluído"))
    }
}
