package eu.kanade.tachiyomi.extension.pt.geasscomics

import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.lang.reflect.Proxy

class ImageInterceptorTest {
    @Test
    fun unrelatedNormalUnsupportedAndNonImageResponsesAreUntouched() {
        val cases = listOf(
            Triple("https://cdn.geasscomics.xyz/covers/a.webp#geass:v2:240:a060bc9", "image/webp", 200),
            Triple("https://other.example/pages/a.webp#geass:v2:240:a060bc9", "image/webp", 200),
            Triple("https://cdn.geasscomics.xyz/pages/a.webp", "image/webp", 200),
            Triple("https://cdn.geasscomics.xyz/pages/a.webp#geass:v3:240:a060bc9", "image/webp", 200),
            Triple("https://cdn.geasscomics.xyz/pages/a.webp#geass:v2:240:a060bc9", "application/json", 200),
            Triple("https://cdn.geasscomics.xyz/pages/a.webp#geass:v2:240:a060bc9", "image/webp", 404),
        )
        for ((url, type, code) in cases) {
            val request = Request.Builder().url(url).build()
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("test").body("unchanged".toResponseBody(type.toMediaType())).build()
            val chain = Proxy.newProxyInstance(
                Interceptor.Chain::class.java.classLoader,
                arrayOf(Interceptor.Chain::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "request" -> request
                    "proceed" -> response
                    else -> error("Unexpected chain call: ${method.name}")
                }
            } as Interceptor.Chain
            response.use { assertSame(url, response, ImageInterceptor().intercept(chain)) }
        }
    }

    @Test
    fun buildGeassImageHeadersSetsRefererOriginAndImageAccept() {
        val baseHeaders = Headers.Builder()
            .add("User-Agent", "TestAgent/1.0")
            .add("Accept", "application/json, text/plain, */*")
            .build()

        val result = buildGeassImageHeaders(baseHeaders, "https://geasscomics.xyz/")

        assertEquals("TestAgent/1.0", result["User-Agent"])
        assertEquals("https://geasscomics.xyz/", result["Referer"])
        assertEquals("https://geasscomics.xyz", result["Origin"])
        assertEquals("image/avif,image/webp,image/apng,image/*,*/*;q=0.8", result["Accept"])
        assertEquals(1, result.values("Accept").size)
    }

    @Test
    fun interceptorAddsRefererAndOriginOnlyWhenMissingOnCdnPages() {
        val pageUrl = "https://cdn.geasscomics.xyz/pages/work/001.webp"
        val coverUrl = "https://cdn.geasscomics.xyz/covers/work/cover.webp"
        val otherUrl = "https://other.example/pages/001.webp"

        fun runIntercept(request: Request): Request {
            var forwarded: Request? = null
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("ok").body("ok".toResponseBody("image/webp".toMediaType())).build()
            val chain = Proxy.newProxyInstance(
                Interceptor.Chain::class.java.classLoader,
                arrayOf(Interceptor.Chain::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "request" -> request
                    "proceed" -> {
                        forwarded = args!![0] as Request
                        response
                    }
                    else -> error("Unexpected chain call: ${method.name}")
                }
            } as Interceptor.Chain
            response.use { assertSame(response, ImageInterceptor().intercept(chain)) }
            return forwarded!!
        }

        val pageWithoutRef = runIntercept(Request.Builder().url(pageUrl).build())
        assertEquals("https://geasscomics.xyz/", pageWithoutRef.header("Referer"))
        assertEquals("https://geasscomics.xyz", pageWithoutRef.header("Origin"))

        val pageWithCustomRef = Request.Builder()
            .url(pageUrl)
            .header("Referer", "https://geasscomics.xyz/read/foo/1")
            .build()
        assertSame(pageWithCustomRef, runIntercept(pageWithCustomRef))

        val coverWithoutRef = Request.Builder().url(coverUrl).build()
        val forwardedCover = runIntercept(coverWithoutRef)
        assertSame(coverWithoutRef, forwardedCover)
        assertNull(forwardedCover.header("Referer"))

        val otherWithoutRef = Request.Builder().url(otherUrl).build()
        val forwardedOther = runIntercept(otherWithoutRef)
        assertSame(otherWithoutRef, forwardedOther)
        assertNull(forwardedOther.header("Referer"))
    }
}
