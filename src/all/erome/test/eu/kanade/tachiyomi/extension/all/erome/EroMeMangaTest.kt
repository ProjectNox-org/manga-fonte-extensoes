package eu.kanade.tachiyomi.extension.all.erome

import keiyoushi.source.model.SManga
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EroMeMangaTest {

    private val baseUrl = "https://www.example.test"

    @Test
    fun `url builders handle popular, latest, search, and sort`() {
        assertEquals(
            "https://www.example.test/explore",
            EroMe.buildExploreUrl(baseUrl, 1, EroMe.SORT_HOT).toString(),
        )
        assertEquals(
            "https://www.example.test/explore/new?page=2",
            EroMe.buildExploreUrl(baseUrl, 2, EroMe.SORT_NEW).toString(),
        )
        assertEquals(
            "https://www.example.test/search?q=sample%20query&o=new&page=3",
            EroMe.buildSearchUrl(baseUrl, 3, " sample query ", EroMe.SORT_NEW).toString(),
        )
    }

    @Test
    fun `upgradeThumbnailUrl strips thumbs segment and query string`() {
        assertEquals(
            "https://s1.example.test/999/abc/photo.jpg",
            EroMe.upgradeThumbnailUrl("https://s1.example.test/999/abc/thumbs/photo.jpg?v=12345"),
        )
        assertEquals(
            "https://s1.example.test/999/abc/full.jpg?v=999",
            EroMe.upgradeThumbnailUrl("https://s1.example.test/999/abc/full.jpg?v=999"),
        )
    }

    @Test
    fun `parseListingPage upgrades card thumbnails, deduplicates, and supports mobile rel next`() {
        val html = """
            <html>
              <head><link rel="next" href="https://www.example.test/explore?page=2" /></head>
              <body>
                <div id="albums">
                  <div class="album" id="album-1">
                    <a class="album-link" href="/a/ALPHA1">
                      <img class="album-thumbnail active" src="https://s1.example.test/10/ALPHA1/thumbs/c1.jpg?v=1">
                    </a>
                    <a class="album-title" href="/a/ALPHA1">Album Alpha</a>
                    <span class="album-user">CreatorOne</span>
                  </div>
                  <div class="album" id="album-1-dup">
                    <a class="album-link" href="/a/ALPHA1">
                      <img class="album-thumbnail active" src="https://s1.example.test/10/ALPHA1/thumbs/dup.jpg">
                    </a>
                    <a class="album-title" href="/a/ALPHA1">Album Alpha Dup</a>
                  </div>
                  <div class="album" id="album-2">
                    <a class="album-link" href="/a/BETA2">
                      <img class="album-thumbnail active" src="data://image/png;base64,AAA" data-rotate-src="https://s2.example.test/20/BETA2/thumbs/c2.jpg?v=2">
                    </a>
                    <a class="album-title" href="/a/BETA2">Album Beta</a>
                  </div>
                </div>
              </body>
            </html>
        """.trimIndent()

        val page = EroMe.parseListingPage(Jsoup.parse(html, baseUrl), baseUrl)
        assertEquals(2, page.mangas.size)
        assertTrue(page.hasNextPage)
        assertEquals("https://s1.example.test/10/ALPHA1/c1.jpg", page.mangas[0].thumbnailUrl)
        assertEquals("CreatorOne", page.mangas[0].author)
        assertEquals("https://s2.example.test/20/BETA2/c2.jpg", page.mangas[1].thumbnailUrl)
    }

    @Test
    fun `parseAlbum handles photo-only album with full-res images and cover`() {
        val html = """
            <html>
              <head><meta property="og:image" content="https://s1.example.test/10/P1/thumbs/og.jpg?v=1"></head>
              <body>
                <h1 class="album-title-page">Photo Only Album</h1>
                <a id="user_name" href="/creator">AuthorA</a>
                <p class="mt-10"><a href="/search?q=one">One</a><a href="/search?q=two">Two</a></p>
                <div class="media-group"><img class="img-front" src="https://s1.example.test/10/P1/img1.jpg?v=1"></div>
                <div class="media-group"><img class="img-front" data-src="//s1.example.test/10/P1/img2.jpg" src="data://image/png;base64,AAA"></div>
                <div class="media-group"><img class="img-front" src="https://s1.example.test/10/P1/img1.jpg?v=1"></div>
              </body>
            </html>
        """.trimIndent()

        val album = EroMe.parseAlbum(Jsoup.parse(html, baseUrl), null, "/a/P1", baseUrl)
        assertEquals(2, album.photos.size)
        assertEquals("https://s1.example.test/10/P1/img1.jpg?v=1", album.photos[0])
        assertEquals("https://s1.example.test/10/P1/img2.jpg", album.photos[1])
        assertEquals("https://s1.example.test/10/P1/img1.jpg?v=1", album.details.thumbnailUrl)
        assertEquals("Images: 2", album.details.description)
        assertEquals(1, album.chapters.size)
        assertEquals("/a/P1#photos", album.chapters[0].url)
        assertEquals("Photos (2)", album.chapters[0].name)
        assertEquals(listOf("One", "Two"), album.details.genres)
        assertEquals(SManga.Status.COMPLETED, album.details.status)
        assertEquals(SManga.ContentRating.Adults, album.details.contentRating)
    }

    @Test
    fun `parseAlbum handles video-only album with empty chapters and upgraded cover`() {
        val html = """
            <html>
              <head><meta property="og:image" content="https://s2.example.test/20/V1/thumbs/poster.jpg?v=1"></head>
              <body>
                <h1 class="album-title-page">Video Only Album</h1>
                <video id="player-1" class="player" poster="https://s2.example.test/20/V1/full_poster.jpg">
                  <source src="https://v2.example.test/20/V1/clip1_720p.mp4" type="video/mp4">
                </video>
              </body>
            </html>
        """.trimIndent()

        val album = EroMe.parseAlbum(Jsoup.parse(html, baseUrl), null, "/a/V1", baseUrl)
        assertTrue(album.photos.isEmpty())
        assertTrue(album.chapters.isEmpty())
        assertEquals("Videos: 1", album.details.description)
        assertEquals("https://s2.example.test/20/V1/full_poster.jpg", album.details.thumbnailUrl)
    }

    @Test
    fun `parseAlbum handles mixed album with both photos and videos`() {
        val html = """
            <html><body>
              <h1 class="album-title-page">Mixed Album</h1>
              <div class="media-group"><img class="img-front" src="https://s3.example.test/30/M1/p1.jpg"></div>
              <div class="media-group"><img class="img-front" src="https://s3.example.test/30/M1/p2.jpg"></div>
              <div class="media-group">
                <video id="player-10" class="player"><source src="https://v3.example.test/30/M1/v1.mp4"></video>
              </div>
              <video id="player-lg-10" class="lg-video-object"><source src="https://v3.example.test/30/M1/v1.mp4"></video>
            </body></html>
        """.trimIndent()

        val album = EroMe.parseAlbum(Jsoup.parse(html, baseUrl), null, "/a/M1", baseUrl)
        assertEquals(2, album.photos.size)
        assertEquals(1, album.chapters.size)
        assertEquals("Photos (2)", album.chapters[0].name)
        assertEquals("Images: 2 | Videos: 1", album.details.description)
    }

    @Test
    fun `albumCache returns cached entry before TTL and expires after TTL`() {
        var now = 1000L
        val cache = EroMe.AlbumCache(maxEntries = 2, ttlMs = 5000L, clockMs = { now })
        val dummy = EroMe.CachedAlbum(
            details = SManga(url = "/a/1", title = "One"),
            chapters = emptyList(),
            photos = listOf("https://s1.example.test/p.jpg"),
        )
        cache.put("/a/1", dummy)
        assertEquals(dummy, cache.get("/a/1"))
        now = 6001L
        assertNull(cache.get("/a/1"))
    }

    @Test
    fun `build gradle declares NSFW content warning, all lang, and lib 1_6`() {
        val gradleFile = listOf(File("build.gradle.kts"), File("src/all/erome/build.gradle.kts"))
            .firstOrNull(File::exists)
        val content = checkNotNull(gradleFile) { "build.gradle.kts not found" }.readText()
        assertTrue(content.contains("contentWarning = ContentWarning.NSFW"))
        assertTrue(content.contains("""lang = "all""""))
        assertTrue(content.contains("""libVersion = "1.6""""))
    }
}
