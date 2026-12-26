package eu.kanade.tachiyomi.extension.pt.sakuramangas

import eu.kanade.tachiyomi.network.HttpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds

class SakuraMangasTest {

    private class CloudflareInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response = chain.proceed(chain.request())
    }

    private fun mockResponse(
        request: Request,
        code: Int = 200,
        body: String = "{}",
        cfMitigated: String? = null,
    ): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message(if (code in 200..299) "OK" else "ERR")
        .apply { if (cfMitigated != null) header("cf-mitigated", cfMitigated) }
        .body(body.toResponseBody())
        .build()

    @Test
    fun configureSakuraClient_doesNotBlockRequestsOnWebViewPatchesAndKeepsCloudflare() {
        val readerPageInterceptor = Interceptor { chain -> chain.proceed(chain.request()) }
        val seenRequests = mutableListOf<Request>()

        val client = configureSakuraClient(
            builder = OkHttpClient.Builder().addInterceptor(CloudflareInterceptor()),
            readerPageInterceptor = readerPageInterceptor,
        )
            .addInterceptor { chain ->
                val req = chain.request()
                seenRequests += req
                mockResponse(req, body = "ok")
            }
            .build()

        assertTrue(client.interceptors.contains(readerPageInterceptor))
        assertTrue(client.interceptors.any { it.javaClass.simpleName == "CloudflareInterceptor" })
        assertTrue(client.networkInterceptors.any { it.javaClass.simpleName == "RateLimitInterceptor" })
        // Only TaggingInterceptor, CloudflareInterceptor, readerPageInterceptor, and our test responder.
        assertEquals(4, client.interceptors.size)

        val coverUrl = "https://sakuramangas.org/obras/test/$COVER_NAME"
        client.newCall(Request.Builder().url(coverUrl).build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        assertEquals(1, seenRequests.size)
        assertEquals(coverUrl, seenRequests.single().url.toString())
    }

    @Test
    fun awaitWebViewPatchesSafely_swallowsIoExceptionAndRethrowsCancellation() = runBlocking {
        var invoked = false
        awaitWebViewPatchesSafely { invoked = true }
        assertTrue(invoked)

        // Missing or outdated Keiyoushi Runtime throws IOException; WebView should still open.
        awaitWebViewPatchesSafely { throw IOException("Keiyoushi Runtime missing") }

        try {
            awaitWebViewPatchesSafely { throw CancellationException("cancelled") }
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // Expected
        }
    }

    @Test
    fun executeWithCsrfToken_fetchesTokenWhenPageIsOneOrCachedTokenIsBlank() = runBlocking {
        var fetchCalls = 0
        val tokensSent = mutableListOf<String>()

        val r1 = executeWithCsrfToken(
            page = 1,
            cachedToken = "old-token",
            fetchToken = {
                fetchCalls++
                "fresh-1"
            },
            post = { token ->
                tokensSent += token
                mockResponse(Request.Builder().url("https://sakuramangas.org/obras/").build())
            },
        )
        r1.close()

        val r2 = executeWithCsrfToken(
            page = 2,
            cachedToken = "",
            fetchToken = {
                fetchCalls++
                "fresh-2"
            },
            post = { token ->
                tokensSent += token
                mockResponse(Request.Builder().url("https://sakuramangas.org/obras/").build())
            },
        )
        r2.close()

        assertEquals(2, fetchCalls)
        assertEquals(listOf("fresh-1", "fresh-2"), tokensSent)
    }

    @Test
    fun executeWithCsrfToken_reusesCachedTokenOnSubsequentPages() = runBlocking {
        var fetchCalls = 0
        val tokensSent = mutableListOf<String>()

        val resp = executeWithCsrfToken(
            page = 3,
            cachedToken = "cached-token",
            fetchToken = {
                fetchCalls++
                "unused"
            },
            post = { token ->
                tokensSent += token
                mockResponse(Request.Builder().url("https://sakuramangas.org/obras/").build())
            },
        )
        resp.close()

        assertEquals(0, fetchCalls)
        assertEquals(listOf("cached-token"), tokensSent)
    }

    @Test
    fun executeWithCsrfToken_retriesOnceOnNonCloudflare403Or419() = runBlocking {
        for (status in listOf(403, 419)) {
            var fetchCalls = 0
            val tokensSent = mutableListOf<String>()
            val req = Request.Builder().url("https://sakuramangas.org/obras/").build()

            val resp = executeWithCsrfToken(
                page = 2,
                cachedToken = "stale-token",
                fetchToken = {
                    fetchCalls++
                    "new-token"
                },
                post = { token ->
                    tokensSent += token
                    if (token == "stale-token") {
                        mockResponse(req, code = status)
                    } else {
                        mockResponse(req, code = 200)
                    }
                },
            )
            assertEquals(200, resp.code)
            resp.close()
            assertEquals(1, fetchCalls)
            assertEquals(listOf("stale-token", "new-token"), tokensSent)
        }
    }

    @Test
    fun executeWithCsrfToken_doesNotRetryCloudflareChallenge403() = runBlocking {
        var fetchCalls = 0
        val postCalls = AtomicInteger(0)
        val req = Request.Builder().url("https://sakuramangas.org/obras/").build()

        try {
            executeWithCsrfToken(
                page = 2,
                cachedToken = "valid-token",
                fetchToken = {
                    fetchCalls++
                    "new-token"
                },
                post = {
                    postCalls.incrementAndGet()
                    mockResponse(req, code = 403, cfMitigated = "challenge")
                },
            )
            fail("Expected HttpException(403)")
        } catch (e: HttpException) {
            assertEquals(403, e.code)
        }

        assertEquals(0, fetchCalls)
        assertEquals(1, postCalls.get())
    }

    @Test
    fun executeWithCsrfToken_failsAfterSingleRetryWhenStill403() = runBlocking {
        var fetchCalls = 0
        val postCalls = AtomicInteger(0)
        val req = Request.Builder().url("https://sakuramangas.org/obras/").build()

        try {
            executeWithCsrfToken(
                page = 2,
                cachedToken = "stale-token",
                fetchToken = {
                    fetchCalls++
                    "refreshed-token"
                },
                post = {
                    postCalls.incrementAndGet()
                    mockResponse(req, code = 403)
                },
            )
            fail("Expected HttpException(403)")
        } catch (e: HttpException) {
            assertEquals(403, e.code)
        }

        assertEquals(1, fetchCalls)
        assertEquals(2, postCalls.get())
    }

    @Test
    fun executeWithCsrfToken_throwsIoExceptionWhenFetchedTokenIsBlank() = runBlocking {
        var postCalls = 0
        try {
            executeWithCsrfToken(
                page = 1,
                cachedToken = "",
                fetchToken = { "   " },
                post = {
                    postCalls++
                    mockResponse(Request.Builder().url("https://sakuramangas.org/obras/").build())
                },
            )
            fail("Expected IOException")
        } catch (_: IOException) {
            // Expected
        }
        assertEquals(0, postCalls)
    }

    @Test
    fun buildSakuraAjaxHeaders_setsAjaxContractAndOptionalCsrf() {
        val withoutToken = buildSakuraAjaxHeaders(Headers.Builder().set("Referer", "https://sakuramangas.org/")).build()
        assertEquals("application/json, text/javascript, */*; q=0.01", withoutToken["Accept"])
        assertEquals("XMLHttpRequest", withoutToken["X-Requested-With"])
        assertNull(withoutToken["X-CSRF-Token"])

        val withToken = buildSakuraAjaxHeaders(Headers.Builder(), csrfToken = "abc123").build()
        assertEquals("abc123", withToken["X-CSRF-Token"])
        assertEquals("XMLHttpRequest", withToken["X-Requested-With"])
    }

    @Test
    fun parsePageIndex_validatesNonNegativeIntegers() {
        assertEquals(0, parsePageIndex("0"))
        assertEquals(12, parsePageIndex("12"))

        for (bad in listOf(null, "", "-1", "abc")) {
            try {
                parsePageIndex(bad)
                fail("Expected IOException for fragment=$bad")
            } catch (_: IOException) {
                // Expected
            }
        }
    }

    @Test
    fun withCancellablePageLock_exitsPromptlyWhenCanceledOrClosedAndUnlocksOnError() = runBlocking {
        supervisorScope {
        val mutex = Mutex()
        mutex.lock()
        try {
            val canceled = AtomicBoolean(false)
            val waiter = async {
                withCancellablePageLock(
                    mutex = mutex,
                    timeout = 5000.milliseconds,
                    pollInterval = 10.milliseconds,
                    isCanceled = canceled::get,
                    checkClosed = {},
                ) { "unreachable" }
            }
            delay(25.milliseconds)
            canceled.set(true)
            try {
                waiter.await()
                fail("Expected IOException(Canceled)")
            } catch (e: IOException) {
                assertEquals("Canceled", e.message)
            }

            try {
                withCancellablePageLock(
                    mutex = mutex,
                    timeout = 50.milliseconds,
                    pollInterval = 10.milliseconds,
                    isCanceled = { false },
                    checkClosed = {},
                ) { "unreachable" }
                fail("Expected timeout IOException")
            } catch (_: IOException) {
                // Expected
            }

            try {
                withCancellablePageLock(
                    mutex = mutex,
                    timeout = 5000.milliseconds,
                    pollInterval = 10.milliseconds,
                    isCanceled = { false },
                    checkClosed = { throw IOException("closed") },
                ) { "unreachable" }
                fail("Expected closed IOException")
            } catch (e: IOException) {
                assertEquals("closed", e.message)
            }
        } finally {
            mutex.unlock()
        }

        // Releases lock even when block throws.
        try {
            withCancellablePageLock(
                mutex = mutex,
                timeout = 500.milliseconds,
                pollInterval = 10.milliseconds,
                isCanceled = { false },
                checkClosed = {},
            ) {
                throw IllegalStateException("boom")
            }
            fail("Expected IllegalStateException")
        } catch (_: IllegalStateException) {
            // Expected
        }
        assertFalse(mutex.isLocked)
        }
    }

    @Test
    fun shouldRetryCatalogueWithFreshToken_checksStatusFlagAndCfHeader() {
        assertTrue(shouldRetryCatalogueWithFreshToken(403, null, alreadyRefreshed = false))
        assertTrue(shouldRetryCatalogueWithFreshToken(419, "", alreadyRefreshed = false))
        assertFalse(shouldRetryCatalogueWithFreshToken(403, "challenge", alreadyRefreshed = false))
        assertFalse(shouldRetryCatalogueWithFreshToken(403, "CHALLENGE", alreadyRefreshed = false))
        assertFalse(shouldRetryCatalogueWithFreshToken(403, null, alreadyRefreshed = true))
        assertFalse(shouldRetryCatalogueWithFreshToken(500, null, alreadyRefreshed = false))
    }
}
