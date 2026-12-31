package eu.kanade.tachiyomi.extension.pt.lermangas

import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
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
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.nodes.Document
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.LinkedHashMap
import java.util.Locale
import java.util.TimeZone
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val OBRA_CACHE_MAX_SIZE = 20
private const val OBRA_CACHE_TTL_MS = 60_000L

private val PAGINATION_TEXT_REGEX = Regex("""Página\s+(\d+)\s*/\s*(\d+)""", RegexOption.IGNORE_CASE)
private val CHAPTER_NUMBER_REGEX = Regex("""(?:cap(?:[íi]tulo)?\.?\s*|ch\.?\s*|-)(\d+(?:[.-]\d+)?)""", RegexOption.IGNORE_CASE)
private val DIACRITICS_REGEX = Regex("""\p{InCombiningDiacriticalMarks}+""")
private val NON_ALNUM_REGEX = Regex("""[^a-z0-9]+""")

internal data class CachedObra(
    val manga: SManga,
    val chapters: List<SChapter>,
    val cachedAtMs: Long,
)

@Source
abstract class LerMangas : KeiSource() {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val obraCache = object : LinkedHashMap<String, CachedObra>(OBRA_CACHE_MAX_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedObra>?): Boolean = size > OBRA_CACHE_MAX_SIZE
    }

    override fun Headers.Builder.configureHeaders(): Headers.Builder = apply {
        set("Origin", baseUrl)
    }

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = apply {
        rateLimit(permits = 3, period = 1.seconds, interval = 250.milliseconds) { url ->
            shouldRateLimitLerMangas(url, baseUrl)
        }
    }

    override fun getImageRequest(page: Page): Request {
        val imageUrl = page.imageUrl
        if (imageUrl.isNullOrBlank()) {
            return super.getImageRequest(page)
        }
        return buildLerMangasImageRequest(imageUrl, baseUrl, headers)
    }

    override fun getFilterList(data: JsonElement?): FilterList = buildLerMangasFilterList()

    // ============================== Popular ==============================

    override suspend fun getPopularMangaList(page: Int): MangasPage {
        val url = buildCatalogUrl(baseUrl, page = page, order = "popular")
        val document = client.get(url, headers = headers, fetch = Fetch.DOCUMENT).asJsoup()
        return parseCatalogPage(document, baseUrl, page)
    }

    // ============================== Latest ===============================

    override suspend fun getLatestMangaList(page: Int): MangasPage {
        val url = buildCatalogUrl(baseUrl, page = page, order = "recentes")
        val document = client.get(url, headers = headers, fetch = Fetch.DOCUMENT).asJsoup()
        return parseCatalogPage(document, baseUrl, page)
    }

    // ============================== Search ===============================

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val order = filters.firstInstanceOrNull<OrderFilter>()?.selectedValue ?: "popular"
        val type = filters.firstInstanceOrNull<TypeFilter>()?.selectedValue.orEmpty()
        val includeGenre = filters.firstInstanceOrNull<IncludeGenreFilter>()?.selectedValue.orEmpty()
        val excludeGenre = filters.firstInstanceOrNull<ExcludeGenreFilter>()?.selectedValue.orEmpty()
        val trimmedQuery = query.trim()

        // /api/search is case- and accent-insensitive (unlike /catalogo?q= which is case-sensitive),
        // but requires at least 2 characters and ignores the scope parameter.
        if (trimmedQuery.length >= 2) {
            if (page > 1) return MangasPage(emptyList(), hasNextPage = false)

            val searchUrl = "$baseUrl/api/search".toHttpUrl().newBuilder()
                .addQueryParameter("scope", "ALL")
                .addQueryParameter("q", trimmedQuery)
                .build()
                .toString()

            val body = client.get(searchUrl, headers = headers, fetch = Fetch.XHR.from("$baseUrl/catalogo")).body.string()
            return parseSearchResults(
                rawJson = body,
                baseUrl = baseUrl,
                typeFilter = type,
                includeGenre = includeGenre,
                excludeGenre = excludeGenre,
                order = order,
                json = json,
            )
        }

        val url = buildCatalogUrl(
            baseUrl = baseUrl,
            page = page,
            order = order,
            type = type,
            includeGenre = includeGenre,
            excludeGenre = excludeGenre,
            query = trimmedQuery,
        )
        val document = client.get(url, headers = headers, fetch = Fetch.DOCUMENT).asJsoup()
        return parseCatalogPage(document, baseUrl, page)
    }

    // ============================= Deep Link =============================

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host) return null
        val firstSegment = url.pathSegments.getOrNull(0) ?: return null
        val slug = url.pathSegments.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return null
        if (firstSegment !in setOf("obra", "ler")) return null

        val cached = fetchObra(slug)
        return cached.manga
    }

    // ============================== Details ==============================

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val slug = extractSlugFromMangaUrl(manga.url)
        val cached = fetchObra(slug)
        return SMangaUpdate(
            manga = if (fetchDetails) cached.manga else manga,
            chapters = if (fetchChapters) cached.chapters else chapters,
        )
    }

    private suspend fun fetchObra(slug: String): CachedObra {
        val now = System.currentTimeMillis()
        synchronized(obraCache) {
            val cached = obraCache[slug]
            if (cached != null && now - cached.cachedAtMs <= OBRA_CACHE_TTL_MS) {
                return cached
            }
        }

        val url = "$baseUrl/obra/$slug"
        val document = client.get(url, headers = headers, fetch = Fetch.DOCUMENT).asJsoup()
        val parsedManga = parseObraDetails(document, slug, baseUrl, json)
        val parsedChapters = parseObraChapters(document, slug, baseUrl, now)
        val entry = CachedObra(parsedManga, parsedChapters, now)

        synchronized(obraCache) {
            obraCache[slug] = entry
        }
        return entry
    }

    // =============================== Pages ===============================

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter)
        val document = client.get(url, headers = headers, fetch = Fetch.DOCUMENT.from("$baseUrl/")).asJsoup()
        return parseReaderPages(document, baseUrl)
    }
}

// ========================= Pure Parsing Helpers =========================

internal fun shouldRateLimitLerMangas(url: HttpUrl, baseUrl: String): Boolean {
    val baseHost = baseUrl.toHttpUrlOrNull()?.host ?: return false
    if (!url.host.equals(baseHost, ignoreCase = true)) return false
    val path = url.encodedPath
    return !path.startsWith("/api/media/") && !path.startsWith("/_next/")
}

internal fun buildLerMangasImageRequest(
    imageUrl: String,
    baseUrl: String,
    baseHeaders: Headers? = null,
): Request {
    val origin = baseUrl.trimEnd('/')
    val builder = Request.Builder().url(imageUrl)
    if (baseHeaders != null) {
        builder.headers(baseHeaders)
    }
    return builder
        .header("Referer", "$origin/")
        .header("Origin", origin)
        .build()
}

internal fun buildCatalogUrl(
    baseUrl: String,
    page: Int,
    order: String = "popular",
    type: String = "",
    includeGenre: String = "",
    excludeGenre: String = "",
    query: String = "",
): String {
    val builder = "$baseUrl/catalogo".toHttpUrl().newBuilder()
    if (query.isNotBlank()) builder.addQueryParameter("q", query)
    if (type.isNotBlank()) builder.addQueryParameter("tipo", type)
    if (includeGenre.isNotBlank()) builder.addQueryParameter("genero", includeGenre)
    if (excludeGenre.isNotBlank()) builder.addQueryParameter("excluir", excludeGenre)
    if (order.isNotBlank()) builder.addQueryParameter("ordem", order)
    if (page > 1) builder.addQueryParameter("pagina", page.toString())
    return builder.build().toString()
}

internal fun parseCatalogPage(document: Document, baseUrl: String, currentPage: Int): MangasPage {
    val seenUrls = mutableSetOf<String>()
    val mangas = mutableListOf<SManga>()

    document.select("article").forEach { article ->
        val link = article.selectFirst("a[href^=\"/obra/\"]") ?: return@forEach
        val rawHref = link.attr("href").trim()
        if (rawHref.isEmpty()) return@forEach

        val relativeUrl = cleanLerMangasUrl(rawHref, baseUrl)
        if (!seenUrls.add(relativeUrl)) return@forEach

        val img = article.selectFirst("img")
        val title = article.select("a[href^=\"/obra/\"]")
            .map { it.text().trim() }
            .firstOrNull { it.isNotEmpty() && !TYPE_BADGES.contains(it.uppercase(Locale.ROOT)) }
            ?: img?.attr("alt")?.trim().orEmpty()

        if (title.isEmpty()) return@forEach

        val coverUrl = normalizeLerMangasAssetUrl(
            raw = img?.attr("src")?.takeIf { it.isNotBlank() } ?: img?.attr("data-src"),
            baseUrl = baseUrl,
        )

        mangas.add(
            SManga(
                url = relativeUrl,
                title = title,
                thumbnailUrl = coverUrl,
            ),
        )
    }

    val hasNextPage = hasNextCatalogPage(document, currentPage, mangas.isNotEmpty())
    return MangasPage(mangas, hasNextPage)
}

internal fun hasNextCatalogPage(document: Document, currentPage: Int, hasItems: Boolean): Boolean {
    if (!hasItems) return false

    val nextLink = document.select("a[href*=\"pagina=\"]").firstOrNull { anchor ->
        val text = anchor.text()
        text.contains("Próxima", ignoreCase = true) || text.contains("→")
    }
    if (nextLink != null) return true

    val pageText = PAGINATION_TEXT_REGEX.find(document.text())
    if (pageText != null) {
        val current = pageText.groupValues[1].toIntOrNull() ?: currentPage
        val total = pageText.groupValues[2].toIntOrNull() ?: current
        return current < total
    }

    return false
}

internal fun parseSearchResults(
    rawJson: String,
    baseUrl: String,
    typeFilter: String = "",
    includeGenre: String = "",
    excludeGenre: String = "",
    order: String = "popular",
    json: Json = defaultJson,
): MangasPage {
    val response = runCatching {
        json.decodeFromString<SearchResponseDto>(rawJson)
    }.getOrElse { return MangasPage(emptyList(), hasNextPage = false) }

    val filtered = response.results
        .filter { it.slug.isNotBlank() && it.title.isNotBlank() }
        .filter { it.contentRating.isNullOrBlank() || it.contentRating.equals("SFW", ignoreCase = true) }
        .filter { typeFilter.isBlank() || it.type.equals(typeFilter, ignoreCase = true) }
        .filter { item ->
            if (includeGenre.isBlank()) {
                true
            } else {
                item.genres.any { genreMatchesSlug(it, includeGenre) }
            }
        }
        .filter { item ->
            if (excludeGenre.isBlank()) {
                true
            } else {
                item.genres.none { genreMatchesSlug(it, excludeGenre) }
            }
        }
        .distinctBy { it.slug }

    val sorted = when (order) {
        "nota" -> filtered.sortedByDescending { it.ratingAvg ?: 0.0 }
        "az" -> filtered.sortedBy { it.title.lowercase(Locale.ROOT) }
        else -> filtered
    }

    val mangas = sorted.map { item ->
        SManga(
            url = "/obra/${item.slug.trim('/')}",
            title = item.title.trim(),
            thumbnailUrl = normalizeLerMangasAssetUrl(item.coverUrl, baseUrl),
            genres = item.genres.map { it.trim() }.filter { it.isNotEmpty() },
            status = parseLerMangasStatus(item.status),
            rating = SManga.Rating.of(item.ratingAvg, 5),
            contentRating = parseLerMangasContentRating(item.contentRating),
        )
    }

    return MangasPage(mangas, hasNextPage = false)
}

internal fun parseObraDetails(
    document: Document,
    slug: String,
    baseUrl: String,
    json: Json = defaultJson,
): SManga {
    val ldItem = extractComicSeriesLdJson(document, json)
    val rscPayload = extractObraRscPayload(document)

    val title = ldItem?.name?.trim()?.takeIf { it.isNotEmpty() }
        ?: rscPayload?.seriesTitle?.trim()?.takeIf { it.isNotEmpty() }
        ?: document.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotEmpty() }
        ?: slug

    val altTitles = ldItem?.alternateName
        ?.split("•", "|", ";")
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() && !it.equals(title, ignoreCase = true) }
        ?.distinct()
        .orEmpty()

    val description = ldItem?.description?.trim()?.takeIf { it.isNotEmpty() }
        ?: document.selectFirst("meta[name=description]")?.attr("content")?.trim()

    val genres = ldItem?.genre
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }
        ?.takeIf { it.isNotEmpty() }
        ?: document.select("a[href^=\"/generos/\"]").map { it.text().trim() }.filter { it.isNotEmpty() }.distinct()

    val coverRaw = ldItem?.image
        ?: document.selectFirst("meta[property=og:image]")?.attr("content")
        ?: document.selectFirst("img[src*=\"/api/media/covers/\"]")?.attr("src")

    val author = extractMetaGridValue(document, "Autor")
    val artist = extractMetaGridValue(document, "Arte")
    val readingLabel = extractMetaGridValue(document, "Leitura")

    val rating = ldItem?.aggregateRating?.let { agg ->
        val best = agg.bestRating ?: 5.0
        SManga.Rating.of(agg.ratingValue, best, agg.ratingCount)
    }

    val status = parseLerMangasStatus(rscPayload?.seriesStatus)
    val readingMode = parseLerMangasReadingMode(readingLabel)

    return SManga(
        url = "/obra/${slug.trim('/')}",
        title = title,
        altTitles = altTitles,
        thumbnailUrl = normalizeLerMangasAssetUrl(coverRaw, baseUrl),
        author = author,
        artist = artist,
        description = description,
        genres = genres,
        status = status,
        rating = rating,
        language = "pt-BR",
        readingMode = readingMode,
        initialized = true,
    )
}

internal fun parseObraChapters(
    document: Document,
    slug: String,
    baseUrl: String,
    nowMs: Long = System.currentTimeMillis(),
): List<SChapter> {
    val rscPayload = extractObraRscPayload(document)
    if (rscPayload != null && rscPayload.chapters.isNotEmpty()) {
        val seenUrls = mutableSetOf<String>()
        return rscPayload.chapters
            .filter { it.slug.isNotBlank() }
            .filter { it.status.isNullOrBlank() || it.status.equals("PUBLISHED", ignoreCase = true) }
            .mapIndexedNotNull { idx, dto ->
                val url = cleanLerMangasUrl("/ler/${slug.trim('/')}/${dto.slug.trim('/')}", baseUrl)
                if (!seenUrls.add(url)) return@mapIndexedNotNull null

                val chapterNumber = dto.number?.takeIf { it.isFinite() } ?: extractChapterNumberFromSlugOrName(dto.slug, dto.title)
                val chapterName = normalizeLerMangasChapterName(chapterNumber, dto.title, dto.slug)
                val dateUpload = parseLerMangasIsoDate(dto.publishedAt ?: dto.createdAt ?: dto.updatedAt)
                val unlockAtMs = parseLerMangasIsoDate(dto.earlyAccessUntil)
                val access = if (unlockAtMs > nowMs) {
                    SChapter.ContentAccess.Scheduled(Instant.fromEpochMilliseconds(unlockAtMs))
                } else {
                    SChapter.ContentAccess.Open
                }

                IndexedChapter(
                    sortNumber = chapterNumber ?: Double.NEGATIVE_INFINITY,
                    dateUpload = dateUpload,
                    originalIndex = idx,
                    chapter = SChapter(
                        url = url,
                        name = chapterName,
                        number = chapterNumber ?: Double.NaN,
                        dateUpload = dateUpload,
                        contentAccess = access,
                        stats = SChapter.Stats(views = dto.views),
                    ),
                )
            }
            .sortedWith(
                compareByDescending<IndexedChapter> { it.sortNumber }
                    .thenByDescending { it.dateUpload }
                    .thenBy { it.originalIndex },
            )
            .map { it.chapter }
    }

    // DOM fallback if RSC payload shape ever changes
    val seenUrls = mutableSetOf<String>()
    return document.select("a[href^=\"/ler/${slug.trim('/')}/\"]").mapIndexedNotNull { idx, link ->
        val rawHref = link.attr("href").trim()
        if (rawHref.isEmpty()) return@mapIndexedNotNull null
        val url = cleanLerMangasUrl(rawHref, baseUrl)
        if (!seenUrls.add(url)) return@mapIndexedNotNull null

        val rawTitle = link.selectFirst("p")?.text()?.trim().orEmpty()
            .ifEmpty { link.text().trim() }
        val chapterSlug = url.substringAfterLast('/')
        val number = extractChapterNumberFromSlugOrName(chapterSlug, rawTitle)

        IndexedChapter(
            sortNumber = number ?: Double.NEGATIVE_INFINITY,
            dateUpload = 0L,
            originalIndex = idx,
            chapter = SChapter(
                url = url,
                name = normalizeLerMangasChapterName(number, rawTitle, chapterSlug),
                number = number ?: Double.NaN,
            ),
        )
    }
        .sortedWith(compareByDescending<IndexedChapter> { it.sortNumber }.thenBy { it.originalIndex })
        .map { it.chapter }
}

internal fun parseReaderPages(
    document: Document,
    baseUrl: String,
    json: Json = defaultJson,
): List<Page> {
    val rscPayload = extractRscObject(document, json, ReaderRscPayloadDto.serializer(), ::isReaderPayloadObject)
    if (rscPayload != null && rscPayload.initialPages.isNotEmpty()) {
        val seenUrls = mutableSetOf<String>()
        val pages = rscPayload.initialPages
            .sortedBy { it.index }
            .mapNotNull { page ->
                val rawUrl = page.urlHd?.takeIf { it.isNotBlank() }
                    ?: page.urlMobile?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val resolved = normalizeLerMangasPageUrl(rawUrl, baseUrl) ?: return@mapNotNull null
                if (!seenUrls.add(resolved)) return@mapNotNull null
                resolved
            }
            .mapIndexed { idx, imgUrl -> Page(idx, imageUrl = imgUrl) }

        if (pages.isNotEmpty()) return pages
    }

    // Fallback: DOM image tags (upgrade cbz-mob -> cbz for sharp full-res pages)
    val seenUrls = mutableSetOf<String>()
    return document.select("img[src*=\"/api/media/\"]")
        .mapNotNull { img ->
            val src = img.attr("src").trim()
            if (src.isEmpty() || src.contains("/covers/") || src.contains("/banners/")) return@mapNotNull null
            val upgraded = normalizeLerMangasPageUrl(src, baseUrl) ?: return@mapNotNull null
            if (!seenUrls.add(upgraded)) return@mapNotNull null
            upgraded
        }
        .mapIndexed { idx, imgUrl -> Page(idx, imageUrl = imgUrl) }
}

private data class IndexedChapter(
    val sortNumber: Double,
    val dateUpload: Long,
    val originalIndex: Int,
    val chapter: SChapter,
)

private val TYPE_BADGES = setOf("MANHWA", "MANGA", "MANGÁ", "MANHUA", "WEBTOON", "NOVEL")

private val defaultJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
}

private fun isObraPayloadObject(element: JsonElement): Boolean = element is JsonObject &&
    "seriesSlug" in element &&
    element["chapters"] is JsonArray

private fun isReaderPayloadObject(element: JsonElement): Boolean = element is JsonObject &&
    element["initialPages"] is JsonArray

private fun extractObraRscPayload(document: Document, json: Json = defaultJson): ObraRscPayloadDto? = extractRscObject(document, json, ObraRscPayloadDto.serializer(), ::isObraPayloadObject)

private val NEXT_F_PUSH_REGEX = Regex("""self\.__next_f\.push\(\[\s*1\s*,\s*("(?:[^"\\]|\\.)*")\s*]\s*\)""")
private val RSC_LINE_PREFIX_REGEX = Regex("""^[0-9a-zA-Z]+:""")

private fun <T> extractRscObject(
    document: Document,
    json: Json,
    deserializer: DeserializationStrategy<T>,
    predicate: (JsonElement) -> Boolean,
): T? {
    document.select("script").forEach { script ->
        val raw = script.data()
        if (!raw.contains("__next_f.push")) return@forEach
        NEXT_F_PUSH_REGEX.findAll(raw).forEach { match ->
            val chunk = runCatching { json.decodeFromString<String>(match.groupValues[1]) }.getOrNull()
                ?: return@forEach
            chunk.lineSequence().forEach { line ->
                val trimmed = line.trim()
                if (trimmed.isEmpty()) return@forEach
                val jsonBody = trimmed.replaceFirst(RSC_LINE_PREFIX_REGEX, "")
                if (!jsonBody.startsWith('{') && !jsonBody.startsWith('[')) return@forEach
                val element = runCatching { json.parseToJsonElement(jsonBody) }.getOrNull() ?: return@forEach
                val found = findMatchingJsonElement(element, predicate) ?: return@forEach
                val decoded = runCatching { json.decodeFromJsonElement(deserializer, found) }.getOrNull()
                if (decoded != null) return decoded
            }
        }
    }
    return null
}

private fun findMatchingJsonElement(
    element: JsonElement,
    predicate: (JsonElement) -> Boolean,
): JsonElement? {
    if (predicate(element)) return element
    when (element) {
        is JsonObject -> element.values.forEach { child ->
            val found = findMatchingJsonElement(child, predicate)
            if (found != null) return found
        }
        is JsonArray -> element.forEach { child ->
            val found = findMatchingJsonElement(child, predicate)
            if (found != null) return found
        }
        else -> Unit
    }
    return null
}

private fun extractComicSeriesLdJson(document: Document, json: Json): ComicSeriesGraphItemDto? {
    document.select("script[type=application/ld+json]").forEach { script ->
        val raw = script.data().trim()
        if (raw.isEmpty()) return@forEach
        val parsed = runCatching { json.decodeFromString<ComicSeriesLdJsonDto>(raw) }.getOrNull()
        val seriesItem = parsed?.graph?.firstOrNull { it.type.equals("ComicSeries", ignoreCase = true) }
        if (seriesItem != null) return seriesItem
    }
    return null
}

private fun extractMetaGridValue(document: Document, label: String): String? {
    val span = document.select("span").firstOrNull {
        it.text().trim().equals(label, ignoreCase = true)
    } ?: return null
    val value = span.parent()?.selectFirst("strong")?.text()?.trim()
    return value?.takeIf { it.isNotEmpty() }
}

internal fun cleanLerMangasUrl(rawUrl: String, baseUrl: String): String {
    val trimmed = rawUrl.trim()
    val withoutDomain = trimmed
        .removePrefix(baseUrl.trimEnd('/'))
        .removePrefix("https://lermangas.net")
        .removePrefix("http://lermangas.net")
    val pathOnly = withoutDomain.substringBefore('?').substringBefore('#')
    return if (pathOnly.startsWith('/')) pathOnly else "/$pathOnly"
}

internal fun extractSlugFromMangaUrl(mangaUrl: String): String = mangaUrl
    .substringBefore('?')
    .substringBefore('#')
    .trimEnd('/')
    .substringAfterLast('/')

internal fun normalizeLerMangasAssetUrl(raw: String?, baseUrl: String): String? {
    val value = raw?.trim().orEmpty()
    if (value.isEmpty()) return null
    return when {
        value.startsWith("http://") || value.startsWith("https://") -> value
        value.startsWith("//") -> "https:$value"
        value.startsWith('/') -> "${baseUrl.trimEnd('/')}$value"
        else -> "${baseUrl.trimEnd('/')}/$value"
    }
}

internal fun normalizeLerMangasPageUrl(raw: String?, baseUrl: String): String? {
    val resolved = normalizeLerMangasAssetUrl(raw, baseUrl) ?: return null
    return resolved.replace("/api/media/cbz-mob/", "/api/media/cbz/")
}

internal fun parseLerMangasStatus(raw: String?): SManga.Status = when (raw?.trim()?.uppercase(Locale.ROOT)) {
    "ONGOING", "EM_ANDAMENTO", "EM ANDAMENTO" -> SManga.Status.ONGOING
    "COMPLETED", "COMPLETO", "FINALIZADO" -> SManga.Status.COMPLETED
    "HIATUS", "ON_HIATUS", "HIATO" -> SManga.Status.ON_HIATUS
    "CANCELLED", "CANCELED", "CANCELADO" -> SManga.Status.CANCELLED
    "DROPPED", "ABANDONADO" -> SManga.Status.DROPPED
    else -> SManga.Status.UNKNOWN
}

internal fun parseLerMangasContentRating(raw: String?): SManga.ContentRating? = when (raw?.trim()?.uppercase(Locale.ROOT)) {
    "SFW", "EVERYONE" -> SManga.ContentRating.Everyone
    "TEEN", "SUGGESTIVE" -> SManga.ContentRating.Teen
    "MATURE" -> SManga.ContentRating.Mature
    "NSFW", "ADULT", "ADULTS", "EROTICA", "HENTAI" -> SManga.ContentRating.Adults
    else -> null
}

internal fun parseLerMangasReadingMode(raw: String?): SManga.ReadingMode? {
    val lower = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
    return when {
        lower.contains("vertical") || lower.contains("webtoon") -> SManga.ReadingMode.LongStrip
        lower.contains("direita") && lower.contains("esquerda") -> SManga.ReadingMode.RightToLeft
        lower.contains("esquerda") && lower.contains("direita") -> SManga.ReadingMode.LeftToRight
        else -> null
    }
}

internal fun parseLerMangasIsoDate(raw: String?): Long {
    val cleaned = raw?.trim()?.removePrefix("\$D").orEmpty()
    if (cleaned.isEmpty()) return 0L
    val patterns = arrayOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
        "yyyy-MM-dd'T'HH:mm:ssXXX",
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd",
    )
    for (pattern in patterns) {
        try {
            val sdf = SimpleDateFormat(pattern, Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
                isLenient = true
            }
            val parsed = sdf.parse(cleaned)?.time
            if (parsed != null && parsed > 0L) return parsed
        } catch (_: Exception) {
            // Try next format
        }
    }
    return 0L
}

internal fun extractChapterNumberFromSlugOrName(slug: String, title: String?): Double? {
    val candidates = listOfNotNull(title, slug)
    for (candidate in candidates) {
        val match = CHAPTER_NUMBER_REGEX.find(candidate) ?: continue
        val normalized = match.groupValues[1].replace('-', '.')
        val num = normalized.toDoubleOrNull()
        if (num != null && num.isFinite()) return num
    }
    return null
}

internal fun normalizeLerMangasChapterName(number: Double?, title: String?, slug: String): String {
    val cleanedTitle = title?.trim()?.replace(Regex("""\s+"""), " ").orEmpty()
    if (number != null && number.isFinite()) {
        val numStr = if (number % 1.0 == 0.0) {
            number.toInt().toString()
        } else {
            number.toBigDecimal().stripTrailingZeros().toPlainString()
        }
        return if (
            cleanedTitle.isEmpty() ||
            cleanedTitle.equals("Capítulo $numStr", ignoreCase = true) ||
            cleanedTitle.equals("Cap. $numStr", ignoreCase = true)
        ) {
            "Cap. $numStr"
        } else {
            cleanedTitle
        }
    }
    return cleanedTitle.ifEmpty { slug.replace('-', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) } }
}

private fun genreMatchesSlug(genreName: String, slug: String): Boolean {
    val normalizedName = Normalizer.normalize(genreName.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(DIACRITICS_REGEX, "")
        .replace(NON_ALNUM_REGEX, "-")
        .trim('-')
    val normalizedSlug = slug.trim().lowercase(Locale.ROOT)
    return normalizedName == normalizedSlug || normalizedName.contains(normalizedSlug)
}
