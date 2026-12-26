package eu.kanade.tachiyomi.extension.all.mangamillion

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaMillionTest {

    private val siteHost = "mangamillion.shueisha.co.jp"
    private val apiHost = "api.mangamillion.shueisha.co.jp"

    private fun fakeResponse(
        request: Request,
        code: Int,
        body: String = "",
        contentType: String = "application/x-protobuf",
        cfMitigated: String? = null,
    ): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_2)
        .code(code)
        .message(if (code == 200) "OK" else "Error")
        .apply {
            if (cfMitigated != null) header("cf-mitigated", cfMitigated)
        }
        .body(body.toResponseBody(contentType.toMediaType()))
        .build()

    @Test
    fun rateLimitTargetsSiteAndApiHostsOnly() {
        assertTrue(shouldRateLimitMangaMillion("https://$apiHost/api/manga_list".toHttpUrl(), siteHost, apiHost))
        assertTrue(shouldRateLimitMangaMillion("https://$siteHost/pt-BR/title/1".toHttpUrl(), siteHost, apiHost))
        assertFalse(shouldRateLimitMangaMillion("https://cdn.example.com/page.avif".toHttpUrl(), siteHost, apiHost))
    }

    @Test
    fun cloudflareAndHtml403DoNotTriggerTokenRefresh() {
        val req = Request.Builder()
            .url("https://$apiHost/api/manga_list")
            .header("Access-Token", "old-token")
            .build()

        val cfHeaderResp = fakeResponse(req, 403, "", "application/x-protobuf", cfMitigated = "challenge")
        assertTrue(isCloudflareOrHtmlBlock(cfHeaderResp))
        assertFalse(shouldAttemptTokenRefresh(cfHeaderResp))

        val htmlResp = fakeResponse(req, 403, "<html><body>Forbidden</body></html>", "text/html; charset=utf-8")
        assertTrue(isCloudflareOrHtmlBlock(htmlResp))
        assertFalse(shouldAttemptTokenRefresh(htmlResp))

        val markerResp = fakeResponse(req, 403, "Just a moment...", "text/plain")
        assertTrue(isCloudflareOrHtmlBlock(markerResp))
        assertFalse(shouldAttemptTokenRefresh(markerResp))

        val tokenResp = fakeResponse(req, 403, "", "application/x-protobuf")
        assertFalse(isCloudflareOrHtmlBlock(tokenResp))
        assertTrue(shouldAttemptTokenRefresh(tokenResp))
    }

    @Test
    fun authInterceptorDoesNotRefreshOnCloudflare403() {
        var refreshCalls = 0
        var networkCalls = 0
        val client = OkHttpClient.Builder()
            .addInterceptor(
                MangaMillionAuthInterceptor(apiHost) {
                    refreshCalls++
                    "new-token"
                },
            )
            .addInterceptor { chain ->
                networkCalls++
                fakeResponse(chain.request(), 403, "<html><title>Just a moment...</title></html>", "text/html")
            }
            .build()

        val req = Request.Builder()
            .url("https://$apiHost/api/manga_list")
            .header("Access-Token", "old-token")
            .build()

        client.newCall(req).execute().use { resp ->
            assertEquals(403, resp.code)
        }
        assertEquals(0, refreshCalls)
        assertEquals(1, networkCalls)
    }

    @Test
    fun authInterceptorRefreshesOnceOnNonCloudflare403AndRespectsNullBackoff() {
        var refreshCalls = 0
        var seenTokens = mutableListOf<String?>()
        val client = OkHttpClient.Builder()
            .addInterceptor(
                MangaMillionAuthInterceptor(apiHost) { rejected ->
                    refreshCalls++
                    assertEquals("old-token", rejected)
                    "fresh-token"
                },
            )
            .addInterceptor { chain ->
                val tok = chain.request().header("Access-Token")
                seenTokens += tok
                if (tok == "old-token") {
                    fakeResponse(chain.request(), 403, "", "application/x-protobuf")
                } else {
                    fakeResponse(chain.request(), 200, "ok", "application/x-protobuf")
                }
            }
            .build()

        val req = Request.Builder()
            .url("https://$apiHost/api/manga_list")
            .header("Access-Token", "old-token")
            .build()

        client.newCall(req).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        assertEquals(1, refreshCalls)
        assertEquals(listOf("old-token", "fresh-token"), seenTokens)

        var backoffNetworkCalls = 0
        val backoffClient = OkHttpClient.Builder()
            .addInterceptor(MangaMillionAuthInterceptor(apiHost) { null })
            .addInterceptor { chain ->
                backoffNetworkCalls++
                fakeResponse(chain.request(), 403, "", "application/x-protobuf")
            }
            .build()

        backoffClient.newCall(req).execute().use { resp ->
            assertEquals(403, resp.code)
        }
        assertEquals(1, backoffNetworkCalls)
    }

    @Test
    fun authInterceptorLeavesRegisterRequestsAlone() {
        var refreshCalls = 0
        var sentToken: String? = "SENTINEL"
        val client = OkHttpClient.Builder()
            .addInterceptor(
                MangaMillionAuthInterceptor(apiHost) {
                    refreshCalls++
                    "new-token"
                },
            )
            .addInterceptor { chain ->
                sentToken = chain.request().header("Access-Token")
                fakeResponse(chain.request(), 200, "", "application/x-protobuf")
            }
            .build()

        val req = Request.Builder()
            .url("https://$apiHost/api/register?service_language=pt-BR")
            .build()

        client.newCall(req).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        assertEquals(0, refreshCalls)
        assertNull(sentToken)
    }
}
