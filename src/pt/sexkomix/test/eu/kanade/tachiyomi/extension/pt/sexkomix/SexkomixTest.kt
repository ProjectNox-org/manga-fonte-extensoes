package eu.kanade.tachiyomi.extension.pt.sexkomix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SexkomixTest {

    private val baseUrl = "https://sexkomix2.com"

    @Test
    fun buildSearchUrlUsesQParamAndEncodesQuery() {
        val url = buildSexkomixSearchUrl(baseUrl, 2, " Sakura Haruno ")
        assertEquals("https://sexkomix2.com/search/?lang=pt&q=Sakura+Haruno&page=2", url)
        assertFalse(url.contains("&s="))
    }

    @Test
    fun parseListSelectsOnlyMainDirectoryAfterSortingBlock() {
        val html = """
            <div id="left_column">
                <ul id="comix_directory">
                    <li class="comix">
                        <a href="//sexkomix2.com/comicsx_pt/1-vip-dup/">
                            <img class="comix_img" data-src="https://cdn.example/vip.jpg" alt="VIP">
                            <div class="comix_title"><h2><p>VIP Dup</p></h2></div>
                        </a>
                    </li>
                </ul>
                <div id="sorting_block_box"></div>
                <ul id="comix_directory">
                    <li class="comix">
                        <a href="//sexkomix2.com/comicsx_pt/8927-sakura-ino/">
                            <img class="comix_img" data-src="https://cdn.example/sakura.jpg" alt="Sakura">
                            <div class="comix_title"><h2><p>Porno comic Sakura Haruno x Ino Yamanaka</p></h2></div>
                        </a>
                    </li>
                </ul>
                <a class="pstr-next" href="?page=2">Next</a>
                <div id="more_comics_directory">
                    <ul id="comix_directory">
                        <li class="comix">
                            <a href="//sexkomix2.com/comicsx_pt/999-random/">
                                <img class="comix_img" data-src="https://cdn.example/random.jpg" alt="Random">
                                <div class="comix_title"><h2><p>Random Footer</p></h2></div>
                            </a>
                        </li>
                    </ul>
                </div>
            </div>
        """.trimIndent()

        val parsed = parseSexkomixList(html, "$baseUrl/search/?lang=pt&q=Sakura&page=1", baseUrl)

        assertEquals(1, parsed.items.size)
        assertTrue(parsed.hasNextPage)
        assertEquals("Porno comic Sakura Haruno x Ino Yamanaka", parsed.items[0].title)
        assertEquals("https://sexkomix2.com/comicsx_pt/8927-sakura-ino/", parsed.items[0].href)
        assertEquals("https://cdn.example/sakura.jpg", parsed.items[0].thumbnailUrl)
    }

    @Test
    fun parseListIgnoresRandomFooterOnEmptySearch() {
        val html = """
            <div id="left_column">
                <div id="sorting_block_box"></div>
                <ul id="comix_directory"></ul>
                <div id="more_comics_directory">
                    <ul id="comix_directory">
                        <li class="comix">
                            <a href="//sexkomix2.com/comicsx_pt/2343-random/">
                                <img class="comix_img" data-src="https://cdn.example/random.jpg" alt="Random">
                                <div class="comix_title"><h2><p>Random Comic</p></h2></div>
                            </a>
                        </li>
                    </ul>
                </div>
            </div>
        """.trimIndent()

        val parsed = parseSexkomixList(html, "$baseUrl/search/?lang=pt&q=zxqv998123notfound&page=1", baseUrl)

        assertTrue(parsed.items.isEmpty())
        assertFalse(parsed.hasNextPage)
    }

    @Test
    fun parseDetailsPrefersRightBoxTitleCoverAndSynopsis() {
        val html = """
            <header>
                <a id="header_background_link"><h1>Quadrinhos pornô</h1></a>
            </header>
            <div id="comix_description">
                <div class="left_box">
                    <img id="comix_cover_img" data-src="https://cdn.example/cover.jpg" alt="Cover">
                </div>
                <div class="right_box">
                    <div class="info_box">
                        <h1><a href="//sexkomix2.com/comicsx_pt/8927-sakura/">Porno comic Sakura Haruno x Ino Yamanaka</a></h1>
                    </div>
                    <div class="info_box">
                        <a href="//sexkomix2.com/categories/?lang=pt&cat=Naruto">Naruto</a>
                        <a href="//sexkomix2.com/tag_pagex/?lang=pt&t=yuri">yuri</a>
                    </div>
                    <div class="info_box">
                        <p id="image-count" style="font-weight:bold;"></p>
                    </div>
                    <div class="info_box">
                        Descrição:
                        <p>Ino e Sakura decidiram tomar banho juntas.</p>
                    </div>
                </div>
            </div>
            <div id="more_comics_directory">
                <img class="comix_img" data-src="https://cdn.example/wrong-related.jpg" alt="Wrong">
            </div>
        """.trimIndent()

        val details = parseSexkomixDetails(html, "$baseUrl/comicsx_pt/8927-sakura/", baseUrl)

        assertEquals("Porno comic Sakura Haruno x Ino Yamanaka", details.title)
        assertEquals("https://cdn.example/cover.jpg", details.thumbnailUrl)
        assertEquals("Ino e Sakura decidiram tomar banho juntas.", details.description)
        assertEquals("Naruto, yuri", details.genre)
    }

    @Test
    fun parseDetailsFallsBackToRightBoxHeadingWithoutLink() {
        val html = """
            <header><h1>Quadrinhos pornô</h1></header>
            <div class="right_box">
                <div class="info_box">
                    <h1>Comic Without Anchor</h1>
                </div>
            </div>
        """.trimIndent()

        val details = parseSexkomixDetails(html, "$baseUrl/comicsx_pt/10-test/", baseUrl)

        assertEquals("Comic Without Anchor", details.title)
    }

    @Test
    fun parsePagesExtractsDataSrcAndSrcFallback() {
        val html = """
            <div id="comix_box">
                <ul id="comix_pages_ul">
                    <li><img class="gallery-img" data-src="https://cdn.example/1.jpg"></li>
                    <li><img class="gallery-img" src="//cdn.example/2.jpg"></li>
                    <li><img class="gallery-img" data-src="/uploads/3.jpg"></li>
                </ul>
            </div>
        """.trimIndent()

        val pages = parseSexkomixPages(html, "$baseUrl/comicsx_pt/10-test/", baseUrl)

        assertEquals(
            listOf(
                "https://cdn.example/1.jpg",
                "https://cdn.example/2.jpg",
                "https://sexkomix2.com/uploads/3.jpg",
            ),
            pages,
        )
    }
}
