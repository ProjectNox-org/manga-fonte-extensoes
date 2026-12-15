package eu.kanade.tachiyomi.multisrc.aurora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AuroraTurnstileTest {
    @Test
    fun rendersConfiguredSiteKeyActionAndTheme() {
        val html = turnstileHtml("0xKEY", action = "gate", theme = "light")

        assertTrue(html.contains("sitekey: \"0xKEY\""))
        assertTrue(html.contains("const action = \"gate\";"))
        assertTrue(html.contains("theme: \"light\""))
    }

    @Test
    fun reducesWebViewUserAgentToChromeMobile() {
        val reduced = reducedChromeUserAgent(
            "Mozilla/5.0 (Linux; Android 13; Pixel 7 Build/TQ3A.230805.001; wv) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Version/4.0 Chrome/131.0.0.0 Mobile Safari/537.36",
        )

        assertEquals(
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            reduced,
        )
    }
}
