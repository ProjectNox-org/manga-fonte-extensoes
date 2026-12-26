package eu.kanade.tachiyomi.extension.pt.mundohentai

import eu.kanade.tachiyomi.source.model.Filter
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
import keiyoushi.source.model.UpdateStrategy
import keiyoushi.utils.asJsoup
import keiyoushi.utils.firstInstance
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.select.Elements
import kotlin.time.Duration.Companion.seconds

@Source
abstract class MundoHentai : KeiSource() {
    override val supportsLatest = false

    override fun OkHttpClient.Builder.configureClient() = rateLimit(1, 2.seconds)

    private fun genericMangaFromElement(element: Element): SManga = SManga.create().apply {
        title = element.select("span.thumb-titulo").text()
        thumbnailUrl = element.select("img.attachment-post-thumbnail").attr("src")
        setUrlWithoutDomain(element.select("a:has(span.thumb-imagem)").attr("href"))
    }

    override suspend fun getPopularMangaList(page: Int): MangasPage {
        val newHeaders = headers.newBuilder()
            .set("Referer", if (page == 1) baseUrl else "$baseUrl/category/doujinshi/page/${page - 1}")
            .build()

        val pageStr = if (page != 1) "page/$page" else ""
        val document = client.get("$baseUrl/category/doujinshi/$pageStr", newHeaders, Fetch.DOCUMENT).asJsoup()
        val mangas = document
            .select("div.lista > ul > li div.thumb-conteudo:has(a[href^=$baseUrl]):not(:contains(Tufos))")
            .map(::genericMangaFromElement)
        val hasNextPage = document.selectFirst("ul.paginacao li.next") != null
        return MangasPage(mangas, hasNextPage)
    }

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val document = if (query.isNotEmpty()) {
            val pageStr = if (page != 1) "page/$page/" else ""
            val url = "$baseUrl/$pageStr".toHttpUrl().newBuilder()
                .addQueryParameter("s", query)
                .build()
            client.get(url, Fetch.DOCUMENT).asJsoup()
        } else {
            val tagFilter = filters.firstInstance<TagFilter>()
            val tagSlug = tagFilter.values[tagFilter.state].slug

            if (tagSlug.isEmpty()) {
                return getPopularMangaList(page)
            }

            val newHeaders = headers.newBuilder()
                .set("Referer", if (page == 1) "$baseUrl/tags" else "$baseUrl/tag/$tagSlug/page/${page - 1}")
                .build()

            val pageStr = if (page != 1) "page/$page" else ""
            client.get("$baseUrl/tag/$tagSlug/$pageStr", newHeaders, Fetch.DOCUMENT).asJsoup()
        }

        val mangas = document
            .select("div.lista > ul > li div.thumb-conteudo:has(a[href^=$baseUrl]):not(:contains(Tufos)):not(:has(span.selo-tipo:contains(Legendado)))")
            .map(::genericMangaFromElement)
        val hasNextPage = document.selectFirst("ul.paginacao li.next") != null

        if (query.isNotEmpty()) {
            val resultCount = parseSearchResultCount(document)
            if (isSearchFallback(page, resultCount, catalogCount = null)) {
                return MangasPage(emptyList(), false)
            }
            if (resultCount != null && hasNextPage) {
                val catalogUrl = baseUrl.toHttpUrl().newBuilder()
                    .addQueryParameter("s", "")
                    .build()
                val catalogCount = parseSearchResultCount(client.get(catalogUrl, Fetch.DOCUMENT).asJsoup())
                if (isSearchFallback(page, resultCount, catalogCount)) {
                    return MangasPage(emptyList(), false)
                }
            }
        }

        return MangasPage(mangas, hasNextPage)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val document = client.get(getMangaUrl(manga), Fetch.DOCUMENT).asJsoup()
        val post = document.select("div.post-box")
        val multipleChapters = document.select("div.listaImagens div.galeriaTab")

        val updatedManga = SManga.create().apply {
            url = manga.url
            title = manga.title
            author = extractDetailAuthor(post)
            genre = post.select("ul.post-itens li:contains(Tags:) a").joinToString { it.text() }
            description = post.select("ul.post-itens li:contains(Cor:)").text()
            status = SManga.Status.COMPLETED
            thumbnailUrl = extractDetailThumbnailUrl(document, manga.thumbnailUrl)
            updateStrategy = if (multipleChapters.isNotEmpty()) UpdateStrategy.ALWAYS_UPDATE else UpdateStrategy.ONLY_FETCH_ONCE
        }

        val chapterList = if (multipleChapters.isNotEmpty()) {
            multipleChapters.map(::chapterFromElement).reversed()
        } else {
            listOf(
                SChapter.create().apply {
                    name = "Capítulo"
                    chapterNumber = 1f
                    setUrlWithoutDomain(document.location())
                },
            )
        }

        return SMangaUpdate(updatedManga, chapterList)
    }

    private fun chapterFromElement(element: Element): SChapter = SChapter.create().apply {
        val chapterId = element.attr("data-id")
        val title = element.selectFirst("div.galeriaTabTitulo")?.text()

        name = "Capítulo $chapterId" + (if (!title.isNullOrEmpty()) " - $title" else "")
        chapterNumber = chapterId.toFloatOrNull() ?: -1f
        setUrlWithoutDomain("${element.ownerDocument()!!.location()}#$chapterId")
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val document = client.get(getChapterUrl(chapter), Fetch.DOCUMENT).asJsoup()
        val chapterId = document.location().substringAfterLast("#", "")
        val gallerySelector = when {
            chapterId.isNotEmpty() -> "div.listaImagens #galeria-$chapterId img"
            else -> "div.listaImagens ul.post-fotos img"
        }

        return document.select(gallerySelector)
            .mapIndexed { i, el -> Page(i, url = document.location(), imageUrl = el.attr("src")) }
    }

    override fun getImageRequest(page: Page): Request = super.getImageRequest(page).newBuilder()
        .header("Referer", page.url)
        .build()

    override fun getFilterList(data: JsonElement?): FilterList = FilterList(
        Filter.Header("Os filtros são ignorados na busca!"),
        TagFilter(getTags()),
    )

    override suspend fun getLatestMangaList(page: Int): MangasPage = throw UnsupportedOperationException()
}

private val SEARCH_COUNT_REGEX = Regex("""^\s*(\d+)\s*-\s*Resultados\s+para:""", RegexOption.IGNORE_CASE)

internal fun parseSearchResultCount(document: Document): Int? {
    val heading = document.selectFirst("h1.pagina-titulo")?.text() ?: return null
    return SEARCH_COUNT_REGEX.find(heading)?.groupValues?.get(1)?.toIntOrNull()
}

internal fun isSearchFallback(
    page: Int,
    resultCount: Int?,
    catalogCount: Int?,
): Boolean {
    if (resultCount == 0) return true
    if (page > 1 && resultCount == null) return true
    if (resultCount != null && catalogCount != null && resultCount >= catalogCount) return true
    return false
}

private fun Element.nonDataUrl(attr: String): String = absUrl(attr)
    .ifEmpty { this.attr(attr).trim() }
    .takeUnless { it.startsWith("data:") }
    .orEmpty()

internal fun extractDetailThumbnailUrl(document: Document, fallback: String? = null): String? {
    val coverImg = document.selectFirst("div.post-box div.post-capa img")
        ?: document.selectFirst("div.post-capa img")
    val fromCover = coverImg?.let { el ->
        el.nonDataUrl("src")
            .ifEmpty { el.nonDataUrl("data-src") }
            .ifEmpty { el.nonDataUrl("data-lazy-src") }
    }?.ifEmpty { null }

    return fromCover
        ?: document.selectFirst("meta[property=og:image]")?.attr("content")?.trim()?.ifEmpty { null }
        ?: fallback
}

internal fun extractDetailAuthor(post: Elements): String? = post
    .select("ul.post-itens li:contains(Artista:) a")
    .filterNot { el ->
        val href = el.attr("href")
        href.contains("/entrar") || href.contains("/cadastro")
    }
    .joinToString { it.text().trim() }
    .ifEmpty { null }
