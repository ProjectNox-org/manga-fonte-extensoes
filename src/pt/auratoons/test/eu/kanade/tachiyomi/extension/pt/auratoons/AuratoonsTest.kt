package eu.kanade.tachiyomi.extension.pt.auratoons

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuratoonsTest {

    private val baseUrl = "https://auratoons.com"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @Test
    fun testParsePopularSection_MatchesNewHeadingAndDeduplicates() {
        val html = """
            <html><body>
                <section>
                    <h2>OBRAS POPULARES</h2>
                    <a href="/manga/outra-obra"><img alt="Outra Obra" src="/api/cover?url=a" /></a>
                </section>
                <section>
                    <h2>MAIS LIDOS AGORA</h2>
                    <a href="/manga/como-cuidar-de-viloes-da-forma-certa">
                        <img alt="Como Cuidar De Vilões Da Forma Certa" src="/api/cover?url=v1&amp;w=512" />
                    </a>
                    <a href="/manga/como-cuidar-de-viloes-da-forma-certa#top">
                        <img alt="Como Cuidar De Vilões Da Forma Certa" src="/api/cover?url=v1&amp;w=512" />
                    </a>
                    <a href="/manga/aventura-de-um-barbaro-em-um-mundo-de-fantasia">
                        <img alt=" Aventura de um Bárbaro " src="https://img.nx-toons.xyz/cover.png" />
                    </a>
                    <a href="/manga/invalida/capitulo/123">
                        <img alt="Ignored Chapter Link" src="/api/cover?url=bad" />
                    </a>
                </section>
                <section>
                    <h2>ÚLTIMAS ATUALIZAÇÕES</h2>
                    <article>
                        <a href="/manga/ultimo"><img alt="Último" src="/api/cover?url=last" /></a>
                    </article>
                </section>
            </body></html>
        """.trimIndent()

        val doc = Jsoup.parse(html)
        val mangas = parseHomeSection(doc, baseUrl, POPULAR_SECTION_TITLE)

        assertEquals(2, mangas.size)
        assertEquals("/manga/como-cuidar-de-viloes-da-forma-certa", mangas[0].url)
        assertEquals("Como Cuidar De Vilões Da Forma Certa", mangas[0].title)
        assertEquals("https://auratoons.com/api/cover?url=v1&w=512", mangas[0].thumbnailUrl)

        assertEquals("/manga/aventura-de-um-barbaro-em-um-mundo-de-fantasia", mangas[1].url)
        assertEquals("Aventura de um Bárbaro", mangas[1].title)
        assertEquals("https://img.nx-toons.xyz/cover.png", mangas[1].thumbnailUrl)

        assertTrue(parseHomeSection(doc, baseUrl, "MAIS LIDOS NO MOMENTO").isEmpty())
    }

    @Test
    fun testExtractMangaSlug() {
        assertEquals(
            "como-cuidar-de-viloes-da-forma-certa",
            extractMangaSlug("/manga/como-cuidar-de-viloes-da-forma-certa/capitulo/152194"),
        )
        assertEquals(
            "pico-marcial",
            extractMangaSlug("https://auratoons.com/manga/pico-marcial/capitulo/99?foo=bar"),
        )
        assertEquals(
            "os-jardins-misticos",
            extractMangaSlug("/manga/os-jardins-misticos#capitulo"),
        )
        assertEquals("solo-obra", extractMangaSlug("/manga/solo-obra/"))
        assertEquals("", extractMangaSlug("/capitulo/152194"))
    }

    @Test
    fun testBuildChapterPagesUrl() {
        val url = buildChapterPagesUrl(baseUrl, "152194", "como-cuidar-de-viloes-da-forma-certa")
        assertEquals("https://auratoons.com/api/nxtoons/chapter-pages", url.toString().substringBefore('?'))
        assertEquals("152194", url.queryParameter("chapterId"))
        assertEquals("como-cuidar-de-viloes-da-forma-certa", url.queryParameter("mangaSlug"))

        val withoutSlug = buildChapterPagesUrl(baseUrl, "152194", "")
        assertEquals("152194", withoutSlug.queryParameter("chapterId"))
        assertNull(withoutSlug.queryParameter("mangaSlug"))
    }

    @Test
    fun testPagesDtoDeserialization() {
        val okPayload = """
            {
              "ok": true,
              "urls": [
                "/api/nxtoons/page-image?chapter=152194&page=0&pk=abc",
                "/api/nxtoons/page-image?chapter=152194&page=1&pk=abc"
              ],
              "source": "nxtoons",
              "allowed": true,
              "remaining": 100
            }
        """.trimIndent()
        val parsed = json.decodeFromString<PagesDto>(okPayload)
        assertEquals(2, parsed.urls.size)
        assertEquals(
            "https://auratoons.com/api/nxtoons/page-image?chapter=152194&page=0&pk=abc",
            absoluteUrl(parsed.urls[0], baseUrl),
        )

        val errPayload = """{"ok":false,"urls":[]}"""
        assertTrue(json.decodeFromString<PagesDto>(errPayload).urls.isEmpty())
    }
}
