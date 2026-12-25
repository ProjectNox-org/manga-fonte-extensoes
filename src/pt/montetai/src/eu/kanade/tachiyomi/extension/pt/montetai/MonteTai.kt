package eu.kanade.tachiyomi.extension.pt.montetai

import eu.kanade.tachiyomi.multisrc.madara.Madara
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.network.rateLimit
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.source.model.SMangaUpdate
import keiyoushi.utils.MarkdownDescription
import keiyoushi.utils.asJsoup
import keiyoushi.utils.attrOrNull
import keiyoushi.utils.getStringOrNull
import keiyoushi.utils.textOrNull
import keiyoushi.utils.tryParseDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.IOException
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

internal const val MONTE_TAI_LAYOUT_CHANGED = "Layout do catálogo do Monte Tai não reconhecido (o site foi alterado); atualize a extensão"

internal fun isDynamicSiteRequest(url: HttpUrl, baseHost: String): Boolean = url.host == baseHost && !url.encodedPath.startsWith("/wp-content/uploads/")

internal data class CatalogResult(val mangas: List<SManga>, val hasNextPage: Boolean)

@Source
abstract class MonteTai : Madara() {
    override val chapterDateFormat = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.forLanguageTag("pt-BR"))

    override val pageSize = 16

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder {
        val baseHost = baseUrl.toHttpUrl().host
        return rateLimit(3, 1.seconds) { isDynamicSiteRequest(it, baseHost) }
            .rateLimit(10, 1.seconds)
    }

    override fun getHomeUrl() = "$baseUrl/obras/"

    override suspend fun getPopularMangaList(page: Int): MangasPage = catalogPage(
        page = page,
        params = mapOf("mt_sort" to "views"),
    )

    override suspend fun getLatestMangaList(page: Int): MangasPage = catalogPage(
        page = page,
        params = mapOf("mt_sort" to "latest"),
    )

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val params = buildMap {
            query.trim().takeIf { it.isNotEmpty() }?.let { put("s", it) }
            filters.filterIsInstance<MonteTaiSortFilter>().firstOrNull()?.value?.takeIf { it.isNotBlank() }?.let { put("mt_sort", it) }
            filters.filterIsInstance<MonteTaiStatusFilter>().firstOrNull()?.value?.takeIf { it.isNotBlank() }?.let { put("mt_status", it) }
            filters.filterIsInstance<MonteTaiTypeFilter>().firstOrNull()?.value?.takeIf { it.isNotBlank() }?.let { put("mt_type", it) }
            filters.filterIsInstance<MonteTaiGenreFilter>().firstOrNull()?.value?.takeIf { it.isNotBlank() }?.let { put("mt_genre", it) }
        }
        return catalogPage(page, params)
    }

    private suspend fun catalogPage(page: Int, params: Map<String, String> = emptyMap()): MangasPage {
        val url = "$baseUrl/obras/".toHttpUrl().newBuilder().apply {
            params.forEach { (name, value) -> addQueryParameter(name, value) }
            if (page > 1) addQueryParameter("mt_page", page.toString())
        }.build().toString()
        val document = fetchDocument(url)
        siteProblem(document)?.let { throw IOException(it) }
        val result = parseCatalogDocument(document)
            ?: throw IOException(MONTE_TAI_LAYOUT_CHANGED)
        return MangasPage(result.mangas, result.hasNextPage)
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host) return null
        val workPath = normalizeWorkPath(url.encodedPath) ?: return null
        val document = fetchDocument(baseUrl.trimEnd('/') + workPath)
        return parseMangaDetails(document).apply { initialized = true }
    }

    override fun getMangaUrl(manga: SManga): String {
        val candidate = manga.memo.getStringOrNull("path")?.takeIf { it.isNotBlank() } ?: manga.url
        return resolveWorkUrl(candidate, manga.url)
    }

    private fun resolveWorkUrl(candidate: String, fallback: String): String {
        val raw = candidate.trim()
        if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) return raw
        if (raw.startsWith("/")) {
            val path = normalizeWorkPath(raw) ?: raw
            return baseUrl.trimEnd('/') + path
        }
        if (raw.all(Char::isDigit)) return "$baseUrl/?p=$raw"
        val normalized = normalizeWorkPath("/" + raw.trimStart('/')) ?: normalizeWorkPath("/" + fallback.trimStart('/'))
        return normalized?.let { baseUrl.trimEnd('/') + it } ?: "$baseUrl/${raw.trimStart('/')}"
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        if (!fetchDetails && !fetchChapters) return SMangaUpdate(manga, chapters)
        val detailUrl = getMangaUrl(manga)
        val document = fetchDocument(detailUrl)
        siteProblem(document)?.let { throw IOException(it) }
        val updated = if (fetchDetails) parseMangaDetails(document) else manga
        val updatedChapters = if (fetchChapters) fetchAllChapters(detailUrl, document) else chapters
        return SMangaUpdate(updated, updatedChapters)
    }

    override suspend fun fetchChapters(mangaPath: String, id: String, mangaPage: Document?): List<SChapter> {
        val detailUrl = resolveWorkUrl(mangaPath, mangaPath)
        return fetchAllChapters(detailUrl, mangaPage)
    }

    private suspend fun fetchAllChapters(detailUrl: String, firstPage: Document?): List<SChapter> {
        val first = firstPage ?: fetchDocument(detailUrl)
        val pageLocation = first.location().toHttpUrlOrNull()
        val url = pageLocation?.toString() ?: detailUrl
        val mangaPath = pageLocation?.encodedPath?.trimEnd('/')?.plus("/") ?: "/"
        val result = mutableListOf<SChapter>()
        result += parseChapterPage(first, mangaPath)
        val totalPages = parsePaginationInfo(first)?.second ?: 1
        if (totalPages > 1) {
            for (page in 2..minOf(totalPages, MAX_CHAPTER_PAGES)) {
                val pageUrl = url.toHttpUrl().newBuilder().addQueryParameter("mt_chapter_page", page.toString()).build().toString()
                val document = fetchDocument(pageUrl)
                val chapters = parseChapterPage(document, mangaPath)
                if (chapters.isEmpty()) break
                result += chapters
            }
        }
        return result.distinctBy { it.url }
    }

    override suspend fun getRelatedMangaList(manga: SManga): List<SManga> = emptyList()

    override suspend fun fetchFilterData(): JsonElement {
        val document = fetchDocument("$baseUrl/obras/")
        siteProblem(document)?.let { throw IOException(it) }
        return buildJsonArray {
            parseGenres(document).forEach { genre ->
                add(
                    buildJsonObject {
                        put("name", genre.name)
                        put("slug", genre.slug)
                    },
                )
            }
        }
    }

    override fun getFilterList(data: JsonElement?): FilterList {
        val genres = (data as? JsonArray)?.mapNotNull { entry ->
            val obj = entry as? JsonObject ?: return@mapNotNull null
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val slug = (obj["slug"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            Genre(name, slug)
        }.orEmpty()
        return FilterList(
            buildList {
                add(MonteTaiSortFilter())
                add(MonteTaiStatusFilter())
                add(MonteTaiTypeFilter())
                if (genres.isNotEmpty()) add(MonteTaiGenreFilter(genres))
            },
        )
    }

    override fun getChapterUrl(chapter: SChapter): String {
        val raw = chapter.url.trim()
        if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) return raw
        val path = if (raw.startsWith("/")) {
            raw
        } else {
            val mangaPath = chapter.memo.getStringOrNull("mangaPath")
                ?: chapter.memo.getStringOrNull("path")
                ?: throw IOException("Atualize a lista de capítulos")
            mangaPath.trimEnd('/') + "/" + raw.trim('/') + "/"
        }
        val normalized = if (path.startsWith("/manga/")) "/obra/" + path.removePrefix("/manga/") else path
        return baseUrl.trimEnd('/') + normalized
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterUrl = getChapterUrl(chapter)
        val document = fetchDocument(chapterUrl)
        siteProblem(document)?.let { throw IOException(it) }
        val images = parseReaderPages(document)
        if (images.isEmpty()) {
            throw IOException("As páginas do capítulo não carregaram no novo leitor do Monte Tai; atualize a extensão")
        }
        return images.mapIndexed { index, imageUrl -> Page(index, url = chapterUrl, imageUrl = imageUrl) }
    }

    private suspend fun fetchDocument(url: String): Document {
        val document = try {
            client.get(url, Fetch.DOCUMENT).asJsoup()
        } catch (e: HttpException) {
            throw IOException("O site do Monte Tai respondeu HTTP ${e.code} ao carregar $url", e)
        }
        if (isCloudflareChallenge(document) || isMaintenancePage(document)) {
            throw IOException(siteProblem(document) ?: "O site do Monte Tai está temporariamente indisponível")
        }
        return document
    }

    companion object {
        private const val MAX_CHAPTER_PAGES = 50
    }
}

internal fun siteProblem(document: Document): String? {
    val title = document.title().lowercase()
    val html = document.html()
    val text = document.body()?.text()?.lowercase().orEmpty()
    return when {
        "just a moment" in title || "um momento" in title || "_cf_chl_opt" in html || document.selectFirst("#challenge-form, .cf-browser-verification") != null ->
            "O site do Monte Tai está protegido pelo Cloudflare; abra a fonte no WebView para concluir a verificação"
        "manuten" in title || "manutenção" in text || "voltamos em breve" in text ->
            "O site do Monte Tai está em manutenção"
        "acesso restrito" in text || "conexão barrada" in text ->
            "O site do Monte Tai bloqueou o acesso"
        else -> null
    }
}

internal fun isCloudflareChallenge(document: Document): Boolean {
    val title = document.title().lowercase()
    return "just a moment" in title || "um momento" in title || "_cf_chl_opt" in document.html() ||
        document.selectFirst("#challenge-form, .cf-browser-verification") != null
}

internal fun isMaintenancePage(document: Document): Boolean {
    val text = document.body()?.text()?.lowercase().orEmpty()
    return "manutenção" in document.title().lowercase() || "voltamos em breve" in text
}

internal fun parseCatalogDocument(document: Document): CatalogResult? {
    if (document.selectFirst(".mtv-grid, .mtv-card, .mtv-empty, .mtv-results-heading, .mtv-pagination") == null) return null
    val cards = document.select("article.mtv-card, .mtv-card").mapNotNull { card ->
        val link = card.selectFirst("a[href*=/obra/]") ?: card.selectFirst("a[href]") ?: return@mapNotNull null
        val href = link.absUrl("href").ifBlank { link.attr("href") }
        val path = href.toHttpUrlOrNull()?.encodedPath ?: return@mapNotNull null
        if (!WORK_PATH_REGEX.matches(path)) return@mapNotNull null
        val title = card.selectFirst("h3, .mtv-card-title")?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: link.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            ?: return@mapNotNull null
        val image = card.selectFirst("img")
        val statusText = card.selectFirst("p")?.text()?.trim()
        SManga(
            url = path,
            title = title,
            thumbnailUrl = image?.let(::extractImageUrl),
            status = statusFromText(statusText),
        )
    }.distinctBy { it.url }
    val pageInfo = parsePaginationInfo(document)
    val hasNext = if (pageInfo != null) {
        pageInfo.first < pageInfo.second
    } else {
        document.select(".mtv-pagination a").any {
            it.text().contains("Próxima", ignoreCase = true) || it.text().contains("Proxima", ignoreCase = true)
        }
    }
    return CatalogResult(cards, hasNext)
}

internal fun parseMangaDetails(document: Document): SManga {
    val location = document.location().toHttpUrlOrNull() ?: document.baseUri().toHttpUrlOrNull()
    val path = location?.encodedPath?.let(::normalizeWorkPath)
        ?: document.baseUri().toHttpUrlOrNull()?.encodedPath?.let(::normalizeWorkPath)
        ?: throw IOException("Não foi possível identificar o endereço da obra no novo site")
    val title = document.selectFirst("#mtv-work-title, .mtv-work-copy h1, .mtv-work-summary h1")?.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        ?: document.selectFirst("meta[property=og:title]")?.attrOrNull("content")?.trim()?.takeIf { it.isNotEmpty() }
        ?: throw IOException("Não foi possível ler os detalhes da obra (layout alterado)")
    val synopsis = document.selectFirst(".mtv-work-synopsis-copy") ?: document.selectFirst(".mtv-work-synopsis")
    val cover = document.selectFirst(".mtv-work-cover, .mtv-hero-bg")?.let(::extractImageUrl)
    val status = document.selectFirst(".mtv-status")?.text()
    val author = document.selectFirst(".mtv-work-author, .mtv-work-meta .author")?.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        ?: document.select("a[href*=/autor/], a[href*=/author/]").eachText().joinToString().trim().ifEmpty { null }
    val artist = document.selectFirst(".mtv-work-artist")?.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        ?: document.select("a[href*=/artista/], a[href*=/artist/]").eachText().joinToString().trim().ifEmpty { null }
    val genres = document.select(".mtv-work-genres a, .mtv-genres-list a, .mtv-genre-list a").eachText().map { it.trim() }.filter { it.isNotEmpty() }
    val mangaId = document.selectFirst("[data-mt-favorite-toggle][data-manga-id]")?.attrOrNull("data-manga-id")
    return SManga(
        url = path,
        title = title,
        thumbnailUrl = cover,
        author = author,
        artist = artist,
        status = statusFromText(status),
        description = MarkdownDescription.Builder()
            .description(synopsis)
            .build(),
        genres = genres,
        memo = buildJsonObject {
            put("path", path)
            mangaId?.takeIf { it.isNotBlank() }?.let { put("id", it) }
        },
    )
}

internal fun parseChapterPage(document: Document, mangaPath: String): List<SChapter> = document.select("a.mtv-chapter").mapNotNull { anchor ->
    val href = anchor.absUrl("href").ifBlank { anchor.attr("href") }
    val path = href.toHttpUrlOrNull()?.encodedPath ?: return@mapNotNull null
    if (!path.startsWith("/obra/")) return@mapNotNull null
    val slug = path.trimEnd('/').substringAfterLast('/').takeIf { it.isNotEmpty() } ?: return@mapNotNull null
    val titleElement = anchor.selectFirst(".mtv-chapter-title")
    val name = titleElement?.clone()?.also { it.select(".mtv-new").remove() }?.text()?.trim()?.takeIf { it.isNotEmpty() }
        ?: anchor.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        ?: return@mapNotNull null
    val time = anchor.selectFirst("time")
    val dateValue = time?.attrOrNull("datetime") ?: time?.textOrNull()?.trim()
    SChapter(
        url = path,
        name = name,
        number = parseChapterNumber(name, slug).let {
            when {
                it == -2f -> null
                !it.isFinite() || it < 0f -> Double.NaN
                else -> it.toString().toDouble()
            }
        },
        dateUpload = parseSiteDate(dateValue),
        memo = buildJsonObject { put("mangaPath", mangaPath) },
    )
}.distinctBy { it.url }

internal fun parseReaderPages(document: Document): List<String> = document.select(".mtv-reader-pages figure.mtv-page img, .mtv-reader-pages img, figure.mtv-page img")
    .mapNotNull { image -> extractImageUrl(image) }
    .distinct()

internal fun parseGenres(document: Document): List<Genre> = document.select("select[name=mt_genre] option").mapNotNull { option ->
    val slug = option.attrOrNull("value")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
    val name = option.textOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
    Genre(name, slug)
}.distinctBy { it.slug }

internal fun parsePaginationInfo(document: Document): Pair<Int, Int>? {
    val paginationText = document.selectFirst(".mtv-pagination")?.textOrNull() ?: document.textOrNull()
    val match = PAGINATION_REGEX.find(paginationText ?: "") ?: return null
    val current = match.groupValues[1].toIntOrNull() ?: return null
    val total = match.groupValues[2].toIntOrNull() ?: return null
    return current to total
}

internal fun parseChapterNumber(name: String?, slug: String?): Float {
    for (source in listOfNotNull(name, slug)) {
        CHAPTER_NUMBER_REGEX.find(source)?.groupValues?.get(1)?.replace(',', '.')?.toFloatOrNull()?.let { return it }
    }
    return -1.0f
}

internal fun parseSiteDate(value: String?): Long {
    val raw = value?.trim()?.takeIf { it.isNotEmpty() } ?: return 0L
    runCatching { return OffsetDateTime.parse(raw).toInstant().toEpochMilli() }
    runCatching {
        return LocalDate.parse(raw, SITE_DATE_FORMAT).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    }
    return SITE_DATE_FORMAT.tryParseDate(raw, ZoneOffset.UTC)
}

internal fun statusFromText(value: String?): SManga.Status {
    val text = value?.lowercase()?.trim().orEmpty()
    return when {
        "andamento" in text || "ongoing" in text || "ativo" in text || "publicando" in text -> SManga.Status.ONGOING
        "conclu" in text || "complet" in text || "finaliz" in text -> SManga.Status.COMPLETED
        "hiato" in text || "hiatus" in text || "pausa" in text || "on hold" in text || "on-hold" in text -> SManga.Status.ON_HIATUS
        "cancel" in text -> SManga.Status.CANCELLED
        else -> SManga.Status.UNKNOWN
    }
}

internal fun extractImageUrl(element: Element): String? {
    val base = element.baseUri().ifBlank { null }
    val attrs = listOf(
        "data-src",
        "data-lazy-src",
        "data-original",
        "data-cfsrc",
        "data-full-url",
        "data-url",
        "data-srcset",
        "srcset",
        "src",
    )
    for (name in attrs) {
        val raw = element.attrOrNull(name)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        val chosen = if (name.endsWith("srcset", ignoreCase = true)) largestSrcset(raw) else raw
        normalizeImageUrl(chosen, base)?.let { return it }
    }
    return null
}

internal fun normalizeImageUrl(raw: String?, baseUri: String?): String? {
    var value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    value = Parser.unescapeEntities(value, false).replace("\\/", "/")
    if (value.startsWith("//")) {
        value = "https:$value"
    } else if (value.startsWith("/")) {
        val base = baseUri?.toHttpUrlOrNull() ?: return null
        val port = if (base.port == HttpUrl.defaultPort(base.scheme)) "" else ":${base.port}"
        value = "${base.scheme}://${base.host}$port$value"
    } else if (!value.startsWith("http://", true) && !value.startsWith("https://", true)) {
        if (value.startsWith("data:", true) || value.startsWith("blob:", true) || value.startsWith("javascript:", true)) return null
        val base = baseUri?.toHttpUrlOrNull() ?: return null
        value = base.resolve(value)?.toString() ?: return null
    }
    val url = value.toHttpUrlOrNull() ?: return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    val lower = url.toString().lowercase()
    if (PLACEHOLDER_REGEX.containsMatchIn(lower)) return null
    if (!IMAGE_EXTENSION_REGEX.containsMatchIn(lower)) return null
    return url.toString()
}

internal fun normalizeWorkPath(path: String): String? {
    val clean = path.trim().ifBlank { return null }
    val converted = when {
        clean.startsWith("/obra/") -> clean
        clean.startsWith("/manga/") -> "/obra/" + clean.removePrefix("/manga/")
        else -> return null
    }
    val parts = converted.trim('/').split('/')
    if (parts.size < 2 || parts[0] != "obra" || parts[1].isBlank()) return null
    return "/obra/${parts[1]}/"
}

private fun largestSrcset(value: String): String? = value.split(',')
    .mapNotNull { candidate ->
        val parts = candidate.trim().split(Regex("\\s+"))
        val url = parts.firstOrNull()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val score = parts.getOrNull(1)?.let { descriptor ->
            when {
                descriptor.endsWith("w", true) -> descriptor.dropLast(1).toDoubleOrNull() ?: 0.0
                descriptor.endsWith("x", true) -> (descriptor.dropLast(1).toDoubleOrNull() ?: 0.0) * 10_000
                else -> 0.0
            }
        } ?: 0.0
        url to score
    }
    .maxByOrNull { it.second }?.first

private val WORK_PATH_REGEX = Regex("""^/obra/[^/]+/?$""")
private val PAGINATION_REGEX = Regex("""Página\s+(\d+)\s+de\s+(\d+)""", RegexOption.IGNORE_CASE)
private val CHAPTER_NUMBER_REGEX = Regex("""(?i)cap[ií]tulo\s*(\d+(?:[.,]\d+)?)""")
private val IMAGE_EXTENSION_REGEX = Regex("""\.(jpe?g|png|webp|avif|gif|bmp)(?:$|\?)""")
private val PLACEHOLDER_REGEX = Regex("""(?:/|^)(placeholder|blank|spacer|loading|pixel|transparent|logo|favicon|avatar)(?:[^a-z]|$)""")
private val SITE_DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.forLanguageTag("pt-BR"))
