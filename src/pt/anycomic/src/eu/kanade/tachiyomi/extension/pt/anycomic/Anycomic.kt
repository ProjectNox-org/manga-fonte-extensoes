package eu.kanade.tachiyomi.extension.pt.anycomic

import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.network.rateLimit
import keiyoushi.source.KeiSource
import keiyoushi.source.SMangaUpdate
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
import java.util.Locale

@Source
abstract class Anycomic : KeiSource() {

    override fun OkHttpClient.Builder.configureClient() = rateLimit(2) { it.host == "anycomic.com.br" }

    override suspend fun getPopularManga(page: Int): MangasPage = catalog(page, "popular")

    override suspend fun getLatestUpdates(page: Int): MangasPage = catalog(page, "latest")

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val url = catalogUrl(page).apply {
            filters.firstInstanceOrNull<SortFilter>()?.toQuery()?.let { addQueryParameter("sortBy", it) }
            filters.firstInstanceOrNull<TagFilter>()?.toQuery()?.let { addQueryParameter("tag", it) }
            filters.firstInstanceOrNull<AdultFilter>()?.toQuery()?.let { addQueryParameter("adult", it) }
            filters.firstInstanceOrNull<AuthorFilter>()?.state?.trim()?.takeIf(String::isNotEmpty)
                ?.let { addQueryParameter("autor", it) }
            if (query.isNotBlank()) addQueryParameter("searchTerm", query)
        }.build()

        return client.get(url, Fetch.DOCUMENT).asJsoup().toMangasPage()
    }

    override suspend fun fetchMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val document = client.get(getMangaUrl(manga), Fetch.DOCUMENT).asJsoup()

        if (fetchDetails) document.parseDetails(manga)

        return SMangaUpdate(manga, if (fetchChapters) document.parseChapters() else chapters)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val response = client.get(getChapterUrl(chapter), Fetch.DOCUMENT)
        if (!response.isSuccessful) throw IOException("AnyComic: HTTP ${response.code} ao abrir ${chapter.name}.")

        val urls = PAGE_IMAGE.findAll(response.asJsoup().html()).map { it.groupValues[1] }.toList()
        if (urls.isEmpty()) throw IOException("AnyComic: ${chapter.name} sem páginas (site bloqueou a leitura?).")

        // imagens distintas por página: usar chapter.url em todas faz o cache do app repetir a primeira
        return urls.mapIndexed { index, url -> Page(index, url, url) }
    }

    override fun getFilterList(data: JsonElement?) = FilterList(
        SortFilter(),
        TagFilter(),
        AdultFilter(),
        Separator(),
        AuthorFilter(),
    )

    private suspend fun catalog(page: Int, sortBy: String): MangasPage {
        val url = catalogUrl(page).addQueryParameter("sortBy", sortBy).build()
        return client.get(url, Fetch.DOCUMENT).asJsoup().toMangasPage()
    }

    private fun catalogUrl(page: Int): HttpUrl.Builder = "$baseUrl/Manga".toHttpUrl().newBuilder()
        .addQueryParameter("page", page.toString())

    private fun Document.toMangasPage(): MangasPage = MangasPage(
        toMangas(),
        selectFirst("nav.catalog-pagination a[aria-label=\"Próxima página\"]") != null,
    )

    private fun Document.toMangas(): List<SManga> = select("a.ac-cover-card").mapNotNull { card ->
        val href = card.absUrl("href").takeUnless(String::isBlank) ?: return@mapNotNull null
        val title = card.selectFirst("h2.ac-cover-title")?.text()?.trim()?.takeUnless(String::isEmpty)
            ?: return@mapNotNull null

        SManga.create().apply {
            setUrlWithoutDomain(href)
            this.title = title
            author = card.selectFirst(".ac-cover-sub")?.text()?.trim()?.takeUnless(String::isEmpty)
            thumbnail_url = card.selectFirst("img")?.absUrl("src")?.takeUnless(String::isBlank)
        }
    }

    private fun Document.parseDetails(manga: SManga) {
        manga.title = selectFirst("h1.md-title")?.text()?.trim() ?: manga.title
        selectFirst(".md-cover img")?.absUrl("src")?.takeUnless(String::isBlank)?.let { manga.thumbnail_url = it }
        selectFirst("a.md-author-link")?.text()?.trim()?.takeUnless(String::isEmpty)?.let { manga.author = it }
        selectFirst("p.md-details-synopsis")?.text()?.trim()?.takeUnless(String::isEmpty)?.let { manga.description = it }
        manga.genre = select("a.md-tag-chip").map { it.text().trim() }.filter(String::isNotEmpty).distinct().joinToString()
    }

    private fun Document.parseChapters(): List<SChapter> {
        val json = CHAPTERS.find(html())?.value
            ?: throw IOException("Lista de capítulos não encontrada no AnyComic.")

        // site lista do mais antigo ao mais novo; apps exibem na ordem recebida
        return json.parseAs<List<ChapterDto>>().asReversed().map { dto ->
            SChapter.create().apply {
                setUrlWithoutDomain(dto.url)
                name = dto.nome
                chapter_number = CHAPTER_NUMBER.find(dto.nome)?.groupValues?.get(1)?.toFloatOrNull() ?: dto.numero.toFloat()
                date_upload = DATE_FORMAT.tryParseDate(dto.data, TIMEZONE)
            }
        }
    }

    companion object {
        private val CHAPTERS = Regex("""\[\{"id":\d+,"numero":\d+.*?\}\]""", RegexOption.DOT_MATCHES_ALL)
        private val PAGE_IMAGE = Regex(""""imagem":"([^"]+)"""")
        private val CHAPTER_NUMBER = Regex("""(\d+(?:\.\d+)?)""")
        private val DATE_FORMAT = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH)
        private val TIMEZONE = ZoneId.of("America/Sao_Paulo")
    }
}
