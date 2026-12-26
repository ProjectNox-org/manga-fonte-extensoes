package eu.kanade.tachiyomi.extension.all.onisaga

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class OniSagaTest {

    private val host = "onisaga.com"

    @Test
    fun rateLimitRulesSeparateApiFromMedia() {
        val client = OkHttpClient.Builder()
            .applyOniSagaRateLimit(host)
            .build()

        assertTrue(
            "Expected RateLimitInterceptor on networkInterceptors",
            client.networkInterceptors.any { it.javaClass.simpleName == "RateLimitInterceptor" },
        )

        val apiUrl = "https://$host/api/rpc/catalog/browse".toHttpUrl()
        val ageUrl = "https://$host/api/age-confirmation".toHttpUrl()
        val mediaUrl = "https://$host/api/media/abc?e=1999999999&r=rel1".toHttpUrl()
        val otherHostUrl = "https://cdn.example.com/image.webp".toHttpUrl()

        assertTrue(shouldRateLimitApi(apiUrl, host))
        assertTrue(shouldRateLimitApi(ageUrl, host))
        assertFalse(shouldRateLimitApi(mediaUrl, host))
        assertTrue(shouldRateLimitMedia(mediaUrl, host))
        assertFalse(shouldRateLimitMedia(apiUrl, host))
        assertFalse(shouldRateLimitApi(otherHostUrl, host))
        assertFalse(shouldRateLimitMedia(otherHostUrl, host))
    }

    @Test
    fun signedUrlExpiryAndReleaseIdHandleMissingOrMalformedParams() {
        assertFalse(isSignedUrlExpired("https://$host/api/media/1".toHttpUrl(), nowEpochSeconds = 1000L))
        assertFalse(isSignedUrlExpired("https://$host/api/media/1?e=notanumber".toHttpUrl(), nowEpochSeconds = 1000L))
        assertTrue(isSignedUrlExpired("https://$host/api/media/1?e=1000".toHttpUrl(), nowEpochSeconds = 1000L))
        assertTrue(isSignedUrlExpired("https://$host/api/media/1?e=999".toHttpUrl(), nowEpochSeconds = 1000L))
        assertFalse(isSignedUrlExpired("https://$host/api/media/1?e=1001".toHttpUrl(), nowEpochSeconds = 1000L))

        assertNull(extractReleaseId("https://$host/api/media/1".toHttpUrl()))
        assertNull(extractReleaseId("https://$host/api/media/1?r=".toHttpUrl()))
        assertEquals("rel-42", extractReleaseId("https://$host/api/media/1?r=rel-42".toHttpUrl()))
    }

    @Test
    fun ageConfirmationGateSerializesConcurrentCallsAndSetsCookieOnce() = runBlocking {
        val cookiePresent = AtomicBoolean(false)
        val posts = AtomicInteger(0)
        val gate = AgeConfirmationGate(
            hasCookie = { cookiePresent.get() },
            postConfirm = {
                posts.incrementAndGet()
                delay(20)
                cookiePresent.set(true)
                true
            },
        )

        (1..6).map { async { gate.ensureConfirmed() } }.awaitAll()
        assertEquals(1, posts.get())

        // Subsequent calls see cookie and do not POST again
        gate.ensureConfirmed()
        assertEquals(1, posts.get())
    }

    @Test
    fun ageConfirmationGateBacksOffAfterHttpFailureAndMissingCookie() = runBlocking {
        var now = 1_000L
        var posts = 0
        val gate = AgeConfirmationGate(
            hasCookie = { false },
            postConfirm = {
                posts++
                false
            },
            clock = { now },
            failureCooldownMs = 60_000L,
        )

        gate.ensureConfirmed()
        gate.ensureConfirmed()
        gate.ensureConfirmed()
        assertEquals("Must not re-POST on every RPC while in cooldown", 1, posts)

        now += 60_000L
        gate.ensureConfirmed()
        assertEquals("Should retry once cooldown expires", 2, posts)
    }

    @Test
    fun ageConfirmationGateBacksOffAfterNetworkException() = runBlocking {
        var now = 1_000L
        var posts = 0
        val gate = AgeConfirmationGate(
            hasCookie = { false },
            postConfirm = {
                posts++
                throw IOException("403 blocked")
            },
            clock = { now },
            failureCooldownMs = 60_000L,
        )

        var threw = false
        try {
            gate.ensureConfirmed()
        } catch (_: IOException) {
            threw = true
        }
        assertTrue(threw)
        assertEquals(1, posts)

        gate.ensureConfirmed()
        assertEquals("Must skip re-POST during cooldown after exception", 1, posts)
    }
}
