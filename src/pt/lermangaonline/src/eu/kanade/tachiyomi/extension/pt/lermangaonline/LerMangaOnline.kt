package eu.kanade.tachiyomi.extension.pt.lermangaonline

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.fetch
import keiyoushi.network.get
import keiyoushi.network.rateLimit
import keiyoushi.source.KeiSource
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.source.model.SMangaUpdate
import keiyoushi.utils.asJsoup
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp", "svg", "jxl")
private val BLOCKING_HTTP_CODES = setOf(403, 429, 503)

@Source
abstract class LerMangaOnline : KeiSource() {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = apply {
        rateLimit(permits = 2, period = 1.seconds, interval = 500.milliseconds) { url ->
            shouldRateLimitLerMangaOnline(url, baseUrl)
        }
    }

    override fun getImageRequest(page: Page): Request {
        val imageUrl = page.imageUrl
        if (imageUrl.isNullOrBlank()) {
            return super.getImageRequest(page)
        }
        return buildLerMangaOnlineImageRequest(imageUrl, baseUrl, headers)
    }

    // ============================== Popular ==============================

    override suspend fun getPopularMangaList(page: Int): MangasPage {
        if (page == 1) {
            val mangas = mutableListOf<SManga>()

            // 1. Top ranking items from aside.mlo-ranking on homepage (most viewed manga)
            try {
                val homeDoc = client.get(baseUrl, headers = headers, fetch = Fetch.DOCUMENT).asJsoup()
                homeDoc.select("aside.mlo-ranking ol li").forEach { li ->
                    val link = li.selectFirst("h3 a") ?: li.selectFirst("a.mlo-rank-cover") ?: return@forEach
                    val title = li.selectFirst("h3 a")?.text() ?: link.text()
                    val href = link.attr("abs:href").ifEmpty { return@forEach }
                    val img = li.selectFirst("img")
                    mangas.add(
                        SManga.create().apply {
                            this.url = cleanMangaUrl(href, baseUrl)
                            this.title = cleanMangaTitle(title)
                            this.thumbnailUrl = extractCoverUrl(img, baseUrl)
                        },
                    )
                }

                // Featured mangas from homepage sections
                homeDoc.select("section.mlo-featured-section .mlo-card, .mlo-featured .mlo-card").forEach { card ->
                    val manga = parseMangaCard(card, baseUrl)
                    if (manga != null) mangas.add(manga)
                }
            } catch (e: Exception) {
                if (e.isCloudflareOrBlockingError()) throw e
            }

            // 2. Supplement with items from /manga/ to provide a full page of 24+ works
            try {
                val catalogDoc = client.get("$baseUrl/manga/", headers = headers, fetch = Fetch.DOCUMENT.from("$baseUrl/")).asJsoup()
                catalogDoc.select("article.mlo-card").mapNotNull { card ->
                    parseMangaCard(card, baseUrl)
                }.forEach { mangas.add(it) }
            } catch (e: Exception) {
                if (e.isCloudflareOrBlockingError()) throw e
            }

            val distinctMangas = mangas.distinctBy { it.url }
            return MangasPage(distinctMangas, hasNextPage = distinctMangas.isNotEmpty())
        }

        // For page > 1: catalog from /manga/page/$page/
        val url = "$baseUrl/manga/page/$page/"
        val document = client.get(url, headers = headers, fetch = Fetch.DOCUMENT.from("$baseUrl/manga/")).asJsoup()
        val mangas = document.select("article.mlo-card").mapNotNull { card ->
            parseMangaCard(card, baseUrl)
        }.distinctBy { it.url }

        val hasNextPage = document.selectFirst(".page-numbers a.next, .page-numbers a:contains(Próximo), a.next") != null
        return MangasPage(mangas, hasNextPage)
    }

    // ============================== Latest ===============================

    override suspend fun getLatestMangaList(page: Int): MangasPage {
        val url = if (page == 1) {
            "$baseUrl/manga/"
        } else {
            "$baseUrl/manga/page/$page/"
        }

        val document = client.get(url, headers = headers, fetch = Fetch.DOCUMENT.from("$baseUrl/")).asJsoup()
        val mangas = document.select("article.mlo-card").mapNotNull { card ->
            parseMangaCard(card, baseUrl)
        }.distinctBy { it.url }

        val hasNextPage = document.selectFirst(".page-numbers a.next, .page-numbers a:contains(Próximo), a.next") != null
        return MangasPage(mangas, hasNextPage)
    }

    // ============================== Search & Filters =====================

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val trimmedQuery = query.trim()

        if (trimmedQuery.isNotEmpty()) {
            val encodedQuery = encodeQuery(trimmedQuery)
            val url = if (page == 1) {
                "$baseUrl/?s=$encodedQuery"
            } else {
                "$baseUrl/page/$page/?s=$encodedQuery"
            }

            val document = client.get(url, headers = headers, fetch = Fetch.DOCUMENT.from("$baseUrl/")).asJsoup()
            val mangas = document.select("article.mlo-card, article.mlo-release-card, .mlo-search-results article, article").mapNotNull { card ->
                parseMangaCard(card, baseUrl)
            }.distinctBy { it.url }

            val hasNextPage = document.selectFirst(".page-numbers a.next, a.next") != null
            return MangasPage(mangas, hasNextPage)
        }

        var selectedGenre: String? = null
        var selectedType: String? = null

        for (filter in filters) {
            when (filter) {
                is GenreFilter -> {
                    if (filter.selected.isNotEmpty() && filter.selected != "ALL") {
                        selectedGenre = filter.selected
                    }
                }
                is TypeFilter -> {
                    if (filter.selected.isNotEmpty() && filter.selected != "ALL") {
                        selectedType = filter.selected
                    }
                }
                else -> {}
            }
        }

        val targetUrl = when {
            selectedGenre != null -> {
                if (page == 1) "$baseUrl/genero/$selectedGenre/" else "$baseUrl/genero/$selectedGenre/page/$page/"
            }
            selectedType == "manhwa" -> {
                if (page == 1) "$baseUrl/manhwa/" else "$baseUrl/manhwa/page/$page/"
            }
            else -> {
                if (page == 1) "$baseUrl/manga/" else "$baseUrl/manga/page/$page/"
            }
        }

        val document = client.get(targetUrl, headers = headers, fetch = Fetch.DOCUMENT.from("$baseUrl/")).asJsoup()
        val mangas = document.select("article.mlo-card, article.mlo-release-card, article").mapNotNull { card ->
            parseMangaCard(card, baseUrl)
        }.distinctBy { it.url }

        val hasNextPage = document.selectFirst(".page-numbers a.next, a.next") != null
        return MangasPage(mangas, hasNextPage)
    }

    // ============================== Manga by URL =========================

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        val path = url.encodedPath
        if (path.startsWith("/manga/")) {
            val slug = path.substringAfter("/manga/").trim('/')
            if (slug.isNotEmpty()) {
                return SManga.create().apply {
                    this.url = "/manga/$slug/"
                    this.title = slug
                }
            }
        }
        return null
    }

    // ============================== Manga Details & Chapters =============

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val fullUrl = "$baseUrl${if (manga.url.startsWith("/")) "" else "/"}${manga.url}"
        val document = client.get(fullUrl, headers = headers, fetch = Fetch.DOCUMENT.from("$baseUrl/")).asJsoup()

        val sManga = if (fetchDetails) {
            manga.apply {
                val h1 = document.selectFirst("h1.mlo-manga-title, .mlo-manga-head h1, h1")
                if (h1 != null) {
                    title = cleanMangaTitle(h1.text())
                }

                val coverImg = document.selectFirst("img.mlo-manga-cover, .mlo-manga-cover img, .mlo-cover img")
                val coverUrl = extractCoverUrl(coverImg, baseUrl)
                if (!coverUrl.isNullOrBlank()) {
                    thumbnailUrl = coverUrl
                }

                // Description: skip editorial intro if story text exists
                val descParas = document.select(".mlo-prose p:not(.mlo-editorial-intro), .mlo-synopsis p")
                val descText = descParas.joinToString("\n\n") { it.text().trim() }.ifBlank {
                    document.selectFirst(".mlo-prose, .mlo-synopsis")?.text()?.trim()
                }
                description = descText?.ifEmpty { null }

                // Genres
                val genreElements = document.select(".mlo-genres a, a[href*='/genero/']")
                val genreList = genreElements.map { it.text().trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("+18") }
                    .distinct()
                genre = genreList.joinToString(", ").ifEmpty { null }

                // Metadata list
                document.select("dl div").forEach { div ->
                    val dt = div.selectFirst("dt")?.text()?.trim()?.lowercase(Locale.ROOT) ?: return@forEach
                    val dd = div.selectFirst("dd")?.text()?.trim() ?: return@forEach

                    when {
                        dt.contains("status") -> status = parseStatus(dd)
                        dt.contains("tipo") && (genre == null || !genre!!.contains(dd, ignoreCase = true)) -> {
                            val currentGenre = genre
                            genre = if (currentGenre.isNullOrEmpty()) dd else "$currentGenre, $dd"
                        }
                        dt.contains("autor") -> author = dd
                        dt.contains("artista") -> artist = dd
                    }
                }
            }
        } else {
            manga
        }

        val chapterList = if (fetchChapters) {
            fetchFullChapterList(document, fullUrl)
        } else {
            chapters
        }

        return SMangaUpdate(sManga, chapterList)
    }

    private suspend fun fetchFullChapterList(initialDoc: Document, mangaUrl: String): List<SChapter> {
        val chapters = mutableListOf<SChapter>()
        val seenUrls = mutableSetOf<String>()

        fun extractFromDoc(doc: Document) {
            doc.select("li[data-chapter-number]").forEach { li ->
                val link = li.selectFirst("a") ?: return@forEach
                val href = link.attr("abs:href").ifEmpty { return@forEach }
                val relativeUrl = cleanChapterUrl(href, baseUrl)
                if (!seenUrls.add(relativeUrl)) return@forEach

                val rawNumber = li.attr("data-chapter-number").toDoubleOrNull()
                val strong = li.selectFirst("strong")
                val rawTitle = strong?.text() ?: link.text()
                val timeEl = li.selectFirst("time")
                val dateStr = timeEl?.attr("datetime") ?: timeEl?.text()

                chapters.add(
                    SChapter.create().apply {
                        url = relativeUrl
                        name = cleanChapterName(rawNumber, rawTitle)
                        chapterNumber = rawNumber?.toFloat() ?: -1f
                        dateUpload = parseIsoDate(dateStr)
                    },
                )
            }
        }

        extractFromDoc(initialDoc)

        // Try fast AJAX batch loading if config is present
        val config = extractChapterConfig(initialDoc)
        val ajaxUrl = config?.ajaxUrl
        val mangaId = config?.mangaId
        val total = config?.total?.toIntOrNull() ?: 0
        val perPage = config?.perPage?.toIntOrNull() ?: 25

        var nextFallbackPage = 2

        if (!ajaxUrl.isNullOrEmpty() && !mangaId.isNullOrEmpty()) {
            if (total > perPage) {
                val totalPages = (total + perPage - 1) / perPage
                for (page in 2..totalPages) {
                    val url = "$ajaxUrl?action=mlo_chapter_batch_1138&manga_id=$mangaId&page=$page"
                    val batchDto = try {
                        val resp = client.get(url, headers = headers, fetch = Fetch.XHR.from(mangaUrl)).use { it.body.string() }
                        json.decodeFromString<LerMangaOnlineChapterBatchDto>(resp)
                    } catch (e: Exception) {
                        if (e.isCloudflareOrBlockingError()) throw e
                        break
                    }

                    val html = batchDto.data?.html.orEmpty()
                    if (!batchDto.success || html.isBlank()) {
                        break
                    }

                    val beforeSize = chapters.size
                    val fragmentDoc = Jsoup.parseBodyFragment(html, baseUrl)
                    extractFromDoc(fragmentDoc)
                    if (chapters.size == beforeSize) {
                        break
                    }

                    nextFallbackPage = page + 1
                    if (batchDto.data?.hasMore == false) {
                        break
                    }
                }

                if (hasAllChapters(chapters.size, total)) {
                    return chapters
                }
            } else {
                // All chapters fit on page 1
                return chapters
            }
        }

        // Fallback: standard pagination via ?cap_page=
        var hasNext = initialDoc.selectFirst(".mlo-chapter-pagination a.next, a.mlo-chapter-loadmore__button[data-mlo-chapter-next]") != null
        val baseCleanUrl = mangaUrl.substringBefore("?").trimEnd('/')
        var page = nextFallbackPage

        while (hasNext) {
            val pageUrl = "$baseCleanUrl/?cap_page=$page"
            try {
                val pageDoc = client.get(pageUrl, headers = headers, fetch = Fetch.DOCUMENT.from(mangaUrl)).asJsoup()
                val initialSize = chapters.size
                extractFromDoc(pageDoc)

                if (chapters.size == initialSize) {
                    break
                }

                hasNext = pageDoc.selectFirst(".mlo-chapter-pagination a.next, a.mlo-chapter-loadmore__button[data-mlo-chapter-next]") != null
                page++
            } catch (e: Exception) {
                if (e.isCloudflareOrBlockingError()) throw e
                break
            }
        }

        return chapters
    }

    private fun extractChapterConfig(doc: Document): LerMangaOnlineChapterConfigDto? {
        val regex = Regex("""var\s+MLO_CHAPTER_LOAD_1138\s*=\s*(\{.*?\});""", RegexOption.DOT_MATCHES_ALL)
        for (script in doc.select("script:not([src])")) {
            val data = script.data()
            if (data.contains("MLO_CHAPTER_LOAD_1138")) {
                val match = regex.find(data)
                if (match != null) {
                    return try {
                        json.decodeFromString<LerMangaOnlineChapterConfigDto>(match.groupValues[1])
                    } catch (_: Exception) {
                        null
                    }
                }
            }
        }
        return null
    }

    // ============================== Pages ================================

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterUrl = chapter.url
        val fullUrl = if (chapterUrl.startsWith("http")) {
            chapterUrl
        } else {
            "$baseUrl${if (chapterUrl.startsWith("/")) "" else "/"}$chapterUrl"
        }

        val html = client.get(fullUrl, headers = headers, fetch = Fetch.DOCUMENT.from("$baseUrl/")).use { it.body.string() }
        val document = Jsoup.parse(html, baseUrl)

        // 1. Check for inline JSON script with {"pages": [...], "originals": [...]}
        for (script in document.select("script:not([src])")) {
            val text = script.data().trim()
            if (text.contains("\"pages\":")) {
                val firstBrace = text.indexOf('{')
                val lastBrace = text.lastIndexOf('}')
                if (firstBrace != -1 && lastBrace > firstBrace) {
                    val jsonStr = text.substring(firstBrace, lastBrace + 1)
                    try {
                        val readerDto = json.decodeFromString<LerMangaOnlineReaderDto>(jsonStr)
                        // Prioritize 'originals' as they directly load with HTTP 200 without 403 proxy blocks
                        val pageUrls = if (readerDto.originals.isNotEmpty()) {
                            readerDto.originals
                        } else {
                            readerDto.pages
                        }

                        val validPages = pageUrls.filter { it.isNotBlank() }
                        if (validPages.isNotEmpty()) {
                            return validPages.mapIndexed { index, url -> Page(index, imageUrl = url.trim()) }
                        }
                    } catch (_: Exception) {}
                }
            }
        }

        // 2. Fallback: Parse from HTML figures
        val pages = mutableListOf<Page>()

        document.select(".mlo-reader-page, figure[data-page]").forEachIndexed { index, figure ->
            val img = figure.selectFirst("img") ?: return@forEachIndexed
            val rawFallback = img.attr("data-mlo-page-urls")
            var imageUrl: String? = null

            if (rawFallback.isNotBlank()) {
                val unescaped = rawFallback.replace("""\/""", "/")
                val match = Regex("""https?://[^\s"'\]]+""").find(unescaped)
                if (match != null) {
                    imageUrl = match.value
                }
            }

            if (imageUrl.isNullOrBlank()) {
                imageUrl = img.attr("abs:src").ifEmpty { img.attr("src") }
            }

            if (!imageUrl.isNullOrBlank()) {
                pages.add(Page(index, imageUrl = imageUrl.trim()))
            }
        }

        if (pages.isNotEmpty()) {
            return pages
        }

        throw Exception("Nenhuma página encontrada para este capítulo.")
    }

    // ============================== Filter Fetching ======================

    override val supportsFilterFetching: Boolean get() = true

    override suspend fun fetchFilterData(): JsonElement {
        val document = client.get("$baseUrl/generos/", headers = headers, fetch = Fetch.DOCUMENT.from("$baseUrl/")).asJsoup()
        val genreDtos = document.select("a[href*='/genero/']").mapNotNull { a ->
            val href = a.attr("abs:href")
            val slug = href.substringAfter("/genero/").trim('/')
            val text = a.text().trim()
            val name = text.replace(Regex("""\s*\d+\s*obras.*$""", RegexOption.IGNORE_CASE), "").trim()
            if (slug.isNotEmpty() && name.isNotEmpty() && !name.startsWith("+18")) {
                LerMangaOnlineGenreDto(name, slug)
            } else {
                null
            }
        }.distinctBy { it.slug }

        val jsonString = json.encodeToString(genreDtos)
        return json.parseToJsonElement(jsonString)
    }

    override fun getFilterList(data: JsonElement?): FilterList = LerMangaOnlineFilters.get(data)

    override fun getMangaUrl(manga: SManga): String = "$baseUrl${if (manga.url.startsWith("/")) "" else "/"}${manga.url}"

    override fun getChapterUrl(chapter: SChapter): String = "$baseUrl${if (chapter.url.startsWith("/")) "" else "/"}${chapter.url}"
}

internal fun shouldRateLimitLerMangaOnline(url: HttpUrl, baseUrl: String): Boolean {
    val siteHost = baseUrl.toHttpUrlOrNull()?.host ?: return false
    if (!url.host.equals(siteHost, ignoreCase = true)) return false
    val lastSegment = url.pathSegments.lastOrNull().orEmpty()
    val ext = if ('.' in lastSegment) lastSegment.substringAfterLast('.').lowercase(Locale.ROOT) else ""
    return ext !in IMAGE_EXTENSIONS
}

internal fun hasAllChapters(loadedCount: Int, totalExpected: Int): Boolean = totalExpected > 0 && loadedCount >= totalExpected

internal fun Throwable.isCloudflareOrBlockingError(): Boolean {
    if (this is CancellationException || this is IOException) return true
    if (this is HttpException && code in BLOCKING_HTTP_CODES) return true
    if (javaClass.simpleName.contains("Cloudflare", ignoreCase = true)) return true
    val msg = message.orEmpty()
    return msg.contains("HTTP error 403") || msg.contains("HTTP error 429") || msg.contains("HTTP error 503")
}

internal fun resolveImageFetchSite(imageUri: HttpUrl, baseUri: HttpUrl?): String {
    if (baseUri == null) return "cross-site"
    val imageHost = imageUri.host.lowercase(Locale.ROOT)
    val baseHost = baseUri.host.lowercase(Locale.ROOT)
    return when {
        imageUri.scheme.equals(baseUri.scheme, ignoreCase = true) &&
            imageHost == baseHost &&
            imageUri.port == baseUri.port -> "same-origin"
        imageHost == baseHost || imageHost.endsWith(".$baseHost") -> "same-site"
        else -> "cross-site"
    }
}

internal fun buildLerMangaOnlineImageRequest(imageUrl: String, baseUrl: String, baseHeaders: Headers? = null): Request {
    val trimmed = imageUrl.trim().replace(" ", "%20")
    val fullUrl = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
        trimmed
    } else {
        "$baseUrl${if (trimmed.startsWith("/")) "" else "/"}$trimmed"
    }

    val uri = fullUrl.toHttpUrlOrNull() ?: fullUrl.toHttpUrl()
    val baseUri = baseUrl.toHttpUrlOrNull()
    val builder = baseHeaders?.newBuilder() ?: Headers.Builder()

    builder
        // Keep Accept without image/avif to prevent decoder initialization errors.
        .set("Accept", "image/webp,image/png,image/jpeg,image/*;q=0.8")
        .set("Sec-Fetch-Dest", "image")
        .set("Sec-Fetch-Mode", "no-cors")
        .removeAll("Origin")

    val fetchSite = resolveImageFetchSite(uri, baseUri)
    val fetch = when (fetchSite) {
        "same-origin", "same-site" -> {
            builder.set("Referer", "$baseUrl/")
            Fetch.IMAGE.from("$baseUrl/")
        }
        else -> {
            builder.removeAll("Referer")
            Fetch.IMAGE
        }
    }
    builder.set("Sec-Fetch-Site", fetchSite)

    return Request.Builder()
        .url(uri)
        .headers(builder.build())
        .fetch(fetch)
        .get()
        .build()
}

internal fun cleanMangaTitle(rawTitle: String): String = rawTitle.trim()
    .replace(Regex("""^(?:Ler|Leia)\s+""", RegexOption.IGNORE_CASE), "")
    .replace(Regex("""\s+Online(?:\s+Gr[áa]tis)?$""", RegexOption.IGNORE_CASE), "")
    .trim()

internal fun cleanChapterName(number: Double?, rawTitle: String?): String {
    val numStr = if (number != null && number >= 0.0) {
        formatNumberString(number)
    } else {
        null
    }

    var cleanTitle = rawTitle?.replace(Regex("""\s+"""), " ")?.trim()?.ifEmpty { null }
    if (cleanTitle != null) {
        cleanTitle = cleanTitle
            .replace(Regex("""\b(?:NOVO|NOVA|HOT)\b""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""^▣\s*"""), "")
            .trim()
    }

    if (cleanTitle != null) {
        val lower = cleanTitle.lowercase(Locale.ROOT)
        if (lower == "prólogo" || lower == "prologo" ||
            lower == "especial" || lower == "one-shot" ||
            lower == "oneshot" || lower == "extra"
        ) {
            return cleanTitle
        }
    }

    if (numStr != null && numStr.isNotEmpty()) {
        val redundantPrefixRegex = Regex(
            """^(?:Cap[ií]tulo|Cap\.?)\s*""" + Regex.escape(numStr) + """\s*[:\-\s]*""",
            RegexOption.IGNORE_CASE,
        )
        val extra = cleanTitle?.replace(redundantPrefixRegex, "")
            ?.trim()
            ?.trim('-', ':', ' ')

        val redundantSecond = Regex(
            """^(?:Cap[ií]tulo|Cap\.?)\s*""" + Regex.escape(numStr) + """\s*$""",
            RegexOption.IGNORE_CASE,
        )

        return if (!extra.isNullOrEmpty() &&
            !extra.equals(numStr, ignoreCase = true) &&
            !extra.matches(redundantSecond)
        ) {
            "Cap. $numStr - $extra"
        } else {
            "Cap. $numStr"
        }
    }

    return cleanTitle ?: "Capítulo"
}

internal fun formatNumberString(number: Double): String = if (number % 1.0 == 0.0) {
    number.toLong().toString()
} else {
    number.toString()
}

internal fun extractCoverUrl(img: Element?, baseUrl: String): String? {
    if (img == null) return null
    val rawFallback = img.attr("data-mlo-cover-urls")
    if (rawFallback.isNotBlank()) {
        val unescaped = rawFallback.replace("""\/""", "/")
        val match = Regex("""https?://[^\s"'\]]+""").find(unescaped)
        if (match != null) {
            return match.value
        }
    }
    val absSrc = img.attr("abs:src")
    if (absSrc.isNotBlank()) return absSrc
    val src = img.attr("src")
    if (src.isNotBlank()) {
        return if (src.startsWith("http")) src else "$baseUrl${if (src.startsWith("/")) "" else "/"}$src"
    }
    return null
}

internal fun parseStatus(status: String?): SManga.Status = when (status?.trim()?.lowercase(Locale.ROOT)) {
    "em andamento", "em lançamento" -> SManga.Status.ONGOING
    "completo", "finalizado" -> SManga.Status.COMPLETED
    "em hiato", "hiato", "pausado" -> SManga.Status.ON_HIATUS
    "cancelado" -> SManga.Status.CANCELLED
    else -> SManga.Status.UNKNOWN
}

internal fun parseIsoDate(dateStr: String?): Long {
    if (dateStr.isNullOrBlank()) return 0L
    return try {
        val datePart = dateStr.substringBefore("+").substringBefore("Z").substringBefore(".")
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        sdf.parse(datePart)?.time ?: 0L
    } catch (_: Exception) {
        0L
    }
}

internal fun parseMangaCard(card: Element, baseUrl: String): SManga? {
    val link = card.selectFirst("h3.mlo-card-title a, h2 a, a.mlo-card-cover, a.mlo-release-cover, a[href*='/manga/']") ?: return null
    val href = link.attr("abs:href").ifEmpty { return null }
    if (!href.contains("/manga/")) return null

    val titleEl = card.selectFirst("h3.mlo-card-title a, h2 a") ?: link
    val rawTitle = titleEl.text().ifEmpty { link.attr("aria-label") }
    val img = card.selectFirst("img")

    return SManga.create().apply {
        this.url = cleanMangaUrl(href, baseUrl)
        this.title = cleanMangaTitle(rawTitle)
        this.thumbnailUrl = extractCoverUrl(img, baseUrl)
    }
}

internal fun cleanMangaUrl(url: String, baseUrl: String): String {
    val withoutDomain = if (url.startsWith(baseUrl)) url.substring(baseUrl.length) else url
    return "/${withoutDomain.trim('/')}/"
}

internal fun cleanChapterUrl(url: String, baseUrl: String): String {
    val withoutDomain = if (url.startsWith(baseUrl)) url.substring(baseUrl.length) else url
    return "/${withoutDomain.trim('/')}/"
}

private fun encodeQuery(query: String): String = try {
    URLEncoder.encode(query, "UTF-8")
} catch (_: Exception) {
    query
}
