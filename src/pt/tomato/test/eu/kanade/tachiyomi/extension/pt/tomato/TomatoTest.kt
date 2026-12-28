package eu.kanade.tachiyomi.extension.pt.tomato

import kotlinx.serialization.json.Json
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class TomatoTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun fakeResponse(request: Request, code: Int, body: String): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_2)
        .code(code)
        .message("HTTP $code")
        .body(body.toResponseBody("application/json".toMediaType()))
        .build()

    @Test
    fun `official client contract excludes native Volley auth endpoints and includes API endpoints`() {
        for (authPath in listOf("/login/", "/register/", "/v3/auth/login", "/v3/auth/register", "/tokenlogin/", "/checkupdate/")) {
            val req = Request.Builder()
                .url("https://prod-api.tomatoanimes.com$authPath")
                .post("{}".toRequestBody("application/json".toMediaType()))
                .build()
            assertFalse("Expected $authPath excluded", req.usesOfficialClientContract())
        }

        for (apiPath in listOf("/v2/manga/feed", "/v2/content/categories")) {
            val req = Request.Builder().url("https://edge.betomato.com$apiPath").build()
            assertTrue("Expected $apiPath included", req.usesOfficialClientContract())
            val patched = req.withOfficialClientHeaders("1.6.5")
            assertEquals("okhttp/4.11.0", patched.header("User-Agent"))
            assertEquals("gzip, deflate", patched.header("Accept-Encoding"))
            assertNotNull(patched.header("request-time"))
        }

        for (nativeMangaPath in listOf("/v3/mangas/298/chapters", "/manga/pages/query/101")) {
            val req = Request.Builder().url("https://prod-api.tomatoanimes.com$nativeMangaPath").build()
            assertFalse("Expected $nativeMangaPath to keep native tomato-android headers", req.usesOfficialClientContract())
        }

        val nativeHeaders = Headers.Builder().build().withMangaNativeHeaders("mock-token")
        assertEquals("tomato-android", nativeHeaders["User-Agent"])
        assertEquals("pt-BR,pt;q=0.9,en-US;q=0.8,en;q=0.7", nativeHeaders["Accept-Language"])
        assertEquals("Bearer mock-token", nativeHeaders["Authorization"])

        val searchReq = Request.Builder()
            .url("https://edge.betomato.com/v2/content/search")
            .post("{}".toRequestBody("application/json".toMediaType()))
            .build()
        assertTrue(searchReq.usesOfficialClientContract())

        val detailsReq = Request.Builder()
            .url("https://prod-api.tomatoanimes.com/manga/query/")
            .post("{}".toRequestBody("application/json".toMediaType()))
            .build()
        assertTrue(detailsReq.usesOfficialClientContract())
    }

    @Test
    fun `fallbackRequest switches between edge and prod only for retryable requests`() {
        val feedGet = Request.Builder().url("https://edge.betomato.com/v2/manga/feed").build()
        assertEquals("prod-api.tomatoanimes.com", feedGet.fallbackRequest()?.url?.host)

        val detailsPost = Request.Builder()
            .url("https://prod-api.tomatoanimes.com/manga/query/")
            .post("{}".toRequestBody("application/json".toMediaType()))
            .build()
        assertEquals("edge.betomato.com", detailsPost.fallbackRequest()?.url?.host)

        val loginPost = Request.Builder()
            .url("https://prod-api.tomatoanimes.com/login/")
            .post("{}".toRequestBody("application/json".toMediaType()))
            .build()
        assertNull(loginPost.fallbackRequest())
    }

    @Test
    fun `requireSuccess distinguishes 401 session expired from 403 endpoint unauthorized`() {
        val req = Request.Builder().url("https://prod-api.tomatoanimes.com/v3/mangas/298/chapters").build()
        try {
            fakeResponse(req, 401, """{"status":false,"message":"authentication failed"}""").requireSuccess()
            fail("Expected IOException")
        } catch (e: IOException) {
            assertEquals(SESSION_EXPIRED_MESSAGE, e.message)
            assertFalse(e.message.orEmpty().contains("WebView", ignoreCase = true))
            assertTrue(e.message.orEmpty().contains("configurações", ignoreCase = true))
        }

        try {
            fakeResponse(req, 403, """{"status":false,"message":"Unauthorized."}""").requireSuccess()
            fail("Expected IOException")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("HTTP 403"))
            assertTrue(e.message.orEmpty().contains("Unauthorized."))
            assertFalse(e.message.orEmpty().contains("sessão", ignoreCase = true))
        }
    }

    @Test
    fun `resolveAuthErrorMessage handles non-JSON 404, 502, v3 errors and legacy codes without null`() {
        val html404 = resolveAuthErrorMessage(null, registering = true, httpCode = 404)
        assertTrue(html404.contains("HTTP 404"))
        assertFalse(html404.contains("null", ignoreCase = true))

        val html502 = resolveAuthErrorMessage(null, registering = false, httpCode = 502)
        assertTrue(html502.contains("HTTP 502"))
        assertFalse(html502.contains("null", ignoreCase = true))

        assertTrue(resolveAuthErrorMessage(null, registering = true, httpCode = 409).contains("Já existe"))
        assertTrue(resolveAuthErrorMessage(null, registering = false, httpCode = 401).contains("inválidos"))
        assertTrue(resolveAuthErrorMessage(null, registering = false, httpCode = 422).contains("hCaptcha"))
        assertTrue(resolveAuthErrorMessage(null, registering = false, httpCode = 423).contains("HTTP 423"))

        val v3Validation = json.decodeFromString<AuthResponseDto>(
            """{"status":false,"error":{"code":"validation_error","message":"Invalid request fields."}}""",
        )
        assertEquals("Invalid request fields.", resolveAuthErrorMessage(v3Validation, true, 400))

        val v3Banned = json.decodeFromString<AuthResponseDto>(
            """{"status":false,"error":{"code":"account_banned","details":{"account":{"user_isbanned":1,"user_ban_reason_text":"Abuso"}}}}""",
        )
        assertTrue(resolveAuthErrorMessage(v3Banned, false, 403).contains("Abuso"))

        assertTrue(resolveAuthErrorMessage(AuthResponseDto(statusCode = 1, message = "Invalid data."), false).contains("Token Manual"))
        assertTrue(resolveAuthErrorMessage(AuthResponseDto(statusCode = 30), false).contains("hCaptcha"))
        assertTrue(resolveAuthErrorMessage(AuthResponseDto(statusCode = 9), true).contains("Já existe"))
        assertTrue(resolveAuthErrorMessage(AuthResponseDto(statusCode = 4, userIsBanned = 1, userBanReasonText = "Abuso"), false).contains("Abuso"))
    }

    @Test
    fun `refresh helpers compute expiry, detect skew, and retry at most once on 401`() = kotlinx.coroutines.runBlocking {
        val now = 1_700_000_000_000L
        assertEquals(now + 1_800_000L, computeTokenExpiresAtMs(1800L, null, now))

        val mockJwt = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJleHAiOjE3MDAwMDE4MDB9.sig"
        assertEquals(1_700_001_800_000L, computeTokenExpiresAtMs(null, mockJwt, now))
        assertEquals(0L, computeTokenExpiresAtMs(null, "not-a-jwt", now))

        assertFalse(isRefreshNeeded(0L, now))
        assertFalse(isRefreshNeeded(now + 120_000L, now))
        assertTrue(isRefreshNeeded(now + 30_000L, now))

        assertTrue(isPermanentRefreshError(401, "invalid_refresh_token"))
        assertTrue(isPermanentRefreshError(401, "session_revoked"))
        assertFalse(isPermanentRefreshError(500, "invalid_refresh_token"))

        val req = Request.Builder().url("https://prod-api.tomatoanimes.com/v2/manga/feed").build()
        val seenTokens = mutableListOf<String>()
        var refreshCalls = 0
        val okRes = performWithSingleRefresh(
            initialToken = "old",
            execute = { tok ->
                seenTokens.add(tok)
                if (tok == "old") fakeResponse(req, 401, """{"status":false}""") else fakeResponse(req, 200, """{"status":true}""")
            },
            refresh = {
                refreshCalls++
                "new"
            },
        )
        okRes.close()
        assertEquals(1, refreshCalls)
        assertEquals(listOf("old", "new"), seenTokens)

        refreshCalls = 0
        try {
            performWithSingleRefresh(
                initialToken = "old",
                execute = { fakeResponse(req, 401, """{"status":false}""") },
                refresh = {
                    refreshCalls++
                    "still-bad"
                },
            )
            fail("Expected IOException")
        } catch (e: IOException) {
            assertEquals(SESSION_EXPIRED_MESSAGE, e.message)
            assertEquals(1, refreshCalls)
        }
    }

    @Test
    fun `validateRegistration and v3 AuthResponseDto follow Tomato 1_6_5 contract`() {
        assertNotNull(Auth.validateRegistration("ab", "a@b.com", "123456"))
        assertNotNull(Auth.validateRegistration("!!!", "a@b.com", "123456"))
        assertNotNull(Auth.validateRegistration("validUser", "a@b.com", "12345"))
        assertNull(Auth.validateRegistration("validUser", "a@b.com", "123456"))

        val v3 = json.decodeFromString<AuthResponseDto>(
            """{"status":true,"session_id":"11111111-1111-1111-1111-111111111111","access_token":"jwt-mock","account":{"uuid":"22222222-2222-2222-2222-222222222222","user_name":"NoxUser"}}""",
        )
        assertEquals("jwt-mock", v3.resolvedToken)
        assertEquals("NoxUser", v3.resolvedUserName)
        assertFalse(v3.resolvedBanned)
    }

    @Test
    fun `DTOs parse feed, search, details, chapters without shadowing, pages, and categories`() {
        val feed = json.decodeFromString<FeedResponseDto>(
            """{"data":[{"type":2,"data":[{"id":15,"name":"Manga A","thumbnail":"https://cdn.example/a.jpg"}]}]}""",
        )
        val sm = feed.data.single().data.single().toSManga()
        assertEquals("/v2/manga/15", sm.url)
        assertEquals("Manga A", sm.title)
        assertEquals("https://cdn.example/a.jpg", sm.thumbnailUrl)

        val search = json.decodeFromString<SearchResponseDto>(
            """{"result":[{"id":16,"name":"Manga B","type":"manga","image":"https://cdn.example/b.jpg"}]}""",
        )
        assertEquals("/v2/manga/16", search.result.single().toSManga().url)

        val encodedSearch = json.encodeToString(
            SearchRequestDto.serializer(),
            SearchRequestDto(token = "t", search = "", page = 0, tags = listOf("Ação"), contentType = "manga"),
        )
        assertTrue("Expected content_type in JSON: $encodedSearch", encodedSearch.contains("\"content_type\":\"manga\""))

        val details = json.decodeFromString<MangaDetailsResponseDto>(
            """{"details":{"id":15,"name":"Manga A","cover":"https://cdn.example/a.jpg","description":"Desc","genre":"Ação, Drama","author":"Autor","status":"Ongoing"}}""",
        )
        assertEquals("Manga A", details.details.name)

        val chaptersV3 = json.decodeFromString<ChaptersResponseDto>(
            """{"status":true,"chapters":[{"id":101,"name":"Cap 1","number":1.5,"source_url":"legacy-ignored","date":"2026-01-01T00:00:00Z","scanlator":"Scan"}],"pagination":{"total":120,"has_more":true}}""",
        )
        assertEquals(true, chaptersV3.status)
        assertEquals(true, chaptersV3.pagination?.hasMore)
        assertEquals(120, chaptersV3.pagination?.total)
        val sc = chaptersV3.resolvedChapters.single().toSChapter()
        assertEquals("/chapter/101", sc.url)
        assertEquals("Cap 1", sc.name)
        assertEquals(1.5f, sc.chapterNumber, 0.001f)
        assertEquals(listOf("Scan"), sc.scanlators)

        val chaptersLegacy = json.decodeFromString<ChaptersResponseDto>(
            """{"data":[{"id":202,"name":"Cap 2","number":2}]}""",
        )
        assertEquals("/chapter/202", chaptersLegacy.resolvedChapters.single().toSChapter().url)

        val pages = json.decodeFromString<PagesResponseDto>("""{"data":[{"page_url":"https://cdn.example/p1.webp"}]}""")
        assertEquals("https://cdn.example/p1.webp", pages.data.single().pageUrl)

        val cats = json.decodeFromString<CategoriesResponseDto>("""{"categories":[{"name":"Ação"}]}""")
        assertEquals("Ação", cats.categories.single().name)
    }

    @Test
    fun `CatalogPager paginates multi-page manga catalog across tags, handles mixed pages, deduplicates, and terminates safely`() {
        val pager = CatalogPager<SearchMangaDto>(
            idOf = { it.id },
            pageSize = 2,
            tags = listOf("Ação", "Fantasia"),
            apiPageSize = 4,
            maxEmptyFilteredPages = 2,
        )

        // Page 1 seed with duplicate ID 10
        val seeded = pager.reset(
            listOf(
                SearchMangaDto(10L, "M10", "manga", "https://cdn.example/10.jpg"),
                SearchMangaDto(10L, "M10-dup", "manga", "https://cdn.example/10.jpg"),
                SearchMangaDto(11L, "M11", "manga", "https://cdn.example/11.jpg"),
            ),
        )
        assertEquals(listOf(10L, 11L), seeded.map { it.id })
        val c0 = pager.cursor()
        assertEquals("Ação", c0.tag)
        assertEquals(0, c0.apiPage)
        assertFalse(c0.exhausted)

        // Tag 0 API page 0 is full (4 raw IDs) but ALL 4 are anime (0 manga added) -> NOT exhausted on first miss
        val added0 = pager.appendApiPage(
            expectedGeneration = c0.generation,
            expectedTagIndex = c0.tagIndex,
            apiPage = 0,
            rawIds = listOf(100L, 101L, 102L, 103L),
            filteredItems = emptyList(),
        )
        assertEquals(0, added0)
        assertEquals(0, pager.cursor().tagIndex)
        assertFalse(pager.cursor().exhausted)
        assertTrue(pager.needsMoreBuffer())

        // Tag 0 API page 1 brings 1 duplicate manga (11) + 3 new manga (12, 13, 14)
        val added1 = pager.appendApiPage(
            expectedGeneration = c0.generation,
            expectedTagIndex = c0.tagIndex,
            apiPage = 1,
            rawIds = listOf(11L, 12L, 13L, 14L),
            filteredItems = listOf(
                SearchMangaDto(11L, "M11-dup", "manga"),
                SearchMangaDto(12L, "M12", "manga", "https://cdn.example/12.jpg"),
                SearchMangaDto(13L, "M13", "manga", "https://cdn.example/13.jpg"),
                SearchMangaDto(14L, "M14", "manga", "https://cdn.example/14.jpg"),
            ),
        )
        assertEquals(3, added1)
        assertEquals(listOf(12L, 13L), pager.takeSlice().map { it.id })
        assertTrue(pager.hasBufferedItems())
        assertTrue(pager.needsMoreBuffer())

        // Tag 0 API page 2 returns 100% duplicate raw IDs -> advances to Tag 1 ("Fantasia")
        assertEquals(
            0,
            pager.appendApiPage(
                expectedGeneration = c0.generation,
                expectedTagIndex = c0.tagIndex,
                apiPage = 2,
                rawIds = listOf(11L, 12L, 13L, 14L),
                filteredItems = listOf(SearchMangaDto(12L, "M12-dup", "manga")),
            ),
        )
        val c1 = pager.cursor()
        assertEquals(1, c1.tagIndex)
        assertEquals("Fantasia", c1.tag)
        assertEquals(0, c1.apiPage)
        assertFalse(c1.exhausted)

        // Tag 1 short page adds 1 item and exhausts catalog
        assertEquals(
            1,
            pager.appendApiPage(
                expectedGeneration = c1.generation,
                expectedTagIndex = c1.tagIndex,
                apiPage = 0,
                rawIds = listOf(20L),
                filteredItems = listOf(SearchMangaDto(20L, "M20", "manga")),
            ),
        )
        assertTrue(pager.cursor().exhausted)
        assertEquals(listOf(14L, 20L), pager.takeSlice().map { it.id })
        assertFalse(pager.hasBufferedItems())

        // Reset clears state for fresh page 1
        val resetItems = pager.reset(listOf(SearchMangaDto(10L, "M10", "manga")))
        assertEquals(listOf(10L), resetItems.map { it.id })
        val cr = pager.cursor()
        assertEquals(0, cr.tagIndex)
        assertEquals(0, cr.apiPage)
        assertFalse(cr.exhausted)

        // Stale generation append is ignored
        assertEquals(0, pager.appendApiPage(c0.generation, 0, 0, listOf(99L), listOf(SearchMangaDto(99L, "Stale", "manga"))))
    }
}
