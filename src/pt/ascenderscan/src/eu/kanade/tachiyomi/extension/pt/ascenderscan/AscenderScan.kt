package eu.kanade.tachiyomi.extension.pt.ascenderscan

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
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.parseAs
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

@Source
abstract class AscenderScan : KeiSource() {

    override fun OkHttpClient.Builder.configureClient() = rateLimit(2)

    override fun Headers.Builder.configureHeaders() = apply {
        set("Accept", "application/json")
        set("Origin", baseUrl)
        set("Referer", "$baseUrl/")
    }

    override suspend fun getPopularMangaList(page: Int): MangasPage = fetchMangaList(sort = "hot", page = page)

    override suspend fun getLatestMangaList(page: Int): MangasPage = fetchMangaList(sort = "recent", page = page)

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val sort = filters.firstInstanceOrNull<SortFilter>()?.sortKey ?: "recent"
        val genre = filters.firstInstanceOrNull<GenreFilter>()?.genreValue.orEmpty()
        return fetchMangaList(sort = sort, page = page, query = query, genre = genre)
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (!url.host.equals(baseUrl.toHttpUrl().host, ignoreCase = true)) return null
        val slug = slugFromMangaUrl(url.toString()) ?: return null
        return fetchMangaDetail(slug)?.toSManga(initialized = true)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val urlSlug = slugFromMangaUrl(manga.url) ?: slugFromMemo(manga.memo)
            ?: throw IOException("URL da obra inválida: ${manga.url}")
        val memoId = mangaIdFromMemo(manga.memo)
        val detail = if (fetchDetails || memoId == null) fetchMangaDetail(urlSlug) else null
        val slug = detail?.slug?.takeIf(String::isNotBlank) ?: urlSlug
        val obraId = memoId ?: detail?.id

        val updatedManga = if (fetchDetails) {
            detail?.toSManga(initialized = true)?.also {
                it.url = manga.url.takeIf(String::isNotBlank) ?: buildMangaUrl(slug)
                it.initialized = true
            } ?: throw IOException("Obra não encontrada: $slug")
        } else {
            manga
        }

        val updatedChapters = if (fetchChapters) {
            val id = obraId ?: throw IOException("ID da obra indisponível: $slug")
            fetchChapters(id, slug)
        } else {
            chapters
        }

        return SMangaUpdate(updatedManga, updatedChapters)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val slug = slugFromMemo(chapter.memo) ?: slugFromChapterUrl(chapter.url)
            ?: throw IOException("URL do capítulo inválida: ${chapter.url}")
        val numero = numeroFromMemo(chapter) ?: throw IOException("Número do capítulo inválido: ${chapter.url}")
        val response = client.get(
            trpcUrl("capitulos.bySlugAndNumero", buildChapterDetailInput(slug, numero)),
        ).parseAs<ChapterDetailResponse>()
        val detail = response.result?.data ?: throw IOException("Capítulo não encontrado: $slug $numero")
        val urls = detail.pageUrls()
        if (urls.isEmpty()) throw IOException("Capítulo sem páginas disponíveis: $slug $numero")
        return urls.mapIndexed { index, imageUrl -> Page(index, imageUrl = imageUrl) }
    }

    override fun getMangaUrl(manga: SManga): String = "$baseUrl${manga.url}"

    override fun getChapterUrl(chapter: SChapter): String = "$baseUrl${chapter.url}"

    override fun getImageRequest(page: Page): Request {
        val imageHeaders = headersBuilder()
            .removeAll("Accept")
            .removeAll("Origin")
            .set("Accept", "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8")
            .set("Referer", "$baseUrl/")
            .build()
        return Request.Builder()
            .url(page.imageUrl!!)
            .headers(imageHeaders)
            .build()
    }

    override fun getFilterList(data: JsonElement?): FilterList = getFilters()

    private suspend fun fetchMangaList(
        sort: String,
        page: Int,
        query: String = "",
        genre: String = "",
    ): MangasPage {
        val input = buildObrasListInput(
            sort = sort,
            page = page,
            query = query,
            genre = genre,
        )
        val response = client.get(trpcUrl("obras.list", input)).parseAs<MangaListResponse>()
        val data = response.result?.data ?: throw IOException("Resposta inválida de obras.list")
        val mangas = data.filter { it.isSupportedType() }.map { it.toSManga() }
        return MangasPage(mangas, hasNextPage = data.size >= PAGE_LIMIT)
    }

    private suspend fun fetchMangaDetail(slug: String): MangaDto? {
        val input = buildJsonObject { put("slug", slug) }
        val response = client.get(trpcUrl("obras.bySlug", input)).parseAs<MangaDetailResponse>()
        return response.result?.data
    }

    private suspend fun fetchChapters(obraId: Int, slug: String): List<SChapter> {
        val response = client.get(
            trpcUrl("capitulos.list", buildChapterListInput(obraId)),
        ).parseAs<ChaptersResponse>()
        val data = response.result?.data ?: throw IOException("Resposta inválida de capitulos.list")
        return data.filter { it.isAvailable() }
            .sortedByDescending { it.numero }
            .map { it.toSChapter(slug) }
    }

    private fun numeroFromMemo(chapter: SChapter): Double? {
        val memoNumber = runCatching {
            chapter.memo["numero"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
        }.getOrNull()
        return memoNumber
            ?: numeroFromChapterUrl(chapter.url)
            ?: chapter.chapterNumber.takeIf { it >= 0f }?.toDouble()
    }

    private fun trpcUrl(procedure: String, input: JsonObject): HttpUrl = buildTrpcUrl(baseUrl, procedure, input)
}
