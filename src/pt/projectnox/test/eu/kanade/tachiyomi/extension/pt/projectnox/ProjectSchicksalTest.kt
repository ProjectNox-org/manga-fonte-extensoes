package eu.kanade.tachiyomi.extension.pt.projectnox

import keiyoushi.source.model.SManga
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectSchicksalTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `auth routing attaches Bearer to own api and ALL media paths including non-adult, never external or public auth`() {
        assertTrue(ProjectNox.shouldAttachBearerToken(true, "/api/mihon/v1/catalog"))
        assertTrue(ProjectNox.shouldAttachBearerToken(true, "/api/mihon/v1/releases"))
        assertTrue(ProjectNox.shouldAttachBearerToken(true, "/api/mihon/v1/work/some-slug"))
        assertTrue(ProjectNox.shouldAttachBearerToken(true, "/api/mihon/v1/chapter/abc/pages"))
        assertTrue(ProjectNox.shouldAttachBearerToken(true, "/api/mihon/v1/auth/revoke"))
        assertTrue(ProjectNox.shouldAttachBearerToken(true, "/media/4c86bd8d-1ad8-4142-a660-55fc0824b22a"))
        assertTrue(ProjectNox.shouldAttachBearerToken(true, "/midia/4c86bd8d-1ad8-4142-a660-55fc0824b22a"))

        // Public auth endpoints never receive stale Bearer tokens
        assertFalse(ProjectNox.shouldAttachBearerToken(true, "/api/mihon/v1/auth/login"))
        assertFalse(ProjectNox.shouldAttachBearerToken(true, "/api/mihon/v1/auth/refresh"))
        assertFalse(ProjectNox.shouldAttachBearerToken(true, "/api/mihon/v1/auth/recover"))
        assertFalse(ProjectNox.shouldAttachBearerToken(true, "/api/mihon/v1/auth/device"))
        assertFalse(ProjectNox.shouldAttachBearerToken(true, "/api/mihon/v1/auth/token"))

        // External CDN or plain HTTP must never receive Bearer token
        assertFalse(ProjectNox.shouldAttachBearerToken(false, "/media/123"))
        assertFalse(ProjectNox.shouldAttachBearerToken(false, "/api/mihon/v1/catalog"))
    }

    @Test
    fun `cookie and origin stripping applies strictly to own api mihon routes`() {
        assertTrue(ProjectNox.shouldStripCookieHeader(true, "/api/mihon/v1/auth/login"))
        assertTrue(ProjectNox.shouldStripCookieHeader(true, "/api/mihon/v1/catalog"))
        assertFalse(ProjectNox.shouldStripCookieHeader(true, "/media/123"))
        assertFalse(ProjectNox.shouldStripCookieHeader(false, "/api/mihon/v1/catalog"))
    }

    @Test
    fun `error classification clearly separates mandatory login from adult restriction`() {
        assertEquals(
            ProjectNox.LOGIN_REQUIRED_MESSAGE,
            ProjectNox.classifyErrorMessage(401, requiresAdult = false, action = "carregar catálogo"),
        )
        assertEquals(
            ProjectNox.LOGIN_REQUIRED_MESSAGE,
            ProjectNox.classifyErrorMessage(401, requiresAdult = true, action = "carregar lançamentos"),
        )
        assertEquals(
            ProjectNox.LOGIN_REQUIRED_MESSAGE,
            ProjectNox.classifyErrorMessage(403, requiresAdult = false, action = "carregar catálogo"),
        )
        assertEquals(
            ProjectNox.ADULT_RESTRICTED_MESSAGE,
            ProjectNox.classifyErrorMessage(403, requiresAdult = true, action = "carregar detalhes da obra"),
        )
        assertTrue(ProjectNox.isAdultDenialBody("""{"error":"Conteúdo adulto (+18) requer conta maior de idade."}"""))
        assertFalse(ProjectNox.isAdultDenialBody("""{"error":"authentication_required"}"""))
    }

    @Test
    fun `catalog and releases v1 DTOs parse cleanly with schicksal media URLs`() {
        val baseUrl = "https://projectschicksal.org"
        val catalogJson = """
            {
              "ok": true,
              "mode": "NORMAL",
              "page": 1,
              "limit": 24,
              "has_more": true,
              "works": [
                {
                  "id": "11111111-1111-1111-1111-111111111111",
                  "title": "Obra Teste",
                  "slug": "obra-teste",
                  "kind": "MANHWA",
                  "status": "ONGOING",
                  "age_rating": 16,
                  "content_rating": "SUGGESTIVE",
                  "cover_url": "https://projectschicksal.org/media/22222222-2222-2222-2222-222222222222?v=4&w=325&poster=1"
                }
              ]
            }
        """.trimIndent()
        val catalog = json.decodeFromString<NoxCatalogV1ResponseDto>(catalogJson)
        assertTrue(catalog.ok)
        assertTrue(catalog.hasMore)
        val manga = catalog.works.single().toSManga(baseUrl)
        assertEquals("/obra/obra-teste", manga.url)
        assertEquals("Obra Teste", manga.title)
        assertEquals(SManga.Status.ONGOING, manga.status)
        assertEquals(
            "https://projectschicksal.org/media/22222222-2222-2222-2222-222222222222?v=4&w=325&poster=1",
            manga.thumbnailUrl,
        )

        val releasesJson = """
            {
              "ok": true,
              "works": [
                {
                  "id": "33333333-3333-3333-3333-333333333333",
                  "slug": "obra-recente",
                  "title": "Obra Recente",
                  "kind": "MANGA",
                  "cover_url": "https://projectschicksal.org/media/44444444-4444-4444-4444-444444444444?v=4&w=325&poster=1"
                }
              ],
              "has_more": true,
              "next_cursor_time": "2026-12-21T20:00:00.000Z",
              "next_cursor_id": "33333333-3333-3333-3333-333333333333"
            }
        """.trimIndent()
        val releases = json.decodeFromString<NoxReleasesV1ResponseDto>(releasesJson)
        assertEquals("2026-12-21T20:00:00.000Z", releases.nextCursorTime)
        assertEquals("33333333-3333-3333-3333-333333333333", releases.nextCursorId)
    }

    @Test
    fun `work detail and chapter pages parse descending chapters, editions, and ordered media URLs`() {
        val baseUrl = "https://projectschicksal.org"
        val detailJson = """
            {
              "ok": true,
              "id": "11111111-1111-1111-1111-111111111111",
              "slug": "obra-teste",
              "title": "Obra Teste",
              "alternative_titles": ["Test Work"],
              "kind": "MANHWA",
              "status": "COMPLETED",
              "author": "Autor X",
              "artist": "Artista Y",
              "synopsis": "Sinopse limpa.",
              "cover_url": "https://projectschicksal.org/media/cover-1?v=4&w=650&poster=1",
              "tags": [{"id": "t1", "name": "Ação", "slug": "acao", "kind": "GENRE"}],
              "chapters": [
                {
                  "id": "ch-2",
                  "number": 2.0,
                  "display_number": "2",
                  "title": "Capítulo 2 - O Começo",
                  "scan_names": ["Scan A", "default"],
                  "edition": "Revisado",
                  "published_at": "2026-12-21T18:00:00Z"
                },
                {
                  "id": "ch-1",
                  "number": 1.0,
                  "display_number": "1",
                  "title": "1",
                  "published_at": "2026-12-20T18:00:00Z"
                },
                {
                  "id": "ch-0",
                  "chapter_kind": "PROLOGUE",
                  "display_number": "Prólogo",
                  "published_at": "2026-12-19T18:00:00Z"
                }
              ]
            }
        """.trimIndent()

        val detail = json.decodeFromString<NoxWorkDetailResponseDto>(detailJson)
        val manga = detail.toSManga(baseUrl)
        assertEquals("Autor X", manga.author)
        assertEquals("Artista Y", manga.artist)
        assertEquals(SManga.Status.COMPLETED, manga.status)
        assertTrue(manga.genres.contains("Ação"))
        assertTrue(manga.description!!.contains("Sinopse limpa."))

        val ch2 = detail.chapters[0].toSChapter(detail.slug)
        assertEquals("ch-2|obra-teste", ch2.url)
        assertEquals("Capítulo 2 - O Começo [Revisado]", ch2.name)
        assertEquals(listOf("Scan A"), ch2.scanlators)
        assertEquals(2f, ch2.chapterNumber)
        assertTrue(ch2.dateUpload > 0L)

        val ch1 = detail.chapters[1].toSChapter(detail.slug)
        assertEquals("Capítulo 1", ch1.name)
        assertTrue(ch1.scanlators.isEmpty())

        val ch0 = detail.chapters[2].toSChapter(detail.slug)
        assertEquals("Prólogo", ch0.name)

        val pagesJson = """
            {
              "chapter_id": "ch-2",
              "pages": [
                {"index": 1, "position": 2, "media_id": "m2", "url": "https://projectschicksal.org/media/m2"},
                {"index": 0, "position": 1, "media_id": "m1", "url": "/media/m1"}
              ]
            }
        """.trimIndent()
        val pagesDto = json.decodeFromString<NoxChapterPagesResponseDto>(pagesJson)
        val ordered = pagesDto.pages.sortedWith(compareBy<NoxPageDto> { it.position }.thenBy { it.index })
        assertEquals("https://projectschicksal.org/media/m1", resolveNoxImageUrl(baseUrl, ordered[0].url, ordered[0].mediaId))
        assertEquals("https://projectschicksal.org/media/m2", resolveNoxImageUrl(baseUrl, ordered[1].url, ordered[1].mediaId))
    }

    @Test
    fun `anti-loop and filter builder behave properly`() {
        val page1 = setOf("/obra/a", "/obra/b")
        val state = ProjectNox.FeedState(firstPage = page1, previousPage = page1, lastPage = 1)
        assertTrue(ProjectNox.shouldStopPagination(emptySet(), 2, state))
        assertTrue(ProjectNox.shouldStopPagination(page1, 2, state))
        assertFalse(ProjectNox.shouldStopPagination(setOf("/obra/c", "/obra/d"), 2, state))

        val filters = ProjectNoxFilters.buildFilterList(emptyList())
        assertTrue(filters.any { it is SortFilter })
        assertTrue(filters.any { it is KindFilter })
        assertTrue(filters.any { it is StatusFilter })
        assertTrue(filters.none { it.name.contains("Classificação", ignoreCase = true) })
    }

    @Test
    fun `source files contain zero visible Project Nox brand leftovers`() {
        val srcDir = java.io.File("src")
        assertTrue(srcDir.exists())
        val forbidden = listOf("Project Nox", "PROJECT NOX", "projectnox.org")
        val hits = mutableListOf<String>()
        srcDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                file.readLines().forEachIndexed { idx, line ->
                    if (forbidden.any { line.contains(it, ignoreCase = false) }) {
                        hits += "${file.name}:${idx + 1}: $line"
                    }
                }
            }
        assertTrue("Leftover brand strings found: $hits", hits.isEmpty())
    }

    @Test
    fun `xp preference summary accurately reflects server xp_eligible flag`() {
        assertTrue(
            ProjectNox.formatXpPreferenceSummary(hasSession = false, xpEligible = false)
                .startsWith("Entre na sua conta"),
        )
        assertTrue(
            ProjectNox.formatXpPreferenceSummary(hasSession = true, xpEligible = true)
                .startsWith("Ativo"),
        )
        assertTrue(
            ProjectNox.formatXpPreferenceSummary(hasSession = true, xpEligible = false)
                .startsWith("Indisponível no Mihon padrão"),
        )
    }

    @Test
    fun `legacy host session flag without valid extension token never locks login`() {
        // Legacy app 0.3.7 (no protocol v2) with stale flag and no token -> NOT connected
        assertFalse(ProjectNox.isSessionConnected(extAccessToken = null, hostProtocolVersion = 0, hostBaseUrl = null, hostSessionActiveFlag = true))
        assertFalse(ProjectNox.isSessionConnected(extAccessToken = "", hostProtocolVersion = 0, hostBaseUrl = "https://projectschicksal.org", hostSessionActiveFlag = true))
        assertFalse(ProjectNox.isSessionConnected(extAccessToken = "   ", hostProtocolVersion = 1, hostBaseUrl = "https://projectschicksal.org", hostSessionActiveFlag = true))
        assertFalse(ProjectNox.isSessionConnected(extAccessToken = null, hostProtocolVersion = 2, hostBaseUrl = "https://projectnox.org", hostSessionActiveFlag = true))
        assertFalse(ProjectNox.isSessionConnected(extAccessToken = null, hostProtocolVersion = 2, hostBaseUrl = "https://projectschicksal.org", hostSessionActiveFlag = false))
        assertFalse(ProjectNox.isSessionConnected(extAccessToken = null, hostSessionActiveFlag = false))

        // Unified Host v2 with matching baseUrl and active session -> CONNECTED (token injected by NetworkHelper)
        assertTrue(ProjectNox.isSessionConnected(extAccessToken = null, hostProtocolVersion = 2, hostBaseUrl = "https://projectschicksal.org", hostSessionActiveFlag = true))
        assertTrue(ProjectNox.isSessionConnected(extAccessToken = null, hostProtocolVersion = 2, hostBaseUrl = "https://projectschicksal.org/", hostSessionActiveFlag = true))

        // Pure Mihon / standalone extension token -> CONNECTED
        assertTrue(ProjectNox.isSessionConnected(extAccessToken = "valid-schicksal-jwt", hostSessionActiveFlag = false))
        assertTrue(ProjectNox.isSessionConnected(extAccessToken = "valid-schicksal-jwt", hostSessionActiveFlag = true))
    }

    @Test
    fun `host v2 adult eligibility and binary catalog mode resolution stay synchronized`() {
        assertTrue(ProjectNox.isAdultEligibleForSession(extSession = null, hostV2Active = true, hostAgeStatus = "ADULT"))
        assertTrue(ProjectNox.isAdultEligibleForSession(extSession = null, hostV2Active = true, hostAgeStatus = "UNKNOWN"))
        assertFalse(ProjectNox.isAdultEligibleForSession(extSession = null, hostV2Active = true, hostAgeStatus = "MINOR"))
        assertFalse(ProjectNox.isAdultEligibleForSession(extSession = null, hostV2Active = false, hostAgeStatus = "ADULT"))

        // Binary toggle only: OFF = NORMAL, ON = ALL (normal + adult together)
        assertEquals("NORMAL", ProjectNox.resolveEffectiveCatalogMode(adultEnabled = false, adultEligible = true))
        assertEquals("NORMAL", ProjectNox.resolveEffectiveCatalogMode(adultEnabled = true, adultEligible = false))
        assertEquals("NORMAL", ProjectNox.resolveEffectiveCatalogMode(adultEnabled = false, adultEligible = false))
        assertEquals("ALL", ProjectNox.resolveEffectiveCatalogMode(adultEnabled = true, adultEligible = true))

        // Legacy migration: any old only_adult / adult / all value migrates cleanly to true (ON = normal + adult)
        assertTrue(ProjectNox.resolveLegacyAdultToggle(currentEnabled = false, legacyMode = "only_adult"))
        assertTrue(ProjectNox.resolveLegacyAdultToggle(currentEnabled = false, legacyMode = "adult"))
        assertTrue(ProjectNox.resolveLegacyAdultToggle(currentEnabled = false, legacyMode = "somente adulto"))
        assertTrue(ProjectNox.resolveLegacyAdultToggle(currentEnabled = false, legacyMode = "Apenas +18"))
        assertTrue(ProjectNox.resolveLegacyAdultToggle(currentEnabled = false, legacyMode = "all"))
        assertFalse(ProjectNox.resolveLegacyAdultToggle(currentEnabled = false, legacyMode = "normal"))
        assertFalse(ProjectNox.resolveLegacyAdultToggle(currentEnabled = false, legacyMode = null))
        assertTrue(ProjectNox.resolveLegacyAdultToggle(currentEnabled = true, legacyMode = "normal"))
    }

    @Test
    fun `adult restriction error never fires without valid token and explicit server denial`() {
        val adultDenial = """{"error":"Conteúdo adulto (+18) requer conta maior de idade."}"""
        val authError = """{"error":"authentication_required"}"""

        // Unauthenticated requests with +18 ON must report login required, never false adult restriction
        assertFalse(ProjectNox.shouldReportAdultRestriction(401, hasValidToken = false, bodyHint = adultDenial))
        assertFalse(ProjectNox.shouldReportAdultRestriction(403, hasValidToken = false, bodyHint = adultDenial))
        assertFalse(ProjectNox.shouldReportAdultRestriction(403, hasValidToken = false, bodyHint = authError))
        assertEquals(
            ProjectNox.LOGIN_REQUIRED_MESSAGE,
            ProjectNox.classifyErrorMessage(
                403,
                requiresAdult = ProjectNox.shouldReportAdultRestriction(403, hasValidToken = false, bodyHint = adultDenial),
                action = "carregar catálogo",
            ),
        )

        // Authenticated requests only report adult restriction when server explicitly denies adult access
        assertFalse(ProjectNox.shouldReportAdultRestriction(403, hasValidToken = true, bodyHint = authError))
        assertFalse(ProjectNox.shouldReportAdultRestriction(403, hasValidToken = true, bodyHint = ""))
        assertTrue(ProjectNox.shouldReportAdultRestriction(403, hasValidToken = true, bodyHint = adultDenial))
        assertEquals(
            ProjectNox.ADULT_RESTRICTED_MESSAGE,
            ProjectNox.classifyErrorMessage(
                403,
                requiresAdult = ProjectNox.shouldReportAdultRestriction(403, hasValidToken = true, bodyHint = adultDenial),
                action = "carregar catálogo",
            ),
        )
    }

    @Test
    fun `all setupPreferenceScreen preferences declare non-empty unique keys without host collisions`() {
        val keys = ProjectNox.ALL_PREFERENCE_KEYS
        assertEquals("Expected 9 extension preferences", 9, keys.size)
        assertTrue("Blank preference key found", keys.all { it.isNotBlank() })
        assertEquals("Duplicate preference keys found: $keys", keys.size, keys.toSet().size)
        assertTrue("Host Solverr key collision detected", keys.none { it.startsWith("solverr_bypass") })

        // Verify source file has zero unkeyed createPreference/addLinkPreference calls inside setupPreferenceScreen
        val ktFile = java.io.File("src/eu/kanade/tachiyomi/extension/pt/projectnox/ProjectNox.kt")
        assertTrue(ktFile.exists())
        val content = ktFile.readText()
        val setupSection = content.substringAfter("override fun setupPreferenceScreen").substringBefore("private fun refreshPreferenceSummaries")
        assertFalse(
            "Found keyless createPreference(context) call",
            Regex("""createPreference\(\s*context\s*\)""").containsMatchIn(setupSection),
        )
        assertTrue("Expected explicit persistent = false default", content.contains("persistent: Boolean = false"))
        assertTrue("Expected setPersistent call", content.contains("setPersistent"))
        assertFalse(
            "Do not call setOrder() explicitly (it breaks host-appended Solverr ordering)",
            content.contains("\"setOrder\""),
        )
    }

    @Test
    fun `avatar and banner crop DTOs parse safely and match CSS cover object-position scale math`() {
        val meJson = """
            {
              "ok": true,
              "user": {
                "id": "u1",
                "username": "yuzumi",
                "display_name": "Tsukiyora",
                "avatar_url": "https://projectschicksal.org/media/a1",
                "avatar_crop": {"x": 28, "y": 0, "zoom": 1.85},
                "banner_url": "https://projectschicksal.org/media/b1",
                "banner_crop": {"x": 100, "y": 15, "zoom": 1.2}
              }
            }
        """.trimIndent()
        val parsed = json.decodeFromString<NoxMeResponseDto>(meJson)
        val user = parsed.user!!
        assertEquals(28f, user.avatarCrop!!.normalizedX(), 0.001f)
        assertEquals(0f, user.avatarCrop!!.normalizedY(), 0.001f)
        assertEquals(1.85f, user.avatarCrop!!.normalizedZoom(), 0.001f)
        assertEquals(100f, user.bannerCrop!!.normalizedX(), 0.001f)
        assertEquals(15f, user.bannerCrop!!.normalizedY(), 0.001f)
        assertEquals(1.2f, user.bannerCrop!!.normalizedZoom(), 0.001f)

        // Portrait 500x1000 inside 200x200 circle: coverScale=0.4, baseW=200, baseH=400.
        // At x=50, y=0, zoom=1 => top-aligned so head/face is preserved (translateY == 0).
        val topCrop = ProjectNoxAuthUi.computeCropTransform(500, 1000, 200, 200, 50f, 0f, 1f)
        assertEquals(0.4f, topCrop.totalScale, 0.0001f)
        assertEquals(0f, topCrop.translateX, 0.0001f)
        assertEquals(0f, topCrop.translateY, 0.0001f)

        // At x=50, y=50, zoom=1 => exact center crop (translateY == -100).
        val centerCrop = ProjectNoxAuthUi.computeCropTransform(500, 1000, 200, 200, 50f, 50f, 1f)
        assertEquals(-100f, centerCrop.translateY, 0.0001f)

        // Out-of-bounds clamping (x=-10 -> 0, y=150 -> 100, zoom=9 -> 3).
        val clamped = ProjectNoxAuthUi.computeCropTransform(500, 1000, 200, 200, -10f, 150f, 9f)
        assertEquals(1.2f, clamped.totalScale, 0.0001f)
        assertEquals(200f - 200f * 3f + 200f, clamped.translateX, 0.01f) // center x zoom=3 keeps center fixed at 100

        // Wide banner 1000x1000 inside 600x200: coverScale=0.6, baseH=600.
        // At y=15, zoom=1 => ty = (200-600)*0.15 = -60 (keeps upper face area visible).
        val bannerTop = ProjectNoxAuthUi.computeCropTransform(1000, 1000, 600, 200, 50f, 15f, 1f)
        assertEquals(0.6f, bannerTop.totalScale, 0.0001f)
        assertEquals(-60f, bannerTop.translateY, 0.0001f)
    }
}
