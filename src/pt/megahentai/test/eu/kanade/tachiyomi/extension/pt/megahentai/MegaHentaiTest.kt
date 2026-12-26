package eu.kanade.tachiyomi.extension.pt.megahentai

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MegaHentaiTest {

    private val chapterUrl = "https://megahentai.biz/ler/stop-smoking-capitulo-125/"

    @Test
    fun extractUnlockTokenFromShortenerLink() {
        val html = """
            <div id="content" class="cap" data-post-id="76628">
              <a href="https://financanova.com/jump/cmv56km32000101p9x9xfv62m?a=stop-smoking-capitulo-125/%3Ftoken%3D688585&amp;u=https://megahentai.biz/ler/stop-smoking-capitulo-125/" rel="nofollow">
                <img id="nolzy" src="https://megahentai.biz/wp-content/uploads/2026/10/liberar-mega.webp">
              </a>
            </div>
        """.trimIndent()
        val document = Jsoup.parse(html, chapterUrl)

        assertTrue(parsePageUrls(document).isEmpty())
        assertEquals("688585", extractUnlockToken(document))
    }

    @Test
    fun extractUnlockTokenFromDirectQueryAndFallbackLink() {
        val html = """
            <div id="content" class="cap">
              <a href="https://megahentai.biz/discord/">Discord</a>
              <a href="/ler/stop-smoking-capitulo-125/?token=abc123">Liberar</a>
            </div>
        """.trimIndent()
        val document = Jsoup.parse(html, chapterUrl)

        assertEquals("abc123", extractUnlockToken(document))
    }

    @Test
    fun extractUnlockTokenReturnsNullWithoutToken() {
        val html = """
            <div id="content" class="cap">
              <a href="https://megahentai.biz/discord/">
                <img id="nolzy" src="https://megahentai.biz/wp-content/uploads/2026/08/discord-mega-1.webp?v=1">
              </a>
            </div>
        """.trimIndent()
        val document = Jsoup.parse(html, chapterUrl)

        assertNull(extractUnlockToken(document))
    }

    @Test
    fun parsePageUrlsSkipsWrappedPromoBanner() {
        val html = """
            <div id="content" class="cap" data-post-id="76628">
              <img id="nolzy" src="https://gall2.megahentai.biz/static/47928/126/1.webp">
              <img id="nolzy" src="https://gall2.megahentai.biz/static/47928/126/2.webp">
              <img id="nolzy" src="">
              <a href="https://megahentai.biz/discord/" rel="nofollow">
                <img id="nolzy" src="https://megahentai.biz/wp-content/uploads/2026/08/discord-mega-1.webp?v=1">
              </a>
            </div>
        """.trimIndent()
        val document = Jsoup.parse(html, chapterUrl)

        assertEquals(
            listOf(
                "https://gall2.megahentai.biz/static/47928/126/1.webp",
                "https://gall2.megahentai.biz/static/47928/126/2.webp",
            ),
            parsePageUrls(document),
        )
    }

    @Test
    fun buildUnlockedChapterUrlStaysOnChapterHostAndReplacesToken() {
        val built = buildUnlockedChapterUrl("https://megahentai.biz/ler/stop-smoking-capitulo-125/?token=old", "688585")

        assertEquals("https://megahentai.biz/ler/stop-smoking-capitulo-125/?token=688585", built.toString())
    }
}
