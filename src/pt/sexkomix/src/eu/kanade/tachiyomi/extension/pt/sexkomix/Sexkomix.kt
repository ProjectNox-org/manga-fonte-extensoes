package eu.kanade.tachiyomi.extension.pt.sexkomix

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
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.jsoup.Jsoup
import java.net.URLEncoder

@Source
abstract class Sexkomix : KeiSource() {

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = rateLimit(2)

    // ============================== Popular (Navegar) ==============================

    override suspend fun getPopularMangaList(page: Int): MangasPage {
        val response = client.get("$baseUrl/search/?lang=pt&sort=date&page=$page".toHttpUrl())
        return parseMangaList(response.body.string(), response.request.url.toString())
    }

    // ============================== Latest (Recentes) ==============================

    override suspend fun getLatestMangaList(page: Int): MangasPage {
        val response = client.get("$baseUrl/home/?lang=pt&sort=date&page=$page".toHttpUrl())
        return parseMangaList(response.body.string(), response.request.url.toString())
    }

    // ============================== Search ==============================

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val url = buildSexkomixSearchUrl(baseUrl, page, query)
        val response = client.get(url.toHttpUrl())
        return parseMangaList(response.body.string(), response.request.url.toString())
    }

    // ============================== Details ==============================

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (!url.toString().contains("/comicsx_pt/")) return null
        val response = client.get(url)
        return parseMangaDetails(response.body.string(), response.request.url.toString())
            .apply { setUrlWithoutDomain(url.toString()) }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val mangaUrl = buildAbsUrl(manga.url)
        val response = client.get(mangaUrl.toHttpUrl())
        val html = response.body.string()
        val reqUrl = response.request.url.toString()

        val details = if (fetchDetails) parseMangaDetails(html, reqUrl).apply { url = manga.url } else manga
        val chapterList = if (fetchChapters) {
            listOf(
                SChapter.create().apply {
                    url = manga.url
                    name = "Ler Comic"
                    chapterNumber = 1f
                },
            )
        } else {
            chapters
        }

        return SMangaUpdate(manga = details, chapters = chapterList)
    }

    // ============================== Pages ==============================

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val response = client.get(buildAbsUrl(chapter.url).toHttpUrl())
        return parseSexkomixPages(response.body.string(), response.request.url.toString(), baseUrl)
            .mapIndexed { i, url -> Page(i, "", url) }
    }

    // ============================== Helpers ==============================

    private fun parseMangaList(html: String, baseUrlStr: String): MangasPage {
        val parsed = parseSexkomixList(html, baseUrlStr, baseUrl)
        val mangas = parsed.items.map { item ->
            SManga.create().apply {
                setUrlWithoutDomain(item.href)
                title = item.title
                thumbnailUrl = item.thumbnailUrl
            }
        }
        return MangasPage(mangas, parsed.hasNextPage)
    }

    private fun parseMangaDetails(html: String, baseUrlStr: String): SManga {
        val details = parseSexkomixDetails(html, baseUrlStr, baseUrl)
        return SManga.create().apply {
            title = details.title
            thumbnailUrl = details.thumbnailUrl
            description = details.description
            genre = details.genre
        }
    }

    private fun buildAbsUrl(path: String): String = when {
        path.startsWith("http") -> path
        path.startsWith("//") -> "https:$path"
        path.startsWith("/") -> "$baseUrl$path"
        else -> "$baseUrl/$path"
    }
}

internal data class SexkomixMangaItem(
    val title: String,
    val href: String,
    val thumbnailUrl: String?,
)

internal data class SexkomixParsedList(
    val items: List<SexkomixMangaItem>,
    val hasNextPage: Boolean,
)

internal data class SexkomixParsedDetails(
    val title: String,
    val thumbnailUrl: String?,
    val description: String?,
    val genre: String,
)

internal fun buildSexkomixSearchUrl(baseUrl: String, page: Int, query: String): String {
    val encoded = URLEncoder.encode(query.trim(), "UTF-8")
    return "$baseUrl/search/?lang=pt&q=$encoded&page=$page"
}

internal fun parseSexkomixList(html: String, baseUrlStr: String, siteBaseUrl: String): SexkomixParsedList {
    val doc = Jsoup.parse(html, baseUrlStr)
    val items = doc.select("#sorting_block_box ~ ul#comix_directory > li.comix").mapNotNull { el ->
        val a = el.selectFirst("a[href*='/comicsx_pt/']") ?: return@mapNotNull null
        val href = resolveSexkomixUrl(a.attr("href"), baseUrlStr, siteBaseUrl)
        val title = el.selectFirst(".comix_title h2 p, .comix_title h2")?.text()?.trim()
            ?: el.selectFirst("img.comix_img")?.attr("alt")?.trim()
            ?: href.trimEnd('/').substringAfterLast("/")
        val thumbnailUrl = el.selectFirst("img.comix_img")?.let {
            resolveSexkomixUrl(it.attr("data-src").ifBlank { it.attr("src") }, baseUrlStr, siteBaseUrl)
        }
        SexkomixMangaItem(title = title, href = href, thumbnailUrl = thumbnailUrl)
    }
    val hasNext = doc.selectFirst("a.pstr-next") != null
    return SexkomixParsedList(items = items, hasNextPage = hasNext)
}

internal fun parseSexkomixDetails(html: String, baseUrlStr: String, siteBaseUrl: String): SexkomixParsedDetails {
    val doc = Jsoup.parse(html, baseUrlStr)
    val title = listOf(
        ".right_box .info_box h1 a",
        ".right_box .info_box h1",
        ".comix_title h1",
        ".comix_title h2",
        "h1",
    ).firstNotNullOfOrNull { doc.selectFirst(it)?.text()?.trim()?.takeIf(String::isNotBlank) }.orEmpty()
    val thumbnailUrl = listOf(
        "#comix_cover_img",
        "img.comix_img",
        ".comix_img_box img",
    ).firstNotNullOfOrNull { sel ->
        doc.selectFirst(sel)?.let {
            resolveSexkomixUrl(it.attr("data-src").ifBlank { it.attr("src") }, baseUrlStr, siteBaseUrl)
        }?.takeIf(String::isNotBlank)
    }
    val description = listOf(
        ".right_box .info_box > p:not(#image-count)",
        ".description",
        ".sinopsis",
        ".comix_description",
    ).firstNotNullOfOrNull { doc.selectFirst(it)?.text()?.trim()?.takeIf(String::isNotBlank) }
    return SexkomixParsedDetails(
        title = title,
        thumbnailUrl = thumbnailUrl,
        description = description,
        genre = doc.select(".right_box .info_box a[href*='/categories/'], .right_box .info_box a[href*='/tag_pagex/']")
            .joinToString { it.text().trim() },
    )
}

internal fun parseSexkomixPages(html: String, baseUrlStr: String, siteBaseUrl: String): List<String> {
    val doc = Jsoup.parse(html, baseUrlStr)
    return doc.select("#comix_box #comix_pages_ul img.gallery-img").map { el ->
        val src = el.attr("data-src").ifBlank { el.attr("src") }
        resolveSexkomixUrl(src, baseUrlStr, siteBaseUrl)
    }
}

internal fun resolveSexkomixUrl(src: String, base: String, siteBaseUrl: String): String {
    if (src.isBlank()) return ""
    return when {
        src.startsWith("http") -> src
        src.startsWith("//") -> "https:$src"
        src.startsWith("/") -> {
            val u = base.toHttpUrl()
            "${u.scheme}://${u.host}$src"
        }
        else -> "$siteBaseUrl/$src"
    }
}
