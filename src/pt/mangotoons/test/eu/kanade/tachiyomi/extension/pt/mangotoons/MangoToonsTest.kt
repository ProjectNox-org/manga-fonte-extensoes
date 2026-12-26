package eu.kanade.tachiyomi.extension.pt.mangotoons

import keiyoushi.network.Fetch
import keiyoushi.source.model.SManga
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class MangoToonsTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `mangaListDto parses catalog, pagination, and normalizes cover urls`() {
        val payload = """
            {
              "pagina": 1,
              "total_paginas": 3,
              "obras": [
                {"id": 10, "nome": "Obra Alpha", "imagem": "/capas/alpha.webp", "status": "Em andamento", "tags": ["Ação", "Fantasia"]},
                {"id": 20, "nome": "Obra Beta", "imagem": "//cdn.mangotoons.com/capas/beta.webp", "status": "Concluído"},
                {"id": 30, "nome": "Obra Gama", "imagem": "data:image/png;base64,AAAA", "status": "Hiato"}
              ]
            }
        """.trimIndent()
        val page = json.decodeFromString(MangaListDto.serializer(), payload).toMangasPage("https://mangotoons.com")
        assertTrue(page.hasNextPage)
        assertEquals(3, page.mangas.size)
        assertEquals("/obra/10", page.mangas[0].url)
        assertEquals("https://mangotoons.com/capas/alpha.webp", page.mangas[0].thumbnailUrl)
        assertEquals(SManga.Status.ONGOING, page.mangas[0].status)
        assertEquals("https://cdn.mangotoons.com/capas/beta.webp", page.mangas[1].thumbnailUrl)
        assertEquals(SManga.Status.COMPLETED, page.mangas[1].status)
        assertNull(page.mangas[2].thumbnailUrl)
        assertEquals(SManga.Status.ON_HIATUS, page.mangas[2].status)

        val lastPayload = """{"pagina": 3, "total_paginas": 3, "obras": [{"id": 99, "nome": "Fim"}]}"""
        val lastPage = json.decodeFromString(MangaListDto.serializer(), lastPayload).toMangasPage("https://mangotoons.com")
        assertFalse(lastPage.hasNextPage)
    }

    @Test
    fun `mangaDto orders chapters descending and parses flexible chapter numbers`() {
        val payload = """
            {
              "id": 42,
              "nome": "Teste",
              "descricao": "Sinopse legal",
              "status": "Em andamento",
              "capitulos": [
                {"numero": "1", "published_at": "2026-12-01T12:00:00Z"},
                {"numero": "Cap. 12.5", "published_at": null},
                {"numero": "10", "published_at": "2026-12-05T12:00:00Z"}
              ]
            }
        """.trimIndent()
        val chapters = json.decodeFromString(MangaDto.serializer(), payload).chapterList()
        assertEquals(listOf(12.5f, 10f, 1f), chapters.map { it.chapterNumber })
        assertEquals("/obra/42/capitulo/12.5", chapters[0].url)
        assertEquals("/obra/42/capitulo/10", chapters[1].url)
        assertEquals("Capítulo 1", chapters[2].name)
        assertTrue(chapters[2].dateUpload > 0L)
    }

    @Test
    fun `manifestDto sorts pages and normalizes relative and protocol-relative cdn urls`() {
        val payload = """
            {
              "pages": [
                {"index": 2, "url": "https://cdn.mangotoons.com/obra/1/p2.webp"},
                {"index": 0, "url": "/obra/1/p0.webp"},
                {"index": 1, "url": "//cdn.mangotoons.com/obra/1/p1.webp"},
                {"index": 3, "url": "data:image/gif;base64,AAAA"}
              ]
            }
        """.trimIndent()
        val pages = json.decodeFromString(ManifestDto.serializer(), payload).toPageList()
        assertEquals(
            listOf(
                "https://cdn.mangotoons.com/obra/1/p0.webp",
                "https://cdn.mangotoons.com/obra/1/p1.webp",
                "https://cdn.mangotoons.com/obra/1/p2.webp",
            ),
            pages.map { it.imageUrl },
        )
    }

    @Test
    fun `sessionManager rejects missing credentials and empty webview token`() = runBlocking {
        val mgr = MangoToonsSessionManager(
            baseUrl = "https://mangotoons.com",
            apiUrl = "https://api.mangotoons.com/api/v1",
            credentials = FakeCreds("", ""),
            tokenStore = FakeTokenStore(null),
            webViewTokenReader = { null },
            requestExecutor = { error("Should not hit network") },
        )
        val err = runCatching { mgr.getJson("https://api.mangotoons.com/api/v1/obras".toHttpUrl()) }.exceptionOrNull()
        assertTrue(err is IOException)
        assertTrue(err!!.message!!.contains("E-mail e Senha"))
    }

    @Test
    fun `sessionManager logs in automatically via API and persists token`() = runBlocking {
        val store = FakeTokenStore(null)
        val calls = mutableListOf<String>()
        val mgr = MangoToonsSessionManager(
            baseUrl = "https://mangotoons.com",
            apiUrl = "https://api.mangotoons.com/api/v1",
            credentials = FakeCreds("user@example.com", "secret-pass"),
            tokenStore = store,
            requestExecutor = { req ->
                calls += "${req.method} ${req.url.encodedPath}"
                when (req.url.encodedPath) {
                    "/api/v1/auth/login" -> {
                        val body = req.body!!.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }
                        assertTrue(body.contains("\"email\":\"user@example.com\""))
                        assertTrue(body.contains("\"password\":\"secret-pass\""))
                        assertNull(req.header("X-Requested-With"))
                        assertEquals(Fetch.Kind.XHR, req.tag(Fetch.Kind::class.java))
                        assertEquals("https://mangotoons.com", req.header("Origin"))
                        assertEquals("https://mangotoons.com/", req.header("Referer"))
                        makeResponse(req, 200, "application/json", """{"token":{"access_token":"fresh.jwt.token"}}""")
                    }
                    "/api/v1/obras" -> {
                        assertEquals("Bearer fresh.jwt.token", req.header("Authorization"))
                        assertNull(req.header("X-Requested-With"))
                        assertEquals(Fetch.Kind.XHR, req.tag(Fetch.Kind::class.java))
                        assertEquals("https://mangotoons.com", req.header("Origin"))
                        assertEquals("https://mangotoons.com/", req.header("Referer"))
                        makeResponse(req, 200, "application/json", """{"pagina":1,"total_paginas":1,"obras":[]}""")
                    }
                    else -> makeResponse(req, 404, "application/json", """{"detail":"Not found"}""")
                }
            },
        )
        val res = mgr.getJson("https://api.mangotoons.com/api/v1/obras".toHttpUrl())
        assertTrue(res.contains("\"obras\":[]"))
        assertEquals("fresh.jwt.token", store.getToken())
        assertEquals(listOf("POST /api/v1/auth/login", "GET /api/v1/obras"), calls)
    }

    @Test
    fun `sessionManager reauthenticates once on 401 and avoids loops when still unauthorized`() = runBlocking {
        var loginCount = 0
        var getCount = 0
        val store = FakeTokenStore("expired.jwt.token")
        val mgr = MangoToonsSessionManager(
            baseUrl = "https://mangotoons.com",
            apiUrl = "https://api.mangotoons.com/api/v1",
            credentials = FakeCreds("user@example.com", "pass"),
            tokenStore = store,
            requestExecutor = { req ->
                when (req.url.encodedPath) {
                    "/api/v1/auth/login" -> {
                        loginCount++
                        makeResponse(req, 200, "application/json", """{"token":{"access_token":"new.jwt.token"}}""")
                    }
                    "/api/v1/obras" -> {
                        getCount++
                        if (req.header("Authorization") == "Bearer expired.jwt.token") {
                            makeResponse(req, 401, "application/json", """{"detail":"Expirado"}""")
                        } else {
                            makeResponse(req, 200, "application/json", """{"pagina":1,"total_paginas":1,"obras":[]}""")
                        }
                    }
                    else -> makeResponse(req, 404, "application/json", "{}")
                }
            },
        )
        mgr.getJson("https://api.mangotoons.com/api/v1/obras".toHttpUrl())
        assertEquals(1, loginCount)
        assertEquals(2, getCount)
        assertEquals("new.jwt.token", store.getToken())

        // Always 401: must retry only once (max 2 GETs total) and throw login error
        var loopLogin = 0
        var loopGet = 0
        val loopMgr = MangoToonsSessionManager(
            baseUrl = "https://mangotoons.com",
            apiUrl = "https://api.mangotoons.com/api/v1",
            credentials = FakeCreds("user@example.com", "pass"),
            tokenStore = FakeTokenStore("tok.1.1"),
            requestExecutor = { req ->
                when (req.url.encodedPath) {
                    "/api/v1/auth/login" -> {
                        loopLogin++
                        makeResponse(req, 200, "application/json", """{"token":{"access_token":"tok.2.2"}}""")
                    }
                    else -> {
                        loopGet++
                        makeResponse(req, 401, "application/json", """{"detail":"Inválido"}""")
                    }
                }
            },
        )
        val err = runCatching { loopMgr.getJson("https://api.mangotoons.com/api/v1/obras".toHttpUrl()) }.exceptionOrNull()
        assertTrue(err is IOException)
        assertEquals(1, loopLogin)
        assertEquals(2, loopGet)
    }

    @Test
    fun `sessionManager invalidates previous token when credentials change`() = runBlocking {
        val creds = FakeCreds("old@example.com", "oldpass")
        val store = FakeTokenStore("old.jwt.token")
        var lastEmail = ""
        val mgr = MangoToonsSessionManager(
            baseUrl = "https://mangotoons.com",
            apiUrl = "https://api.mangotoons.com/api/v1",
            credentials = creds,
            tokenStore = store,
            requestExecutor = { req ->
                when (req.url.encodedPath) {
                    "/api/v1/auth/login" -> {
                        val body = req.body!!.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }
                        lastEmail = body
                        makeResponse(req, 200, "application/json", """{"token":{"access_token":"second.jwt.token"}}""")
                    }
                    else -> makeResponse(req, 200, "application/json", """{"pagina":1,"total_paginas":1,"obras":[]}""")
                }
            },
        )
        // First call uses existing token
        mgr.getJson("https://api.mangotoons.com/api/v1/obras".toHttpUrl())
        assertEquals("old.jwt.token", store.getToken())

        // User updates credentials in settings -> must clear token and re-authenticate
        creds.emailValue = "new@example.com"
        creds.passwordValue = "newpass"
        mgr.onCredentialsChanged()
        mgr.getJson("https://api.mangotoons.com/api/v1/obras".toHttpUrl())
        assertTrue(lastEmail.contains("new@example.com"))
        assertEquals("second.jwt.token", store.getToken())
    }

    @Test
    fun `sessionManager handles invalid credentials, 2FA, 403 vip, 429, cloudflare, and non-json html`() = runBlocking {
        // Invalid credentials should not hammer /auth/login twice for same pair
        var badLoginAttempts = 0
        val badCredsMgr = MangoToonsSessionManager(
            baseUrl = "https://mangotoons.com",
            apiUrl = "https://api.mangotoons.com/api/v1",
            credentials = FakeCreds("bad@example.com", "wrong"),
            tokenStore = FakeTokenStore(null),
            requestExecutor = { req ->
                badLoginAttempts++
                makeResponse(req, 401, "application/json", """{"detail":"E-mail ou senha incorretos."}""")
            },
        )
        val eBad1 = runCatching { badCredsMgr.getJson("https://api.mangotoons.com/api/v1/obras".toHttpUrl()) }.exceptionOrNull()
        val eBad2 = runCatching { badCredsMgr.getJson("https://api.mangotoons.com/api/v1/obras".toHttpUrl()) }.exceptionOrNull()
        assertTrue(eBad1?.message?.contains("E-mail ou senha incorretos") == true)
        assertTrue(eBad2?.message?.contains("E-mail ou senha incorretos") == true)
        assertEquals(1, badLoginAttempts)

        // 2FA required
        val mfaMgr = MangoToonsSessionManager(
            baseUrl = "https://mangotoons.com",
            apiUrl = "https://api.mangotoons.com/api/v1",
            credentials = FakeCreds("mfa@example.com", "pass"),
            tokenStore = FakeTokenStore(null),
            requestExecutor = { req ->
                makeResponse(req, 200, "application/json", """{"mfa_required":true,"mfa_token":"temp"}""")
            },
        )
        val eMfa = runCatching { mfaMgr.getJson("https://api.mangotoons.com/api/v1/obras".toHttpUrl()) }.exceptionOrNull()
        assertTrue(eMfa?.message?.contains("2FA") == true)

        fun mgrReturning(code: Int, mime: String, body: String) = MangoToonsSessionManager(
            baseUrl = "https://mangotoons.com",
            apiUrl = "https://api.mangotoons.com/api/v1",
            credentials = FakeCreds("", ""),
            tokenStore = FakeTokenStore("a.b.c"),
            requestExecutor = { req -> makeResponse(req, code, mime, body) },
        )

        val e403 = runCatching { mgrReturning(403, "application/json", """{"detail":"Exclusivo para assinantes VIP."}""").getJson("https://api.mangotoons.com/api/v1/obras".toHttpUrl()) }.exceptionOrNull()
        assertTrue(e403?.message?.contains("VIP") == true)

        val e429 = runCatching { mgrReturning(429, "application/json", """{"detail":"Too many requests"}""").getJson("https://api.mangotoons.com/api/v1/obras".toHttpUrl()) }.exceptionOrNull()
        assertTrue(e429?.message?.contains("429") == true)

        val eCf = runCatching { mgrReturning(403, "text/html", "<html><title>Just a moment...</title></html>").getJson("https://api.mangotoons.com/api/v1/obras".toHttpUrl()) }.exceptionOrNull()
        assertTrue(eCf?.message?.contains("Cloudflare") == true)

        val eHtml = runCatching { mgrReturning(200, "text/html", "<html><body>Login</body></html>").getJson("https://api.mangotoons.com/api/v1/obras".toHttpUrl()) }.exceptionOrNull()
        assertTrue(eHtml?.message?.contains("inesperada") == true)
    }

    @Test
    fun `sessionManager reuses existing webview jwt when credentials are empty`() = runBlocking {
        val store = FakeTokenStore(null)
        val mgr = MangoToonsSessionManager(
            baseUrl = "https://mangotoons.com",
            apiUrl = "https://api.mangotoons.com/api/v1",
            credentials = FakeCreds("", ""),
            tokenStore = store,
            webViewTokenReader = { "web.jwt.token" },
            requestExecutor = { req ->
                assertEquals("Bearer web.jwt.token", req.header("Authorization"))
                makeResponse(req, 200, "application/json", """{"pagina":1,"total_paginas":1,"obras":[]}""")
            },
        )
        val body = mgr.getJson("https://api.mangotoons.com/api/v1/obras".toHttpUrl())
        assertTrue(body.contains("\"obras\":[]"))
        assertEquals("web.jwt.token", store.getToken())
    }

    @Test
    fun `apiHeaders omits X-Requested-With and sets bearer auth only when token is present`() {
        val mgr = MangoToonsSessionManager(
            baseUrl = "https://mangotoons.com",
            apiUrl = "https://api.mangotoons.com/api/v1",
            credentials = FakeCreds("", ""),
            tokenStore = FakeTokenStore(null),
            requestExecutor = { error("Should not hit network") },
        )
        val unauth = mgr.apiHeaders(token = null)
        assertNull(unauth["X-Requested-With"])
        assertNull(unauth["Authorization"])
        assertEquals("application/json", unauth["Accept"])
        assertEquals("https://mangotoons.com", unauth["Origin"])
        assertEquals("https://mangotoons.com/", unauth["Referer"])

        val auth = mgr.apiHeaders(token = "jwt.token")
        assertNull(auth["X-Requested-With"])
        assertEquals("Bearer jwt.token", auth["Authorization"])
    }

    private class FakeCreds(var emailValue: String, var passwordValue: String) : MangoToonsCredentialStore {
        override fun getEmail(): String = emailValue
        override fun getPassword(): String = passwordValue
    }

    private class FakeTokenStore(private var value: String?) : MangoToonsTokenStore {
        override fun getToken(): String? = value
        override fun setToken(token: String?) {
            value = token
        }
    }

    private fun makeResponse(req: Request, code: Int, mime: String, body: String): Response = Response.Builder()
        .request(req)
        .protocol(Protocol.HTTP_2)
        .code(code)
        .message("Msg")
        .body(body.toResponseBody(mime.toMediaType()))
        .build()
}
