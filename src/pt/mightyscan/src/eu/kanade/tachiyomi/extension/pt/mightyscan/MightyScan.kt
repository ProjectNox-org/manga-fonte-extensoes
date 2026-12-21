package eu.kanade.tachiyomi.extension.pt.mightyscan

import android.content.SharedPreferences
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import eu.kanade.tachiyomi.source.ConfigurableSource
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
import keiyoushi.utils.getPreferencesLazy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds

@Source
abstract class MightyScan :
    KeiSource(),
    ConfigurableSource {

    override val supportsLatest = true

    private val preferences by getPreferencesLazy()
    private val json = Json { ignoreUnknownKeys = true }
    private val feedPageSignatures = ConcurrentHashMap<String, FeedState>()

    private val SharedPreferences.showNsfw
        get() = getBoolean(PREF_SHOW_NSFW, DEFAULT_SHOW_NSFW)

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        SwitchPreferenceCompat(screen.context).apply {
            key = PREF_SHOW_NSFW
            title = "Exibir conteúdo +18"
            summary = "Ative para exibir obras classificadas como 18+ em Populares, Recentes e Busca."
            setDefaultValue(DEFAULT_SHOW_NSFW)
        }.also(screen::addPreference)
    }

    override fun OkHttpClient.Builder.configureClient() = this
        .rateLimit(2, 1.seconds)

    override fun Headers.Builder.configureHeaders() = this
        .set("User-Agent", USER_AGENT)
        .set("Accept", "application/json,image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
        .set("Accept-Language", "pt-BR,pt;q=0.9,en-US;q=0.8,en;q=0.7")
        .set("Referer", "$baseUrl/")

    private fun apiHeaders(countExact: Boolean = false): Headers = Headers.Builder()
        .set("User-Agent", USER_AGENT)
        .set("Accept", "application/json")
        .set("Accept-Language", "pt-BR,pt;q=0.9,en-US;q=0.8,en;q=0.7")
        .set("Referer", "$baseUrl/")
        .set("Origin", baseUrl)
        .set("apikey", SUPABASE_ANON_KEY)
        .set("Authorization", "Bearer $SUPABASE_ANON_KEY")
        .apply {
            if (countExact) set("Prefer", "count=exact")
        }
        .build()

    override suspend fun getPopularMangaList(page: Int): MangasPage {
        val showNsfw = preferences.showNsfw
        return fetchCatalogPage(
            page = page,
            order = "views.desc,id.desc",
            query = "",
            statusFilter = null,
            ratingFilter = null,
            publicationFilter = null,
            tagFilter = null,
            showNsfw = showNsfw,
            feedKey = "popular:nsfw=$showNsfw",
        )
    }

    override suspend fun getLatestMangaList(page: Int): MangasPage {
        val showNsfw = preferences.showNsfw
        return fetchCatalogPage(
            page = page,
            order = "updated_at.desc,id.desc",
            query = "",
            statusFilter = null,
            ratingFilter = null,
            publicationFilter = null,
            tagFilter = null,
            showNsfw = showNsfw,
            feedKey = "latest:nsfw=$showNsfw",
        )
    }

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val showNsfw = preferences.showNsfw
        val sort = filters.firstInstanceOrNull<SortFilter>()?.value ?: "views.desc,id.desc"
        val status = filters.firstInstanceOrNull<StatusFilter>()?.value
        val rating = filters.firstInstanceOrNull<RatingFilter>()?.value
        val publication = filters.firstInstanceOrNull<PublicationFilter>()?.value
        val tag = filters.firstInstanceOrNull<TagFilter>()?.value
        val key = "search:nsfw=$showNsfw:$sort:${status.orEmpty()}:${rating.orEmpty()}:${publication.orEmpty()}:${tag.orEmpty()}:${query.trim().lowercase()}"

        return fetchCatalogPage(
            page = page,
            order = sort,
            query = query,
            statusFilter = status,
            ratingFilter = rating,
            publicationFilter = publication,
            tagFilter = tag,
            showNsfw = showNsfw,
            feedKey = key,
        )
    }

    private suspend fun fetchCatalogPage(
        page: Int,
        order: String,
        query: String,
        statusFilter: String?,
        ratingFilter: String?,
        publicationFilter: String?,
        tagFilter: String?,
        showNsfw: Boolean,
        feedKey: String,
    ): MangasPage {
        val url = buildCatalogUrl(
            page = page,
            order = order,
            query = query,
            statusFilter = statusFilter,
            ratingFilter = ratingFilter,
            publicationFilter = publicationFilter,
            tagFilter = tagFilter,
            showNsfw = showNsfw,
        ) ?: return MangasPage(emptyList(), false)

        val response = client.get(url, headers = apiHeaders(countExact = true), ensureSuccess = false)
        return response.use { res ->
            ensureApiOk(res, "carregar catálogo")
            val body = res.body.string()
            val items = json.decodeFromString<List<ObraDto>>(body)
            val total = parseContentRangeTotal(res.header("Content-Range"))
            val offset = (page.coerceAtLeast(1) - 1) * PAGE_SIZE
            val hasNext = if (total != null) {
                items.isNotEmpty() && (offset + items.size) < total
            } else {
                items.size >= PAGE_SIZE
            }
            val parsed = MangasPage(
                items.map { it.toSManga(includeDetails = false) },
                hasNext,
            )
            applyAntiLoop(feedKey, page, parsed)
        }
    }

    override suspend fun fetchFilterData(): JsonElement {
        val url = "$SUPABASE_URL/rest/v1/obras".toHttpUrl().newBuilder()
            .addQueryParameter("select", "tags")
            .addQueryParameter("limit", "500")
            .build()
        return runCatching {
            client.get(url, headers = apiHeaders(), ensureSuccess = false).use { res ->
                if (!res.isSuccessful) return@use JsonArray(emptyList())
                val rows = json.decodeFromString<List<TagsOnlyDto>>(res.body.string())
                val tags = rows.flatMap { it.tags.orEmpty() }
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .sortedWith(String.CASE_INSENSITIVE_ORDER)
                JsonArray(tags.map(::JsonPrimitive))
            }
        }.getOrDefault(JsonArray(emptyList()))
    }

    override fun getFilterList(data: JsonElement?): FilterList {
        val dynamicTags = (data as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
            .orEmpty()
        return FilterList(
            SortFilter(),
            StatusFilter(),
            RatingFilter(includeAdult = preferences.showNsfw),
            PublicationFilter(),
            TagFilter(dynamicTags),
        )
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host) return null
        if (url.encodedPath.endsWith("/leitor.html")) {
            val capId = url.queryParameter("id")?.toLongOrNull() ?: return null
            val capUrl = "$SUPABASE_URL/rest/v1/capitulos".toHttpUrl().newBuilder()
                .addQueryParameter("select", "obra_id")
                .addQueryParameter("id", "eq.$capId")
                .addQueryParameter("limit", "1")
                .build()
            val obraId = client.get(capUrl, headers = apiHeaders(), ensureSuccess = false).use { res ->
                ensureApiOk(res, "resolver obra do capítulo")
                json.decodeFromString<List<CapituloDto>>(res.body.string()).firstOrNull()?.obraId
            } ?: return null
            return fetchObraDetailsById(obraId)
        }

        val titulo = url.queryParameter("titulo")?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val apiUrl = "$SUPABASE_URL/rest/v1/obras".toHttpUrl().newBuilder()
            .addQueryParameter("select", OBRA_COLUMNS)
            .addQueryParameter("titulo", "eq.$titulo")
            .addQueryParameter("limit", "1")
            .build()
        return client.get(apiUrl, headers = apiHeaders(), ensureSuccess = false).use { res ->
            ensureApiOk(res, "abrir obra")
            json.decodeFromString<List<ObraDto>>(res.body.string()).firstOrNull()?.toSManga(includeDetails = true)
        }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val obraId = parseObraId(manga.url)
            ?: throw IOException("ID de obra inválido: ${manga.url}")

        val updatedManga = if (fetchDetails) {
            fetchObraDetailsById(obraId)
                ?: throw IOException("Obra não encontrada no Mighty Scan (id=$obraId)")
        } else {
            manga
        }

        val updatedChapters = if (fetchChapters) {
            fetchAllApprovedChapters(obraId)
        } else {
            chapters
        }

        return SMangaUpdate(updatedManga, updatedChapters)
    }

    private suspend fun fetchObraDetailsById(obraId: Long): SManga? {
        val url = "$SUPABASE_URL/rest/v1/obras".toHttpUrl().newBuilder()
            .addQueryParameter("select", OBRA_COLUMNS)
            .addQueryParameter("id", "eq.$obraId")
            .addQueryParameter("limit", "1")
            .build()
        return client.get(url, headers = apiHeaders(), ensureSuccess = false).use { res ->
            ensureApiOk(res, "carregar detalhes da obra")
            json.decodeFromString<List<ObraDto>>(res.body.string()).firstOrNull()?.toSManga(includeDetails = true)
        }
    }

    private suspend fun fetchAllApprovedChapters(obraId: Long): List<SChapter> {
        val collected = mutableListOf<CapituloDto>()
        var offset = 0
        while (true) {
            val url = "$SUPABASE_URL/rest/v1/capitulos".toHttpUrl().newBuilder()
                .addQueryParameter("select", "id,obra_id,numero,temporada,status,created_at")
                .addQueryParameter("obra_id", "eq.$obraId")
                .addQueryParameter("status", "eq.aprovado")
                .addQueryParameter("order", "id.desc")
                .addQueryParameter("limit", CHAPTER_PAGE_SIZE.toString())
                .addQueryParameter("offset", offset.toString())
                .build()
            val batch = client.get(url, headers = apiHeaders(), ensureSuccess = false).use { res ->
                ensureApiOk(res, "carregar capítulos")
                json.decodeFromString<List<CapituloDto>>(res.body.string())
            }
            if (batch.isEmpty()) break
            collected.addAll(batch)
            if (batch.size < CHAPTER_PAGE_SIZE) break
            offset += batch.size
        }
        return buildChapterList(collected)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterId = parseChapterId(chapter.url)
            ?: throw IOException("ID de capítulo inválido: ${chapter.url}")
        val url = "$SUPABASE_URL/rest/v1/capitulos".toHttpUrl().newBuilder()
            .addQueryParameter("select", "id,paginas")
            .addQueryParameter("id", "eq.$chapterId")
            .addQueryParameter("limit", "1")
            .build()

        val rawChapter = client.get(url, headers = apiHeaders(), ensureSuccess = false).use { res ->
            ensureApiOk(res, "carregar páginas do capítulo")
            json.decodeFromString<List<CapituloDto>>(res.body.string()).firstOrNull()
        } ?: throw IOException("Capítulo não encontrado no Mighty Scan (id=$chapterId)")

        val pages = parsePagesList(rawChapter.paginas, json)
        if (pages.isEmpty()) {
            throw IOException("Nenhuma página válida encontrada neste capítulo.")
        }
        return pages.mapIndexed { index, imageUrl ->
            Page(index, imageUrl = imageUrl)
        }
    }

    override fun getMangaUrl(manga: SManga): String {
        val encoded = URLEncoder.encode(manga.title, "UTF-8").replace("+", "%20")
        return "$baseUrl/detalhes.html?titulo=$encoded"
    }

    override fun getChapterUrl(chapter: SChapter): String {
        val chapterId = parseChapterId(chapter.url) ?: return baseUrl
        return "$baseUrl/leitor.html?id=$chapterId"
    }

    private fun ensureApiOk(response: Response, action: String) {
        if (response.isSuccessful) return
        val code = response.code
        throw when (code) {
            401, 403 -> IOException("Acesso bloqueado (HTTP $code) ao $action no Mighty Scan. Verifique se o site mudou a chave pública.")
            404 -> IOException("Recurso não encontrado (HTTP 404) ao $action no Mighty Scan.")
            429 -> IOException("Limite de requisições atingido (HTTP 429) ao $action. Tente novamente em instantes.")
            else -> IOException("Erro HTTP $code ao $action no Mighty Scan.")
        }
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

    private data class FeedState(
        val firstPage: Set<String>,
        val previousPage: Set<String>,
        val lastPage: Int,
    )

    internal companion object {
        const val PREF_SHOW_NSFW = "pref_show_adult_content"
        const val DEFAULT_SHOW_NSFW = false
        const val SUPABASE_URL = "https://ejamsifdqfaajwysaore.supabase.co"
        const val SUPABASE_ANON_KEY = "sb_publishable_J_T130mkBJySpykUmw96TQ_CeAotwOF"
        const val PAGE_SIZE = 24
        const val CHAPTER_PAGE_SIZE = 500
        const val OBRA_COLUMNS = "id,titulo,capa_url,autor,artista,scan,classificacao,status,tipo,tags,sinopse,nota,total_votos,dia_lancamento,ultimo_capitulo,views,tipo_publicacao,created_at,updated_at"
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        internal sealed interface RatingQuery {
            data object All : RatingQuery
            data object ExcludeAdult : RatingQuery
            data class Exact(val rating: String) : RatingQuery
            data object EmptyResult : RatingQuery
        }

        internal fun resolveRatingQuery(ratingFilter: String?, showNsfw: Boolean): RatingQuery {
            val normalized = ratingFilter?.trim()?.takeIf(String::isNotEmpty)
            if (showNsfw) {
                return if (normalized != null) RatingQuery.Exact(normalized) else RatingQuery.All
            }
            return when {
                normalized == null -> RatingQuery.ExcludeAdult
                normalized.equals("18+", ignoreCase = true) -> RatingQuery.EmptyResult
                else -> RatingQuery.Exact(normalized)
            }
        }

        internal fun buildCatalogUrl(
            page: Int,
            order: String,
            query: String,
            statusFilter: String? = null,
            ratingFilter: String? = null,
            publicationFilter: String? = null,
            tagFilter: String? = null,
            showNsfw: Boolean = DEFAULT_SHOW_NSFW,
        ): HttpUrl? {
            val ratingQuery = resolveRatingQuery(ratingFilter, showNsfw)
            if (ratingQuery === RatingQuery.EmptyResult) return null

            val offset = (page.coerceAtLeast(1) - 1) * PAGE_SIZE
            val builder = "$SUPABASE_URL/rest/v1/obras".toHttpUrl().newBuilder()
                .addQueryParameter("select", OBRA_COLUMNS)
                .addQueryParameter("order", order)
                .addQueryParameter("limit", PAGE_SIZE.toString())
                .addQueryParameter("offset", offset.toString())

            val cleanQuery = sanitizeSearchQuery(query)
            if (cleanQuery.isNotEmpty()) {
                builder.addQueryParameter(
                    "or",
                    "(titulo.ilike.*$cleanQuery*,autor.ilike.*$cleanQuery*,artista.ilike.*$cleanQuery*)",
                )
            }
            if (!statusFilter.isNullOrBlank()) {
                builder.addQueryParameter("status", "eq.$statusFilter")
            }
            when (ratingQuery) {
                RatingQuery.All -> Unit
                RatingQuery.ExcludeAdult -> builder.addQueryParameter("classificacao", "neq.18+")
                is RatingQuery.Exact -> builder.addQueryParameter("classificacao", "eq.${ratingQuery.rating}")
                RatingQuery.EmptyResult -> return null
            }
            if (!publicationFilter.isNullOrBlank()) {
                builder.addQueryParameter("tipo_publicacao", "eq.$publicationFilter")
            }
            if (!tagFilter.isNullOrBlank()) {
                builder.addQueryParameter("tags", "cs.{\"${escapePostgrestArrayValue(tagFilter)}\"}")
            }
            return builder.build()
        }
    }
}
