package eu.kanade.tachiyomi.extension.pt.mrtenzus

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MRTenzusTest {
    private class TestSource : MRTenzus() {
        override val name get() = "MR Tenzus"
        override val lang get() = "pt-BR"
        override val id get() = 1L
        override val baseUrl get() = "https://mrtenzus.com"

        val viewCountEnabled get() = sendViewCount
        fun configure(builder: OkHttpClient.Builder): OkHttpClient.Builder = builder.configureClient()
    }

    // HttpSource's constructor is a compile-only stub in JVM tests, so allocate without running it.
    private fun testSource(): TestSource {
        val field = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null) as sun.misc.Unsafe
        return unsafe.allocateInstance(TestSource::class.java) as TestSource
    }

    @Test
    fun configureClientUsesSinglePermitRateLimitAndDisablesViewCount() {
        val source = testSource()
        assertFalse(source.viewCountEnabled)

        val client = source.configure(OkHttpClient.Builder()).build()
        val rateLimitInterceptor = client.networkInterceptors.firstOrNull {
            it.javaClass.name == "keiyoushi.network.RateLimitInterceptor"
        }
        assertNotNull("Expected RateLimitInterceptor to be installed", rateLimitInterceptor)

        val rulesField = rateLimitInterceptor!!.javaClass.getDeclaredField("rateLimits").apply { isAccessible = true }
        val rules = rulesField.get(rateLimitInterceptor) as List<*>
        assertEquals(1, rules.size)

        val rule = rules.single()!!
        val permitsField = rule.javaClass.getDeclaredField("permits").apply { isAccessible = true }
        assertEquals(1, permitsField.getInt(rule))

        val shouldLimitField = rule.javaClass.getDeclaredField("shouldLimit").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val shouldLimit = shouldLimitField.get(rule) as (HttpUrl) -> Boolean
        assertTrue(shouldLimit("https://mrtenzus.com/".toHttpUrl()))
        assertTrue(shouldLimit("https://mrtenzus.com/wp-admin/admin-ajax.php".toHttpUrl()))
        assertFalse(shouldLimit("https://mrtenzus.com/wp-content/uploads/2026/01/cover.webp".toHttpUrl()))
    }

    @Test
    fun shouldRateLimitExcludesOnlyUploadsPrefix() {
        assertTrue(shouldRateLimitMRTenzus("https://mrtenzus.com/".toHttpUrl()))
        assertTrue(shouldRateLimitMRTenzus("https://mrtenzus.com/manga/obra/".toHttpUrl()))
        assertTrue(shouldRateLimitMRTenzus("https://mrtenzus.com/wp-admin/admin-ajax.php".toHttpUrl()))
        assertTrue(shouldRateLimitMRTenzus("https://mrtenzus.com/page/wp-content/uploads/fake".toHttpUrl()))
        assertFalse(shouldRateLimitMRTenzus("https://mrtenzus.com/wp-content/uploads/2026/01/cover.webp".toHttpUrl()))
        assertFalse(shouldRateLimitMRTenzus("https://mrtenzus.com/wp-content/uploads/WP-manga/data/manga_1/ch-1/01.jpg".toHttpUrl()))
    }
}
