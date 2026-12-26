package eu.kanade.tachiyomi.extension.pt.animexnovel

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.network.post
import keiyoushi.network.rateLimit
import keiyoushi.source.KeiSource
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.utils.asJsoup
import keiyoushi.utils.parseAs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.text.Normalizer
import kotlin.collections.map
import kotlin.collections.plusAssign
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@Source
abstract class AnimeXNovel : KeiSource() {

    override val supportsLatest: Boolean = true

    override fun OkHttpClient.Builder.configureClient() = this
        .readTimeout(1.minutes)
        .callTimeout(1.minutes)
        .rateLimit(3, 1.seconds)

    // ========================== Popular ===================================

    private val popularFilter = FilterList(
        listOf(
            BoxList("", setOf("Mangá", "Manhwa", "Manhua").map { BoxValue("", it) }).apply {
                state.forEach { it.state = true }
            },
        ),
    )

    override suspend fun getPopularMangaList(page: Int): MangasPage = getSearchMangaList(page, "", popularFilter)

    // ========================== Latest ====================================

    override suspend fun getLatestMangaList(page: Int): MangasPage {
        val mangas = client.get(baseUrl, Fetch.DOCUMENT).asJsoup()
            .let(::parseLatestMangaList)
        return MangasPage(mangas, hasNextPage = false)
    }

    // ========================== Search ====================================

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val form = FormBody.Builder()
            .add("action", "axn_filter_obras")
            .add("posts_per_page", "21")
            .add("search", normalizeSearchQuery(query))
            .add("paged", page.toString())
            .apply {
                filters.filterIsInstance<BoxList>()
                    .also { filterList ->
                        filterList.find { it.name.contains("ordem", ignoreCase = true) }
                            ?.state?.find(CheckBox::state)?.let {
                                if (it.id.isBlank()) return@let
                                add("letra", it.id)
                            }
                    }
                    .filterNot { it.name.contains("ordem", ignoreCase = true) }
                    .flatMap(BoxList::state)
                    .filter { it.state && it.id.isNotBlank() }
                    .forEach { filter -> add("terms[]", filter.id) }
            }
            .build()
        return client.post("$baseUrl/wp-admin/admin-ajax.php", Fetch.DOCUMENT, form).asJsoup().let(::searchMangaParse)
    }

    private var lastManga: SManga? = null

    private fun searchMangaParse(document: Document): MangasPage {
        val mangas = document.select("a.axn-card").map(::mangaFromElement).toMutableList()
        val hasNextPage = mangas.isNotEmpty() && mangas.size > 1

        when {
            hasNextPage -> {
                lastManga = mangas.removeAt(mangas.lastIndex)
            }
            else -> {
                lastManga?.let { mangas += it }
            }
        }

        return MangasPage(mangas, hasNextPage = hasNextPage)
    }

    // ========================== Details ===================================

    override suspend fun getMangaByUrl(url: okhttp3.HttpUrl): SManga = parseMangaDetails(client.get(url, Fetch.DOCUMENT).asJsoup(), url.toString())

    // ========================== Chapters ==================================

    override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean) = client.get(getMangaUrl(manga), Fetch.DOCUMENT).asJsoup().let { document ->
        keiyoushi.source.model.SMangaUpdate(
            if (fetchDetails) parseMangaDetails(document, getMangaUrl(manga)) else manga,
            if (fetchChapters) fetchChapterList(document) else chapters,
        )
    }

    private suspend fun fetchChapterList(document: Document): List<SChapter> {
        val category = document.selectFirst("[id^=axn-list-][data-categoria]")
            ?.attr("data-categoria") ?: return emptyList()
        val url = "$baseUrl/wp-json/wp/v2/posts".toHttpUrl().newBuilder()
            .addQueryParameter("categories", category)
            .addQueryParameter("orderby", "date")
            .addQueryParameter("order", "desc")
            .addQueryParameter("per_page", "100")
        val chapters = mutableListOf<SChapter>()
        for (page in 1..MAX_CHAPTER_PAGES) {
            url.setQueryParameter("page", page.toString())
            val response = client.get(url.build(), Fetch.XHR, ensureSuccess = false)
            val shouldContinue = response.use { res ->
                if (!res.isSuccessful) return@use false
                val totalPages = res.header("X-WP-TotalPages")?.toIntOrNull()
                val rawChapters = res.parseAs<List<ChapterDto>>()
                chapters += chapterListParse(rawChapters)
                shouldFetchNextChapterPage(page, MAX_CHAPTER_PAGES, totalPages, rawChapters.size)
            }
            if (!shouldContinue) break
        }
        return chapters
    }

    private fun chapterListParse(rawChapters: List<ChapterDto>): List<SChapter> = rawChapters
        .map(ChapterDto::toSChapter)
        .onEach { chapter -> chapter.setUrlWithoutDomain(chapter.url) }
        .filter { it.url.contains("capitulo") }

    // ========================== Pages =====================================

    private val pageContainerSelector = ".spice-block-img-gallery, .wp-block-gallery, .spnc-entry-content"

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val document = client.get(getChapterUrl(chapter), Fetch.DOCUMENT).asJsoup()
        val images = document.selectFirst(pageContainerSelector)?.select("img")
            ?: document.select("article .entry-content img[src*=/wp-content/uploads/]")
        return images.mapIndexed { index, element ->
            Page(index, imageUrl = element.absUrl("src"))
        }
    }

    // =========================== Filters ==================================

    private class BoxList(title: String, values: List<BoxValue>) : Filter.Group<CheckBox>(title, values.map { CheckBox(it.name, it.id) })

    private class CheckBox(name: String, val id: String = name) : Filter.CheckBox(name)

    private class BoxValue(val name: String, val id: String = name)

    private var options: List<Pair<String, List<BoxValue>>> = emptyList()

    private val scope = CoroutineScope(Dispatchers.IO)

    private var fetchFiltersAttempts: Int = 0

    private fun fetchFilters() {
        if (fetchFiltersAttempts < 3 && options.isEmpty()) {
            try {
                options = client.newCall(filterRequest()).execute()
                    .use { parseOptions(it.asJsoup()) }
            } catch (_: Exception) {
            } finally {
                fetchFiltersAttempts++
            }
        }
    }

    private fun filterRequest(): Request = Request.Builder().url("$baseUrl/pesquisar").headers(headers).get().build()

    private fun parseOptions(document: Document): List<Pair<String, List<BoxValue>>> {
        val filtersSelectors = setOf(
            "grp-alfabeto",
            "grp-demografia",
            "grp-classificacao",
            "grp-categorias",
            "grp-tags",
        )
        return filtersSelectors.mapNotNull { selector ->
            val title = document.selectFirst(".filter-section-title:has( + #$selector)")?.text()
                ?: return@mapNotNull null
            title to document.select("#$selector .axn-chip").map { element ->
                BoxValue(element.text(), element.attr("data-value"))
            }
        }
    }

    override fun getFilterList(data: JsonElement?): FilterList {
        scope.launch { fetchFilters() }

        val filters: MutableList<Filter<out Any>> = mutableListOf()

        if (options.isNotEmpty()) {
            options.forEachIndexed { index, (title, values) ->
                if (index != 0) {
                    filters += Filter.Separator()
                }
                filters += BoxList(title, values)
            }
        } else {
            filters += listOf(
                Filter.Separator(),
                Filter.Header("Aperte 'Redefinir' para tentar mostrar os filtros"),
            )
        }
        return FilterList(filters)
    }

    // =========================== Utils ====================================

    private fun mangaFromElement(element: Element): SManga = parseMangaCard(element)
}

internal const val MAX_CHAPTER_PAGES = 100

private val AUTHOR_LABEL_REGEX = Regex("^autor(?:a|es)?\\s*:\\s*(.+)$", RegexOption.IGNORE_CASE)
private val ARTIST_LABEL_REGEX = Regex("^arte\\s*:\\s*(.+)$", RegexOption.IGNORE_CASE)
private val GENRE_LABEL_REGEX = Regex("^g[êe]neros?\\s*:\\s*(.+)$", RegexOption.IGNORE_CASE)
private val INLINE_SYNOPSIS_REGEX = Regex("^sinopse\\s*:\\s*", RegexOption.IGNORE_CASE)

internal fun normalizeSearchQuery(query: String): String {
    val decomposed = Normalizer.normalize(query.trim(), Normalizer.Form.NFD)
    val result = StringBuilder(decomposed.length)
    var lastBaseIsAsciiLetter = false
    for (ch in decomposed) {
        if (Character.getType(ch) == Character.NON_SPACING_MARK.toInt()) {
            if (lastBaseIsAsciiLetter) continue
        } else {
            lastBaseIsAsciiLetter = ch in 'A'..'Z' || ch in 'a'..'z'
        }
        result.append(ch)
    }
    return Normalizer.normalize(result.toString(), Normalizer.Form.NFC)
}

internal fun shouldFetchNextChapterPage(
    page: Int,
    maxPages: Int,
    totalPages: Int?,
    rawCount: Int,
): Boolean = rawCount > 0 && page < maxPages && (totalPages == null || page < totalPages)

internal fun parseLatestMangaList(document: Document): List<SManga> {
    val container = document.select(".axn-section-header")
        .firstOrNull { header ->
            header.selectFirst("h1, h2, h3, h4, h5, h6")
                ?.text()
                ?.trim()
                ?.equals("Últimos Mangás", ignoreCase = true) == true
        }
        ?.nextElementSibling()
        ?.takeIf { it.hasClass("axn-piz-container") }
        ?: document.selectFirst(".axn-section-wrapper:has(.widget-title:contains(Últimos Mangás)) .axn-piz-container")
    return container?.select(".axn-piz-card")?.map(::parseMangaCard).orEmpty()
}

internal fun parseMangaDetails(document: Document, url: String) = SManga.create().apply {
    title = document.selectFirst("h1")!!.text()
    thumbnailUrl = document.selectFirst("meta[itemprop=image]")?.absUrl("content")?.takeIf(String::isNotBlank)
        ?: document.selectFirst(".wp-block-media-text__media img")?.absUrl("src")?.takeIf(String::isNotBlank)
        ?: document.selectFirst("meta[property=og:image]")?.absUrl("content")?.takeIf(String::isNotBlank)
    author = extractInfoField(document, AUTHOR_LABEL_REGEX)
    artist = extractInfoField(document, ARTIST_LABEL_REGEX)
    genre = document.selectFirst("meta[itemprop=genre]")?.attr("content")?.takeIf(String::isNotBlank)
        ?: extractInfoField(document, GENRE_LABEL_REGEX)
    description = extractDescription(document)
        ?: document.selectFirst("meta[itemprop=description]")?.attr("content")?.takeIf(String::isNotBlank)
        ?: extractJsonLdString(document, "description")
    val statusText = document.selectFirst("meta[itemprop=creativeWorkStatus]")?.attr("content")?.takeIf(String::isNotBlank)
        ?: extractJsonLdString(document, "creativeWorkStatus")
    status = when (statusText?.trim()?.lowercase()) {
        "ongoing", "em andamento", "em lançamento", "em lancamento" -> SManga.Status.ONGOING
        "completed", "completo", "concluído", "concluido", "finalizado" -> SManga.Status.COMPLETED
        else -> SManga.Status.UNKNOWN
    }

    setUrlWithoutDomain(url)
}

private fun parseMangaCard(element: Element): SManga = SManga.create().apply {
    title = element.selectFirst("h2, h3, .search-content")!!.text()
    thumbnailUrl = element.selectFirst("img")?.absUrl("src")
    setUrlWithoutDomain(element.selectFirst("a")!!.absUrl("href"))
}

private fun extractInfoField(document: Document, labelRegex: Regex): String? = document.select(".wp-block-media-text__content li, ul.wp-block-list li")
    .firstNotNullOfOrNull { item ->
        labelRegex.matchEntire(item.text().trim())?.groupValues?.getOrNull(1)?.trim()?.takeIf(String::isNotBlank)
    }
    ?: document.select("li").firstNotNullOfOrNull { item ->
        labelRegex.matchEntire(item.text().trim())?.groupValues?.getOrNull(1)?.trim()?.takeIf(String::isNotBlank)
    }

private fun extractJsonLdString(document: Document, key: String): String? = document.select("script#axn-data, script[type=application/ld+json]")
    .firstNotNullOfOrNull { script ->
        runCatching {
            val obj = Json.parseToJsonElement(script.data().trim()) as? JsonObject
            (obj?.get(key) as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content?.trim()?.takeIf(String::isNotBlank)
        }.getOrNull()
    }

private fun extractDescription(document: Document): String? {
    val synopsisHeading = document.select("h1, h2, h3, h4, h5, h6")
        .firstOrNull { heading ->
            val rawLabel = heading.selectFirst(".wp-block-accordion-heading__toggle-title")?.text()
                ?: heading.text()
            val normalized = rawLabel.trim().trimEnd('+', ':').trim().lowercase()
            normalized == "ler sinopse" || normalized == "sinopse"
        }
    if (synopsisHeading != null) {
        val paragraphs = synopsisHeading.parents()
            .asSequence()
            .mapNotNull { ancestor ->
                ancestor.select(".eb-accordion-content p")
                    .takeIf { it.isNotEmpty() }
                    ?: ancestor.select(".wp-block-accordion-panel p")
                        .takeIf { it.isNotEmpty() }
            }
            .firstOrNull()
            ?.map { it.text().trim() }
            ?.filter(String::isNotBlank)
            .orEmpty()
        if (paragraphs.isNotEmpty()) {
            return paragraphs.joinToString("\n\n")
        }
    }
    return extractInlineSynopsis(document)
}

private fun extractInlineSynopsis(document: Document): String? {
    val firstParagraph = document.select(".wp-block-media-text__content > p")
        .firstOrNull { INLINE_SYNOPSIS_REGEX.containsMatchIn(it.text().trim()) }
        ?: return null
    val paragraphs = mutableListOf<String>()
    firstParagraph.text().trim().replaceFirst(INLINE_SYNOPSIS_REGEX, "").trim()
        .takeIf(String::isNotBlank)
        ?.let(paragraphs::add)
    var sibling = firstParagraph.nextElementSibling()
    while (sibling != null && sibling.tagName() == "p") {
        sibling.text().trim().takeIf(String::isNotBlank)?.let(paragraphs::add)
        sibling = sibling.nextElementSibling()
    }
    return paragraphs.joinToString("\n\n").takeIf(String::isNotBlank)
}
