package eu.kanade.tachiyomi.extension.all.hentaihand

import eu.kanade.tachiyomi.network.HttpException
import keiyoushi.network.Fetch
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class HentaiHandTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun setUpInjekt() {
            Injekt.addSingleton(Json { ignoreUnknownKeys = true })
        }
    }

    @Test
    fun `query resolver aborts immediately on WAF 403 without firing remaining lookups`() = runBlocking {
        val resolver = HentaiHandQueryResolver()
        val calls = mutableListOf<String>()
        var thrown: HttpException? = null
        try {
            resolver.resolveOrNull("some-tag") { _, uri ->
                calls += uri
                throw HttpException(403)
            }
        } catch (e: HttpException) {
            thrown = e
        }
        assertEquals(403, thrown?.code)
        assertEquals(listOf("tags"), calls)
    }

    @Test
    fun `query resolver aborts immediately on 429 and IOException`() = runBlocking {
        val resolver = HentaiHandQueryResolver()
        val calls429 = mutableListOf<String>()
        var thrown429: HttpException? = null
        try {
            resolver.resolveOrNull("rate-limited") { _, uri ->
                calls429 += uri
                throw HttpException(429)
            }
        } catch (e: HttpException) {
            thrown429 = e
        }
        assertEquals(429, thrown429?.code)
        assertEquals(listOf("tags"), calls429)

        val callsIo = mutableListOf<String>()
        var threwIo = false
        try {
            resolver.resolveOrNull("offline") { _, uri ->
                callsIo += uri
                throw IOException("network error")
            }
        } catch (_: IOException) {
            threwIo = true
        }
        assertTrue(threwIo)
        assertEquals(listOf("tags"), callsIo)
    }

    @Test
    fun `query resolver negatively caches misses and positively caches hits`() = runBlocking {
        val resolver = HentaiHandQueryResolver()
        val missCalls = AtomicInteger(0)
        assertNull(
            resolver.resolveOrNull("no-match") { _, _ ->
                missCalls.incrementAndGet()
                null
            },
        )
        assertEquals(3, missCalls.get())
        assertNull(
            resolver.resolveOrNull("No-Match") { _, _ ->
                missCalls.incrementAndGet()
                null
            },
        )
        assertEquals(3, missCalls.get())

        val hitCalls = AtomicInteger(0)
        assertEquals(
            "artists" to 42,
            resolver.resolveOrNull("fav-artist") { _, uri ->
                hitCalls.incrementAndGet()
                if (uri == "artists") 42 else null
            },
        )
        assertEquals(2, hitCalls.get())
        assertEquals(
            "artists" to 42,
            resolver.resolveOrNull("fav-artist") { _, _ ->
                hitCalls.incrementAndGet()
                99
            },
        )
        assertEquals(2, hitCalls.get())
    }

    @Test
    fun `query resolver continues past 404 to next lookup endpoint`() = runBlocking {
        val resolver = HentaiHandQueryResolver()
        val calls = mutableListOf<String>()
        val result = resolver.resolveOrNull("hero") { _, uri ->
            calls += uri
            when (uri) {
                "tags" -> throw HttpException(404)
                "artists" -> 77
                else -> null
            }
        }
        assertEquals("artists" to 77, result)
        assertEquals(listOf("tags", "artists"), calls)
    }

    @Test
    fun `auth interceptor synchronizes login, sends Fetch XHR, and avoids lookalike hosts`() {
        val loginCalls = AtomicInteger(0)
        val seenAuthHeaders = mutableListOf<String?>()
        val interceptor = HentaiHandAuthInterceptor(
            baseUrlProvider = { "https://hentaihand.com" },
            headersProvider = { Headers.headersOf("Referer", "https://hentaihand.com/") },
            credentialsProvider = { "user" to "pass" },
        )
        val client = OkHttpClient.Builder()
            .addInterceptor(interceptor)
            .addInterceptor(
                Interceptor { chain ->
                    val req = chain.request()
                    if (req.url.encodedPath == "/api/login") {
                        loginCalls.incrementAndGet()
                        assertEquals(Fetch.Kind.XHR, req.tag(Fetch.Kind::class.java))
                        assertEquals("https://hentaihand.com", req.header("Origin"))
                        Thread.sleep(50)
                        jsonResponse(req, 200, """{"auth":{"access_token":"tok123"}}""")
                    } else {
                        synchronized(seenAuthHeaders) {
                            seenAuthHeaders += req.header("Authorization")
                        }
                        jsonResponse(req, 200, """{"data":[]}""")
                    }
                },
            )
            .build()

        val latch = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(4)
        val futures = (1..4).map {
            pool.submit {
                latch.await()
                client.newCall(Request.Builder().url("https://hentaihand.com/api/comics").build()).execute().use {
                    assertEquals(200, it.code)
                }
            }
        }
        latch.countDown()
        futures.forEach { it.get() }
        pool.shutdown()

        assertEquals(1, loginCalls.get())
        assertEquals(listOf("Bearer tok123", "Bearer tok123", "Bearer tok123", "Bearer tok123"), seenAuthHeaders)

        client.newCall(Request.Builder().url("https://hentaihand.com.evil.com/api/comics").build()).execute().use {
            assertEquals(200, it.code)
        }
        assertNull(seenAuthHeaders.last())
    }

    @Test
    fun `auth interceptor closes response on 401 and WAF html 403 login errors`() {
        val interceptor401 = HentaiHandAuthInterceptor(
            baseUrlProvider = { "https://hentaihand.com" },
            headersProvider = { Headers.headersOf() },
            credentialsProvider = { "user" to "bad" },
        )
        var body401Closed = false
        val client401 = OkHttpClient.Builder()
            .addInterceptor(interceptor401)
            .addInterceptor { chain ->
                val req = chain.request()
                val body = object : okhttp3.ResponseBody() {
                    override fun contentType() = "application/json".toMediaType()
                    override fun contentLength() = 0L
                    override fun source() = okio.Buffer()
                    override fun close() {
                        body401Closed = true
                    }
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_2)
                    .code(401)
                    .message("Unauthorized")
                    .body(body)
                    .build()
            }
            .build()

        var threw401 = false
        try {
            client401.newCall(Request.Builder().url("https://hentaihand.com/api/comics").build()).execute().close()
        } catch (e: IOException) {
            threw401 = e.message?.contains("username and password") == true
        }
        assertTrue(threw401)
        assertTrue(body401Closed)

        val interceptor403 = HentaiHandAuthInterceptor(
            baseUrlProvider = { "https://hentaihand.com" },
            headersProvider = { Headers.headersOf() },
            credentialsProvider = { "user" to "pass" },
        )
        var body403Closed = false
        val client403 = OkHttpClient.Builder()
            .addInterceptor(interceptor403)
            .addInterceptor { chain ->
                val req = chain.request()
                val body = object : okhttp3.ResponseBody() {
                    override fun contentType() = "text/html; charset=utf-8".toMediaType()
                    override fun contentLength() = 0L
                    override fun source() = okio.Buffer()
                    override fun close() {
                        body403Closed = true
                    }
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_2)
                    .code(403)
                    .message("Forbidden")
                    .body(body)
                    .build()
            }
            .build()

        var threw403 = false
        try {
            client403.newCall(Request.Builder().url("https://hentaihand.com/api/comics").build()).execute().close()
        } catch (e: IOException) {
            threw403 = e.message?.contains("Cloudflare/WAF") == true
        }
        assertTrue(threw403)
        assertTrue(body403Closed)
    }

    @Test
    fun `auth interceptor refreshes stale token once on json 401 and ignores html 401`() {
        val loginCalls = AtomicInteger(0)
        val interceptor = HentaiHandAuthInterceptor(
            baseUrlProvider = { "https://hentaihand.com" },
            headersProvider = { Headers.headersOf() },
            credentialsProvider = { "user" to "pass" },
        )
        val client = OkHttpClient.Builder()
            .addInterceptor(interceptor)
            .addInterceptor { chain ->
                val req = chain.request()
                when {
                    req.url.encodedPath == "/api/login" -> {
                        val n = loginCalls.incrementAndGet()
                        jsonResponse(req, 200, """{"auth":{"access_token":"tok$n"}}""")
                    }
                    req.url.encodedPath == "/api/ok" ->
                        jsonResponse(req, 200, """{"data":[]}""")
                    req.url.encodedPath == "/api/comics" && req.header("Authorization") == "Bearer tok1" ->
                        jsonResponse(req, 401, """{"error":"expired"}""")
                    req.url.encodedPath == "/api/waf" ->
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_2)
                            .code(401)
                            .message("Unauthorized")
                            .body("<html>Just a moment...</html>".toResponseBody("text/html; charset=utf-8".toMediaType()))
                            .build()
                    else -> jsonResponse(req, 200, """{"data":[]}""")
                }
            }
            .build()

        // Prime cached token (tok1)
        client.newCall(Request.Builder().url("https://hentaihand.com/api/ok").build()).execute().use {
            assertEquals(200, it.code)
        }
        assertEquals(1, loginCalls.get())

        // Cached tok1 returning JSON 401 triggers exactly one refresh (tok2) and retry
        client.newCall(Request.Builder().url("https://hentaihand.com/api/comics").build()).execute().use {
            assertEquals(200, it.code)
        }
        assertEquals(2, loginCalls.get())

        // HTML/CF 401 must not trigger token refresh or retry
        client.newCall(Request.Builder().url("https://hentaihand.com/api/waf").build()).execute().use {
            assertEquals(401, it.code)
        }
        assertEquals(2, loginCalls.get())
    }

    private fun jsonResponse(req: Request, code: Int, body: String): Response = Response.Builder()
        .request(req)
        .protocol(Protocol.HTTP_2)
        .code(code)
        .message(if (code == 200) "OK" else "Error")
        .body(body.toResponseBody("application/json".toMediaType()))
        .build()
}