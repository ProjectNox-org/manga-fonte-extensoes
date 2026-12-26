package eu.kanade.tachiyomi.extension.pt.portalyaoi

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class PortalYaoiTest {

    @Test
    fun test1_decodeContentNode_withDefaultKey() {
        val rawUrl = "https://portalyaoi.com/wp-content/uploads/ch102/01.jpg"
        val enc = "QNBDLdwAWQgACwgUesUVHgVWWEUSDpwBAhADXRhEVo0XfVAHbxFWd4VBFpUWE1hGMc0QAVBU"
        val decrypted = PortalYaoi.decodeContentNode(enc)
        assertEquals(rawUrl, decrypted)
    }

    @Test
    fun test2_decodeContentNode_withExtractedKey() {
        val customKey = "custom_test_key_1234567890abcdef"
        val rawUrl = "https://portalyaoi.com/wp-content/uploads/ch1/sample.png"

        // Encrypt with custom key
        val keyBytes = customKey.toByteArray(Charsets.UTF_8)
        val urlBytes = rawUrl.toByteArray(Charsets.UTF_8)
        val xored = ByteArray(urlBytes.size) { i ->
            (urlBytes[i].toInt() xor keyBytes[i % keyBytes.size].toInt()).toByte()
        }
        val encoded = Base64.getEncoder().encodeToString(xored).reversed()

        val html = """
            <html>
            <head>
                <script id="lbl-shield-decrypt">
                    var _k = "$customKey";
                </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()
        val doc = Jsoup.parse(html)
        val extractedKey = PortalYaoi.extractKey(doc)
        assertEquals(customKey, extractedKey)

        val decrypted = PortalYaoi.decodeContentNode(encoded, extractedKey)
        assertEquals(rawUrl, decrypted)
    }

    @Test
    fun test3_legacyDataObfDecodesNormally() {
        val rawUrl = "https://portalyaoi.com/wp-content/uploads/ch1/02.jpg"
        val encodedObf = Base64.getEncoder().encodeToString(rawUrl.toByteArray()).reversed()
        val decrypted = PortalYaoi.decodePageUrl(encodedObf)
        assertEquals(rawUrl, decrypted)
    }

    @Test
    fun test4_pageListParse_decodesProtectedChapterImages() {
        val enc1 = "QNBDLdwAWQgACwgUesUVHgVWWEUSDpwBAhADXRhEVo0XfVAHbxFWd4VBFpUWE1hGMc0QAVBU"
        val enc2 = "QNBDLRwAWQgACwgUesUVHgVWWEUSDpwBAhADXRhEVo0XfVAHbxFWd4VBFpUWE1hGMc0QAVBU"

        val html = """
            <html>
            <head>
                <script id="lbl-shield-decrypt">
                    var _k = "8a4346524681d2d9322f02ebb94cf4bd7f4f57f1811d326936efc760cf140a88";
                </script>
            </head>
            <body>
                <div class="reading-content">
                    <div class="page-break">
                        <img class="wp-manga-chapter-img" src="data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7" data-content-node="$enc1" />
                    </div>
                    <div class="page-break">
                        <img class="wp-manga-chapter-img" src="data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7" data-content-node="$enc2" />
                    </div>
                </div>
            </body>
            </html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "https://portalyaoi.com/manga/test/capitulo-102/")
        val pages = PortalYaoi.parsePagesFromDocument(doc)

        assertEquals(2, pages.size)
        assertEquals("https://portalyaoi.com/wp-content/uploads/ch102/01.jpg", pages[0].imageUrl)
        assertEquals("https://portalyaoi.com/wp-content/uploads/ch102/02.jpg", pages[1].imageUrl)
    }

    @Test
    fun test5_extractKey_fallbackWhenMissing() {
        val doc = Jsoup.parse("<html><body><div>No script here</div></body></html>")
        val key = PortalYaoi.extractKey(doc)
        assertEquals(PortalYaoi.DEFAULT_NODE_KEY, key)
    }

    @Test
    fun test6_normalImagesParsedCorrectly() {
        val html = """
            <html>
            <body>
                <div class="reading-content">
                    <div class="page-break">
                        <img class="wp-manga-chapter-img" src="https://portalyaoi.com/wp-content/uploads/ch1/01.jpg" />
                    </div>
                    <div class="page-break">
                        <img class="wp-manga-chapter-img" data-src="https://portalyaoi.com/wp-content/uploads/ch1/02.jpg" />
                    </div>
                </div>
            </body>
            </html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "https://portalyaoi.com/manga/test/capitulo-1/")
        val pages = PortalYaoi.parsePagesFromDocument(doc)

        assertEquals(2, pages.size)
        assertEquals("https://portalyaoi.com/wp-content/uploads/ch1/01.jpg", pages[0].imageUrl)
        assertEquals("https://portalyaoi.com/wp-content/uploads/ch1/02.jpg", pages[1].imageUrl)
    }

    @Test
    fun test7_noRegressionInDetailsAndChapters() {
        val detailsHtml = """
            <div class="post-title">
                <h1>Jinx</h1>
            </div>
            <div class="author-content">
                <a href="/autor/mingwa/">Mingwa</a>
            </div>
            <div class="artist-content">
                <a href="/artista/mingwa/">Mingwa</a>
            </div>
            <div class="description-summary">
                <div class="summary__content">
                    <p>Sinopse da obra Jinx.</p>
                </div>
            </div>
            <div class="genres-content">
                <a href="/manga-genre/yaoi/">Yaoi</a>
                <a href="/manga-genre/drama/">Drama</a>
            </div>
            <div class="summary_image">
                <img src="https://portalyaoi.com/wp-content/uploads/cover.jpg" />
            </div>
            <ul class="main version-chap">
                <li class="wp-manga-chapter    ">
                    <a href="https://portalyaoi.com/manga/jinx/capitulo-102/">Capítulo 102</a>
                    <span class="chapter-release-date"><i>02/06/2026</i></span>
                </li>
                <li class="wp-manga-chapter    ">
                    <a href="https://portalyaoi.com/manga/jinx/capitulo-101/">Capítulo 101</a>
                    <span class="chapter-release-date"><i>22/05/2026</i></span>
                </li>
            </ul>
        """.trimIndent()
        val doc = Jsoup.parse(detailsHtml, "https://portalyaoi.com/manga/jinx/")
        val manga = PortalYaoi.parseDetailsFromDocument(doc)
        assertEquals("Jinx", manga.title)
        assertEquals("Mingwa", manga.author)
        assertEquals("Mingwa", manga.artist)
        assertEquals("Sinopse da obra Jinx.", manga.description)
        assertNotNull(manga.genre)
        assertTrue(manga.genre!!.contains("Yaoi"))
        assertTrue(manga.genre!!.contains("Drama"))
        assertEquals("https://portalyaoi.com/wp-content/uploads/cover.jpg", manga.thumbnailUrl)

        val chapters = PortalYaoi.parseChapterListFromDocument(doc)
        assertEquals(2, chapters.size)
        assertEquals("capitulo-102", chapters[0].first)
        assertEquals("Capítulo 102", chapters[0].second)
        assertEquals("capitulo-101", chapters[1].first)
        assertEquals("Capítulo 101", chapters[1].second)
    }

    // The previous version read a file under ~/.gemini and returned silently when it was missing, so it
    // proved nothing on any other machine. This fixture is generated from the documented transform and
    // pushed through the real parser.
    @Test
    fun test8_parsesFullChapterWithTwelveProtectedPages() {
        val key = PortalYaoi.DEFAULT_VNODE_KEY
        val urls = (1..12).map {
            "https://s3.us-east-005.backblazeb2.com/LERBL.COM/WP-manga/data/manga_6a7885d80cf60/capitulo-62/%03d.jpeg".format(it)
        }
        val imgs = urls.joinToString("") { url ->
            """<img class="wp-manga-chapter-img" data-py-vnode="${encodePyVnode(url, key)}">"""
        }
        val doc = Jsoup.parse(
            """<div class="reading-content">$imgs</div>""",
            "https://portalyaoi.com/manga/2020/capitulo-62/",
        )
        val pages = PortalYaoi.parsePagesFromDocument(doc)
        assertEquals(12, pages.size)
        assertEquals(urls.first(), pages.first().imageUrl)
        assertEquals(urls.last(), pages.last().imageUrl)
    }

    /** Inverse of [PortalYaoi.decodePyVnode], used to build a hermetic fixture. */
    private fun encodePyVnode(url: String, key: String): String {
        val hex = buildString {
            url.toByteArray(Charsets.UTF_8).forEachIndexed { i, byte ->
                val value = (((byte.toInt() and 0xFF) + 17) % 256) xor (key[i % key.length].code)
                append("%02x".format(value))
            }
        }
        return hex.reversed()
    }

    @Test
    fun test13_cloudflareChallengeIsDetectedInsteadOfAnEmptyCatalog() {
        val doc = Jsoup.parse(
            """<html><head><title>Um momento…</title></head><body>
            |<script>window._cf_chl_opt={cvId:"3"};</script></body></html>""".trimMargin(),
            "https://portalyaoi.com/?post_type=wp-manga",
        )
        assertTrue(PortalYaoi.isCloudflareChallenge(doc))
    }

    @Test
    fun test14_ordinaryPagesAreNotMistakenForAChallenge() {
        val doc = Jsoup.parse(
            """<html><head><title>Portal Yaoi</title></head><body>
            |<div class="page-item-detail">capítulo</div></body></html>""".trimMargin(),
            "https://portalyaoi.com/?post_type=wp-manga",
        )
        assertTrue(!PortalYaoi.isCloudflareChallenge(doc))
    }

    @Test
    fun test9_decodePyVnode_withDefaultKey() {
        val enc = "5e7141beb5274232770242904ba46b0bb13b141122345124f45442a427b75142b7779414b1b124c137313e01141234e1d14494c51590370e71245e540e2e374eb1217ec14e44b53efb52f17b0480a45b318be4717e5b3e1b9717a2cb5b6b6ec1"
        val expected = "https://portalyaoi.com/wp-content/uploads/WP-manga/data/manga_670e75a4ceaed/capitulo-44/001.webp"
        val decrypted = PortalYaoi.decodePyVnode(enc)
        assertEquals(expected, decrypted)
    }

    @Test
    fun test10_decodePyVnode_withExtractedKey() {
        val customKey = "custom_vnode_test_key_0123456789"
        val rawUrl = "https://portalyaoi.com/wp-content/uploads/ch44/sample.webp"

        // Encrypt with customKey using the inverse of _py_hydrate:
        // orig = (xored - 17 + 256) % 256  =>  xored = (orig + 17) % 256
        // byteVal = xored ^ keyChar
        val rawBytes = rawUrl.toByteArray(Charsets.UTF_8)
        val klen = customKey.length
        val hexChars = StringBuilder()
        for (i in rawBytes.indices) {
            val orig = rawBytes[i].toInt() and 0xFF
            val xored = (orig + 17) % 256
            val keyChar = customKey[i % klen].code
            val byteVal = xored xor keyChar
            hexChars.append(String.format("%02x", byteVal))
        }
        val encodedHex = hexChars.reverse().toString()

        val html = """
            <html>
            <head>
                <script>
                    var __k = "$customKey";
                </script>
            </head>
            <body></body>
            </html>
        """.trimIndent()
        val doc = Jsoup.parse(html)
        val extractedKey = PortalYaoi.extractVnodeKey(doc)
        assertEquals(customKey, extractedKey)

        val decrypted = PortalYaoi.decodePyVnode(encodedHex, extractedKey)
        assertEquals(rawUrl, decrypted)
    }

    @Test
    fun test11_parsePagesFromDocument_modernPyVnode() {
        val enc1 = "5e7141beb5274232770242904ba46b0bb13b141122345124f45442a427b75142b7779414b1b124c137313e01141234e1d14494c51590370e71245e540e2e374eb1217ec14e44b53efb52f17b0480a45b318be4717e5b3e1b9717a2cb5b6b6ec1"
        val enc2 = "5e7141beb5374232770242904ba46b0bb13b141122345124f45442a427b75142b7779414b1b124c137313e01141234e1d14494c51590370e71245e540e2e374eb1217ec14e44b53efb52f17b0480a45b318be4717e5b3e1b9717a2cb5b6b6ec1"

        val html = """
            <html>
            <head>
                <script>
                    var __k = "${PortalYaoi.DEFAULT_VNODE_KEY}";
                </script>
            </head>
            <body>
                <div class="reading-content">
                    <div class="page-break">
                        <img class="wp-manga-chapter-img" src="data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7" data-src="data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7" data-py-vnode="$enc1" />
                    </div>
                    <div class="page-break">
                        <img class="wp-manga-chapter-img" src="data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7" data-src="data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7" data-py-vnode="$enc2" />
                    </div>
                </div>
            </body>
            </html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "https://portalyaoi.com/manga/alpha-trauma/capitulo-44/")
        val pages = PortalYaoi.parsePagesFromDocument(doc)

        assertEquals(2, pages.size)
        assertEquals("https://portalyaoi.com/wp-content/uploads/WP-manga/data/manga_670e75a4ceaed/capitulo-44/001.webp", pages[0].imageUrl)
        assertEquals("https://portalyaoi.com/wp-content/uploads/WP-manga/data/manga_670e75a4ceaed/capitulo-44/002.webp", pages[1].imageUrl)
    }

    @Test
    fun test12_extractVnodeKey_fallbackWhenMissing() {
        val doc = Jsoup.parse("<html><body><div>No script here</div></body></html>")
        val key = PortalYaoi.extractVnodeKey(doc)
        assertEquals(PortalYaoi.DEFAULT_VNODE_KEY, key)
    }

    @Test
    fun test15_originRulesCoverTheSiteAndItsSubdomains() {
        assertEquals(
            setOf("https://portalyaoi.com", "https://*.portalyaoi.com"),
            WebViewOriginHeader.originRulesFor("https://portalyaoi.com/manga/alpha-trauma/"),
        )
        assertTrue(WebViewOriginHeader.originRulesFor("").isEmpty())
        assertTrue(WebViewOriginHeader.originRulesFor("ftp://portalyaoi.com").isEmpty())
    }

    @Test
    fun test17_decodesStreamTokenImages() {
        val key = "cb45eaf593ce2ed5ba112035416e8f3e974c280272515aca403d542d3eedb282"
        val token = "Ii1XXC1yYDFxbiRiWSEtWBokX2d0cDRtcnMwGmghbWGMiX04lS2KlJE0eXgvIxkmamgzF2tXamJ1GyIaGoQlGHJpbWcaGRltdG4XYWgbK3MtK3R1NhgaHjAeMhtlJlchK2poZVd0W3Rcc3E1HGhpZlpsaCs="
        assertEquals(
            "https://cdn.portalyaoi.com/file/LERBL.COM/WP-manga/data/manga_6380befcdcddc/capitulo-102-6-aviso-de-retorno/001.webp",
            PortalYaoi.decodeStreamToken(token, key),
        )
        assertEquals("", PortalYaoi.decodeStreamToken(token, ""))
    }

    @Test
    fun test18_pageListParse_decodesStreamTokenChapterImages() {
        val token = "Ii1XXC1yYDFxbiRiWSEtWBokX2d0cDRtcnMwGmghbWGMiX04lS2KlJE0eXgvIxkmamgzF2tXamJ1GyIaGoQlGHJpbWcaGRltdG4XYWgbK3MtK3R1NhgaHjAeMhtlJlchK2poZVd0W3Rcc3E1HGhpZlpsaCs="
        val html = """
            <html>
            <head>
                <script>
                    var _t0 = "cb45eaf593ce2ed5";
                    var _t1 = "ba112035416e8f3e";
                    var _t2 = "974c280272515aca";
                    var _t3 = "403d542d3eedb282";
                    function _getPKey() { return _t0 + _t1 + _t2 + _t3; }
                </script>
            </head>
            <body>
                <div class="reading-content">
                    <div class="page-break">
                        <img class="wp-manga-chapter-img" src="data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7" data-stream-token="$token" />
                    </div>
                </div>
            </body>
            </html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "https://portalyaoi.com/manga/jinx/capitulo-102-6-aviso-de-retorno/")
        val pages = PortalYaoi.parsePagesFromDocument(doc)

        assertEquals(1, pages.size)
        assertEquals(
            "https://cdn.portalyaoi.com/file/LERBL.COM/WP-manga/data/manga_6380befcdcddc/capitulo-102-6-aviso-de-retorno/001.webp",
            pages[0].imageUrl,
        )
    }

    @Test
    fun test16_firewallBlockIsNotReportedAsASolvableChallenge() {
        // Captured from the site: the WAF answers the injected X-Requested-With header with this page.
        val html = """
            <html>
            <head><title>Attention Required! | Cloudflare</title></head>
            <body>
                <h1>Sorry, you have been blocked</h1>
                <div id="cf-error-details">You are unable to access portalyaoi.com</div>
            </body>
            </html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "https://portalyaoi.com/")

        assertTrue(PortalYaoi.isCloudflareWafBlock(doc))
        assertTrue(!PortalYaoi.isCloudflareChallenge(doc))
    }

    @Test
    fun test19_parsePyhArchiveCardsAndPagination() {
        val html = """
            <html><body>
                <div class="pyh-grid-6">
                    <article class="pyh-card">
                        <a href="https://portalyaoi.com/manga/mix-up/" class="pyh-card-cover">
                            <span class="pyh-genre-overlay">BL</span>
                            <img src="https://portalyaoi.com/wp-content/uploads/2025/07/transferir-1-1.jpg" alt="MIX-UP" loading="lazy" />
                        </a>
                        <div class="pyh-card-body">
                            <h3 class="pyh-card-title">
                                <a href="https://portalyaoi.com/manga/mix-up/" title="MIX-UP">MIX-UP</a>
                            </h3>
                        </div>
                    </article>
                    <article class="pyh-card">
                        <a href="https://portalyaoi.com/manga/swapping/" class="pyh-card-cover">
                            <img src="https://portalyaoi.com/wp-content/uploads/2026/10/SWAPPING-V-768x1024.jpg" alt="Swapping" />
                        </a>
                        <div class="pyh-card-body">
                            <h3 class="pyh-card-title">
                                <a href="https://portalyaoi.com/manga/swapping/" title="Swapping">Swapping</a>
                            </h3>
                        </div>
                    </article>
                </div>
                <nav class="pyh-pagination" aria-label="Paginação">
                    <span aria-current="page" class="page-numbers current">1</span>
                    <a class="next page-numbers" href="https://portalyaoi.com/page/2/?post_type=wp-manga&amp;m_orderby=views">&raquo;</a>
                </nav>
            </body></html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "https://portalyaoi.com/?post_type=wp-manga&m_orderby=views")
        val mangas = PortalYaoi.parsePyhArchive(doc, "https://portalyaoi.com")

        assertEquals(2, mangas.size)
        assertEquals("/manga/mix-up/", mangas[0].url)
        assertEquals("MIX-UP", mangas[0].title)
        assertEquals("https://portalyaoi.com/wp-content/uploads/2025/07/transferir-1-1.jpg", mangas[0].thumbnailUrl)
        assertEquals("/manga/swapping/", mangas[1].url)
        assertEquals("Swapping", mangas[1].title)
        assertNotNull(doc.selectFirst(PortalYaoi.NEXT_PAGE_SELECTOR))
    }

    @Test
    fun test20_parsePyhDetailsAndChapterSelectors() {
        val html = """
            <html><head>
                <meta property="og:image" content="https://portalyaoi.com/wp-content/uploads/2025/07/transferir-1-1.jpg" />
            </head><body>
                <section class="pyh-manga-hero">
                    <div class="pyh-manga-poster">
                        <img src="https://portalyaoi.com/wp-content/uploads/2025/07/transferir-1-1.jpg" alt="MIX-UP" />
                    </div>
                    <div class="pyh-manga-head-info">
                        <h1>MIX-UP</h1>
                        <div class="pyh-manga-badges">
                            <span class="pyh-meta-chip is-accent"><i class="fas fa-circle-dot"></i> Em Andamento</span>
                            <span class="pyh-meta-chip"><i class="fas fa-book"></i> 32 caps</span>
                            <span class="pyh-meta-chip"><i class="fas fa-pen-nib"></i> GYEUL</span>
                        </div>
                    </div>
                    <div class="pyh-manga-body-info">
                        <div class="pyh-genre-pills pyh-manga-genres">
                            <a href="https://portalyaoi.com/genero/bl/" class="pyh-genre-pill">BL</a>
                            <a href="https://portalyaoi.com/genero/yaoi/" class="pyh-genre-pill">Yaoi</a>
                        </div>
                        <p class="pyh-manga-synopsis">Sinopse de teste.</p>
                    </div>
                </section>
                <div class="pyh-chapters-grid" id="pyh-chapters-grid">
                    <a href="https://portalyaoi.com/manga/mix-up/capitulo-31/" class="pyh-chap-card">
                        <span class="pyh-chap-card-left">
                            <span class="pyh-chap-card-title">Capítulo 31</span>
                            <span class="pyh-chap-new-badge">NOVO</span>
                        </span>
                        <span class="pyh-chap-card-date">24/12/2026</span>
                    </a>
                </div>
            </body></html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "https://portalyaoi.com/manga/mix-up/")
        val details = PortalYaoi.parsePyhDetails(doc, "5954", "/manga/mix-up/", "https://portalyaoi.com")

        assertEquals("/manga/mix-up/", details.url)
        assertEquals("MIX-UP", details.title)
        assertEquals("GYEUL", details.author)
        assertEquals(keiyoushi.source.model.SManga.Status.ONGOING, details.status)
        assertEquals(listOf("BL", "Yaoi"), details.genres)
        assertEquals("Sinopse de teste.", details.description)
        assertEquals("https://portalyaoi.com/wp-content/uploads/2025/07/transferir-1-1.jpg", details.thumbnailUrl)

        val chapter = doc.selectFirst(PortalYaoi.CHAPTER_LIST_SELECTOR)
        assertNotNull(chapter)
        assertEquals("https://portalyaoi.com/manga/mix-up/capitulo-31/", chapter!!.selectFirst("a")!!.absUrl("href"))
        assertEquals("Capítulo 31", chapter.selectFirst(PortalYaoi.CHAPTER_NAME_SELECTOR)!!.text())
        assertEquals("24/12/2026", chapter.selectFirst(PortalYaoi.CHAPTER_DATE_SELECTOR)!!.text())
    }

    @Test
    fun test21_decodesPySrcRc4ChapterImages() {
        val token = "cFzWDue5R8HviKqzRMxJ5BLF+GyF3iV4cFy8bPU6W3+Ljs2iV33byeybvKpcmeoaDb30QQbts7YVphPSbpgiZHcx+zj8jCRzqgmXHOvqNdtdOhXHKdV0kho/7Jx+XBku6yVF"
        val html = """
            <html>
            <head>
                <script>
                    var _m2 = "a27e5a19c7bf93f4";
                    var _m0 = "98262e162f7aa8a2";
                    var _m3 = "e61f60283f82b49d";
                    var _m1 = "a5b31d49a4f574ce";
                    function _getPKey() { return [_m0, _m1, _m2, _m3].join(""); }
                </script>
            </head>
            <body>
                <img src="data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7" data-py-src="$token" id="image-0" class="wp-manga-chapter-img">
            </body>
            </html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "https://portalyaoi.com/manga/mix-up/capitulo-31/")
        val key = PortalYaoi.extractPySrcKey(doc)
        assertEquals("98262e162f7aa8a2a5b31d49a4f574cea27e5a19c7bf93f4e61f60283f82b49d", key)
        val pages = PortalYaoi.parsePagesFromDocument(doc)
        assertEquals(1, pages.size)
        assertEquals(
            "https://cdn.portalyaoi.com/file/LERBL.COM/WP-manga/data/manga_687e5f4cb1f77/capitulo-31/001.png",
            pages[0].imageUrl,
        )
        assertEquals("", PortalYaoi.decodePySrc(token, ""))
    }

    @Test
    fun test22_extractPyStreamConfig_extractsMetadataAndRejectsCrossOriginAjaxUrl() {
        val html = """
            <html><body>
                <input type="hidden" id="wp-manga-current-chap" data-id="126056" value="capitulo-40" />
                <img src="data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7" data-py-idx="0" class="wp-manga-chapter-img" />
                <img src="data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7" data-py-idx="1" class="wp-manga-chapter-img" />
                <script>
                    var ajaxUrl = "https://portalyaoi.com/wp-admin/admin-ajax.php";
                    var tsSiteKey = "0x4AAAAAAHBFLB0k0vopn5X5";
                    xhr.send('action=py_r_stream&cid=126056&stage=1');
                </script>
            </body></html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "https://portalyaoi.com/manga/shining-summer/capitulo-40/")
        val config = PortalYaoi.extractPyStreamConfig(doc, "https://portalyaoi.com")
        assertNotNull(config)
        assertEquals("126056", config!!.chapId)
        assertEquals("https://portalyaoi.com/wp-admin/admin-ajax.php", config.ajaxUrl)
        assertEquals("0x4AAAAAAHBFLB0k0vopn5X5", config.siteKey)
        assertEquals(listOf("0", "1"), config.indices)

        val evilHtml = html.replace("https://portalyaoi.com/wp-admin/admin-ajax.php", "https://evil.example/ajax")
        val evilDoc = Jsoup.parse(evilHtml, "https://portalyaoi.com/manga/shining-summer/capitulo-40/")
        val evilConfig = PortalYaoi.extractPyStreamConfig(evilDoc, "https://portalyaoi.com")
        assertEquals("https://portalyaoi.com/wp-admin/admin-ajax.php", evilConfig!!.ajaxUrl)
    }

    @Test
    fun test23_unpackPyStreamPayload_andParsePyStreamPages() {
        val rawJson = """{"0":"https://cdn.portalyaoi.com/001.webp","1":"https://cdn.portalyaoi.com/002.webp"}"""
        val key = "secretKey:126056"
        val keyBytes = key.toByteArray(Charsets.ISO_8859_1)
        val rawBytes = rawJson.toByteArray(Charsets.UTF_8)
        val xored = ByteArray(rawBytes.size) { i ->
            ((rawBytes[i].toInt() and 0xFF) xor (keyBytes[i % keyBytes.size].toInt() and 0xFF)).toByte()
        }
        val b64 = Base64.getEncoder().encodeToString(xored)
        assertEquals(rawJson, PortalYaoi.unpackPyStreamPayload(b64, key))
        assertEquals("", PortalYaoi.unpackPyStreamPayload(b64, ""))

        val objMap = PortalYaoi.parsePyStreamPages(
            JsonObject(
                mapOf(
                    "0" to JsonPrimitive("https://cdn.portalyaoi.com/001.webp"),
                    "1" to JsonNull,
                    "2" to JsonPrimitive(123),
                ),
            ),
        )
        assertEquals(mapOf("0" to "https://cdn.portalyaoi.com/001.webp"), objMap)

        val arrMap = PortalYaoi.parsePyStreamPages(
            JsonArray(
                listOf(
                    JsonPrimitive("https://cdn.portalyaoi.com/001.webp"),
                    JsonPrimitive("https://cdn.portalyaoi.com/002.webp"),
                ),
            ),
        )
        assertEquals(
            mapOf(
                "0" to "https://cdn.portalyaoi.com/001.webp",
                "1" to "https://cdn.portalyaoi.com/002.webp",
            ),
            arrMap,
        )
    }
}
