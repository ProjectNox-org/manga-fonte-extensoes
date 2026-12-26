package eu.kanade.tachiyomi.extension.pt.brasilhentai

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
import keiyoushi.utils.parseAs
import keiyoushi.utils.toJsonElement
import keiyoushi.utils.tryParse
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import kotlin.time.Instant

@Source
abstract class BrasilHentai : KeiSource() {
    override val supportsLatest = false

    override fun OkHttpClient.Builder.configureClient() = rateLimit(4)

    override suspend fun getPopularMangaList(page: Int) = popularMangaParse(client.get("$baseUrl/page/$page", Fetch.DOCUMENT).asJsoup())

    private fun popularMangaParse(document: Document): MangasPage {
        val mangas = selectMangaArticles(document).mapNotNull { element ->
            val anchor = element.selectFirst("a[title]") ?: return@mapNotNull null
            SManga.create().apply {
                title = anchor.attr("title")
                thumbnailUrl = element.selectFirst("img")?.absUrl("src")
                setUrlWithoutDomain(anchor.absUrl("href"))
            }
        }
        val hasNextPage = mangas.isNotEmpty() && document.selectFirst(".next.page-numbers") != null
        return MangasPage(mangas, hasNextPage)
    }

    override suspend fun getLatestMangaList(page: Int) = throw UnsupportedOperationException()

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val category = filters.firstInstanceOrNull<CategoryFilter>()?.selectedValue() ?: ""

        val url = if (category.isEmpty()) {
            "$baseUrl/page/$page".toHttpUrl().newBuilder()
                .addQueryParameter("s", query)
                .build()
        } else {
            "$baseUrl/category/$category/page/$page/".toHttpUrl()
        }

        return popularMangaParse(client.get(url, Fetch.DOCUMENT).asJsoup())
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.pathSegments.count(String::isNotBlank) < 1) return null
        return getMangaUpdate(
            SManga.create().apply { this.url = url.encodedPath },
            emptyList(),
            true,
            false,
        ).manga()
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val doc = client.get(getMangaUrl(manga), Fetch.DOCUMENT).asJsoup()
        val chapterList = if (isTufosAffiliateDetail(doc)) {
            emptyList()
        } else {
            listOf(
                SChapter.create().apply {
                    name = "Capítulo único"
                    url = manga.url
                    dateUpload = Instant.tryParse(
                        doc.selectFirst(".entry-date.published")?.attr("datetime"),
                    )
                },
            )
        }

        return SMangaUpdate(
            SManga.create().apply {
                url = manga.url
                title = doc.selectFirst("h1")!!.ownText()
                thumbnailUrl = doc.selectFirst(".entry-content p a img")?.absUrl("src")
                description = doc.selectFirst(".entry-content")?.text()
                genre = doc.select(".cat-links a").eachText().joinToString()

                author = doc.selectFirst(".author")?.text()
                status = SManga.Status.COMPLETED
            },
            chapterList,
        )
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val document = client.get(getChapterUrl(chapter), Fetch.DOCUMENT).asJsoup()
        val imageUrls = parsePageUrls(document)
        if (imageUrls.isEmpty() && isTufosAffiliateDetail(document)) {
            throw Exception("Post promocional externo (Tufos) sem páginas disponíveis no site.")
        }
        return imageUrls.mapIndexed { index, imageUrl ->
            Page(index, imageUrl = imageUrl)
        }
    }

    override val supportsFilterFetching = true

    override suspend fun fetchFilterData() = client.get(baseUrl, Fetch.DOCUMENT).asJsoup().select("#categories-2 li a").associate { element ->
        val url = element.absUrl("href")
        val category = url.split("/").filter { it.isNotBlank() }.last()
        element.ownText() to category
    }.toJsonElement()

    override fun getFilterList(data: JsonElement?) = FilterList(
        listOfNotNull(
            data?.parseAs<Map<String, String>>()
                ?.takeIf { it.isNotEmpty() }
                ?.let { CategoryFilter("Categoria", it.toList()) },
        ),
    )
}

private val TUFOS_HOST_REGEX = Regex("""(?:^|\.)tufos\.com\.br$""", RegexOption.IGNORE_CASE)

internal fun isTufosAffiliateUrl(rawUrl: String): Boolean {
    val url = rawUrl.trim().toHttpUrlOrNull() ?: return false
    return TUFOS_HOST_REGEX.containsMatchIn(url.host)
}

internal fun isTufosAffiliateCard(article: Element): Boolean {
    val entryContent = article.selectFirst(".entry-content") ?: return false
    val hasTufosLink = entryContent.select("a[href]").any { isTufosAffiliateUrl(it.absUrl("href")) }
    return hasTufosLink && entryContent.selectFirst("a.more-link") == null
}

internal fun selectMangaArticles(document: Document): List<Element> = document.select(".content-area article").filterNot(::isTufosAffiliateCard)

internal fun parsePageUrls(document: Document): List<String> = document.select(".entry-content p > img")
    .map { it.absUrl("src") }
    .filter { it.isNotBlank() }

internal fun isTufosAffiliateDetail(document: Document): Boolean {
    val entryContent = document.selectFirst(".entry-content") ?: return false
    if (parsePageUrls(document).isNotEmpty()) return false
    return entryContent.select("a[href]").any { isTufosAffiliateUrl(it.absUrl("href")) }
}
