package eu.kanade.tachiyomi.extension.pt.gomangas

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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLDecoder

private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
private const val PAGE_LIMIT = 28

@Source
abstract class GoMangas : KeiSource() {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = apply {
        rateLimit(permits = 3)
    }

    override fun Headers.Builder.configureHeaders(): Headers.Builder = apply {
        set("User-Agent", USER_AGENT)
        set("Referer", "$baseUrl/")
    }

    override fun getImageRequest(page: Page): Request {
        val imageUrl = page.imageUrl
        if (imageUrl.isNullOrBlank()) {
            return super.getImageRequest(page)
        }
        return buildGoMangasImageRequest(imageUrl, baseUrl, headers)
    }

    // ============================== Popular ==============================

    override suspend fun getPopularMangaList(page: Int): MangasPage {
        val url = "$baseUrl/mangas".toHttpUrl().newBuilder()
            .addQueryParameter("order", "popular")
            .addQueryParameter("page", page.toString())
            .build()

        val response = client.get(url, headers = headers)
        val doc = Jsoup.parse(response.body.string(), baseUrl)
        return parseMangasPage(doc, page)
    }

    // ============================== Latest ===============================

    override suspend fun getLatestMangaList(page: Int): MangasPage {
        val url = "$baseUrl/mangas".toHttpUrl().newBuilder()
            .addQueryParameter("order", "recentes")
            .addQueryParameter("page", page.toString())
            .build()

        val response = client.get(url, headers = headers)
        val doc = Jsoup.parse(response.body.string(), baseUrl)
        return parseMangasPage(doc, page)
    }

    // ============================== Search & Filters =====================

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val trimmedQuery = query.trim()

        val url = if (trimmedQuery.isNotEmpty()) {
            "$baseUrl/busca".toHttpUrl().newBuilder().apply {
                addQueryParameter("q", trimmedQuery)
                addQueryParameter("page", page.toString())
                applyFilters(this, filters)
            }.build()
        } else {
            "$baseUrl/mangas".toHttpUrl().newBuilder().apply {
                addQueryParameter("page", page.toString())
                applyFilters(this, filters)
            }.build()
        }

        val response = client.get(url, headers = headers)
        val doc = Jsoup.parse(response.body.string(), baseUrl)
        return parseMangasPage(doc, page)
    }

    private fun applyFilters(builder: HttpUrl.Builder, filters: FilterList) {
        for (filter in filters) {
            when (filter) {
                is SortFilter -> {
                    if (filter.selected.isNotEmpty()) {
                        builder.setQueryParameter("order", filter.selected)
                    }
                }
                is TypeFilter -> {
                    if (filter.selected.isNotEmpty()) {
                        builder.setQueryParameter("type", filter.selected)
                    }
                }
                is StatusFilter -> {
                    if (filter.selected.isNotEmpty()) {
                        builder.setQueryParameter("status", filter.selected)
                    }
                }
                is GenreFilter -> {
                    if (filter.selected.isNotEmpty()) {
                        builder.setQueryParameter("genre", filter.selected)
                    }
                }
                else -> {}
            }
        }
    }

    private fun parseMangasPage(doc: Document, page: Int): MangasPage {
        val cards = doc.select("a[href^='/manga/']")
        val mangas = mutableListOf<SManga>()
        val seenUrls = mutableSetOf<String>()

        for (card in cards) {
            val href = card.attr("href").trim()
            if (href.isNotEmpty() && seenUrls.add(href)) {
                val manga = parseCardElement(card, baseUrl)
                mangas.add(manga)
            }
        }

        val hasNextPage = mangas.size >= PAGE_LIMIT &&
            (doc.selectFirst("a[href*='page=${page + 1}']") != null || page < 25)

        return MangasPage(mangas, hasNextPage)
    }

    // ============================== Manga by URL =========================

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        val path = url.encodedPath
        if (path.startsWith("/manga/")) {
            val slug = path.substringAfter("/manga/").substringBefore("/").trim()
            if (slug.isNotEmpty()) {
                return SManga.create().apply {
                    this.url = "/manga/$slug"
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
        val fullUrl = if (manga.url.startsWith("http")) manga.url else "$baseUrl${manga.url}"
        val response = client.get(fullUrl, headers = headers)
        val html = response.body.string()
        val doc = Jsoup.parse(html, fullUrl)

        val sManga = if (fetchDetails) parseMangaDetails(doc, manga, html, baseUrl) else manga
        val chapterList = if (fetchChapters) parseChapterList(html, doc) else chapters

        return SMangaUpdate(sManga, chapterList)
    }

    private fun parseMangaDetails(doc: Document, manga: SManga, html: String, baseUrl: String): SManga = SManga.create().apply {
        this.url = manga.url
        this.title = doc.selectFirst("meta[property='og:title']")?.attr("content")?.trim()
            ?: doc.selectFirst("h1")?.text()?.trim()
            ?: manga.title

        val descMeta = doc.selectFirst("meta[name='description']")?.attr("content")?.trim()
            ?: doc.selectFirst("meta[property='og:description']")?.attr("content")?.trim()
        this.description = descMeta?.ifEmpty { null }

        // Resolve cover: preserve valid catalog cover or extract real illustrated cover; NEVER use opengraph-image
        this.thumbnailUrl = extractMangaCover(doc, manga, html)

        var parsedAuthor: String? = null
        val parsedGenres = mutableListOf<String>()

        val schemaMatch = SCHEMA_BOOK_REGEX.find(html)
        if (schemaMatch != null) {
            try {
                val rawJson = schemaMatch.groupValues[1]
                    .replace("&quot;", "\"")
                    .replace("\\\"", "\"")
                val schemaDto = json.decodeFromString<BookSchemaDto>(rawJson)
                parsedAuthor = schemaDto.author?.name?.takeIf { it.isNotBlank() }
                parsedGenres.addAll(schemaDto.genre.filter { it.isNotBlank() })
            } catch (_: Exception) {}
        }

        if (parsedAuthor == null) {
            val authorText = doc.select("p:contains(por )").text()
            if (authorText.contains("por ")) {
                parsedAuthor = authorText.substringAfter("por ").trim().ifEmpty { null }
            }
        }

        this.author = parsedAuthor
        this.artist = parsedAuthor

        if (parsedGenres.isEmpty()) {
            val genreBadges = doc.select("a[href*='genre=']")
            for (g in genreBadges) {
                val gName = g.text().trim()
                if (gName.isNotEmpty()) parsedGenres.add(gName)
            }
        }

        this.genres = parsedGenres.distinct()

        this.status = when {
            html.contains("Em andamento") -> SManga.Status.ONGOING
            html.contains("Completo") -> SManga.Status.COMPLETED
            html.contains("Hiato") -> SManga.Status.ON_HIATUS
            html.contains("Cancelado") -> SManga.Status.CANCELLED
            else -> SManga.Status.UNKNOWN
        }
    }

    private fun parseChapterList(html: String, doc: Document): List<SChapter> {
        val rscPayload = extractRscPayload(html, json)

        // 1. Primary: Extract compact chapter tuples from Next.js RSC payload
        val compactChapters = parseCompactChapters(rscPayload.ifEmpty { html }, json)
        if (compactChapters.isNotEmpty()) {
            return compactChapters
        }

        // 2. Secondary: Legacy object array JSON format
        val jsonMatch = CHAPTERS_JSON_REGEX.find(rscPayload) ?: CHAPTERS_JSON_REGEX.find(html)
        if (jsonMatch != null) {
            try {
                val unescaped = jsonMatch.groupValues[1]
                    .replace("\\\"", "\"")
                    .replace("\\\\", "\\")
                val dtoList = json.decodeFromString<List<GoMangasChapterDto>>(unescaped)
                val chapters = dtoList
                    .map { it.toSChapter() }
                    .distinctBy { it.url }

                if (chapters.isNotEmpty()) {
                    return chapters
                }
            } catch (_: Exception) {}
        }

        // 3. Fallback: Parse from HTML anchor elements
        return parseChapterListFromHtml(doc)
    }

    // ============================== Pages ================================

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterUrl = chapter.url
        val fullUrl = if (chapterUrl.startsWith("http")) chapterUrl else "$baseUrl$chapterUrl"

        val response = client.get(fullUrl, headers = headers)
        val html = response.body.string()

        val pages = parsePageList(html, json)
        if (pages.isNotEmpty()) {
            return pages
        }

        throw Exception("Nenhuma página encontrada para este capítulo.")
    }

    // ============================== Filters ==============================

    override fun getFilterList(data: JsonElement?): FilterList = GoMangasFilters.get()

    companion object {
        internal val CHAPTERS_JSON_REGEX = Regex("""\\?"chapters\\?":\s*(\[\s*\{\\?"id\\?":.+?\}\])""")
        internal val COMPACT_CHAPTERS_HEADER_REGEX = Regex("""\\?"obraSlug\\?":\s*\\?"([^"\\]+)\\?",\s*\\?"chapters\\?":\s*(?=\[)""")
        internal val PAGES_HEADER_REGEX = Regex(""""pages"\s*:\s*(?=\[)""")
        internal val PAGES_JSON_REGEX = Regex("""\\?"pages\\?":\s*(\[\s*\{\\?"imageUrl\\?":.+?\}\])""")
        internal val CANONICAL_PAGE_URL_REGEX = Regex("""https://(?:pub-[a-z0-9]+\.r2\.dev|imagens\.gomangas\.com)/manga/[^"'\s\\]+\.(?:webp|jpg|png|jpeg|avif)""", RegexOption.IGNORE_CASE)
        internal val RESIZED_PAGE_URL_REGEX = Regex("""https://imagens\.gomangas\.com/m(\d+)/((?:x|manga)/[^"'\s\\]+\.(?:webp|jpg|png|jpeg|avif))""", RegexOption.IGNORE_CASE)
        private val SCHEMA_BOOK_REGEX = Regex("""(\{"@context":"https?://schema\.org","@type":"Book"[^<>]+\})""")
    }
}

internal fun extractRscPayload(html: String, json: Json): String {
    val marker = "self.__next_f.push([1,\""
    val sb = StringBuilder()
    var searchFrom = 0
    while (true) {
        val start = html.indexOf(marker, searchFrom)
        if (start == -1) break
        val quoteStart = start + marker.length - 1
        var i = quoteStart + 1
        var escaped = false
        while (i < html.length) {
            val ch = html[i]
            if (escaped) {
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (ch == '"') {
                break
            }
            i++
        }
        if (i >= html.length) break
        val jsonLiteral = html.substring(quoteStart, i + 1)
        try {
            sb.append(json.decodeFromString<String>(jsonLiteral))
        } catch (_: Exception) {}
        searchFrom = i + 1
    }
    return sb.toString()
}

internal fun extractBalancedJsonArray(source: String, startIndex: Int): String? {
    if (startIndex < 0 || startIndex >= source.length || source[startIndex] != '[') return null
    var depth = 0
    var inString = false
    var escaped = false
    for (i in startIndex until source.length) {
        val ch = source[i]
        if (inString) {
            if (escaped) {
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (ch == '"') {
                inString = false
            }
        } else {
            when (ch) {
                '"' -> inString = true
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0) {
                        return source.substring(startIndex, i + 1)
                    }
                }
            }
        }
    }
    return null
}

internal fun parseCompactChapters(payload: String, json: Json): List<SChapter> {
    val headerMatch = GoMangas.COMPACT_CHAPTERS_HEADER_REGEX.find(payload) ?: return emptyList()
    val obraSlug = headerMatch.groupValues[1].trim()
    if (obraSlug.isEmpty()) return emptyList()

    val rawArray = extractBalancedJsonArray(payload, headerMatch.range.last + 1) ?: return emptyList()
    val jsonArray = try {
        json.decodeFromString<JsonArray>(rawArray)
    } catch (_: Exception) {
        return emptyList()
    }

    val chapters = mutableListOf<SChapter>()
    val seenUrls = mutableSetOf<String>()

    for (entry in jsonArray) {
        val tuple = entry as? JsonArray ?: continue
        val label = (tuple.getOrNull(0) as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?.trim()
            ?.ifEmpty { null }
            ?: continue

        val rawTitle = (tuple.getOrNull(1) as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?.trim()
            ?.ifEmpty { null }

        val explicitSlug = (tuple.getOrNull(2) as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?.trim()
            ?.ifEmpty { null }

        val slug = explicitSlug ?: "$obraSlug-capitulo-$label"
        val chapterUrl = "/ler/$slug"
        if (!seenUrls.add(chapterUrl)) continue

        val parsedNumber = label.toDoubleOrNull()
        val chapterName = if (parsedNumber != null) {
            formatChapterName(label, parsedNumber, rawTitle)
        } else {
            rawTitle ?: label
        }

        chapters.add(
            SChapter.create().apply {
                this.url = chapterUrl
                this.name = chapterName
                this.chapterNumber = parsedNumber?.toFloat() ?: -1f
                this.dateUpload = 0L
            },
        )
    }

    return chapters
}

internal fun parseChapterListFromHtml(doc: Document): List<SChapter> {
    val anchors = doc.select("a[href^='/ler/']")
    val chapters = mutableListOf<SChapter>()
    val seenUrls = mutableSetOf<String>()

    for (a in anchors) {
        val href = a.attr("href").trim()
        if (href.isEmpty()) continue
        val fullText = a.text().trim()
        if (a.hasClass("rounded-full") ||
            fullText.contains("Iniciar leitura", ignoreCase = true) ||
            fullText.contains("Último cap.", ignoreCase = true)
        ) {
            continue
        }
        if (!seenUrls.add(href)) continue

        val tnumText = a.selectFirst("span.tnum")?.text()?.trim()
        val titleText = a.selectFirst("span.truncate")?.text()?.trim()
        val dateText = a.selectFirst("span.text-paper-500, span.shrink-0:not(.tnum)")?.text()?.trim()
        val slug = href.substringAfter("/ler/").trim()
        val chapterNum = parseChapterNumberFromText(slug, tnumText ?: fullText)
        val numStr = if (tnumText != null) {
            tnumText.replace(Regex("""^Cap\.?\s*""", RegexOption.IGNORE_CASE), "").trim()
        } else if (chapterNum >= 0f) {
            formatNumberString(chapterNum)
        } else {
            ""
        }
        val chapterName = formatChapterName(
            numberLabel = numStr,
            number = if (chapterNum >= 0f) chapterNum.toDouble() else null,
            rawTitle = titleText,
        )
        val uploadDate = parsePortugueseDate(dateText)
        chapters.add(
            SChapter.create().apply {
                this.url = href
                this.name = chapterName
                this.chapterNumber = chapterNum
                this.dateUpload = uploadDate
            },
        )
    }

    return chapters
}

internal fun parsePageList(html: String, json: Json): List<Page> {
    val rscPayload = extractRscPayload(html, json)

    // 1. Primary: Extract pages JSON array from decoded Next.js RSC payload
    if (rscPayload.isNotEmpty()) {
        val pagesHeader = GoMangas.PAGES_HEADER_REGEX.find(rscPayload)
        if (pagesHeader != null) {
            val rawArray = extractBalancedJsonArray(rscPayload, pagesHeader.range.last + 1)
            if (rawArray != null) {
                try {
                    val pagesDto = json.decodeFromString<List<GoMangasPageDto>>(rawArray)
                    val pages = pagesDto
                        .filter { it.imageUrl.isNotBlank() && !it.imageUrl.contains("/covers/") && !it.imageUrl.contains("opengraph") }
                        .mapIndexed { index, p -> Page(index, imageUrl = p.imageUrl.trim()) }
                    if (pages.isNotEmpty()) {
                        return pages
                    }
                } catch (_: Exception) {}
            }
        }
    }

    // 2. Secondary: Legacy escaped JSON regex directly on HTML
    val jsonMatch = GoMangas.PAGES_JSON_REGEX.find(html)
    if (jsonMatch != null) {
        try {
            val unescaped = jsonMatch.groupValues[1]
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
            val pagesDto = json.decodeFromString<List<GoMangasPageDto>>(unescaped)
            val pages = pagesDto
                .filter { it.imageUrl.isNotBlank() && !it.imageUrl.contains("/covers/") && !it.imageUrl.contains("opengraph") }
                .mapIndexed { index, p -> Page(index, imageUrl = p.imageUrl.trim()) }
            if (pages.isNotEmpty()) {
                return pages
            }
        } catch (_: Exception) {}
    }

    // 3. Fallback: Regex URL extraction supporting r2.dev and imagens.gomangas.com (canonical + m\d+)
    val fallbackUrls = extractFallbackPageUrls(rscPayload.ifEmpty { html })
        .ifEmpty { extractFallbackPageUrls(html) }

    return fallbackUrls.mapIndexed { index, url -> Page(index, imageUrl = url) }
}

internal fun extractFallbackPageUrls(payload: String): List<String> {
    val canonicalUrls = GoMangas.CANONICAL_PAGE_URL_REGEX.findAll(payload)
        .map { it.value.replace("\\\"", "").replace("\\", "").trim() }
        .filter { it.isNotBlank() && !it.contains("/covers/") && !it.contains("opengraph") }
        .distinct()
        .toList()
    if (canonicalUrls.isNotEmpty()) {
        return canonicalUrls
    }

    val resizedByPath = linkedMapOf<String, Pair<Int, String>>()
    for (match in GoMangas.RESIZED_PAGE_URL_REGEX.findAll(payload)) {
        val url = match.value.replace("\\\"", "").replace("\\", "").trim()
        if (url.isBlank() || url.contains("/covers/") || url.contains("opengraph")) continue
        val width = match.groupValues[1].toIntOrNull() ?: 0
        val relativePath = match.groupValues[2]
        val existing = resizedByPath[relativePath]
        if (existing == null || width > existing.first) {
            resizedByPath[relativePath] = width to url
        }
    }
    return resizedByPath.values.map { it.second }
}

internal fun parseCardElement(element: Element, baseUrl: String): SManga = SManga.create().apply {
    this.url = element.attr("href").trim()
    this.title = element.selectFirst("h3")?.text()?.trim()
        ?: element.selectFirst("img")?.attr("alt")?.removePrefix("Capa de ")?.trim()
        ?: ""
    this.thumbnailUrl = extractCoverUrl(element)
}

internal fun extractCoverUrl(element: Element): String {
    val img = if (element.tagName() == "img") element else element.selectFirst("img") ?: return ""
    val rawSrc = img.attr("abs:src")
        .ifEmpty { img.attr("src") }
        .ifEmpty { img.attr("srcset") }
        .trim()
    return cleanCoverUrl(rawSrc)
}

internal fun cleanCoverUrl(rawUrl: String): String {
    if (rawUrl.isBlank()) return ""
    var cleaned = rawUrl.replace("&amp;", "&").replace("\\", "").trim()
    if (cleaned.contains("url=")) {
        val encoded = cleaned.substringAfter("url=").substringBefore("&")
        try {
            cleaned = URLDecoder.decode(encoded, "UTF-8")
        } catch (_: Exception) {}
    } else if (cleaned.startsWith("http%3A", ignoreCase = true) || cleaned.startsWith("https%3A", ignoreCase = true)) {
        try {
            cleaned = URLDecoder.decode(cleaned, "UTF-8")
        } catch (_: Exception) {}
    }
    return cleaned
}

internal fun isValidCoverUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val trimmed = url.trim()
    if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return false
    val lower = trimmed.lowercase()
    if (lower.contains("opengraph-image") ||
        lower.contains("/opengraph") ||
        lower.contains("banner") ||
        lower.contains("/cards/") ||
        lower.contains("manifest")
    ) {
        return false
    }
    return lower.contains("/covers/") ||
        lower.endsWith(".jpg") ||
        lower.endsWith(".jpeg") ||
        lower.endsWith(".webp") ||
        lower.endsWith(".png") ||
        lower.endsWith(".avif")
}

internal fun extractMangaCover(doc: Document, manga: SManga, html: String): String? = extractMangaCover(doc, manga.url, manga.thumbnailUrl, html)

internal fun extractMangaCover(doc: Document, mangaUrl: String, existingThumbnail: String?, html: String): String? {
    if (isValidCoverUrl(existingThumbnail)) {
        return existingThumbnail
    }

    val mainImg = doc.selectFirst("img[alt^='Capa de '], img[alt*='Capa de']")
    if (mainImg != null) {
        val cover = extractCoverUrl(mainImg)
        if (isValidCoverUrl(cover)) {
            return cover
        }
    }

    val anyCoverImg = doc.selectFirst("img[src*='covers'], img[srcset*='covers']")
    if (anyCoverImg != null) {
        val cover = extractCoverUrl(anyCoverImg)
        if (isValidCoverUrl(cover)) {
            return cover
        }
    }

    val slug = mangaUrl.substringAfter("/manga/").substringBefore("/").trim()
    if (slug.isNotEmpty()) {
        val rawMatch = Regex(
            """https://imagens\.gomangas\.com/covers/""" + Regex.escape(slug) + """\.(?:jpg|webp|png|jpeg)""",
            RegexOption.IGNORE_CASE,
        ).find(html)
        if (rawMatch != null && isValidCoverUrl(rawMatch.value)) {
            return rawMatch.value
        }

        val encMatch = Regex(
            """https%3A%2F%2Fimagens\.gomangas\.com%2Fcovers%2F""" + Regex.escape(slug) + """\.(?:jpg|webp|png|jpeg)""",
            RegexOption.IGNORE_CASE,
        ).find(html)
        if (encMatch != null) {
            val decoded = cleanCoverUrl(encMatch.value)
            if (isValidCoverUrl(decoded)) {
                return decoded
            }
        }

        return "https://imagens.gomangas.com/covers/$slug.jpg"
    }

    return null
}

internal fun parseChapterNumberFromText(slug: String, text: String): Float {
    val match = Regex("""(?:capitulo|cap\.?)\s*(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE).find(text)
        ?: Regex("""capitulo-(\d+(?:-\d+)?)""", RegexOption.IGNORE_CASE).find(slug)
    if (match != null) {
        val raw = match.groupValues[1].replace("-", ".")
        return raw.toFloatOrNull() ?: -1f
    }
    return -1f
}

internal fun buildGoMangasImageRequest(imageUrl: String, baseUrl: String, baseHeaders: Headers? = null): Request {
    val trimmed = imageUrl.trim().replace(" ", "%20")
    val fullUrl = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
        trimmed
    } else {
        "$baseUrl${if (trimmed.startsWith("/")) "" else "/"}$trimmed"
    }

    val uri = fullUrl.toHttpUrlOrNull() ?: fullUrl.toHttpUrl()
    val builder = baseHeaders?.newBuilder() ?: Headers.Builder()

    builder
        .set("User-Agent", USER_AGENT)
        .set("Accept", "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8")
        .set("Sec-Fetch-Dest", "image")
        .set("Sec-Fetch-Mode", "no-cors")
        .removeAll("Origin")

    if (uri.host.contains("gomangas.com")) {
        builder.set("Referer", "$baseUrl/")
        builder.set("Sec-Fetch-Site", "same-site")
    } else {
        builder.removeAll("Referer")
        builder.set("Sec-Fetch-Site", "cross-site")
    }

    return Request.Builder()
        .url(uri)
        .headers(builder.build())
        .get()
        .build()
}
