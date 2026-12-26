package eu.kanade.tachiyomi.extension.all.myreadingmanga

import okhttp3.HttpUrl.Companion.toHttpUrl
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

class MyReadingMangaTest {

    private val baseHost = "myreadingmanga.info"

    @Test
    fun clientInstallsRateLimiterAndStripsXRequestedWith() {
        var seenRequestedWith: String? = "SENTINEL"
        val client = OkHttpClient.Builder()
            .applyMyReadingMangaClient(baseHost)
            .addInterceptor { chain ->
                seenRequestedWith = chain.request().header("X-Requested-With")
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_2)
                    .code(200)
                    .message("OK")
                    .body(ByteArray(0).toResponseBody(null))
                    .build()
            }
            .build()

        assertTrue(
            "Expected RateLimitInterceptor on networkInterceptors",
            client.networkInterceptors.any { it.javaClass.simpleName == "RateLimitInterceptor" },
        )

        val request = Request.Builder()
            .url("https://$baseHost/genre-sitemap.xml")
            .header("X-Requested-With", "RandomAppToken")
            .build()

        client.newCall(request).execute().use { response ->
            assertEquals(200, response.code)
        }
        assertNull("X-Requested-With must be stripped on app requests", seenRequestedWith)
    }

    @Test
    fun rateLimitAppliesOnlyToSiteHost() {
        assertTrue(shouldRateLimitMyReadingManga("https://$baseHost/wp-json/wp/v2/genre".toHttpUrl(), baseHost))
        assertTrue(shouldRateLimitMyReadingManga("https://$baseHost/tags/".toHttpUrl(), baseHost))
        assertFalse(shouldRateLimitMyReadingManga("https://i0.wp.com/myreadingmanga.info/wp-content/uploads/1.jpg".toHttpUrl(), baseHost))
    }
}
