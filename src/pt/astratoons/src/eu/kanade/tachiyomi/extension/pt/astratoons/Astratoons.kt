package eu.kanade.tachiyomi.extension.pt.astratoons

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
import keiyoushi.source.model.genre
import keiyoushi.source.model.SMangaUpdate
import keiyoushi.utils.asJsoup
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.parseAs
import keiyoushi.utils.tryParseDate
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.jsoup.nodes.Document
import java.io.IOException
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Source
abstract class Astratoons : KeiSource() {

    override fun OkHttpClient.Builder.configureClient() = rateLimit(2)

    override suspend fun getPopularMangaList(page: Int): MangasPage = client.get(catalogUrl(ordem = "vistas", page = page), Fetch.DOCUMENT).asJsoup().toMangasPage()

    override suspend fun getLatestMangaList(page: Int): MangasPage {
        val url = "$baseUrl/manga/ajax/load-more-releases/?page=$page".toHttpUrl()
        val dto = client.get(url, Fetch.XHR).parseAs<ReleasesDto>()
        val mangas = dto.html.asJsoup(baseUrl).toMangas()
        return MangasPage(mangas, dto.hasNext)
    }

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        var url = catalogUrl(
            ordem = filters.firstInstanceOrNull<SortFilter>()?.toQuery(),
            page = page,
        ).newBuilder()

        if (query.isNotBlank()) url.addQueryParameter("q", query)

        filters.firstInstanceOrNull<StatusFilter>()?.toQuery()?.takeIf(String::isNotEmpty)
            ?.let { url.addQueryParameter("status", it) }
        filters.firstInstanceOrNull<TypeFilter>()?.state?.filter { it.state }
            ?.forEach { url.addQueryParameter("tipo", it.value) }
        filters.firstInstanceOrNull<TagFilter>()?.state?.filter { it.state }
            ?.forEach { url.addQueryParameter("genero", it.value) }

        return client.get(url.build(), Fetch.DOCUMENT).asJsoup().toMangasPage()
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val document = client.get(getMangaUrl(manga), Fetch.DOCUMENT).asJsoup()

        if (fetchDetails) document.parseDetails(manga)

        return SMangaUpdate(
            manga,
            if (fetchChapters) fetchAllChapters(manga, document) else chapters,
        )
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val document = client.get(getChapterUrl(chapter), Fetch.DOCUMENT).asJsoup()
        if (document.selectFirst("[data-capitulo]") == null) {
            throw IOException("Capítulo exclusivo para assinantes. Desbloqueie em astratoons.com.")
        }

        return document.select("#leitor [data-paginas] img")
            .mapNotNull { it.absUrl("src").takeUnless(String::isBlank) }
            .mapIndexed { index, url -> Page(index, chapter.url, url) }
    }

    override fun getFilterList(data: JsonElement?) = FilterList(
        SortFilter(),
        StatusFilter(),
        TypeFilter(),
        TagFilter(),
    )

    // Library entries created by 1.6.x point at the removed /comics/{slug} paths.
    override fun getMangaUrl(manga: SManga): String = baseUrl + manga.url.toSitePath()

    override fun getChapterUrl(chapter: SChapter): String = baseUrl + chapter.url.toSitePath()

    private fun String.toSitePath(): String {
        val path = replaceFirst(LEGACY_COMICS, "/")
        return if (path.endsWith("/")) path else "$path/"
    }

    private fun catalogUrl(ordem: String?, page: Int): HttpUrl = "$baseUrl/manga/todos/".toHttpUrl().newBuilder()
        .apply {
            addQueryParameter("page", page.toString())
            ordem?.let { addQueryParameter("ordem", it) }
        }
        .build()

    private fun Document.toMangasPage(): MangasPage = MangasPage(toMangas(), selectFirst("a[aria-label=\"Próxima\"]") != null)

    private fun Document.toMangas(): List<SManga> = select("article").mapNotNull { article ->
        val link = article.selectFirst("a[title]") ?: return@mapNotNull null
        SManga.create().apply {
            title = link.attr("title")
            setUrlWithoutDomain(link.absUrl("href"))
            thumbnailUrl = article.selectFirst("img")?.absUrl("src")
        }
    }

    private fun Document.parseDetails(manga: SManga) = manga.apply {
        title = selectFirst("h1")?.text() ?: title
        thumbnailUrl = selectFirst("img[alt$=Capa]")?.absUrl("src") ?: thumbnailUrl
        description = selectFirst("[data-sinopse-texto]")?.text()?.trim()?.takeUnless(String::isEmpty)
        genre = select("a[href^=\"/manga/todos/?genero=\"]")
            .map { it.text().trim() }
            .distinct()
            .joinToString()
        author = detail("Autor")
        artist = detail("Artista")

        status = select("span.etiqueta").firstNotNullOfOrNull { STATUS[it.text().trim().lowercase()] }
            ?: SManga.Status.UNKNOWN
    }

    private fun Document.detail(label: String): String? = select("dl dt").firstOrNull { it.text().trim().equals(label, ignoreCase = true) }
        ?.nextElementSibling()
        ?.text()
        ?.trim()
        ?.takeUnless(String::isEmpty)

    private suspend fun fetchAllChapters(manga: SManga, firstPage: Document): List<SChapter> {
        val chapters = mutableListOf<SChapter>()
        var document = firstPage
        var page = 1

        while (true) {
            chapters += document.toChapters()
            if (document.selectFirst("a[aria-label=\"Próxima\"]") == null) break
            page++
            document = client.get("${getMangaUrl(manga)}?page=$page&sort=desc", Fetch.DOCUMENT).asJsoup()
        }

        return chapters
    }

    private fun Document.toChapters(): List<SChapter> = select("li[data-cap]").mapNotNull { item ->
        val link = item.selectFirst("a[data-link-cap]") ?: return@mapNotNull null
        val href = link.absUrl("href")

        SChapter.create().apply {
            setUrlWithoutDomain(href)
            name = link.selectFirst("span.truncate")?.text() ?: "Capítulo"
            if (item.selectFirst("span.bg-vip") != null) name = "🔒 $name"
            chapterNumber = CHAPTER_NUMBER.find(href)?.groupValues?.get(1)?.toFloatOrNull() ?: -1f
            dateUpload = DATE_FORMAT.tryParseDate(item.selectFirst("p.text-xs span")?.text(), TIMEZONE)
        }
    }

    companion object {
        private val LEGACY_COMICS = Regex("^/comics/")
        private val CHAPTER_NUMBER = Regex("""/capitulo/([\d.]+)/""")
        private val DATE_FORMAT = DateTimeFormatter.ofPattern("dd/MM/yyyy")
        private val TIMEZONE = ZoneId.of("America/Sao_Paulo")

        private val STATUS = mapOf(
            "em andamento" to SManga.Status.ONGOING,
            "completo" to SManga.Status.COMPLETED,
            "hiato" to SManga.Status.ON_HIATUS,
            "cancelado" to SManga.Status.CANCELLED,
        )
    }
}
