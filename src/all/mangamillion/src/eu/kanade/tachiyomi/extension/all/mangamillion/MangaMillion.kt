package eu.kanade.tachiyomi.extension.all.mangamillion

import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.network.post
import keiyoushi.network.rateLimit
import keiyoushi.source.KeiSource
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.source.model.SMangaUpdate
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parseAs
import keiyoushi.utils.parseAsProto
import keiyoushi.utils.string
import keiyoushi.utils.toJsonElement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import kotlin.time.Duration.Companion.seconds

@Source
abstract class MangaMillion : KeiSource() {
    private val domain get() = baseUrl.toHttpUrl().host
    private val apiUrl get() = "https://api.$domain/api"
    private val preferences by getPreferencesLazy()
    private val tokenMutex = Mutex()

    @Volatile
    private var tokenRefreshBackoffUntilMs = 0L
    private val serviceLang: String
        get() = if (lang in SERVICE_LANGUAGES) lang else "en"

    private val token: String
        get() = preferences.getString(TOKEN_PREF_KEY, "").orEmpty()

    override fun OkHttpClient.Builder.configureClient() = apply {
        val siteHost = domain
        val apiHost = "api.$siteHost"
        rateLimit(permits = 3, period = 1.seconds) { shouldRateLimitMangaMillion(it, siteHost, apiHost) }
        addInterceptor(ImageInterceptor())
        addInterceptor(
            MangaMillionAuthInterceptor(
                apiHost = apiHost,
                refreshToken = { rejected -> runBlocking { getToken(rejected = rejected) } },
            ),
        )
    }

    override fun Headers.Builder.configureHeaders() = apply {
        if (token.isNotEmpty()) set("Access-Token", token)
    }

    private suspend fun getToken(rejected: String): String? = tokenMutex.withLock {
        token.takeIf { it.isNotEmpty() && it != rejected }?.let { return it }
        if (rejected.isNotEmpty() && token == rejected && System.currentTimeMillis() < tokenRefreshBackoffUntilMs) {
            return null
        }

        val url = "$apiUrl/register".toHttpUrl().newBuilder()
            .addQueryParameter("service_language", serviceLang)
            .build()

        val newToken = try {
            client.post(url, Fetch.XHR, EMPTY_BODY).parseAsProto<TokenResponse>().token.accessToken
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            tokenRefreshBackoffUntilMs = System.currentTimeMillis() + TOKEN_REFRESH_COOLDOWN_MS
            throw e
        }
        preferences.edit().putString(TOKEN_PREF_KEY, newToken).apply()
        tokenRefreshBackoffUntilMs = System.currentTimeMillis() + TOKEN_REFRESH_COOLDOWN_MS
        newToken
    }

    override suspend fun getPopularMangaList(page: Int): MangasPage {
        val url = "$apiUrl/manga_list".toHttpUrl().newBuilder()
            .addQueryParameter("service_language", serviceLang)
            .addQueryParameter("avif_enable", "true")
            .build()

        val result = client.get(url, Fetch.XHR).parseAsProto<SeriesResponse>()
        val mangas = result.allSeries.seriesList
            .filter { lang in it.languages }
            .sortedByDescending { it.series.views }
            .map { it.series.toSManga() }
        return MangasPage(mangas, false)
    }

    override suspend fun getLatestMangaList(page: Int): MangasPage {
        val url = "$apiUrl/manga_list".toHttpUrl().newBuilder()
            .addQueryParameter("service_language", serviceLang)
            .addQueryParameter("avif_enable", "true")
            .build()

        val result = client.get(url, Fetch.XHR).parseAsProto<SeriesResponse>()
        val mangas = result.allSeries.seriesList
            .filter { lang in it.languages }
            .sortedByDescending { it.series.uploadTime }
            .map { it.series.toSManga() }
        return MangasPage(mangas, false)
    }

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val tagIds = filters.filterIsInstance<TagIdGroup>().flatMap { it.checkedIds }
        val ratingIds = filters.firstInstanceOrNull<RatingFilter>()?.checkedIds.orEmpty()
        val url = "$apiUrl/search".toHttpUrl().newBuilder()
            .addQueryParameter("service_language", serviceLang)
            .addQueryParameter("avif_enable", "true")
            .addQueryParameter("translated_language", lang)
            .apply {
                if (query.isNotBlank()) {
                    addQueryParameter("text", query)
                }
                if (tagIds.isNotEmpty()) {
                    addQueryParameter("tag_id", tagIds.joinToString(","))
                }
                if (ratingIds.isNotEmpty()) {
                    addQueryParameter("rating_id", ratingIds.joinToString(","))
                }
            }
            .build()

        val result = client.get(url, Fetch.XHR).parseAsProto<SearchResponse>()
        val mangas = result.allSeries.seriesList
            .filter { lang in it.languages }
            .map { it.series.toSManga() }
        return MangasPage(mangas, false)
    }

    override val supportsFilterFetching = true

    override suspend fun fetchFilterData(): JsonElement {
        val url = "$apiUrl/search_parameter".toHttpUrl().newBuilder()
            .addQueryParameter("service_language", serviceLang)
            .addQueryParameter("avif_enable", "true")
            .build()

        return client.get(url, Fetch.XHR).parseAsProto<SearchParameterResponse>().searchParameter.toJsonElement()
    }

    override fun getFilterList(data: JsonElement?): FilterList {
        val result = data?.parseAs<SearchParameter>() ?: return FilterList()

        return FilterList(
            buildList {
                if (result.genres.isNotEmpty()) add(GenreFilter(result.genres))
                if (result.themes.isNotEmpty()) add(ThemeFilter(result.themes))
                if (result.highlights.isNotEmpty()) add(HighlightsFilter(result.highlights))
                if (result.ratings.isNotEmpty()) add(RatingFilter(result.ratings))
            },
        )
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = coroutineScope {
        val mangas = async {
            if (!fetchDetails) return@async manga
            val url = "$apiUrl/title_detail".toHttpUrl().newBuilder()
                .addQueryParameter("service_language", serviceLang)
                .addQueryParameter("avif_enable", "true")
                .addQueryParameter("original_title_id", manga.url)
                .build()
            client.get(url, Fetch.XHR).parseAsProto<DetailsResponse>().detailsEntry.details.toSManga()
        }
        val chapterList = async {
            if (!fetchChapters) return@async chapters
            val url = "$apiUrl/chapter_list".toHttpUrl().newBuilder()
                .addQueryParameter("service_language", serviceLang)
                .addQueryParameter("avif_enable", "true")
                .addQueryParameter("original_title_id", manga.url)
                .addQueryParameter("translated_language", lang)
                .build()

            client.get(url, Fetch.XHR).parseAsProto<ChapterResponse>().chapterEntry.chapterGroups
                .flatMap { it.chapterList }
                .filter { it.isAvailable }
                .map { it.toSChapter(manga.url) }
                .fixExtraChapterNumbers()
                .reversed()
        }

        SMangaUpdate(
            mangas.await(),
            chapterList.await(),
        )
    }

    private fun List<SChapter>.fixExtraChapterNumbers(): List<SChapter> = apply {
        for (i in indices) {
            val chapter = this[i]
            if (chapter.chapterNumber == -1F) {
                chapter.chapterNumber = when {
                    i > 0 -> this[i - 1].chapterNumber + 0.01F
                    size > 1 -> this[1].chapterNumber - 0.01F
                    else -> 0F
                }
            }
        }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = "$apiUrl/viewer".toHttpUrl().newBuilder()
            .addQueryParameter("service_language", serviceLang)
            .addQueryParameter("avif_enable", "true")
            .addQueryParameter("translated_chapter_id", chapter.url)
            .addQueryParameter("quality", "middle")
            .build()

        val viewer = client.get(url, Fetch.XHR).parseAsProto<ViewerResponse>().viewer
        return viewer.pageList.mapIndexed { index, page ->
            Page(index, imageUrl = page.imageUrl + "#${viewer.key}:${viewer.iv}")
        }
    }

    override fun getMangaUrl(manga: SManga): String = "$baseUrl/$serviceLang/title/${manga.url}"

    override fun getChapterUrl(chapter: SChapter): String = "$baseUrl/$serviceLang/title/${chapter.memo["titleId"]!!.string}/chapter/${chapter.url}"

    companion object {
        private const val TOKEN_PREF_KEY = "access_token"
        private const val TOKEN_REFRESH_COOLDOWN_MS = 30_000L
        private val EMPTY_BODY = ByteArray(0).toRequestBody()
        private val SERVICE_LANGUAGES = setOf(
            "de", "en", "es", "fr", "hi", "id", "it", "ja", "ko-KR", "pt-BR", "ru", "th", "vi", "zh-CN",
        )
    }
}

internal fun shouldRateLimitMangaMillion(url: HttpUrl, siteHost: String, apiHost: String): Boolean = url.host == apiHost || url.host == siteHost

internal fun isCloudflareOrHtmlBlock(response: Response): Boolean {
    if (response.header("cf-mitigated")?.equals("challenge", ignoreCase = true) == true) return true
    val contentType = response.header("Content-Type") ?: response.body.contentType()?.toString().orEmpty()
    if (contentType.contains("text/html", ignoreCase = true)) return true
    val bodySnippet = runCatching { response.peekBody(2048).string() }.getOrDefault("")
    return bodySnippet.isNotEmpty() && CLOUDFLARE_BLOCK_MARKERS.any { bodySnippet.contains(it, ignoreCase = true) }
}

internal fun shouldAttemptTokenRefresh(response: Response): Boolean = response.code == 403 && !isCloudflareOrHtmlBlock(response)

internal class MangaMillionAuthInterceptor(
    private val apiHost: String,
    private val refreshToken: (rejected: String) -> String?,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.url.host != apiHost || request.url.pathSegments.lastOrNull() == "register") {
            return chain.proceed(request)
        }

        val usedToken = request.header("Access-Token").orEmpty()
        if (usedToken.isNotEmpty()) {
            val response = chain.proceed(request)
            if (!shouldAttemptTokenRefresh(response)) return response

            val newToken = try {
                refreshToken(usedToken)
            } catch (e: Exception) {
                response.close()
                throw e
            }
            if (newToken.isNullOrEmpty() || newToken == usedToken) {
                return response
            }
            response.close()
            return chain.proceed(request.newBuilder().header("Access-Token", newToken).build())
        }

        val newToken = refreshToken(usedToken)
        val nextRequest = if (newToken.isNullOrEmpty()) {
            request
        } else {
            request.newBuilder().header("Access-Token", newToken).build()
        }
        return chain.proceed(nextRequest)
    }
}

private val CLOUDFLARE_BLOCK_MARKERS = listOf(
    "just a moment",
    "um momento",
    "cf-browser-verification",
    "challenge-platform",
    "__cf_chl_",
    "attention required",
    "sorry, you have been blocked",
)
