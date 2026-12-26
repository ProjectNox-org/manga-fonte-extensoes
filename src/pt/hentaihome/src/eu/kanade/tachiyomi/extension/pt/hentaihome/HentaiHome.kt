package eu.kanade.tachiyomi.extension.pt.hentaihome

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
import keiyoushi.source.model.UpdateStrategy
import keiyoushi.utils.asJsoup
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.parseAs
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.coroutines.cancellation.CancellationException

@Source
abstract class HentaiHome : KeiSource() {

    private val baseHost: String by lazy { baseUrl.toHttpUrl().host }

    @Volatile
    private var cachedStickyPaths: Set<String>? = null

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = apply {
        rateLimit(3) { !it.encodedPath.startsWith("/wp-content/uploads/") }
    }

    override suspend fun getPopularMangaList(page: Int): MangasPage = fetchWpPosts(page, orderByTitle = true)

    override suspend fun getLatestMangaList(page: Int): MangasPage = fetchWpPosts(page)

    private suspend fun fetchWpPosts(page: Int, orderByTitle: Boolean = false): MangasPage {
        val url = "$baseUrl/wp-json/wp/v2/posts".toHttpUrl().newBuilder().apply {
            if (orderByTitle) {
                addQueryParameter("orderby", "title")
                addQueryParameter("order", "asc")
            }
            addQueryParameter("sticky", "false")
            addQueryParameter("per_page", "20")
            addQueryParameter("page", page.toString())
        }.build()

        val response = client.get(url)
        val posts = response.parseAs<List<JsonObject>>()
        val totalPages = response.header("X-WP-TotalPages")?.toIntOrNull() ?: 1
        return parseWpJsonPosts(posts, baseHost, totalPages, page)
    }

    private suspend fun getStickyPaths(): Set<String> {
        cachedStickyPaths?.let { return it }
        return try {
            val url = "$baseUrl/wp-json/wp/v2/posts".toHttpUrl().newBuilder()
                .addQueryParameter("sticky", "true")
                .addQueryParameter("per_page", "100")
                .build()
            val posts = client.get(url).parseAs<List<JsonObject>>()
            extractStickyPaths(posts, baseHost).also { cachedStickyPaths = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptySet()
        }
    }

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        if (query.isNotBlank()) {
            val url = if (page > 1) {
                "$baseUrl/page/$page/".toHttpUrl().newBuilder()
                    .addQueryParameter("s", query.trim())
                    .build()
            } else {
                baseUrl.toHttpUrl().newBuilder()
                    .addQueryParameter("s", query.trim())
                    .build()
            }
            return parseHentaiHomeListing(client.get(url).asJsoup(), baseHost, getStickyPaths())
        }

        val category = filters.firstInstanceOrNull<CategoryFilter>()?.selected().orEmpty()
        return if (category.isNotEmpty()) {
            fetchListing("$baseUrl/categoria/$category", page)
        } else {
            getLatestMangaList(page)
        }
    }

    private suspend fun fetchListing(listingUrl: String, page: Int): MangasPage {
        val targetUrl = if (page > 1) {
            val trimmed = listingUrl.trimEnd('/')
            "$trimmed/page/$page/"
        } else {
            listingUrl
        }
        return parseHentaiHomeListing(client.get(targetUrl).asJsoup(), baseHost, getStickyPaths())
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host) return null
        val slug = url.pathSegments.firstOrNull { it.isNotEmpty() } ?: return null

        val manga = SManga.create().apply { this.url = "/$slug/" }
        return getMangaUpdate(manga, emptyList(), fetchDetails = true, fetchChapters = false)
            .manga()
            .apply { initialized = true }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val document = fetchPostDocument(getMangaUrl(manga).toHttpUrl())

        val publishedTime = document.selectFirst("meta[property=article:published_time]")?.attr("content")
        val dateUpload = parseDate(publishedTime)

        val updatedManga = SManga.create().apply {
            url = manga.url
            title = document.selectFirst(".post-conteudo h1")?.text() ?: manga.title
            thumbnailUrl = document.selectFirst(".post-conteudo .foto img, .post-conteudo .gallery-item img")
                ?.absUrl("src")
                ?: manga.thumbnailUrl
            description = document.selectFirst(".post-conteudo .post-texto")?.text()

            val categories = document.select(".post-conteudo .post-tags a[href*=/categoria/]").map { it.text() }
            val tags = document.select(".post-conteudo .post-tags a[href*=/tag/]").map { it.text() }
            genre = (categories + tags).distinct().joinToString()

            status = SManga.Status.COMPLETED
            updateStrategy = UpdateStrategy.ONLY_FETCH_ONCE
            initialized = true
        }

        val chapterList = listOf(
            SChapter.create().apply {
                url = manga.url
                name = "Capítulo"
                chapterNumber = 1F
                this.dateUpload = dateUpload
            },
        )

        return SMangaUpdate(updatedManga, chapterList)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val document = fetchPostDocument(getChapterUrl(chapter).toHttpUrl())
        return extractPageUrls(document).mapIndexed { index, imageUrl ->
            Page(index, imageUrl = imageUrl)
        }
    }

    private suspend fun fetchPostDocument(url: HttpUrl): Document {
        val response = client.get(url)
        if (!response.request.url.host.equals(baseHost, ignoreCase = true)) {
            val redirectHost = response.request.url.host
            response.close()
            throw Exception("Post externo ou promocional redirecionado para $redirectHost não é suportado.")
        }
        val document = response.asJsoup()
        if (!hasPostContent(document)) {
            throw Exception("Este post é promocional ou externo e não possui galeria.")
        }
        return document
    }

    override fun getFilterList(data: JsonElement?): FilterList = FilterList(
        Filter.Header("Filtros são ignorados na busca por texto"),
        CategoryFilter(),
    )

    private fun parseDate(dateStr: String?): Long {
        if (dateStr.isNullOrEmpty()) return 0L
        return try {
            val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            format.parse(dateStr)?.time ?: 0L
        } catch (_: Exception) {
            0L
        }
    }
}

private fun normalizePostPath(path: String): String {
    val trimmed = path.trim('/')
    return if (trimmed.isEmpty()) "/" else "/$trimmed/"
}

internal fun internalPostPathOrNull(
    rawUrl: String,
    baseHost: String,
    stickyPaths: Set<String> = emptySet(),
    isSticky: Boolean = false,
): String? {
    if (isSticky) return null
    val parsed = rawUrl.toHttpUrlOrNull() ?: return null
    if (!parsed.host.equals(baseHost, ignoreCase = true)) return null
    val normalizedPath = normalizePostPath(parsed.encodedPath)
    if (normalizedPath == "/" || normalizedPath in stickyPaths) return null
    val slug = parsed.pathSegments.firstOrNull { it.isNotEmpty() }?.lowercase(Locale.ROOT).orEmpty()
    if (slug.startsWith("game-") || slug.contains("-hq-game")) return null
    return parsed.encodedPath
}

internal fun extractStickyPaths(posts: List<JsonObject>, baseHost: String): Set<String> = posts.mapNotNull { post ->
    val link = post["link"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
    val parsed = link.toHttpUrlOrNull() ?: return@mapNotNull null
    if (!parsed.host.equals(baseHost, ignoreCase = true)) return@mapNotNull null
    normalizePostPath(parsed.encodedPath).takeIf { it != "/" }
}.toSet()

internal fun parseWpJsonPosts(
    posts: List<JsonObject>,
    baseHost: String,
    totalPages: Int,
    page: Int,
): MangasPage {
    val mangas = posts.mapNotNull { post ->
        val isSticky = post["sticky"]?.jsonPrimitive?.booleanOrNull == true
        val link = post["link"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
        val path = internalPostPathOrNull(link, baseHost, isSticky = isSticky) ?: return@mapNotNull null
        val rawTitle = post["title"]?.jsonObject?.get("rendered")?.jsonPrimitive?.contentOrNull.orEmpty()
        val ogImage = post["yoast_head_json"]?.jsonObject?.get("og_image")?.jsonArray
            ?.firstOrNull()?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull

        SManga.create().apply {
            url = path
            title = Parser.unescapeEntities(rawTitle, false)
            thumbnailUrl = ogImage
        }
    }

    return MangasPage(mangas, hasNextPage = page < totalPages)
}

internal fun parseHentaiHomeListing(
    document: Document,
    baseHost: String,
    stickyPaths: Set<String> = emptySet(),
): MangasPage {
    val mangas = document.select("ul.videos li .video-conteudo").mapNotNull { item ->
        val anchor = item.selectFirst(".thumb-conteudo a") ?: return@mapNotNull null
        val path = internalPostPathOrNull(anchor.absUrl("href"), baseHost, stickyPaths = stickyPaths)
            ?: return@mapNotNull null
        val img = item.selectFirst(".thumb-conteudo img")
        val titleText = item.selectFirst(".titulo h2")?.text()
            ?: anchor.attr("title").ifEmpty { return@mapNotNull null }

        SManga.create().apply {
            url = path
            title = titleText
            thumbnailUrl = img?.let { el ->
                el.attr("src").takeIf(String::isNotBlank)?.let { el.absUrl("src") }
                    ?: el.attr("data-src").takeIf(String::isNotBlank)?.let { el.absUrl("data-src") }
            }
        }
    }

    val hasNextPage = document.selectFirst("ul.paginacao li.next a") != null
    return MangasPage(mangas, hasNextPage)
}

internal fun hasPostContent(document: Document): Boolean = document.selectFirst(".post-conteudo") != null

internal fun extractPageUrls(document: Document): List<String> = buildList {
    document.select(".post-conteudo .foto a.fancybox, .post-conteudo .foto a[rel=gallery]").forEach { a ->
        val href = a.takeIf { it.attr("href").isNotBlank() }?.absUrl("href").orEmpty()
        if (href.isNotEmpty()) add(href)
    }
    if (isEmpty()) {
        document.select(".post-conteudo .gallery .gallery-item img").forEach { img ->
            val src = img.attr("src").takeIf(String::isNotBlank)?.let { img.absUrl("src") }
                ?: img.attr("data-src").takeIf(String::isNotBlank)?.let { img.absUrl("data-src") }
                ?: ""
            if (src.isNotEmpty()) add(src)
        }
    }
}
