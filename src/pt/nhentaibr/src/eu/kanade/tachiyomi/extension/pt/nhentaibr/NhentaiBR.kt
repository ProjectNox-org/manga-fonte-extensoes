package eu.kanade.tachiyomi.extension.pt.nhentaibr

import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.get
import keiyoushi.network.rateLimit
import keiyoushi.source.KeiSource
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.source.model.UpdateStrategy
import keiyoushi.utils.asJsoup
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds

@Source
abstract class NhentaiBR : KeiSource() {

    override val supportsLatest = true

    private val feedPageSignatures = ConcurrentHashMap<String, FeedState>()

    @Volatile
    private var catalogBaseline: CatalogBaseline? = null

    override fun OkHttpClient.Builder.configureClient() = this
        .rateLimit(1, 1.seconds) { !it.encodedPath.startsWith("/wp-content/uploads/") }

    override fun okhttp3.Headers.Builder.configureHeaders() = this
        .set("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
        .set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
        .set("Accept-Language", "pt-BR,pt;q=0.9,en-US;q=0.8,en;q=0.7")

    override suspend fun getPopularMangaList(page: Int): MangasPage = fetchListing(pageUrl("$baseUrl/popular/", page), page, "popular")

    override suspend fun getLatestMangaList(page: Int): MangasPage = fetchListing(pageUrl("$baseUrl/ultimos/", page), page, "latest")

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val trimmed = query.trim()
        val url = searchUrl(baseUrl, page, query)
        return fetchListing(url.toString(), page, "search:${trimmed.lowercase()}", searchQuery = trimmed)
    }

    private suspend fun fetchListing(
        url: String,
        page: Int,
        feedKey: String,
        searchQuery: String? = null,
    ): MangasPage {
        val document = client.get(url, ensureSuccess = false).use { res ->
            if (res.code == 404 && page > 1) {
                return MangasPage(emptyList(), false)
            }
            if (!res.isSuccessful) {
                throw IOException("Erro HTTP ${res.code} ao carregar listagem ($url)")
            }
            res.asJsoup()
        }
        val parsed = parseMangas(document, baseUrl)
        if (searchQuery != null) {
            if (searchQuery.isEmpty() && page == 1) {
                catalogBaseline = parseCatalogBaseline(document, parsed)
            } else if (searchQuery.isNotEmpty() && isSearchNoResults(document)) {
                val resultCount = parseResultCount(document)
                val baseline = getCatalogBaseline(resultCount)
                if (baseline != null && isCatalogFallback(resultCount, parsed, page, baseline)) {
                    return MangasPage(emptyList(), false)
                }
            }
        }
        return applyAntiLoop(feedKey, page, parsed)
    }

    private suspend fun getCatalogBaseline(currentCount: Int?): CatalogBaseline? {
        val cached = catalogBaseline
        if (cached != null && (currentCount == null || cached.count == null || currentCount <= cached.count)) {
            return cached
        }
        return try {
            val document = client.get(searchUrl(baseUrl, 1, ""), ensureSuccess = false).use { res ->
                if (!res.isSuccessful) null else res.asJsoup()
            } ?: return cached
            val parsed = parseMangas(document, baseUrl)
            parseCatalogBaseline(document, parsed).also { catalogBaseline = it }
        } catch (_: IOException) {
            cached
        }
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host) return null
        val document = client.get(url, ensureSuccess = false).use { res ->
            if (res.code == 404) return null
            if (!res.isSuccessful) throw IOException("Erro HTTP ${res.code} ao abrir obra")
            res.asJsoup()
        }
        return parseMangaDetails(document, url.encodedPath)
    }

    override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean) = client.get(getMangaUrl(manga), ensureSuccess = false).use { res ->
        if (!res.isSuccessful) throw IOException("Erro HTTP ${res.code} ao carregar detalhes")
        res.asJsoup()
    }.let { document ->
        keiyoushi.source.model.SMangaUpdate(
            if (fetchDetails) parseMangaDetails(document, manga.url) else manga,
            if (fetchChapters) parseChapterList(document, manga.url) else chapters,
        )
    }

    private fun parseMangaDetails(document: Document, path: String): SManga {
        val box = document.selectFirst("div.container > div.post-box") ?: error("Required value was null.")
        val hasChapters = document.select("div.galeriaTabItem").isNotEmpty()
        return SManga.create().apply {
            setUrlWithoutDomain(path)
            title = box.selectFirst("h1.post-titulo")!!.text()
            thumbnailUrl = box.selectFirst("div.post-capa > img.wp-post-image")?.imageUrl()?.replace(IMAGE_SIZE, "")
            author = metadata(box, "Artista")
            genre = box.select("ul.post-itens > li").filter {
                metadataLabel(it) in setOf("Categorias", "Tags")
            }.flatMap { it.select("a").map(Element::text) }.distinct().joinToString()
            description = listOf("Cor", "Paródia", "Páginas").mapNotNull { label ->
                metadata(box, label)?.let { "$label: $it" }
            }.joinToString("\n").takeIf(String::isNotEmpty)
            status = SManga.Status.COMPLETED
            updateStrategy = if (!hasChapters) {
                UpdateStrategy.ONLY_FETCH_ONCE
            } else {
                UpdateStrategy.ALWAYS_UPDATE
            }
        }
    }

    private fun parseChapterList(document: Document, path: String): List<SChapter> = document.select("div.galeriaTabItem").mapIndexed { index, element ->
        val gallery = element.selectFirst("div.galeriaConteudo[id~=^galeria-\\d+$]")
        val chapter = gallery?.selectFirst(".galeriaTabCapitulo")?.text().orEmpty()
        val title = gallery?.selectFirst(".galeriaTabTitulo")?.text().orEmpty()
        SChapter.create().apply {
            url = gallery?.id()?.let { "$path#$it" } ?: path
            name = when {
                chapter.isEmpty() && title.isEmpty() -> "Capítulo"
                chapter.isEmpty() -> title
                title.isEmpty() -> chapter
                else -> "$chapter: $title"
            }
            chapterNumber = NUMBER.find(chapter)?.groupValues?.get(1)?.toFloatOrNull() ?: index + 1f
            dateUpload = document.selectFirst("meta[property=\"article:published_time\"]")
                ?.attr("content")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L
        }
    }.ifEmpty {
        listOf(
            SChapter.create().apply {
                url = path
                name = "Capítulo único"
                chapterNumber = 1f
            },
        )
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = getChapterUrl(chapter).toHttpUrl()
        val document = client.get(url, ensureSuccess = false).use { res ->
            if (!res.isSuccessful) throw IOException("Erro HTTP ${res.code} ao carregar páginas")
            res.asJsoup()
        }
        val fragment = url.fragment
        val selector = if (fragment.isNullOrEmpty()) {
            "div.post-box.listaImagens ul.post-fotos > li > a > img"
        } else {
            "div.galeriaConteudo#$fragment img"
        }
        return document.select(selector).mapIndexed { index, image ->
            Page(index, imageUrl = image.imageUrl())
        }.distinctBy { it.imageUrl }
    }

    private fun applyAntiLoop(feedKey: String, page: Int, parsed: MangasPage): MangasPage {
        val signature = parsed.mangas.map { it.url }.toSet()
        if (page <= 1) {
            feedPageSignatures[feedKey] = FeedState(firstPage = signature, previousPage = signature, lastPage = 1)
            return if (signature.isEmpty()) MangasPage(emptyList(), false) else parsed
        }
        val state = feedPageSignatures[feedKey]
        val isRepeated = signature.isEmpty() ||
            (state != null && (signature == state.firstPage || (page == state.lastPage + 1 && signature == state.previousPage)))
        if (isRepeated) {
            return MangasPage(emptyList(), false)
        }
        feedPageSignatures[feedKey] = FeedState(
            firstPage = state?.firstPage ?: signature,
            previousPage = signature,
            lastPage = page,
        )
        return parsed
    }

    private fun metadata(box: Element, label: String): String? = box.select("ul.post-itens > li").firstOrNull { metadataLabel(it) == label }
        ?.select("a")?.joinToString { it.text() }?.takeIf(String::isNotEmpty)

    private fun metadataLabel(element: Element): String = element.selectFirst("strong")?.text()?.trimEnd(':').orEmpty()

    private fun Element.imageUrl(): String = absUrl("data-src").ifEmpty { absUrl("src") }

    override fun getFilterList(data: JsonElement?): FilterList = FilterList()

    private data class FeedState(
        val firstPage: Set<String>,
        val previousPage: Set<String>,
        val lastPage: Int,
    )

    internal data class CatalogBaseline(
        val count: Int?,
        val firstPageUrls: List<String>,
    )

    internal companion object {
        private val IMAGE_SIZE = Regex("-\\d+x\\d+(?=\\.(?:jpe?g|png|webp|avif)$)")
        private val NUMBER = Regex("(\\d+(?:\\.\\d+)?)")
        private val RESULT_COUNT = Regex("^\\s*([\\d.,]+)\\s*-\\s*Resultados\\s+para:", RegexOption.IGNORE_CASE)

        internal fun isSearchNoResults(document: Document): Boolean = document.body()?.hasClass("search-no-results") == true

        internal fun parseResultCount(document: Document): Int? = document.selectFirst("h1.pagina-titulo")?.text()
            ?.let { RESULT_COUNT.find(it)?.groupValues?.get(1) }
            ?.filter(Char::isDigit)
            ?.toIntOrNull()

        internal fun parseCatalogBaseline(document: Document, parsed: MangasPage): CatalogBaseline = CatalogBaseline(
            count = parseResultCount(document),
            firstPageUrls = parsed.mangas.map { it.url },
        )

        internal fun isCatalogFallback(
            resultCount: Int?,
            parsed: MangasPage,
            page: Int,
            baseline: CatalogBaseline,
        ): Boolean {
            if (resultCount == null || baseline.count == null || resultCount != baseline.count) {
                return false
            }
            return page > 1 || (parsed.mangas.isNotEmpty() && parsed.mangas.map { it.url } == baseline.firstPageUrls)
        }

        internal fun pageUrl(url: String, page: Int): String {
            val clean = url.trimEnd('/')
            return if (page > 1) "$clean/page/$page/" else "$clean/"
        }

        internal fun searchUrl(baseUrl: String, page: Int, query: String): HttpUrl {
            val clean = baseUrl.trimEnd('/')
            val path = if (page > 1) "$clean/page/$page/" else "$clean/"
            return path.toHttpUrl().newBuilder().addQueryParameter("s", query).build()
        }

        internal fun parseMangas(document: Document, baseUrl: String): MangasPage {
            val origin = baseUrl.trimEnd('/') + "/"
            val mangas = document.select("div.lista > ul > li > div.thumb-conteudo > a:has(span.thumb-imagem)[href^=\"$origin\"]")
                .mapNotNull { element ->
                    val href = element.absUrl("href").takeIf { it.startsWith(origin) } ?: return@mapNotNull null
                    val title = element.selectFirst("span.thumb-titulo")?.text()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
                    val img = element.selectFirst("span.thumb-imagem img.wp-post-image")
                    val path = runCatching { href.toHttpUrl().encodedPath }.getOrNull() ?: return@mapNotNull null
                    SManga.create().apply {
                        url = path
                        this.title = title
                        thumbnailUrl = img?.let { it.absUrl("data-src").ifEmpty { it.absUrl("src") } }?.replace(IMAGE_SIZE, "")
                    }
                }
                .distinctBy { it.url }
            return MangasPage(mangas, mangas.isNotEmpty() && document.selectFirst("ul.paginacao li.next > a[href]") != null)
        }
    }
}
