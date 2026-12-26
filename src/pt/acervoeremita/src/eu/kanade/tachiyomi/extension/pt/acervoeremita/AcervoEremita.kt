package eu.kanade.tachiyomi.extension.pt.acervoeremita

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
import keiyoushi.utils.extractNextJs
import keiyoushi.utils.parseAs
import keiyoushi.utils.string
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.nodes.Document
import kotlin.time.Duration.Companion.seconds

@Source
abstract class AcervoEremita : KeiSource() {

    override fun OkHttpClient.Builder.configureClient() = rateLimit(3, 1.seconds)

    override suspend fun getPopularMangaList(page: Int) = parseMangasPage(client.get("$baseUrl/explore?page=$page", Fetch.DOCUMENT))

    override suspend fun getLatestMangaList(page: Int) = parseMangasPage(client.get("$baseUrl/explore?page=$page&sort=release&dir=desc", Fetch.DOCUMENT))

    private val mangaSubString = "work"

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val url = "$baseUrl/explore".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("q", query)
            .build()
        return parseMangasPage(client.get(url, Fetch.DOCUMENT))
    }

    private fun parseMangasPage(response: Response): MangasPage {
        val dto = response.extractNextJs<PageableMangas>()!!
        val mangas = dto.works.map { it.toSManga() }
        return MangasPage(mangas, dto.pagination.hasNext)
    }

    override fun getMangaUrl(manga: SManga) = "$baseUrl/$mangaSubString".toHttpUrl().newBuilder()
        .addPathSegment(manga.memo["slug"]!!.string)
        .build().toString()

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host || extractWorkSlug(url) == null) {
            return null
        }
        return parseSManga(client.get(url, Fetch.DOCUMENT).asJsoup()).apply {
            initialized = true
        }
    }

    override fun getChapterUrl(chapter: SChapter) = "$baseUrl/$mangaSubString/${chapter.memo["slug"]!!.string}/read?chapter=${chapter.chapterNumber}&page=1"

    override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean): SMangaUpdate {
        val manga = when {
            fetchDetails -> parseSManga(client.get(getMangaUrl(manga), Fetch.DOCUMENT).asJsoup())
            else -> manga
        }

        val chapterList: List<SChapter> = when {
            fetchChapters -> fetchChaptersList(manga)
            else -> chapters
        }

        return SMangaUpdate(manga, chapterList)
    }

    private fun parseSManga(document: Document) = SManga.create().apply {
        val slug = extractWorkSlug(document.location().toHttpUrl())
            ?: error("Could not extract work slug from ${document.location()}")
        title = document.selectFirst("h1")!!.text()
        thumbnailUrl = document.selectFirst("img[data-component*=cover]")?.absUrl("src")
        description = document.selectFirst("p[data-component*=description]")?.text()
        genre = document.select("[data-component*=__hero__categories] > span").joinToString { it.text() }
        url = slug
        memo = buildJsonObject {
            put("slug", slug)
        }
    }

    private suspend fun fetchChaptersList(manga: SManga): List<SChapter> {
        val slug = manga.memo["slug"]!!.string
        val seenIds = mutableSetOf<Long>()
        val chapters = mutableListOf<SChapter>()
        var cursor: String? = null
        do {
            val url = "$baseUrl/api/$mangaSubString/chapters".toHttpUrl().newBuilder()
                .addQueryParameter("workSlug", slug)
                .addQueryParameter("limit", CHAPTER_PAGE_LIMIT.toString())
                .addQueryParameter("order", "desc")
                .apply {
                    if (cursor != null) {
                        addQueryParameter("cursor", cursor)
                    }
                }
                .build()
            val dto = client.get(url, Fetch.XHR).parseAs<PageableChapters>()
            dto.chapters.forEach { chapter ->
                if (seenIds.add(chapter.chapterId)) {
                    chapters += chapter.toSChapter(manga)
                }
            }
            val nextCursor = dto.pagination.nextCursor
            val hasNext = dto.pagination.hasNext && nextCursor != null && nextCursor != cursor
            cursor = nextCursor
        } while (hasNext)
        return chapters
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val document = client.get(getChapterUrl(chapter), Fetch.DOCUMENT).asJsoup()
        return document.select("[data-component*=ReaderScreen] > img").mapIndexed { index, element ->
            Page(index, imageUrl = element.absUrl("src"))
        }
    }

    override fun getImageRequest(page: Page): Request {
        val headers = headersBuilder()
            .set("Accept-Language", "pt-BR,en-US;q=0.9,en;q=0.8")
            .set("Referer", page.imageUrl!!)
            .build()
        return super.getImageRequest(page).newBuilder()
            .headers(headers)
            .build()
    }
}

internal const val CHAPTER_PAGE_LIMIT = 80

internal fun extractWorkSlug(url: HttpUrl): String? {
    val segments = url.pathSegments
    val workIndex = segments.indexOf("work")
    if (workIndex == -1) return null
    return segments.getOrNull(workIndex + 1)?.takeIf { it.isNotBlank() }
}
