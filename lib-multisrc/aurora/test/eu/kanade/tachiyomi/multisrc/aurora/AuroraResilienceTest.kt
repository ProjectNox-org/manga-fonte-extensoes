package eu.kanade.tachiyomi.multisrc.aurora

import keiyoushi.utils.toJsonString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton

class AuroraResilienceTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun discoversAuroraRoutesFromBundleOrResponse() {
        val discovered = discoverRoutes(
            """fetch("/api/reader/unlock"); fetch("/api/gate/init"); fetch("/api/atfield/keys");""",
            AuroraRoutes(GATE_START_ROUTE, GATE_UNLOCK_ROUTE, READER_KEY_ROUTE),
        )
        assertEquals("/api/gate/init", discovered.gateStart)
        assertEquals("/api/reader/unlock", discovered.unlock)
        assertEquals("/api/atfield/keys", discovered.key)
        assertEquals(
            listOf("/api/gate/init", "/api/gate/start", "/api/reader/gate/start"),
            routeCandidates(GATE_START_ROUTE, listOf("/api/gate/init", "/api/reader/gate/start"), discovered.gateStart),
        )
    }

    @Test
    fun parsesAlternateDtoFieldNames() {
        val series = json.decodeFromString<SeriesDto>(
            """{"data":[{"name":"One Piece","href":"/manga/one-piece","image":"/cover.webp","genres":["Ação"]}]}""",
        ).series.single()
        assertEquals("One Piece", series.title)
        assertEquals("/manga/one-piece", series.slug)
        assertEquals("/cover.webp", series.coverUrl)
        assertEquals(listOf("Ação"), series.genre)

        val chapter = json.decodeFromString<ChapterDto>(
            """{"chapter_id":"9","chapter_number":"12.5","upload_date":"2026-03-15T12:00:00Z"}""",
        )
        assertEquals("9", chapter.id)
        assertEquals("12.5", chapter.number)
        assertEquals("2026-03-15T12:00:00Z", chapter.releaseDate)

        val pages = json.decodeFromString<PagesDto>(
            """{"images":[{"imageUrl":"/pages/1.webp"},{"src":"https://cdn.example/2.webp"}]}""",
        )
        assertEquals(listOf("/pages/1.webp", "https://cdn.example/2.webp"), pages.pages.map { it.url })

        val key = json.decodeFromString<KeyDto>("""{"key":"abc","version":2,"expires":1700000000}""")
        assertEquals("abc", key.k)
        assertEquals(2, key.v)
        assertEquals(1700000000L, key.e)
    }

    @Test
    fun parsesAlternateGatePayloadFields() {
        val started = json.decodeFromString<GateResponse>(
            """{"result":{"gateToken":"t1","min_wait_seconds":7,"gate_url":"https://gate.example"}}""",
        )
        val data = started.data
        assertEquals("t1", data.token)
        assertEquals(7, data.minWaitSeconds)
        assertEquals("https://gate.example", data.gateUrl)

        val direct = json.decodeFromString<GateResponse>(
            """{"gate":{"gate_token":"t2","waitSeconds":4,"return_to":"/manga/series/1"}}""",
        )
        assertEquals("t2", direct.data.token)
        assertEquals(4, direct.data.minWaitSeconds)
        assertEquals("/manga/series/1", direct.data.returnTo)
    }

    @Test
    fun extractsReaderPagesFromAlternateKeysAndFields() {
        val payload = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="
        val flight = """5:["${'$'}","L20",null,{"images":[{"imageUrl":"$payload"}]}]"""
        val rsc = extractReader(flight, "text/x-component", "https://reader.example/manga/series/1")
        assertEquals(listOf(payload), rsc.urls)

        val html = "<script>self.__next_f.push(${listOf("1", flight).toJsonString()})</script>"
        assertEquals(listOf(payload), extractReader(html, "text/html", "https://reader.example/manga/series/1").urls)
        assertTrue(extractReader("5:{\"pages\":[]}", "text/x-component", "https://reader.example/manga/series/1").urls.isEmpty())
    }

    companion object {
        @JvmStatic
        @BeforeClass
        fun setup() {
            Injekt.addSingleton(Json { ignoreUnknownKeys = true })
        }
    }
}
