package eu.kanade.tachiyomi.extension.all.erome

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.get
import keiyoushi.network.rateLimit
import keiyoushi.source.KeiSource
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.source.model.SMangaUpdate
import keiyoushi.utils.asJsoup
import keiyoushi.utils.firstInstanceOrNull
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

@Source
abstract class EroMe : KeiSource() {

    override val supportsLatest = true

    override fun Headers.Builder.configureHeaders(): Headers.Builder = set("Origin", baseUrl)

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = this
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .rateLimit(permits = 2, period = 1.seconds) {
            it.host == "www.erome.com" || it.host == "erome.com"
        }

    // ============================== Popular ===============================
    override suspend fun getPopularMangaList(page: Int): MangasPage = fetchListingPage(buildExploreUrl(baseUrl, page, SORT_HOT))

    // =============================== Latest ===============================
    override suspend fun getLatestMangaList(page: Int): MangasPage = fetchListingPage(buildExploreUrl(baseUrl, page, SORT_NEW))

    // =============================== Search ===============================
    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val sort = filters.firstInstanceOrNull<SortFilter>()?.selectedValue() ?: SORT_HOT
        val trimmedQuery = query.trim()
        val url = if (trimmedQuery.isNotEmpty()) {
            buildSearchUrl(baseUrl, page, trimmedQuery, sort)
        } else {
            buildExploreUrl(baseUrl, page, sort)
        }
        return fetchListingPage(url)
    }

    private suspend fun fetchListingPage(url: HttpUrl): MangasPage {
        val response = client.get(url, ensureSuccess = false)
        return response.use {
            when {
                it.code == 404 -> MangasPage(emptyList(), false)
                !it.isSuccessful -> throw IOException("HTTP ${it.code}")
                else -> parseListingPage(it.asJsoup(), baseUrl)
            }
        }
    }

    // ============================== Filters ===============================
    override fun getFilterList(data: kotlinx.serialization.json.JsonElement?): FilterList = FilterList(
        SortFilter(),
    )

    internal class SortFilter :
        Filter.Select<String>(
            name = "Sort",
            values = SORT_OPTIONS.map { it.first }.toTypedArray(),
        ) {
        fun selectedValue(): String = SORT_OPTIONS.getOrElse(state) { SORT_OPTIONS.first() }.second
    }

    // ========================== Details & Chapters ========================
    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val albumKey = toRelativePath(manga.url, baseUrl) ?: manga.url.substringBefore("#")
        val cached = getOrFetchAlbum(albumKey, manga)
        return SMangaUpdate(
            manga = if (fetchDetails) cached.details else manga,
            chapters = if (fetchChapters) cached.chapters else chapters,
        )
    }

    // =============================== Pages ================================
    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val albumKey = toRelativePath(chapter.url, baseUrl) ?: chapter.url.substringBefore("#")
        val cached = getOrFetchAlbum(albumKey, fallbackManga = null)
        return cached.photos.mapIndexed { index, photoUrl ->
            Page(index = index, imageUrl = photoUrl)
        }
    }

    private suspend fun getOrFetchAlbum(albumKey: String, fallbackManga: SManga?): CachedAlbum {
        albumCache.get(albumKey)?.let { return it }
        val albumUrl = "${baseUrl.trimEnd('/')}$albumKey"
        val document = client.get(albumUrl).use { it.asJsoup() }
        val parsed = parseAlbum(
            document = document,
            fallbackManga = fallbackManga,
            albumUrl = albumKey,
            baseUrl = baseUrl,
        )
        albumCache.put(albumKey, parsed)
        return parsed
    }

    private val albumCache = AlbumCache(maxEntries = 24, ttlMs = 5 * 60 * 1000L)

    internal class AlbumCache(
        private val maxEntries: Int,
        private val ttlMs: Long,
        private val clockMs: () -> Long = System::currentTimeMillis,
    ) {
        private data class Entry(val value: CachedAlbum, val createdAtMs: Long)

        private val map = object : LinkedHashMap<String, Entry>(maxEntries, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean = size > maxEntries
        }

        @Synchronized
        fun get(key: String): CachedAlbum? {
            val entry = map[key] ?: return null
            if (clockMs() - entry.createdAtMs > ttlMs) {
                map.remove(key)
                return null
            }
            return entry.value
        }

        @Synchronized
        fun put(key: String, value: CachedAlbum) {
            map[key] = Entry(value, clockMs())
        }
    }

    internal data class CachedAlbum(
        val details: SManga,
        val chapters: List<SChapter>,
        val photos: List<String>,
    )

    internal companion object {
        internal const val SORT_HOT = "hot"
        internal const val SORT_NEW = "new"

        private val SORT_OPTIONS = listOf(
            "Hot" to SORT_HOT,
            "New" to SORT_NEW,
        )

        private const val ALBUM_CARD_SELECTOR = "div#albums > div.album, div.album"
        private const val NEXT_PAGE_SELECTOR = "ul.pagination a[rel=next], a.page-link[rel=next], link[rel=next][href]"

        internal fun buildExploreUrl(baseUrl: String, page: Int, sort: String): HttpUrl {
            val safePage = page.coerceAtLeast(1)
            return baseUrl.trimEnd('/').toHttpUrl().newBuilder()
                .addPathSegment("explore")
                .apply {
                    if (sort == SORT_NEW) addPathSegment("new")
                    if (safePage > 1) addQueryParameter("page", safePage.toString())
                }
                .build()
        }

        internal fun buildSearchUrl(baseUrl: String, page: Int, query: String, sort: String): HttpUrl {
            val safePage = page.coerceAtLeast(1)
            return baseUrl.trimEnd('/').toHttpUrl().newBuilder()
                .addPathSegment("search")
                .addQueryParameter("q", query.trim())
                .apply {
                    if (sort == SORT_NEW) addQueryParameter("o", SORT_NEW)
                    if (safePage > 1) addQueryParameter("page", safePage.toString())
                }
                .build()
        }

        internal fun parseListingPage(document: Document, baseUrl: String): MangasPage {
            val seenUrls = HashSet<String>()
            val items = document.select(ALBUM_CARD_SELECTOR).mapNotNull { element ->
                val link = element.selectFirst("a.album-link[href]")
                    ?: element.selectFirst("a.album-title[href]")
                    ?: return@mapNotNull null
                val relativeUrl = toRelativePath(link.attr("href"), baseUrl) ?: return@mapNotNull null
                if (!seenUrls.add(relativeUrl)) return@mapNotNull null

                val titleText = element.selectFirst("a.album-title")?.text()?.trim()
                    ?.takeIf(String::isNotEmpty)
                    ?: element.selectFirst("img.album-thumbnail")?.attr("alt")?.trim().orEmpty()
                        .ifEmpty { relativeUrl.substringAfterLast('/') }

                val thumb = element.selectFirst("img.album-thumbnail.active")
                    ?.let { extractCoverUrl(it, baseUrl) }
                    ?: element.select("img.album-thumbnail").firstNotNullOfOrNull { extractCoverUrl(it, baseUrl) }

                SManga(
                    url = relativeUrl,
                    title = titleText,
                    thumbnailUrl = thumb,
                    author = element.selectFirst("span.album-user")?.text()?.trim()?.takeIf(String::isNotEmpty),
                )
            }

            val hasNextPage = items.isNotEmpty() && document.selectFirst(NEXT_PAGE_SELECTOR) != null
            return MangasPage(items, hasNextPage)
        }

        internal fun extractPhotoUrls(document: Document, baseUrl: String): List<String> {
            val candidates = document.select("div.media-group img.img-front, img.img-front")
            val seen = LinkedHashSet<String>()
            for (img in candidates) {
                val url = extractFullImageUrl(img, baseUrl) ?: continue
                seen.add(url)
            }
            return seen.toList()
        }

        internal fun parseAlbum(
            document: Document,
            fallbackManga: SManga?,
            albumUrl: String,
            baseUrl: String,
        ): CachedAlbum {
            val cleanAlbumUrl = toRelativePath(albumUrl, baseUrl) ?: albumUrl.substringBefore("#")
            val photos = extractPhotoUrls(document, baseUrl)
            val videoCount = document.select("video.player").ifEmpty {
                document.select("video:not(.lg-video-object)")
            }.mapNotNull { videoEl ->
                videoEl.id().removePrefix("player-lg-").removePrefix("player-").trim().ifEmpty { null }
            }.distinct().size

            val titleText = document.selectFirst("h1.album-title-page")?.text()?.trim()
                ?.takeIf(String::isNotEmpty)
                ?: document.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
                    ?.takeIf(String::isNotEmpty)
                ?: fallbackManga?.title.orEmpty()

            val coverUrl = photos.firstOrNull()
                ?: document.select("video[poster]").firstNotNullOfOrNull { normalizeMediaUrl(it.attr("poster"), baseUrl) }
                ?: document.selectFirst("meta[property=og:image]")?.attr("content")
                    ?.let { normalizeMediaUrl(it, baseUrl) }
                    ?.let(::upgradeThumbnailUrl)
                ?: fallbackManga?.thumbnailUrl?.let(::upgradeThumbnailUrl)

            val authorName = document.selectFirst("a#user_name")?.text()?.trim()
                ?.takeIf(String::isNotEmpty)
                ?: fallbackManga?.author

            val tags = document.select("p.mt-10 a[href*=\"/search?q=\"]")
                .map { it.text().trim() }
                .filter(String::isNotEmpty)
                .distinct()

            val summary = buildList {
                if (photos.isNotEmpty()) add("Images: ${photos.size}")
                if (videoCount > 0) add("Videos: $videoCount")
            }.joinToString(" | ")

            val details = SManga(
                url = fallbackManga?.url ?: cleanAlbumUrl,
                title = titleText,
                thumbnailUrl = coverUrl,
                author = authorName,
                genres = tags,
                description = summary,
                status = SManga.Status.COMPLETED,
                contentRating = SManga.ContentRating.Adults,
                initialized = true,
            )

            val chapters = if (photos.isEmpty()) {
                emptyList()
            } else {
                listOf(
                    SChapter(
                        url = "$cleanAlbumUrl#photos",
                        name = "Photos (${photos.size})",
                        number = 1.0,
                    ),
                )
            }

            return CachedAlbum(details = details, chapters = chapters, photos = photos)
        }

        internal fun upgradeThumbnailUrl(url: String): String {
            if (!url.contains("/thumbs/")) return url
            return url.replace("/thumbs/", "/").substringBefore("?")
        }

        private fun extractCoverUrl(element: Element, baseUrl: String): String? = extractFullImageUrl(element, baseUrl)?.let(::upgradeThumbnailUrl)

        private fun extractFullImageUrl(element: Element, baseUrl: String): String? {
            val candidates = listOf(
                element.attr("data-src"),
                element.attr("data-original"),
                element.attr("src"),
                element.attr("data-rotate-src"),
            )
            return candidates.firstNotNullOfOrNull { normalizeMediaUrl(it, baseUrl) }
        }

        internal fun normalizeMediaUrl(raw: String, baseUrl: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("data:", ignoreCase = true)) return null
            return when {
                trimmed.startsWith("//") -> "https:$trimmed"
                trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
                trimmed.startsWith("/") -> "${baseUrl.trimEnd('/')}$trimmed"
                else -> baseUrl.trimEnd('/').toHttpUrlOrNull()?.resolve(trimmed)?.toString()
            }?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        }

        private fun toRelativePath(raw: String, baseUrl: String): String? {
            val abs = normalizeMediaUrl(raw, baseUrl) ?: return null
            val httpUrl = abs.toHttpUrlOrNull() ?: return null
            return httpUrl.encodedPath.ifEmpty { null }?.substringBefore("#")
        }
    }
}
