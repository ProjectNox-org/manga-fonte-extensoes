package eu.kanade.tachiyomi.extension.pt.argoscomics

import keiyoushi.source.model.SManga
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArgosComicsTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @Test
    fun testDefaultActionIds() {
        val hexActionId = Regex("^[0-9a-f]{40,}$")
        assertEquals(
            setOf("search", "getOne", "getAllChapters", "getPages", "login"),
            DEFAULT_ACTION_IDS.keys,
        )
        DEFAULT_ACTION_IDS.values.forEach { id ->
            assertTrue("Invalid action ID: $id", hexActionId.matches(id))
        }
        assertEquals("40af7019e464d32470781315a6cd6b05b9227984c6", DEFAULT_ACTION_IDS["search"])
        assertEquals("60d128143e3fe4ab8e94d2a0afcaf6e5adc53395cd", DEFAULT_ACTION_IDS["getOne"])
        assertEquals("60c9ff4dd23b0b1799e5ea8d6cd80afb35239f953c", DEFAULT_ACTION_IDS["getAllChapters"])
        assertEquals("60b2ff1a9b4de8407460cbcb66f90f89f933874609", DEFAULT_ACTION_IDS["login"])
    }

    @Test
    fun testChunkNamesAndActionIdDiscovery() {
        val html = """
            <script src="/_next/static/chunks/dcce6ae60d6b325d.js"></script>
            <script src="/_next/static/chunks/ef19d3976ea2da99.js"></script>
            <script src="/_next/static/chunks/dcce6ae60d6b325d.js"></script>
        """.trimIndent()

        assertEquals(
            listOf("dcce6ae60d6b325d.js", "ef19d3976ea2da99.js"),
            chunkNames(html),
        )

        val js = """
            const r=(0,t.createServerReference)("60b2ff1a9b4de8407460cbcb66f90f89f933874609",t.callServer,void 0,t.findSourceMapURL,"login");
            const s=createServerReference("40af7019e464d32470781315a6cd6b05b9227984c6",t.callServer,void 0,t.findSourceMapURL,"search");
        """.trimIndent()

        assertEquals("60b2ff1a9b4de8407460cbcb66f90f89f933874609", actionIdIn(js, "login"))
        assertEquals("40af7019e464d32470781315a6cd6b05b9227984c6", actionIdIn(js, "search"))
        assertNull(actionIdIn(js, "missingAction"))
    }

    @Test
    fun testStaleActionAndLoggedInHelpers() {
        assertTrue(isStaleAction(404, "Server action not found."))
        assertFalse(isStaleAction(404, "Not found"))
        assertFalse(isStaleAction(500, "Server action not found."))

        assertTrue(loggedIn("0:{\"a\":\"$@1\"}\n1:{\"user\":{\"id\":\"u1\"}}"))
        assertFalse(loggedIn("0:{\"a\":\"$@1\"}\n1:{\"error\":\"Credenciais inválidas\"}"))
    }

    @Test
    fun testCatalogAndSearchDtoDeserialization() {
        val listPayload = """
            {
              "projects": [
                {
                  "id": "b130f3fe-ddaf-4e00-b25c-9a8bc4d30236",
                  "title": "Agricultura No Modo Hack Em Outro Mundo",
                  "cover_image": "https://supabase.aniargos.com/storage/v1/object/public/argos-comic/cover.webp",
                  "link": "agricultura-no-modo-hack-em-outro-mundo",
                  "status": "UP_TO_DATE"
                }
              ],
              "pagination": {
                "currentPage": 1,
                "totalPages": 9,
                "hasNextPage": true
              }
            }
        """.trimIndent()

        val page = json.decodeFromString<MangasListDto>(listPayload).toMangasPage()
        assertTrue(page.hasNextPage)
        assertEquals(1, page.mangas.size)
        assertEquals("/b130f3fe-ddaf-4e00-b25c-9a8bc4d30236/agricultura-no-modo-hack-em-outro-mundo", page.mangas[0].url)
        assertEquals(SManga.Status.ONGOING, page.mangas[0].status)

        val latestPayload = """
            {
              "lastUpdates": [
                {
                  "id": "6333017f-ca96-429a-bb22-4cd401a0ecbd",
                  "title": "Um Discípulo Vilão Não Pode Ser Um Santo",
                  "cover_image": "https://supabase.aniargos.com/storage/v1/object/public/argos-comic/latest.webp",
                  "link": "um-discipulo-vilao-nao-pode-ser-um-santo",
                  "status": "FINISHED"
                }
              ]
            }
        """.trimIndent()

        val latest = json.decodeFromString<LatestMangas>(latestPayload).toMangasPage()
        assertFalse(latest.hasNextPage)
        assertEquals(SManga.Status.COMPLETED, latest.mangas[0].status)

        val searchPayload = """
            [
              {
                "id": "a264a6fd-d1e8-4266-9ddd-2f413f13534a",
                "title": "A Santa Decidiu Revelar A Verdade",
                "cover_image": "https://supabase.aniargos.com/storage/v1/object/public/argos-comic/search.webp",
                "link": "a-santa-decidiu-revelar-a-verdade",
                "type": "MANGA"
              }
            ]
        """.trimIndent()

        val searchManga = json.decodeFromString<List<MangaDto>>(searchPayload).single().toSManga()
        assertEquals(SManga.Status.UNKNOWN, searchManga.status)
        assertEquals("/a264a6fd-d1e8-4266-9ddd-2f413f13534a/a-santa-decidiu-revelar-a-verdade", searchManga.url)
    }

    @Test
    fun testDetailsChaptersAndPagesDtoDeserialization() {
        val detailsPayload = """
            {
              "title": "Agricultura No Modo Hack Em Outro Mundo",
              "alt_titles": ["Yuru fuwa Nouka"],
              "cover_image": "https://supabase.aniargos.com/storage/v1/object/public/argos-comic/cover.webp",
              "status": "ACTIVE",
              "synopsis": "Sinopse de teste.",
              "genders": [{"name": "Aventura"}, {"name": "Fantasia"}],
              "authors": [{"name": "Autor Exemplo"}],
              "artists": [{"name": "Artista Exemplo"}]
            }
        """.trimIndent()

        val details = json.decodeFromString<MangaDetailsDto>(detailsPayload).toSManga()
        assertEquals(SManga.Status.ONGOING, details.status)
        assertEquals("Aventura, Fantasia", details.genre)
        assertEquals("Autor Exemplo", details.author)
        assertEquals("Artista Exemplo", details.artist)
        assertTrue(details.description.orEmpty().contains("Sinopse de teste."))

        val chaptersPayload = """
            {
              "groupName": "Volume",
              "groups": [
                {
                  "chapters": [
                    {
                      "id": "3c55e4a6-7775-45e3-a12b-f836cb612730",
                      "title": 24,
                      "created_at": "2026-03-02T03:21:56.188Z"
                    },
                    {
                      "id": "3c55e4a6-7775-45e3-a12b-f836cb612731",
                      "title": 23.5,
                      "created_at": "2026-03-01T03:21:56.188Z"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val chapters = json.decodeFromString<VolumeChapterDto>(chaptersPayload)
            .toChapterList("/b130f3fe-ddaf-4e00-b25c-9a8bc4d30236/agricultura-no-modo-hack-em-outro-mundo")
        assertEquals(2, chapters.size)
        assertEquals("24", chapters[0].name)
        assertEquals(24f, chapters[0].chapterNumber, 0f)
        assertEquals("/b130f3fe-ddaf-4e00-b25c-9a8bc4d30236/agricultura-no-modo-hack-em-outro-mundo/capitulo/24", chapters[0].url)
        assertTrue(chapters[0].dateUpload > 0L)
        assertEquals("23.5", chapters[1].name)

        val pagesPayload = """
            {
              "pages": [
                {"photo": "https://supabase.aniargos.com/storage/v1/object/public/pages/1.webp"},
                {"photo": "https://supabase.aniargos.com/storage/v1/object/public/pages/2.webp"}
              ]
            }
        """.trimIndent()

        val pages = json.decodeFromString<PagesDto>(pagesPayload).toPageList()
        assertEquals(2, pages.size)
        assertEquals("https://supabase.aniargos.com/storage/v1/object/public/pages/1.webp", pages[0].imageUrl)
        assertEquals("https://supabase.aniargos.com/storage/v1/object/public/pages/2.webp", pages[1].imageUrl)
    }
}
