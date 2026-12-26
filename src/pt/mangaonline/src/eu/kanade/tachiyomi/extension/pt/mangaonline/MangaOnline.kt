package eu.kanade.tachiyomi.extension.pt.mangaonline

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
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.Calendar
import kotlin.time.Duration.Companion.seconds

@Source
abstract class MangaOnline : KeiSource() {

    override fun OkHttpClient.Builder.configureClient() = rateLimit(2, 1.seconds)

    // ============================== Popular ================================

    override suspend fun getPopularMangaList(page: Int): MangasPage {
        val document = client.get("$baseUrl/manga/page/$page/?ordem=popular").asJsoup()

        val mangas = document.select(POPULAR_CARD_SELECTOR).mapNotNull(::mangaFromElement)
        val hasNextPage = document.selectFirst(POPULAR_NEXT_SELECTOR) != null

        return MangasPage(mangas, hasNextPage)
    }

    // ============================== Latest ================================

    override suspend fun getLatestMangaList(page: Int): MangasPage {
        val url = if (page == 1) "$baseUrl/?atualizacoes=1" else "$baseUrl/page/$page/?atualizacoes=1"
        val document = client.get(url).asJsoup()

        val mangas = document.select(LATEST_CARD_SELECTOR).mapNotNull(::mangaFromElement)
        val hasNextPage = document.selectFirst(LATEST_NEXT_SELECTOR) != null

        return MangasPage(mangas, hasNextPage)
    }

    private fun mangaFromElement(element: Element): SManga? {
        val card = parseMangaCard(element) ?: return null
        return SManga.create().apply {
            title = card.title
            setUrlWithoutDomain(card.url)
            thumbnailUrl = card.thumbnailUrl
        }
    }

    // ============================== Search ================================

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val url = baseUrl.toHttpUrl().newBuilder().apply {
            if (query.isNotBlank()) {
                addQueryParameter("s", query)
                if (page > 1) {
                    addQueryParameter("paged", page.toString())
                }
            } else {
                addPathSegment("manga")
                if (page > 1) {
                    addPathSegment("page")
                    addPathSegment(page.toString())
                }
                val order = filters.firstInstanceOrNull<SortFilter>()?.selectedValue ?: "popular"
                addQueryParameter("ordem", order)
            }
        }.build()

        val document = client.get(url).asJsoup()
        val mangas = document.select(SEARCH_CARD_SELECTOR).mapNotNull(::mangaFromElement)
        val hasNextPage = document.selectFirst(SEARCH_NEXT_SELECTOR) != null

        return MangasPage(mangas, hasNextPage)
    }

    // ============================== Details ================================

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val document = client.get(getMangaUrl(manga)).asJsoup()

        val updatedManga = manga.apply {
            title = parseMangaTitle(document, manga.title)
            document.selectFirst(".manga-cover img")?.attr("abs:src")?.ifEmpty { null }?.let { thumbnailUrl = it }
            description = document.selectFirst(".synopsis-content")?.text()
            genre = parseMangaGenres(document)

            document.select(".manga-meta-item").forEach { item ->
                val label = item.selectFirst(".meta-label")?.text() ?: return@forEach
                val value = item.selectFirst(".meta-value")?.text() ?: return@forEach

                when (label) {
                    "Status:" -> status = parseStatus(value)
                    "Autor:" -> author = value
                    "Artista:" -> artist = value
                }
            }
        }

        val updatedChapters = if (fetchChapters) fetchChapterList(document) else chapters

        return SMangaUpdate(updatedManga, updatedChapters)
    }

    private fun fetchChapterList(document: Document): List<SChapter> = parseChapterItems(document).map { item ->
        SChapter.create().apply {
            name = item.name
            setUrlWithoutDomain(item.url)
            dateUpload = parseRelativeDateMs(item.dateText)
        }
    }

    private fun parseStatus(status: String) = when (status) {
        "Em Lançamento", "Em Andamento" -> SManga.Status.ONGOING
        "Completo" -> SManga.Status.COMPLETED
        "Cancelado" -> SManga.Status.CANCELLED
        "Pausado", "Hiato" -> SManga.Status.ON_HIATUS
        else -> SManga.Status.UNKNOWN
    }

    // ============================== Pages ================================

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val document = client.get(getChapterUrl(chapter)).asJsoup()
        return parsePageImageUrls(document).mapIndexed { index, url ->
            Page(index, imageUrl = url)
        }
    }

    // ============================== Helpers ================================

    override fun getFilterList(data: JsonElement?): FilterList = FilterList(
        SortFilter(),
    )

    class SortFilter :
        Filter.Select<String>(
            "Ordenar por",
            arrayOf("Mais populares", "Mais recentes"),
        ) {
        val selectedValue: String
            get() = when (state) {
                0 -> "popular"
                1 -> "recentes"
                else -> "popular"
            }
    }
}

internal const val POPULAR_CARD_SELECTOR = "article.manga-card-modern, .manga-archive-grid article.home-manga-card, article.home-manga-card"
internal const val LATEST_CARD_SELECTOR = "article.manga-card-modern, .home-latest-grid article.home-manga-card, article.home-manga-card"
internal const val SEARCH_CARD_SELECTOR = ".manga-grid.search-results-grid .manga-card, article.manga-card-modern, .manga-archive-grid article.home-manga-card, article.home-manga-card"
internal const val POPULAR_NEXT_SELECTOR = ".pagination-container a.next, .manga-archive-pagination a.next, a.next.page-numbers"
internal const val LATEST_NEXT_SELECTOR = ".pagination-container a.next, .home-latest-pagination a.next, .home-latest-pagination span.is-current + a, a.next.page-numbers, link[rel=next]"
internal const val SEARCH_NEXT_SELECTOR = "a.next.page-numbers, .pagination-container a.next, .manga-archive-pagination a.next"
internal const val PAGE_IMAGE_SELECTOR = "img.chapter-image, .chapter-image-container img, .chapter-images img"

internal data class ParsedMangaCard(
    val title: String,
    val url: String,
    val thumbnailUrl: String?,
)

internal data class ParsedChapter(
    val name: String,
    val url: String,
    val dateText: String?,
)

internal fun parseMangaCard(element: Element): ParsedMangaCard? {
    val link = element.selectFirst("a.manga-cover-link, a.manga-card-link, h3.manga-title-modern a, h3 a, a:has(h3)")
        ?: element.selectFirst("a")
        ?: return null
    val url = link.attr("abs:href").ifEmpty { return null }
    val titleElement = element.selectFirst("h3.manga-title-modern a, h3.manga-title-modern, h3.manga-card-title, h3 a, h3")
    val title = titleElement?.text()?.trim()?.ifEmpty { null }
        ?: element.selectFirst("img")?.attr("alt")?.trim()?.ifEmpty { null }
        ?: ""
    val thumbnailUrl = element.selectFirst("img")?.let { img ->
        img.attr("abs:src").ifEmpty { img.attr("abs:data-src") }.ifEmpty { null }
    }
    return ParsedMangaCard(title = title, url = url, thumbnailUrl = thumbnailUrl)
}

internal fun parseMangaTitle(document: Document, fallback: String): String {
    val heading = document.selectFirst("h1.manga-title") ?: return fallback
    return heading.ownText().trim().ifEmpty { null }
        ?: heading.text().removePrefix("br").trim().ifEmpty { null }
        ?: fallback
}

internal fun parseMangaGenres(document: Document): String = document.select(".manga-tags a, .manga-tags .manga-tag")
    .map { it.text().trim() }
    .filter { it.isNotEmpty() && !it.all(Char::isDigit) }
    .distinct()
    .joinToString()

internal fun parseChapterItems(document: Document): List<ParsedChapter> {
    val container = document.selectFirst(".chapters-container") ?: return emptyList()
    return container.select(".chapters-list .chapter-item").mapNotNull { el ->
        val link = el.selectFirst(".chapter-link") ?: return@mapNotNull null
        val url = link.attr("abs:href").ifEmpty { return@mapNotNull null }
        ParsedChapter(
            name = el.selectFirst(".chapter-number")?.text()?.trim()?.ifEmpty { null } ?: "Capítulo",
            url = url,
            dateText = el.selectFirst(".chapter-date")?.text()?.trim()?.ifEmpty { null },
        )
    }
}

internal fun parsePageImageUrls(document: Document): List<String> = document.select(PAGE_IMAGE_SELECTOR).mapNotNull { img ->
    img.attr("abs:src").ifEmpty { img.attr("abs:data-src") }.ifEmpty { null }
}

internal fun parseRelativeDateMs(date: String?, now: Calendar = Calendar.getInstance()): Long {
    if (date.isNullOrEmpty()) return 0L

    val number = Regex("""\d+""").find(date)?.value?.toIntOrNull() ?: return 0L
    val cal = now.clone() as Calendar

    return when {
        date.contains("ano", true) -> cal.apply { add(Calendar.YEAR, -number) }.timeInMillis
        date.contains("mês", true) || date.contains("meses", true) -> cal.apply { add(Calendar.MONTH, -number) }.timeInMillis
        date.contains("semana", true) -> cal.apply { add(Calendar.WEEK_OF_YEAR, -number) }.timeInMillis
        date.contains("dia", true) -> cal.apply { add(Calendar.DAY_OF_MONTH, -number) }.timeInMillis
        date.contains("hora", true) -> cal.apply { add(Calendar.HOUR, -number) }.timeInMillis
        date.contains("minuto", true) -> cal.apply { add(Calendar.MINUTE, -number) }.timeInMillis
        else -> 0L
    }
}
