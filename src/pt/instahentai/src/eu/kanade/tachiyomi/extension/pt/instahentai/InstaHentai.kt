package eu.kanade.tachiyomi.extension.pt.instahentai

import android.util.Log
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.get
import keiyoushi.source.KeiSource
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.utils.asJsoup
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.nodes.Document
import java.util.concurrent.TimeUnit

@Source
abstract class InstaHentai : KeiSource() {

    override val supportsLatest = true

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = this
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)

    override suspend fun getPopularMangaList(page: Int): MangasPage = client.get("$baseUrl/melhores/page/$page/").asJsoup().toMangasPage()

    override suspend fun getLatestMangaList(page: Int): MangasPage = client.get(if (page == 1) baseUrl else "$baseUrl/page/$page/").asJsoup().toMangasPage()

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage = client
        .get("$baseUrl/page/$page/?s=${java.net.URLEncoder.encode(query, Charsets.UTF_8.name())}")
        .asJsoup().toMangasPage()

    override suspend fun getMangaByUrl(url: okhttp3.HttpUrl): SManga = parseMangaDetails(client.get(url).asJsoup()).apply {
        setUrlWithoutDomain(url.toString())
    }

    override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean) = client.get(getMangaUrl(manga)).asJsoup().let { document ->
        keiyoushi.source.model.SMangaUpdate(
            if (fetchDetails) parseMangaDetails(document).apply { url = manga.url } else manga,
            if (fetchChapters) parseChapterList(document) else chapters,
        )
    }

    private fun parseMangaDetails(document: Document): SManga {
        val manga = SManga.create()
        manga.title = document.selectFirst("h1")?.text()?.trim().orEmpty()
        manga.thumbnailUrl = document.selectFirst("img[itemprop=image]")?.absUrl("src")
        manga.author = document.selectFirst("a[href*=/autor/]")?.text()?.trim()
        manga.artist = document.selectFirst("a[href*=/artista/]")?.text()?.trim()
        manga.genres = document.select("a[href*=/genero/], a[href*=/categoria/]")
            .map { it.text().trim() }.filter { it.isNotBlank() }
        manga.description = document.selectFirst(".description, .sinopse, [class*=sinopse]")?.text()?.trim()
            ?: document.select("p").map { it.text().trim() }.maxByOrNull { it.length }
        manga.status = SManga.Status.UNKNOWN
        manga.initialized = true
        return manga
    }

    private fun parseChapterList(document: Document): List<SChapter> = document
        .select("a[href*=/ler/ler-]")
        .map { link ->
            SChapter.create().apply {
                url = link.attr("href")
                name = link.text().trim().ifBlank { "Capítulo ${parseChapterNumber(url)}" }
                chapterNumber = parseChapterNumber(url)
                dateUpload = link.parent()?.select("span")?.lastOrNull()?.text()?.let(::parseDate) ?: 0L
            }
        }
        .distinctBy { it.url }
        .sortedWith(compareByDescending<SChapter> { it.chapterNumber }.thenByDescending { it.dateUpload })

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterUrl = getChapterUrl(chapter)
        val initialResponse = client.get(chapterUrl)
        Log.d(DEBUG_TAG, "stage=CHAPTER_RESPONSE status=${initialResponse.code} contentType=${initialResponse.header("Content-Type")}")
        val initialDocument = initialResponse.asJsoup()

        val directImages = parsePageUrls(initialDocument, baseUrl)
        if (directImages.isNotEmpty()) {
            Log.d(DEBUG_TAG, "stage=DIRECT_PARSE pages=${directImages.size}")
            return directImages.mapIndexed { index, image -> Page(index, url = chapterUrl, imageUrl = image) }
        }

        val tokenUrl = extractProtectorTokenUrl(initialDocument, baseUrl)
            ?: throw IllegalStateException("Nenhuma página ou token de leitura encontrado no capítulo")

        val tokenHeaders = headers.newBuilder().set("Referer", chapterUrl).build()
        val tokenResponse = client.get(tokenUrl, headers = tokenHeaders)
        Log.d(DEBUG_TAG, "stage=TOKEN_RESPONSE status=${tokenResponse.code} contentType=${tokenResponse.header("Content-Type")}")
        val images = parsePageUrls(tokenResponse.asJsoup(), baseUrl)
        Log.d(DEBUG_TAG, "stage=TOKEN_PARSE pages=${images.size}")
        if (images.isEmpty()) throw IllegalStateException("Nenhuma página encontrada após resolver o token do capítulo")

        images.forEachIndexed { index, image ->
            val url = image.toHttpUrl()
            Log.d(DEBUG_TAG, "stage=PAGE index=$index host=${url.host} path=${url.encodedPath}")
        }
        return images.mapIndexed { index, image -> Page(index, url = tokenUrl, imageUrl = image) }
    }

    override fun getImageRequest(page: Page): Request = Request.Builder()
        .url(page.imageUrl!!).headers(headers.newBuilder().set("Referer", page.url).build()).get().build()

    override fun getFilterList(data: JsonElement?): FilterList = FilterList()

    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url

    override fun getChapterUrl(chapter: SChapter): String = chapter.url.absoluteUrl(baseUrl)

    private fun Document.toMangasPage(): MangasPage = MangasPage(parseMangas(this, baseUrl), false)

    private companion object {
        const val DEBUG_TAG = "INSTAHENTAI_DEBUG"
    }
}
