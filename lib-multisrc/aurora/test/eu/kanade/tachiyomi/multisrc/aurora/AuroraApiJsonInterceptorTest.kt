package eu.kanade.tachiyomi.multisrc.aurora

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AuroraApiJsonInterceptorTest {

    private fun execute(path: String, code: Int, contentType: String, server: String? = "cloudflare"): Response {
        val client = OkHttpClient.Builder()
            .addInterceptor(AuroraApiJsonInterceptor)
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("response")
                    .apply {
                        header("Content-Type", contentType)
                        if (server != null) header("Server", server)
                    }
                    .body("{}".toResponseBody(contentType.toMediaType()))
                    .build()
            }
            .build()
        return client.newCall(Request.Builder().url("https://example.com$path").build()).execute()
    }

    @Test
    fun `removes the Cloudflare Server marker from API JSON errors`() {
        execute("/api/gate/start", 403, "application/json; charset=utf-8").use { response ->
            assertEquals(403, response.code)
            assertNull(response.header("Server"))
        }
    }

    @Test
    fun `keeps the Server header outside API JSON errors`() {
        execute("/api/gate/start", 403, "text/html").use { response ->
            assertEquals("cloudflare", response.header("Server"))
        }
        execute("/api/reader/home", 200, "application/json").use { response ->
            assertEquals("cloudflare", response.header("Server"))
        }
        execute("/manga/series/1", 403, "application/json").use { response ->
            assertEquals("cloudflare", response.header("Server"))
        }
    }
}
