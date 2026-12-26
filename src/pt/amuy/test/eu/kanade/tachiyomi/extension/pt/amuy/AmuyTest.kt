package eu.kanade.tachiyomi.extension.pt.amuy

import eu.kanade.tachiyomi.multisrc.madara.MadaraBase
import okhttp3.OkHttpClient
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AmuyTest {
    private class TestSource : Amuy() {
        override val name get() = "Amuy"
        override val lang get() = "pt-BR"
        override val id get() = 1L
        override val baseUrl get() = "https://apenasmaisumyaoi.com"

        val viewCountEnabled get() = sendViewCount
        fun configured(builder: OkHttpClient.Builder) = builder.configureClient()
    }

    // HttpSource's constructor is a compile-only stub in JVM tests, so allocate without running it.
    private fun testSource(): TestSource {
        val field = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null) as sun.misc.Unsafe
        return unsafe.allocateInstance(TestSource::class.java) as TestSource
    }

    @Test
    fun sendViewCountIsDisabledToAvoidExtraAdminAjaxPosts() {
        val source = testSource()
        assertFalse(source.viewCountEnabled)
    }

    @Test
    fun enqueueViewCountReturnsImmediatelyWithoutCallingClient() {
        val source = testSource()
        val document = Jsoup.parse(
            """
            <html>
              <head>
                <script id="wp-manga-js-extra">
                  var manga = {"enable_manga_view":"1","manga_id":"42","chapter_slug":"cap-1","nonce":"abc123"};
                </script>
              </head>
            </html>
            """.trimIndent(),
            "https://apenasmaisumyaoi.com/manga/obra/cap-1/",
        )
        val method = MadaraBase::class.java.getDeclaredMethod("enqueueViewCount", Document::class.java)
        method.isAccessible = true
        // Throws NullPointerException if sendViewCount were true and enqueueViewCount touched the stubbed client.
        method.invoke(source, document)
    }

    @Test
    fun configureClientInstallsRateLimitInterceptor() {
        val client = testSource().configured(OkHttpClient.Builder()).build()
        assertTrue((client.interceptors + client.networkInterceptors).isNotEmpty())
    }
}
