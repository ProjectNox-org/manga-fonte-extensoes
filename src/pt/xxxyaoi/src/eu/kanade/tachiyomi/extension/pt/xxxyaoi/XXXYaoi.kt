package eu.kanade.tachiyomi.extension.pt.xxxyaoi

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.fetch
import keiyoushi.network.get
import keiyoushi.network.post
import keiyoushi.network.rateLimit
import keiyoushi.source.KeiSource
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.source.model.SMangaUpdate
import keiyoushi.utils.MarkdownDescription
import keiyoushi.utils.asJsoup
import keiyoushi.utils.attrOrNull
import keiyoushi.utils.firstInstance
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.getStringOrNull
import keiyoushi.utils.getTurnstileToken
import keiyoushi.utils.textOrNull
import keiyoushi.utils.tryParseDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Cookie
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

@Source
abstract class XXXYaoi : KeiSource() {

    override val supportsFilterFetching = true

    override val supportsRelatedMangas = true

    override fun OkHttpClient.Builder.configureClient() = apply {
        addInterceptor(TransientRetryInterceptor())
        addInterceptor(ImageContentInterceptor())
        addInterceptor(::imageInterceptor)
        rateLimit(3, 1.seconds)
    }

    @Volatile
    private var libraryConfig: LibraryConfig? = null

    private val clearance by lazy {
        CloudflareClearance({ baseUrl }, { headers["User-Agent"] }) { client.cookieJar }
    }

    private val gateLock = Any()

    @Volatile
    private var gateExpiry = 0L

    @Volatile
    private var failedGate: Pair<Long, IOException>? = null

    override fun getHomeUrl() = "$baseUrl/biblioteca/"

    override suspend fun getPopularMangaList(page: Int): MangasPage = libraryPage(page)

    override suspend fun getLatestMangaList(page: Int): MangasPage = libraryPage(page, orderby = "latest")

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage = libraryPage(
        page = page,
        orderby = filters.firstInstance<SortFilter>().value,
        search = query.trim(),
        status = filters.firstInstance<StatusFilter>().value,
        genre = filters.firstInstanceOrNull<GenreFilter>()?.value,
    )

    private suspend fun libraryPage(
        page: Int,
        orderby: String? = null,
        search: String = "",
        status: String? = null,
        genre: String? = null,
    ): MangasPage {
        val home = getHomeUrl().toHttpUrl()
        val initialUrl = home.newBuilder().apply {
            if (search.isNotBlank()) addQueryParameter("search", search)
            if (!genre.isNullOrBlank()) addQueryParameter("genre", genre)
        }.build()
        val document = fetchDocument(initialUrl.toString())
        val totalPages = totalPages(document)
        val cards = parseCatalogCards(document)
        val canUseServerPage = page == 1 && orderby == null && status == null
        if (canUseServerPage) {
            if (cards.isEmpty() && !hasLibraryMarkup(document) && search.isBlank() && genre.isNullOrBlank()) {
                throw IOException(LIBRARY_CHANGED)
            }
            return MangasPage(cards, totalPages > page)
        }

        val ajax = fetchLibraryAjax(document, home, page, orderby, search, status, genre)
        if (ajax != null) return ajax

        val fallbackUrl = home.newBuilder().apply {
            if (page > 1) addQueryParameter("pg", page.toString())
            if (!orderby.isNullOrBlank()) addQueryParameter("orderby", orderby)
            if (search.isNotBlank()) addQueryParameter("search", search)
            if (!status.isNullOrBlank()) addQueryParameter("status", status)
            if (!genre.isNullOrBlank()) addQueryParameter("genre", genre)
        }.build()
        val fallback = if (fallbackUrl == initialUrl) document else fetchDocument(fallbackUrl.toString())
        val fallbackCards = parseCatalogCards(fallback)
        if (fallbackCards.isEmpty() && !hasLibraryMarkup(fallback) && search.isBlank() && genre.isNullOrBlank() && status.isNullOrBlank()) {
            throw IOException(LIBRARY_CHANGED)
        }
        return MangasPage(fallbackCards, totalPages(fallback) > page)
    }

    private suspend fun fetchLibraryAjax(
        document: Document,
        libraryUrl: HttpUrl,
        page: Int,
        orderby: String?,
        search: String,
        status: String?,
        genre: String?,
    ): MangasPage? {
        var sourceDocument = document
        repeat(2) { attempt ->
            val config = libraryConfig ?: decodeLibraryConfig(sourceDocument)?.also { libraryConfig = it }
            if (config == null) return null
            try {
                return postLibrary(config, libraryUrl, page, orderby, search, status, genre)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                libraryConfig = null
                if (attempt == 1) throw e
                sourceDocument = fetchDocument(getHomeUrl())
            }
        }
        return null
    }

    private suspend fun postLibrary(
        config: LibraryConfig,
        libraryUrl: HttpUrl,
        page: Int,
        orderby: String?,
        search: String,
        status: String?,
        genre: String?,
    ): MangasPage {
        clearance.ensure()
        val ajaxUrl = baseUrl.toHttpUrl().newBuilder().addPathSegments("wp-admin/admin-ajax.php").build()
        client.cookieJar.saveFromResponse(
            ajaxUrl,
            listOf(
                Cookie.Builder()
                    .hostOnlyDomain(ajaxUrl.host)
                    .path("/")
                    .name(config.cookieName)
                    .value(config.cookieValue)
                    .expiresAt(System.currentTimeMillis() + COOKIE_TTL_MS)
                    .build(),
            ),
        )
        val statusValue = status.orEmpty()
        val genreValue = genre.orEmpty()
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("action", "xyaoi_library_filter")
            .addFormDataPart(config.tokenName, config.tokenValue)
            .addFormDataPart(config.checksumName, config.checksum(page, search, statusValue, genreValue).toString())
            .addFormDataPart("search", search)
            .addFormDataPart("status", statusValue)
            .addFormDataPart("genre", genreValue)
            .addFormDataPart("orderby", orderby ?: "latest")
            .addFormDataPart("criador", "0")
            .addFormDataPart("page", page.toString())
            .build()
        val text = try {
            client.post(ajaxUrl, Fetch.XHR.from(libraryUrl.toString()), body).use { response ->
                response.body?.string().orEmpty()
            }
        } catch (e: HttpException) {
            if (e.code == 403 || e.code == 503) throw IOException("$LIBRARY_REFUSED (HTTP ${e.code})", e)
            throw IOException(LIBRARY_REFUSED, e)
        } catch (e: IOException) {
            throw IOException(LIBRARY_REFUSED, e)
        }
        val json = parseJsonOrNull(text) as? JsonObject ?: throw IOException(LIBRARY_REFUSED)
        val success = (json["success"] as? JsonPrimitive)?.booleanOrNull == true
        val data = json["data"] as? JsonObject
        if (!success || data == null) throw IOException(LIBRARY_REFUSED)
        val html = (data["html"] as? JsonPrimitive)?.contentOrNull ?: throw IOException(LIBRARY_REFUSED)
        val currentPage = (data["current_page"] as? JsonPrimitive)?.intOrNull ?: page
        val total = (data["total_pages"] as? JsonPrimitive)?.intOrNull ?: currentPage
        val mangas = parseCatalogCards(html.asJsoup(libraryUrl.toString()))
        return MangasPage(mangas, currentPage < total)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val document = fetchDocument(getMangaUrl(manga))
        return SMangaUpdate(parseMangaDetails(document).apply { url = manga.url }, parseChapters(document))
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        val baseHost = baseUrl.toHttpUrl().host
        if (url.host != baseHost || url.pathSegments.firstOrNull() != "bl" || url.pathSegments.size < 2) return null
        val seriesUrl = url.newBuilder().encodedPath("/").addPathSegment("bl").addPathSegment(url.pathSegments[1])
            .addPathSegment("").query(null).build()
        return parseMangaDetails(fetchDocument(seriesUrl.toString())).apply { initialized = true }
    }

    override fun getChapterUrl(chapter: SChapter): String = resolveChapterUrl(baseUrl, chapter)

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterUrl = getChapterUrl(chapter).toHttpUrlOrNull() ?: throw IOException(CHAPTER_UNAVAILABLE)
        val fetch = Fetch.DOCUMENT.from(seriesUrl(chapter).toString())
        val document = fetchDocument(chapterUrl.toString(), fetch)
        if (document.isCloudflareChallenge()) throw IOException(CLOUDFLARE_BLOCKED)

        val extraction = decodeReaderPages(document, baseUrl)
        if (extraction == null) {
            if (document.selectFirst("iframe[src*=player]") != null) throw IOException(VIDEO_CHAPTER)
            if (document.selectFirst("#wp-manga-current-chap") == null && document.selectFirst(".reading-content") == null) {
                throw IOException(CHAPTER_UNAVAILABLE)
            }
            throw IOException(READER_CHANGED)
        }
        val meta = encodeReaderImages(ReaderImages(extraction.siteKey, extraction.headers))
        val pageUrl = chapterUrl.newBuilder().fragment(meta).build().toString()
        return extraction.urls.mapIndexed { index, imageUrl -> Page(index, url = pageUrl, imageUrl = imageUrl) }
    }

    override fun getImageRequest(page: Page): Request {
        val pageUrl = page.url.toHttpUrlOrNull()
        val chapterUrl = pageUrl?.newBuilder()?.fragment(null)?.build()
        val images = decodeReaderImages(pageUrl?.fragment)
        val request = buildImageRequest(page, headers["User-Agent"], images?.headers.orEmpty())
        val builder = request.newBuilder()
            .fetch(Fetch.XHR.from(chapterUrl?.toString() ?: page.url))
        if (chapterUrl != null && !images?.siteKey.isNullOrBlank()) {
            builder.tag(ReaderChapter::class.java, ReaderChapter(chapterUrl.toString(), images.siteKey))
        }
        return builder.build()
    }

    private fun imageInterceptor(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val chapter = request.tag(ReaderChapter::class.java) ?: return chain.proceed(request)
        var response = proceedImage(chain, request)
        if (response.header("cf-mitigated")?.equals("challenge", ignoreCase = true) == true) {
            response.close()
            runBlocking { clearance.ensure(force = true) }
            response = chain.proceed(request)
        }
        if (response.header("cf-mitigated")?.equals("challenge", ignoreCase = true) == true) {
            response.close()
            throw IOException(CLOUDFLARE_BLOCKED)
        }
        if (!needsGate(response) || chapter.siteKey.isBlank()) return response

        response.close()
        ensureGate(chain, chapter, currentSessionExpiry())
        response = chain.proceed(request)
        if (response.header("cf-mitigated")?.equals("challenge", ignoreCase = true) == true) {
            response.close()
            throw IOException(CLOUDFLARE_BLOCKED)
        }
        if (!needsGate(response)) return response

        response.close()
        val fallbackRequest = request.newBuilder()
            .header("Referer", "${origin(baseUrl)}/")
            .build()
        response = chain.proceed(fallbackRequest)
        if (!needsGate(response)) return response
        response.close()
        throw IOException(GATE_REFUSED)
    }

    private fun proceedImage(chain: Interceptor.Chain, request: Request): Response = try {
        chain.proceed(request)
    } catch (e: IOException) {
        if (!e.isCloudflareFailure()) throw e
        runBlocking { clearance.ensure(force = true) }
        chain.proceed(request)
    }

    private fun needsGate(response: Response): Boolean {
        if (response.code == 403 || response.code == 410) return true
        if (!response.isSuccessful) return false
        val contentType = response.header("Content-Type")?.lowercase().orEmpty()
        return contentType.startsWith("text/") || "application/xhtml" in contentType || "application/json" in contentType
    }

    private fun ensureGate(chain: Interceptor.Chain, chapter: ReaderChapter, rejected: Long?) {
        synchronized(gateLock) {
            val now = System.currentTimeMillis() / 1000
            val current = currentSessionExpiry()
            if (current != null && current != rejected && current > now + SESSION_MARGIN_SECONDS) return
            failedGate?.takeIf { now - it.first < 10L }?.let { throw it.second }
            try {
                runBlocking { clearance.ensure() }
                val token = runBlocking { getTurnstileToken(chapter.url, chapter.siteKey) }
                val expiry = postGate(chain, chapter, buildJsonObject { put("ts", token) })
                gateExpiry = expiry
                if ((currentSessionExpiry() ?: expiry) <= now) throw IOException(GATE_REFUSED)
                failedGate = null
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                val fallback = runCatching {
                    postGate(chain, chapter, buildJsonObject { put("cf_fb", 1) })
                }.getOrNull()
                if (fallback != null) {
                    gateExpiry = fallback
                    failedGate = null
                    return
                }
                val error = e as? IOException ?: IOException(GATE_REFUSED, e)
                failedGate = now to error
                throw error
            }
        }
    }

    private fun postGate(chain: Interceptor.Chain, chapter: ReaderChapter, payload: JsonObject): Long {
        val gateRequest = Request.Builder()
            .url("$baseUrl/xy-gate")
            .headers(headers)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .fetch(Fetch.XHR.from(chapter.url))
            .build()
        return chain.proceed(gateRequest).use { response ->
            if (!response.isSuccessful) throw IOException(GATE_REFUSED)
            val body = response.body?.string().orEmpty()
            val json = parseJsonOrNull(body) as? JsonObject
            val ok = (json?.get("ok") as? JsonPrimitive)?.booleanOrNull == true
            if (!ok) throw IOException(GATE_REFUSED)
            (json?.get("exp") as? JsonPrimitive)?.longOrNull
                ?: currentSessionExpiry()
                ?: (System.currentTimeMillis() / 1000 + DEFAULT_GATE_SECONDS)
        }
    }

    private fun currentSessionExpiry(): Long? = listOfNotNull(
        sessionExpiryCookie(),
        gateExpiry.takeIf { it > 0 },
    ).maxOrNull()

    private fun sessionExpiryCookie(): Long? = client.cookieJar.loadForRequest(baseUrl.toHttpUrl())
        .firstOrNull { it.name == SESSION_COOKIE }
        ?.value
        ?.toLongOrNull()

    override suspend fun getRelatedMangaList(manga: SManga): List<SManga> {
        val document = fetchDocument(getMangaUrl(manga))
        val sameCreators = document.select(".related-manga .related-reading-wrap").mapNotNull { item ->
            val link = item.selectFirst(".widget-title a") ?: item.selectFirst("a[href]") ?: return@mapNotNull null
            val path = link.seriesPath() ?: return@mapNotNull null
            val title = link.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                ?: item.selectFirst("img")?.attrOrNull("alt")?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            SManga(url = path, title = title, thumbnailUrl = item.selectFirst("img")?.cover())
        }
        val scanWorks = document.select("a.xyaoi-scan-work-item").mapNotNull { link ->
            val path = link.seriesPath() ?: return@mapNotNull null
            val title = link.attrOrNull("title")?.takeIf { it.isNotBlank() }
                ?: link.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            SManga(url = path, title = title, thumbnailUrl = link.selectFirst("img")?.cover())
        }
        return (sameCreators + scanWorks).distinctBy { it.url }
    }

    override fun getFilterList(data: JsonElement?): FilterList {
        val genres = (data as? JsonArray)?.mapNotNull { entry ->
            val obj = entry as? JsonObject ?: return@mapNotNull null
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val slug = (obj["slug"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Genre(name, slug)
        }.orEmpty()
        return FilterList(
            buildList {
                add(SortFilter())
                add(StatusFilter())
                if (genres.isNotEmpty()) add(GenreFilter(genres))
            },
        )
    }

    override suspend fun fetchFilterData(): JsonElement {
        val document = fetchDocument(getHomeUrl())
        if (document.isCloudflareChallenge()) throw IOException(CLOUDFLARE_BLOCKED)
        return buildJsonArray {
            document.select("[data-genre]").mapNotNull { element ->
                val slug = element.attrOrNull("data-genre")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val name = element.selectFirst("span:not(.xyaoi-genre-count)")?.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: element.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return@mapNotNull null
                Genre(name, slug)
            }.distinctBy { it.slug }.forEach { genre ->
                add(
                    buildJsonObject {
                        put("name", genre.name)
                        put("slug", genre.slug)
                    },
                )
            }
        }
    }

    private suspend fun fetchDocument(url: String, fetch: Fetch = Fetch.DOCUMENT): Document {
        clearance.ensure()
        return try {
            fetchDocumentAttempt(url, fetch)
        } catch (e: IOException) {
            if (!e.isCloudflareFailure()) throw e
            clearance.ensure(force = true)
            fetchDocumentAttempt(url, fetch)
        }
    }

    private suspend fun fetchDocumentAttempt(url: String, fetch: Fetch): Document {
        val body = try {
            client.get(url, fetch).use { response -> response.body?.string().orEmpty() }
        } catch (e: HttpException) {
            if (e.code == 403 || e.code == 503) throw IOException(CLOUDFLARE_BLOCKED, e)
            throw e
        }
        if (isCloudflareChallengeBody(body)) throw IOException(CLOUDFLARE_BLOCKED)
        val document = body.asJsoup(url)
        if (document.isCloudflareChallenge()) throw IOException(CLOUDFLARE_BLOCKED)
        return document
    }

    private fun Throwable.isCloudflareFailure(): Boolean = generateSequence(this) { it.cause }.any { cause ->
        cause.javaClass.simpleName.contains("Cloudflare", ignoreCase = true) ||
            cause.message?.contains("Cloudflare", ignoreCase = true) == true ||
            cause.message == CLOUDFLARE_BLOCKED
    }

    private fun seriesUrl(chapter: SChapter): HttpUrl {
        val mangaPath = chapter.memo.getStringOrNull("mangaPath") ?: return baseUrl.toHttpUrl()
        return baseUrl.toHttpUrl().newBuilder().encodedPath(mangaPath).build()
    }

    private class ReaderChapter(val url: String, val siteKey: String)

    companion object {
        private const val SESSION_COOKIE = "xy_sl_exp"
        private const val SESSION_MARGIN_SECONDS = 120L
        private const val DEFAULT_GATE_SECONDS = 3600L
        private const val COOKIE_TTL_MS = 7L * 24 * 60 * 60 * 1000
        private const val LIBRARY_REFUSED = "A biblioteca do site recusou o pedido, tente novamente"
        private const val GATE_REFUSED = "O site não liberou as imagens do capítulo, tente novamente"
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
    }
}

internal fun parseCatalogCards(document: Document): List<SManga> {
    val links = document.select("a.xyaoi-card-thumb-link, a.xyaoi-card-link, a[href]:has(img[alt])")
    return links.mapNotNull { link ->
        val path = link.seriesPath() ?: return@mapNotNull null
        val image = link.selectFirst("img") ?: return@mapNotNull null
        val title = image.attrOrNull("alt")?.takeIf { it.isNotBlank() }
            ?: link.parent()?.selectFirst("a[href]:not(.xyaoi-card-thumb-link)")?.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            ?: link.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            ?: return@mapNotNull null
        SManga(
            url = path,
            title = title,
            thumbnailUrl = image.cover(),
            status = (link.selectFirst("[class*=status]")?.text()).toStatus(),
        )
    }.distinctBy { it.url }
}

internal fun parseMangaDetails(document: Document): SManga {
    val location = document.location().toHttpUrlOrNull()
        ?: document.baseUri().toHttpUrlOrNull()
        ?: throw IOException("Não foi possível identificar a obra (layout alterado)")
    val title = document.selectFirst("h1")?.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        ?: document.selectFirst("meta[property=og:title]")?.attrOrNull("content")?.trim()?.takeIf { it.isNotEmpty() }
        ?: throw IOException("Não foi possível ler os detalhes da obra (layout alterado)")
    val synopsis = document.selectFirst(".xyaoi-synopsis-text, .summary_content, .entry-content")
    return SManga(
        url = location.encodedPath,
        title = title,
        author = document.select("a[href*=/author/]").eachText().joinToString().trim().ifEmpty { null },
        artist = document.select("a[href*=/artist/]").eachText().joinToString().trim().ifEmpty { null },
        status = document.property("STATUS").toStatus(),
        thumbnailUrl = document.selectFirst(".xyaoi-cover-img, meta[property=og:image]")?.let { element ->
            if (element.tagName() == "meta") element.attrOrNull("content") else element.cover()
        },
        description = MarkdownDescription.Builder()
            .description(synopsis)
            .field("Lançamento", document.property("LANÇAMENTO"))
            .field("Classificação", document.property("CLASSIFICAÇÃO"))
            .field("Info", document.property("INFO"))
            .altTitles(
                document.selectFirst("#xyaoi-alt-content, .xyaoi-alt-titles-body")?.text()
                    ?.split(ALT_TITLE_SEPARATOR)?.map(String::trim)?.filter(String::isNotEmpty).orEmpty(),
                "Nomes alternativos",
            )
            .build(),
        genres = buildList {
            document.property("TIPO")?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
            addAll(document.select("a[rel=tag][href*='?genre=']").eachText().map(String::trim).filter(String::isNotEmpty))
        }.distinct(),
    )
}

internal fun parseChapters(document: Document): List<SChapter> {
    val mangaUrl = document.location().toHttpUrlOrNull()
        ?: document.baseUri().toHttpUrlOrNull()
        ?: return emptyList()
    val mangaPath = mangaUrl.encodedPath
    val scan = document.property("SCAN")?.trim()?.takeIf { it.isNotEmpty() }
    val currentRows = document.select("a.xyaoi-chapter-row")
    val rows = currentRows.ifEmpty {
        document.select("li > a[href], .wp-manga-chapter a[href], .chapter-item a[href], a.xyaoi-chap-link[href]")
    }
    val key = chapterAttributeKey(document)
    val chapters = rows.mapNotNull { row ->
        val decodedItem = decodeChapterItem(row, key)
        val slug = chapterSlugFromHref(row, mangaUrl, mangaPath)
            ?: decodedItem?.second?.takeIf { it.isNotBlank() }
            ?: chapterSlugFromAttributes(row, key, mangaUrl, mangaPath)
            ?: return@mapNotNull null
        val name = chapterName(row) ?: decodedItem?.third?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        SChapter(
            url = slug,
            name = name,
            chapterNumber = parseChapterNumber(name, slug),
            scanlators = listOfNotNull(scan),
            dateUpload = parseDate(row.selectFirst("time")?.textOrNull()?.trim()),
            thumbnail = row.selectFirst(".xyaoi-chapter-thumb-wrapper:not(.has-fallback) img")?.cover()?.let { SChapter.Thumbnail(it) },
            memo = buildJsonObject { put("mangaPath", mangaPath) },
        )
    }.distinctBy { it.url }
    if (rows.isNotEmpty() && chapters.isEmpty()) {
        throw IOException("Não foi possível ler a lista de capítulos, atualize a extensão")
    }
    return chapters
}

private fun chapterAttributeKey(document: Document): String? {
    val wrapper = document.selectFirst(".xyaoi-chapters-wrapper") ?: return null
    val attrs = wrapper.attributes().map { it.key to it.value }
    return attrs.firstOrNull { (name, value) -> name.startsWith("data-") && value.isNotBlank() && !isHexString(value) }?.second
        ?: attrs.firstOrNull { (name, _) -> name.startsWith("data-") }?.second
}

private fun chapterSlugFromHref(row: Element, mangaUrl: HttpUrl, mangaPath: String): String? {
    val href = row.absUrl("href").ifBlank { row.attrOrNull("href").orEmpty() }
    return chapterSlugFromUrl(href, mangaUrl, mangaPath)
}

private fun chapterSlugFromAttributes(row: Element, key: String?, mangaUrl: HttpUrl, mangaPath: String): String? {
    for (attribute in row.attributes()) {
        val value = attribute.value.trim()
        if (value.isEmpty()) continue
        val candidates = buildList {
            if (value.startsWith("/") || value.startsWith("http://", true) || value.startsWith("https://", true)) add(value)
            if (key != null && (isHexString(value) || attribute.key.startsWith("data-"))) {
                decodeXorHex(value, key, 13)?.let(::add)
            }
            decodeReversedBase64(value)?.let(::add)
        }
        candidates.firstNotNullOfOrNull { chapterSlugFromUrl(it, mangaUrl, mangaPath)?.let { slug -> slug } }?.let { return it }
    }
    return null
}

private fun decodeChapterItem(row: Element, key: String?): Triple<String?, String?, String?>? {
    val parent = row.parent()
    val elements = listOfNotNull(parent) + parent?.select("li[data-p_], li[data-]").orEmpty()
    for (element in elements) {
        for (attribute in element.attributes()) {
            val value = attribute.value.trim()
            if (key == null || !isHexString(value)) continue
            val decoded = decodeXorHex(value, key, 13) ?: continue
            val json = parseJsonOrNull(decoded) as? JsonArray ?: continue
            val values = json.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            if (values.size >= 3) return Triple(values[0], values[1], values[2])
        }
    }
    return null
}

private fun chapterSlugFromUrl(value: String, mangaUrl: HttpUrl, mangaPath: String): String? {
    val url = value.trim().toHttpUrlOrNull() ?: return null
    if (url.host != mangaUrl.host) return null
    val path = url.encodedPath
    if (!path.startsWith(mangaPath) || path == mangaPath) return null
    val slug = path.removePrefix(mangaPath).trimEnd('/')
    if (slug.isEmpty() || '/' in slug) return null
    return slug
}

private fun chapterName(row: Element): String? {
    val spans = row.select("header > span").filterNot { span ->
        span.classNames().any { it.startsWith("xyaoi-chap-") } ||
            span.text().trim().equals("NOVO", true) ||
            span.text().trim().equals("Lido", true)
    }
    val fromSpans = spans.joinToString(" ") { it.text().trim() }.trim()
    if (fromSpans.isNotEmpty()) return fromSpans
    return row.selectFirst("header > *")?.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        ?: row.attrOrNull("title")?.trim()?.takeIf { it.isNotEmpty() }
}

internal fun parseChapterNumber(name: String?, slug: String?): Float {
    val sources = listOfNotNull(name, slug)
    val labeled = Regex("""(?i)cap[ií]tulo\s*(\d+(?:[.,]\d+)?)""")
    val compact = Regex("""(?i)(?:^|[-_/])cap(?:itulo)?[-_ ]*(\d+(?:[.,]\d+)?)""")
    for (source in sources) {
        labeled.find(source)?.groupValues?.get(1)?.replace(',', '.')?.toFloatOrNull()?.let { return it }
        compact.find(source)?.groupValues?.get(1)?.replace(',', '.')?.toFloatOrNull()?.let { return it }
    }
    return Regex("""\d+(?:\.\d+)?""").find(slug.orEmpty())?.value?.toFloatOrNull() ?: -1.0f
}

internal fun parseDate(date: String?): Long {
    val value = date?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return 0L
    val amount = AGO_REGEX.find(value)?.groupValues?.get(1)?.toLongOrNull() ?: return DATE_FORMAT.tryParseDate(value, SITE_ZONE)
    val unit = when {
        "minuto" in value -> ChronoUnit.MINUTES
        "hora" in value -> ChronoUnit.HOURS
        "dia" in value -> ChronoUnit.DAYS
        else -> return 0L
    }
    return ZonedDateTime.now(ZoneOffset.UTC).minus(amount, unit).toInstant().toEpochMilli()
}

private fun Document.property(label: String): String? = selectFirst(":matchesOwn(^$label$) + *:not(:containsOwn(Não informado))")?.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }

private fun Element.seriesPath(): String? {
    val url = absUrl("href").toHttpUrlOrNull() ?: attrOrNull("href")?.toHttpUrlOrNull() ?: return null
    return url.encodedPath.takeIf { SERIES_PATH.matches(it) }
}

private fun Element.cover(): String? = coverImageUrl()?.replace(RESIZED_REGEX, "")

internal fun String?.toStatus(): SManga.Status {
    val status = this?.lowercase() ?: return SManga.Status.UNKNOWN
    return when {
        "andamento" in status -> SManga.Status.ONGOING
        "conclu" in status -> SManga.Status.COMPLETED
        "hiatus" in status || "hiato" in status -> SManga.Status.ON_HIATUS
        else -> SManga.Status.UNKNOWN
    }
}

internal fun resolveChapterUrl(baseUrl: String, chapter: SChapter): String {
    val rawUrl = chapter.url.trim()
    if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) return rawUrl
    if (rawUrl.startsWith("/")) return baseUrl.trimEnd('/') + rawUrl
    val mangaPath = chapter.memo.getStringOrNull("mangaPath") ?: throw IOException("Atualize a lista de capítulos")
    return baseUrl.toHttpUrl().newBuilder().encodedPath(mangaPath).addPathSegment(rawUrl.trim('/')).addPathSegment("").build().toString()
}

internal fun buildImageRequest(
    page: Page,
    userAgent: String?,
    siteHeaders: Map<String, String> = emptyMap(),
): Request {
    require('\n' !in page.url && '\r' !in page.url) { "XXX Yaoi: referência de capítulo inválida." }
    val rawUrl = page.url.toHttpUrlOrNull()
        ?: throw IllegalArgumentException("XXX Yaoi: referência de capítulo inválida.")
    require(rawUrl.username.isEmpty() && rawUrl.password.isEmpty()) { "XXX Yaoi: referência de capítulo inválida." }
    val chapterUrl = rawUrl.newBuilder().fragment(null).build()
    val rawImageUrl = page.imageUrl?.trim()
        ?.takeIf { it.isNotEmpty() && '\n' !in it && '\r' !in it }
        ?: throw IllegalArgumentException("XXX Yaoi: endereço de imagem inválido.")
    val imageUrl = rawImageUrl.toHttpUrlOrNull()
        ?.takeIf { (it.scheme == "http" || it.scheme == "https") && it.username.isEmpty() && it.password.isEmpty() }
        ?: throw IllegalArgumentException("XXX Yaoi: endereço de imagem inválido.")
    return Request.Builder()
        .url(imageUrl)
        .headers(
            Headers.Builder().apply {
                userAgent?.let { set("User-Agent", it) }
                set("Accept", "image/*")
                set("Referer", chapterUrl.toString())
                siteHeaders.forEach { (name, value) ->
                    if (name.isNotBlank() && '\n' !in name && '\r' !in name && '\n' !in value && '\r' !in value) {
                        add(name, value)
                    }
                }
            }.build(),
        )
        .get()
        .build()
}

internal class TransientRetryInterceptor(
    private val maxRetries: Int = 2,
    private val sleepMs: (Long) -> Unit = { Thread.sleep(it) },
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        var attempt = 0
        var response = chain.proceed(request)
        if (request.method != "GET") return response
        while (attempt < maxRetries && response.code in RETRY_CODES && !chain.call().isCanceled()) {
            // Leave Cloudflare challenges unhandled here so WebView challenge recovery handles them cleanly.
            if (response.isCloudflareChallengeResponse()) break
            val waitMs = retryDelayMs(response, attempt)
            response.close()
            attempt++
            sleepMs(waitMs)
            if (chain.call().isCanceled()) throw IOException("Request canceled")
            response = chain.proceed(request)
        }
        return response
    }

    private fun Response.isCloudflareChallengeResponse(): Boolean {
        if (header("cf-mitigated") == "challenge") return true
        if (code != 403 && code != 503) return false
        val snippet = runCatching { peekBody(4096).string() }.getOrDefault("")
        return "_cf_chl_opt" in snippet || "Just a moment" in snippet
    }

    private fun retryDelayMs(response: Response, attempt: Int): Long {
        val retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()
        if (retryAfter != null && retryAfter in 1..3) return retryAfter * 1000L
        return if (attempt == 0) 400L else 900L
    }

    companion object {
        private val RETRY_CODES = setOf(429, 502, 503, 504)
    }
}

internal class ImageContentInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        val expectsImage = request.header("Accept")?.contains("image/", ignoreCase = true) == true
        if (!expectsImage || !response.isSuccessful) return response
        val contentType = response.header("Content-Type")?.lowercase().orEmpty()
        if (contentType.startsWith("text/") || contentType.startsWith("application/xhtml") || contentType.startsWith("application/json")) {
            response.close()
            throw IOException("XXX Yaoi: resposta inesperada ($contentType) ao baixar imagem.")
        }
        return response
    }
}

private fun origin(url: String): String = url.toHttpUrlOrNull()?.let { parsed ->
    val port = if (parsed.port == HttpUrl.defaultPort(parsed.scheme)) "" else ":${parsed.port}"
    "${parsed.scheme}://${parsed.host}$port"
} ?: url.trimEnd('/')

private fun totalPages(document: Document): Int {
    document.selectFirst("#xyaoi-pagination-wrap[data-total-pages]")?.attrOrNull("data-total-pages")?.toIntOrNull()
        ?.takeIf { it > 0 }?.let { return it }
    document.selectFirst("[data-total-pages]")?.attrOrNull("data-total-pages")?.toIntOrNull()
        ?.takeIf { it > 0 }?.let { return it }
    return document.select("button[data-page]").mapNotNull { it.attrOrNull("data-page")?.toIntOrNull() }.maxOrNull()?.takeIf { it > 0 } ?: 1
}

private fun hasLibraryMarkup(document: Document): Boolean = document.selectFirst("#xyaoi-cards-container, .xyaoi-grid-wrapper, .xyaoi-filter-box, .xyaoi-cards-grid") != null

internal fun LibraryConfig.checksum(page: Int, search: String, status: String, genre: String): Int = page * pageFactor +
    search.codePointCount(0, search.length) * searchFactor +
    status.length * statusFactor +
    genre.length * genreFactor +
    checksumBase

private val SERIES_PATH = Regex("""^/bl/[^/]+/$""")
private val RESIZED_REGEX = Regex("""-\d+x\d+(?=\.\w+$)""")
private val AGO_REGEX = Regex("""^(\d+) .+ atrás$""")
private val ALT_TITLE_SEPARATOR = Regex("""[,;]""")
private val SITE_ZONE: ZoneId = ZoneId.of("America/Sao_Paulo")
private val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.ROOT).withZone(SITE_ZONE)
