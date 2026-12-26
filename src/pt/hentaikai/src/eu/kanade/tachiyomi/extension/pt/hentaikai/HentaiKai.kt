package eu.kanade.tachiyomi.extension.pt.hentaikai

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.source.KeiSource
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.source.model.SMangaUpdate
import keiyoushi.source.model.UpdateStrategy
import keiyoushi.utils.asJsoup
import keiyoushi.utils.firstInstanceOrNull
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

@Source
abstract class HentaiKai : KeiSource() {

    override suspend fun getPopularMangaList(page: Int): MangasPage {
        val url = if (page == 1) "$baseUrl/mangas-hentai/" else "$baseUrl/mangas-hentai/page/$page/"
        return typeList(url, page, "mangas-hentai")
    }

    override suspend fun getLatestMangaList(page: Int): MangasPage {
        val url = if (page == 1) "$baseUrl/hentais/" else "$baseUrl/hentais/page/$page/"
        return typeList(url, page, "hentais")
    }

    private suspend fun typeList(url: String, page: Int, typePath: String): MangasPage {
        val document = client.get(url, Fetch.DOCUMENT).asJsoup()
        val mangas = document.select("a:has(div.box-info-serie)").map(::listingParse)
        val hasNextPage = document.selectFirst("a[href*=\"/$typePath/page/${page + 1}/\"]") != null
        return MangasPage(mangas, hasNextPage)
    }

    private fun listingParse(element: Element): SManga = SManga.create().apply {
        url = element.attr("abs:href").toHttpUrl().encodedPath.removePrefix("/")
        val rawTitle = element.attr("title").ifBlank {
            element.selectFirst("img")?.attr("alt").orEmpty()
        }.trim()
        check(rawTitle.isNotBlank()) { "Empty title for entry: $url" }
        title = rawTitle
        thumbnailUrl = element.selectFirst("img")?.let(::extractImageUrl)
    }

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        if (page > 1) return MangasPage(emptyList(), false)
        val type = filters.firstInstanceOrNull<TypeFilter>()?.toUriPart() ?: ""
        val base = if (type.isBlank()) baseUrl else "$baseUrl/$type"
        val url = base.toHttpUrl().newBuilder()
            .apply { if (query.isNotBlank()) addQueryParameter("s", query) }
            .build()
        val document = client.get(url, Fetch.DOCUMENT).asJsoup()
        if (isNoSearchResults(document, query)) return MangasPage(emptyList(), false)
        return MangasPage(document.select("a:has(div.box-info-serie)").map(::listingParse), false)
    }

    override fun getFilterList(data: JsonElement?): FilterList = FilterList(
        Filter.Header("Content type"),
        TypeFilter(),
    )

    private class TypeFilter :
        Filter.Select<String>(
            "Type",
            arrayOf(
                "All",
                "Hentais",
                "Mangás Hentai",
                "Doujinshis",
                "HQs Hentai",
                "Hentai 3D",
                "Imagens Hentai",
                "One-shots",
                "Animes Hentai",
                "Coloridos",
                "Exclusivo",
            ),
        ) {
        fun toUriPart(): String = when (state) {
            1 -> "hentais"
            2 -> "mangas-hentai"
            3 -> "doujinshis"
            4 -> "hqs-hentai"
            5 -> "hentai-3d"
            6 -> "imagens-hentai"
            7 -> "one-shots"
            8 -> "animes-hentai"
            9 -> "cor/colorido"
            10 -> "exclusivo"
            else -> ""
        }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val document = client.get("$baseUrl/${manga.url}", Fetch.DOCUMENT).asJsoup()

        val updatedManga = manga.apply {
            val rawTitle = document.selectFirst("h1")?.text()?.trim().orEmpty()
            check(rawTitle.isNotBlank()) { "Empty title for ${manga.url}" }
            title = rawTitle
            thumbnailUrl = extractThumbnailUrl(document)
            updateStrategy = UpdateStrategy.ONLY_FETCH_ONCE
        }

        val updatedChapters = listOf(
            SChapter.create().apply {
                url = manga.url
                name = "Oneshot"
            },
        )

        return SMangaUpdate(updatedManga, updatedChapters)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> = parsePageUrls(
        client.get("$baseUrl/${chapter.url}", Fetch.DOCUMENT).asJsoup(),
    ).mapIndexed { index, url -> Page(index, imageUrl = url) }
}

internal fun extractImageUrl(element: Element): String? = element.attr("data-lazy-src")
    .ifEmpty { element.attr("data-src") }
    .ifEmpty { element.attr("src") }
    .trim()
    .takeIf { it.isNotBlank() && !it.startsWith("data:") }

internal fun isNoSearchResults(document: Document, query: String): Boolean {
    if (query.isBlank()) return false
    return document.selectFirst("main h2.text-pag")
        ?.text()
        ?.contains("Nenhum resultado", ignoreCase = true) == true
}

internal fun extractThumbnailUrl(document: Document): String? = document.selectFirst(".box-serie-post img")?.let(::extractImageUrl)
    ?: parsePageUrls(document).firstOrNull()

internal fun parsePageUrls(document: Document): List<String> {
    val galleryImages = document.select("li img[data-src]")
        .mapNotNull(::extractImageUrl)
        .distinct()
    if (galleryImages.isNotEmpty()) {
        return galleryImages
    }

    return document.select(
        ".area-info-post-single-advertiser .sinopse-info p > a > img, " +
            ".area-info-post-single-advertiser .sinopse-info p > img",
    )
        .filter { img -> img.parents().none { it.tagName() == "noscript" } }
        .mapNotNull(::extractImageUrl)
        .distinct()
}
