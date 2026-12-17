package eu.kanade.tachiyomi.multisrc.aurora

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton

/** Issue #229: `/api/gate/start` can require a Turnstile token minted with action `gate`, while other builds use
 *  `gate_disabled` plus `/api/reader/unlock` with no action. The app reads the page flow and adapts at runtime. */
class AdaptiveGateTest {

    companion object {
        @BeforeClass
        @JvmStatic
        fun registerJson() {
            runCatching { Injekt.addSingleton(Json { ignoreUnknownKeys = true }) }
        }
    }

    private val chapterUrl = "https://mangasbrasuka.org/manga/four-knights/264"
    private val chapterPath = "/manga/four-knights/264"
    private val gateToken = "37247fa8-d40d-457f-a784-500fe4a4f1f4"
    private val captchaJson = """{"error":{"code":"captcha_required","message":"Verificacao humana necessaria"}}"""
    private val failedJson = """{"error":{"code":"captcha_failed","message":"Verificacao invalida"}}"""
    private val flight = "5:[\"$\",\"L20\",null,{\"pages\":[{\"id\":1,\"url\":\"AQAAUOQAAQIDBAUGB5yGwMmTg4dR5RnAFpwcv8iftD41ZjPYAiHJOWVBZ_Z0Ouykdb7_C_UhKkC7\"}],\"capId\":\"264\"}]\n"

    @Test
    fun `detects gate flow site key action and routes from the chapter HTML`() {
        val gateBody = """
            <div data-sitekey="0x4AAAAAAGJWjt4GW9mm0m-J"></div>
            <script>ReadingGateScreen; const action = "gate"; const route = "/api/reader/unlock";</script>
        """.trimIndent()
        val gateHints = detectGateHints(gateBody)
        assertEquals(GateFlow.GATE_START, gateHints.flow)
        assertEquals("0x4AAAAAAGJWjt4GW9mm0m-J", gateHints.siteKey)
        assertEquals("gate", gateHints.action)
        assertEquals("/api/reader/unlock", gateHints.routes.unlock)
        assertEquals(listOf("gate", null), actionCandidates(gateHints, null))

        val unlockHints = detectGateHints("<script>ReaderUnlockClient</script>")
        assertEquals(GateFlow.READER_UNLOCK, unlockHints.flow)
        assertEquals(listOf(null, "gate"), actionCandidates(unlockHints, "gate"))
        assertEquals(listOf("gate", null), actionCandidates(GateHints(), "gate"))
    }

    @Test
    fun `403 captcha-required on gate start alternates action and retries with the accepted token`() = runBlocking {
        val actions = mutableListOf<String?>()
        val startBodies = mutableListOf<String>()
        val client = client { req ->
            when (req.url.encodedPath) {
                "/api/gate/start" -> {
                    val body = req.bodyText()
                    startBodies += body
                    when {
                        body.contains("\"captchaToken\":\"token-gate\"") -> jsonResponse(req, 403, failedJson)
                        body.contains("\"captchaToken\":\"token-none\"") -> jsonResponse(
                            req,
                            200,
                            """{"data":{"token":"$gateToken","returnTo":"$chapterPath","minWaitSeconds":0,"method":"bcm"}}""",
                        )
                        else -> jsonResponse(req, 403, captchaJson)
                    }
                }
                "/gate/callback" -> textResponse(req, 200, "text/x-component", flight)
                else -> textResponse(req, 404, "text/plain", "not found")
            }
        }
        val response = unlockReader(
            client = client,
            chapterUrl = chapterUrl,
            headers = Headers.headersOf("User-Agent", "TestAgent"),
            timing = GateTiming(),
            adaptiveCaptchaSolver = { _, siteKey, action ->
                assertEquals("0x4AAAAAAGJWjt4GW9mm0m-J", siteKey)
                actions += action
                "token-${action ?: "none"}"
            },
            gateHints = GateHints(GateFlow.GATE_START, "0x4AAAAAAGJWjt4GW9mm0m-J"),
            wait = {},
            execute = { c, req, _ -> c.newCall(req).execute() },
        )
        response.use { assertEquals(flight, it.body.string()) }
        assertEquals(listOf("gate", null), actions)
        assertEquals(
            listOf(
                """{"returnTo":"$chapterPath"}""",
                """{"returnTo":"$chapterPath","captchaToken":"token-gate"}""",
                """{"returnTo":"$chapterPath","captchaToken":"token-none"}""",
            ),
            startBodies,
        )
    }

    @Test
    fun `gate_disabled with ReaderUnlockClient solves without action then alternates on unlock rejection`() = runBlocking {
        val actions = mutableListOf<String?>()
        val seen = mutableListOf<String>()
        val unlockBodies = mutableListOf<String>()
        val client = client { req ->
            seen += "${req.method} ${req.url.encodedPath}"
            when (req.url.encodedPath) {
                "/api/gate/start" -> jsonResponse(req, 400, """{"error":{"code":"gate_disabled"}}""")
                "/api/reader/unlock" -> {
                    val body = req.bodyText()
                    unlockBodies += body
                    if (body.contains("\"token\":\"token-none\"")) {
                        jsonResponse(req, 403, failedJson)
                    } else {
                        jsonResponse(req, 200, """{"ok":true}""")
                    }
                }
                chapterPath -> textResponse(req, 200, "text/x-component", flight)
                else -> textResponse(req, 404, "text/plain", "not found")
            }
        }
        val response = unlockReader(
            client = client,
            chapterUrl = chapterUrl,
            headers = Headers.headersOf("User-Agent", "TestAgent"),
            timing = GateTiming(),
            adaptiveCaptchaSolver = { _, _, action ->
                actions += action
                "token-${action ?: "none"}"
            },
            gateHints = GateHints(GateFlow.READER_UNLOCK),
            wait = {},
            execute = { c, req, _ -> c.newCall(req).execute() },
        )
        response.use { assertEquals(flight, it.body.string()) }
        assertEquals(listOf(null, "gate"), actions)
        assertEquals(
            listOf(
                """{"returnTo":"$chapterPath","token":"token-none"}""",
                """{"returnTo":"$chapterPath","token":"token-gate"}""",
            ),
            unlockBodies,
        )
        assertEquals(
            listOf("POST /api/gate/start", "POST /api/reader/unlock", "POST /api/reader/unlock", "GET $chapterPath"),
            seen,
        )
    }

    @Test
    fun `a 403 after all action candidates is reported instead of swallowed`() = runBlocking {
        val client = client { req ->
            when (req.url.encodedPath) {
                "/api/gate/start" -> jsonResponse(req, 403, captchaJson)
                "/api/reader/unlock" -> jsonResponse(req, 403, captchaJson)
                else -> textResponse(req, 404, "text/plain", "not found")
            }
        }
        val error = assertThrows(IllegalStateException::class.java) {
            runBlocking {
                unlockReader(
                    client = client,
                    chapterUrl = chapterUrl,
                    headers = Headers.headersOf("User-Agent", "TestAgent"),
                    timing = GateTiming(),
                    adaptiveCaptchaSolver = { _, _, _ -> "stale-token" },
                    gateHints = GateHints(GateFlow.READER_UNLOCK),
                    wait = {},
                    execute = { c, req, _ -> c.newCall(req).execute() },
                ).close()
            }
        }
        assertTrue(error.message!!.contains("HTTP 403 captcha-required"))
        assertTrue(error.message!!.contains("start=403/captcha_required"))
    }

    private fun Request.bodyText(): String = Buffer().also { body?.writeTo(it) }.readUtf8()

    private fun client(handler: (Request) -> Response): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(Interceptor { chain -> handler(chain.request()) })
        .build()

    private fun jsonResponse(request: Request, code: Int, body: String): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message(if (code in 200..299) "OK" else "Error")
        .header("Content-Type", "application/json; charset=utf-8")
        .body(body.toResponseBody("application/json".toMediaType()))
        .build()

    private fun textResponse(request: Request, code: Int, contentType: String, body: String): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message(if (code in 200..299) "OK" else "Error")
        .header("Content-Type", contentType)
        .body(body.toResponseBody(contentType.toMediaType()))
        .build()
}
