package eu.kanade.tachiyomi.extension.all.hentaihand

import android.content.SharedPreferences
import eu.kanade.tachiyomi.multisrc.hentaihand.IdDto
import eu.kanade.tachiyomi.multisrc.hentaihand.LoginRequestDto
import eu.kanade.tachiyomi.multisrc.hentaihand.LoginResponseDto
import eu.kanade.tachiyomi.multisrc.hentaihand.MangaDto
import eu.kanade.tachiyomi.multisrc.hentaihand.ResponseDto
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.fetch
import keiyoushi.network.get
import keiyoushi.network.rateLimit
import keiyoushi.source.model.MangasPage
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parseAs
import keiyoushi.utils.toJsonRequestBody
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import eu.kanade.tachiyomi.multisrc.hentaihand.HentaiHand as BaseHentaiHand

@Source
abstract class HentaiHand : BaseHentaiHand() {

    override val chapters = false

    override val hhLangId = when (lang) {
        "all" -> emptyList()
        "ja" -> listOf(3, 29)
        "en" -> listOf(2, 27)
        "zh" -> listOf(1, 50)
        "bg" -> listOf(4)
        "ceb" -> listOf(5, 44)
        "other" -> listOf(6)
        "tl" -> listOf(7, 55)
        "ar" -> listOf(8, 49)
        "el" -> listOf(9)
        "sr" -> listOf(10)
        "jv" -> listOf(11, 51)
        "uk" -> listOf(12, 46)
        "tr" -> listOf(13, 41)
        "fi" -> listOf(14, 54)
        "la" -> listOf(15)
        "mn" -> listOf(16)
        "eo" -> listOf(17, 47)
        "sk" -> listOf(18)
        "cs" -> listOf(19, 52)
        "ko" -> listOf(30, 39)
        "ru" -> listOf(31)
        "it" -> listOf(32)
        "es" -> listOf(33, 37)
        "pt-BR" -> listOf(34)
        "th" -> listOf(35, 40)
        "fr" -> listOf(36)
        "id" -> listOf(38)
        "vi" -> listOf(42)
        "de" -> listOf(43)
        "pl" -> listOf(45)
        "hu" -> listOf(48)
        "nl" -> listOf(53)
        "hi" -> listOf(56)
        else -> emptyList()
    }

    private val localPrefs: SharedPreferences by getPreferencesLazy()
    private val queryResolver = HentaiHandQueryResolver()
    private val filterCacheLock = Any()
    private val localFilterIdCache = object : LinkedHashMap<String, Int>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?): Boolean = size > MAX_FILTER_CACHE_SIZE
    }

    private val authInterceptor by lazy {
        HentaiHandAuthInterceptor(
            baseUrlProvider = { baseUrl },
            headersProvider = { headers },
            credentialsProvider = {
                localPrefs.getString(USERNAME_TITLE, USERNAME_DEFAULT).orEmpty() to
                    localPrefs.getString(PASSWORD_TITLE, PASSWORD_DEFAULT).orEmpty()
            },
        )
    }

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = addInterceptor(authInterceptor)
        .rateLimit(2)

    private suspend fun lookupFilterIdSafe(query: String, uri: String, exactMatchOnly: Boolean = false): Int? {
        val key = "$uri:$query"
        if (!exactMatchOnly) {
            synchronized(filterCacheLock) {
                localFilterIdCache[key]?.let { return it }
            }
        }
        val lookupUrl = "$baseUrl/api/$uri".toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .build()
        val results = client.get(lookupUrl, Fetch.XHR).use { response ->
            response.parseAs<ResponseDto<List<IdDto>>>().data
        }
        if (results.isEmpty()) return null
        val exact = results.firstOrNull { it.name.equals(query, ignoreCase = true) }?.id
        if (exactMatchOnly) return exact
        return (exact ?: results.first().id).also { id ->
            synchronized(filterCacheLock) {
                localFilterIdCache[key] = id
            }
        }
    }

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val url = "$baseUrl/api/comics".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())

        val hasLookupState = filters.any { it is LookupFilter && it.state.isNotBlank() }
        val trimmedQuery = query.trim()
        val queryFilter = if (trimmedQuery.isNotEmpty() && !hasLookupState) {
            queryResolver.resolveOrNull(trimmedQuery) { q, uri ->
                lookupFilterIdSafe(q, uri, exactMatchOnly = true)
            }
        } else {
            null
        }

        if (queryFilter != null) {
            url.addQueryParameter("${queryFilter.first}[0]", queryFilter.second.toString())
        } else if (trimmedQuery.isNotEmpty()) {
            url.addQueryParameter("q", query)
        }

        hhLangId.forEachIndexed { index, it ->
            url.addQueryParameter("languages[${-index - 1}]", it.toString())
        }

        filters.forEach { filter ->
            when (filter) {
                is SortFilter -> url.addQueryParameter("sort", SORT_PAIRS[filter.state].second)
                is OrderFilter -> url.addQueryParameter("order", ORDER_PAIRS[filter.state].second)
                is DurationFilter -> url.addQueryParameter("duration", DURATION_PAIRS[filter.state].second)
                is AttributesGroupFilter -> filter.state.forEach {
                    if (it.state) url.addQueryParameter("attributes", it.value)
                }
                is StatusGroupFilter -> filter.state.forEach {
                    if (it.state) url.addQueryParameter("statuses", it.value)
                }
                is LookupFilter -> {
                    filter.state.split(",").map { it.trim() }.filter { it.isNotBlank() }.map {
                        lookupFilterIdSafe(it, filter.uri) ?: throw Exception("No ${filter.singularName} \"$it\" was found")
                    }.forEachIndexed { index, it ->
                        if (!(filter.uri == "languages" && hhLangId.contains(it))) {
                            url.addQueryParameter("${filter.uri}[$index]", it.toString())
                        }
                    }
                }
                else -> {}
            }
        }

        return client.get(url.build(), Fetch.XHR).use { response ->
            val resp = response.parseAs<ResponseDto<List<MangaDto>>>()
            MangasPage(resp.data.map { it.toSManga() }, !resp.next_page_url.isNullOrEmpty())
        }
    }

    override fun getFilterList(data: JsonElement?) = FilterList(
        SortFilter(SORT_PAIRS),
        OrderFilter(ORDER_PAIRS),
        DurationFilter(DURATION_PAIRS),
        Filter.Header("Separate terms with commas (,)"),
        CategoriesFilter(),
        TagsFilter(),
        ArtistsFilter(),
        GroupsFilter(),
        CharactersFilter(),
        ParodiesFilter(),
        LanguagesFilter(),
        AttributesGroupFilter(ATTRIBUTE_PAIRS),
        StatusGroupFilter(STATUS_PAIRS),
    )

    private class SortFilter(pairs: List<Pair<String, String>>) : Filter.Select<String>("Sort By", pairs.map { it.first }.toTypedArray())
    private class OrderFilter(pairs: List<Pair<String, String>>) : Filter.Select<String>("Order By", pairs.map { it.first }.toTypedArray())
    private class DurationFilter(pairs: List<Pair<String, String>>) : Filter.Select<String>("Duration", pairs.map { it.first }.toTypedArray())
    private class AttributeFilter(name: String, val value: String) : Filter.CheckBox(name)
    private class AttributesGroupFilter(pairs: List<Pair<String, String>>) : Filter.Group<AttributeFilter>("Attributes", pairs.map { AttributeFilter(it.first, it.second) })
    private class StatusFilter(name: String, val value: String) : Filter.CheckBox(name)
    private class StatusGroupFilter(pairs: List<Pair<String, String>>) : Filter.Group<StatusFilter>("Status", pairs.map { StatusFilter(it.first, it.second) })

    private class CategoriesFilter : LookupFilter("Categories", "categories", "category")
    private class TagsFilter : LookupFilter("Tags", "tags", "tag")
    private class ArtistsFilter : LookupFilter("Artists", "artists", "artist")
    private class GroupsFilter : LookupFilter("Groups", "groups", "group")
    private class CharactersFilter : LookupFilter("Characters", "characters", "character")
    private class ParodiesFilter : LookupFilter("Parodies", "parodies", "parody")
    private class LanguagesFilter : LookupFilter("Other Languages", "languages", "language")

    companion object {
        private const val USERNAME_TITLE = "Username"
        private const val USERNAME_DEFAULT = ""
        private const val PASSWORD_TITLE = "Password"
        private const val PASSWORD_DEFAULT = ""
        private const val MAX_FILTER_CACHE_SIZE = 100

        private val SORT_PAIRS = listOf(
            "Upload Date" to "uploaded_at",
            "Title" to "title",
            "Pages" to "pages",
            "Favorites" to "favorites",
            "Popularity" to "popularity",
        )
        private val ORDER_PAIRS = listOf(
            "Descending" to "desc",
            "Ascending" to "asc",
        )
        private val DURATION_PAIRS = listOf(
            "Today" to "day",
            "This Week" to "week",
            "This Month" to "month",
            "This Year" to "year",
            "All Time" to "all",
        )
        private val ATTRIBUTE_PAIRS = listOf(
            "Translated" to "translated",
            "Speechless" to "speechless",
            "Rewritten" to "rewritten",
        )
        private val STATUS_PAIRS = listOf(
            "Ongoing" to "ongoing",
            "Complete" to "complete",
            "On Hold" to "onhold",
            "Canceled" to "canceled",
        )
    }
}

internal sealed interface QueryResolution {
    data class Found(val uri: String, val id: Int) : QueryResolution
    data object Miss : QueryResolution
}

internal class HentaiHandQueryResolver(
    private val maxCacheSize: Int = 50,
) {
    private val cacheLock = Any()
    private val queryCache = object : LinkedHashMap<String, QueryResolution>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, QueryResolution>?): Boolean = size > maxCacheSize
    }

    suspend fun resolveOrNull(
        trimmedQuery: String,
        lookup: suspend (query: String, uri: String) -> Int?,
    ): Pair<String, Int>? {
        val cacheKey = trimmedQuery.lowercase()
        synchronized(cacheLock) {
            when (val cached = queryCache[cacheKey]) {
                is QueryResolution.Found -> return cached.uri to cached.id
                QueryResolution.Miss -> return null
                null -> Unit
            }
        }

        for (uri in QUERY_LOOKUP_URIS) {
            val id = try {
                lookup(trimmedQuery, uri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpException) {
                if (e.code != 404) throw e
                null
            } catch (e: IOException) {
                throw e
            } ?: continue
            val found = QueryResolution.Found(uri, id)
            synchronized(cacheLock) {
                queryCache[cacheKey] = found
            }
            return found.uri to found.id
        }

        synchronized(cacheLock) {
            queryCache[cacheKey] = QueryResolution.Miss
        }
        return null
    }

    companion object {
        val QUERY_LOOKUP_URIS = listOf("tags", "artists", "characters")
    }
}

internal class HentaiHandAuthInterceptor(
    private val baseUrlProvider: () -> String,
    private val headersProvider: () -> Headers,
    private val credentialsProvider: () -> Pair<String, String>,
) : Interceptor {
    private val lock = Any()

    @Volatile
    private var token: String = ""

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val (username, password) = credentialsProvider()
        if (username.isEmpty() || password.isEmpty()) {
            return chain.proceed(request)
        }
        val baseUrl = baseUrlProvider().trimEnd('/')
        val siteUrl = baseUrl.toHttpUrlOrNull() ?: return chain.proceed(request)
        val reqUrl = request.url
        if (reqUrl.scheme != siteUrl.scheme || reqUrl.host != siteUrl.host || reqUrl.port != siteUrl.port) {
            return chain.proceed(request)
        }
        if (reqUrl.encodedPath == LOGIN_PATH) {
            return chain.proceed(request)
        }

        var usedToken = token
        var freshLogin = false
        if (usedToken.isEmpty()) {
            synchronized(lock) {
                if (token.isEmpty()) {
                    token = login(chain, baseUrl, username, password)
                    freshLogin = true
                }
                usedToken = token
            }
        }

        val response = chain.proceed(request.withBearer(usedToken))
        if (response.code != 401 || isHtmlOrChallenge(response)) {
            return response
        }
        synchronized(lock) {
            if (token == usedToken) {
                token = ""
            }
        }
        if (freshLogin) {
            return response
        }
        response.close()
        val refreshedToken = synchronized(lock) {
            if (token.isEmpty()) {
                token = login(chain, baseUrl, username, password)
            }
            token
        }
        return chain.proceed(request.withBearer(refreshedToken))
    }

    private fun login(chain: Interceptor.Chain, baseUrl: String, username: String, password: String): String {
        val body = LoginRequestDto(username, password, rememberMe = true).toJsonRequestBody()
        val loginHeaders = headersProvider().newBuilder()
            .set("Origin", baseUrl)
            .build()
        val loginRequest = Request.Builder()
            .url("$baseUrl$LOGIN_PATH")
            .headers(loginHeaders)
            .post(body)
            .fetch(Fetch.XHR.from("$baseUrl/"))
            .build()
        return chain.proceed(loginRequest).use { response ->
            if (response.code == 401) {
                throw IOException("Failed to login, check if username and password are correct")
            }
            if (!response.isSuccessful) {
                val code = response.code
                if (code in WAF_STATUS_CODES && isHtmlOrChallenge(response)) {
                    throw IOException("Login blocked by Cloudflare/WAF (HTTP $code)")
                }
                throw IOException("Failed to login (HTTP $code)")
            }
            try {
                response.parseAs<LoginResponseDto>().auth.access_token
            } catch (e: IllegalArgumentException) {
                throw IOException("Cannot parse login response body", e)
            }
        }
    }

    private fun Request.withBearer(bearer: String): Request = newBuilder()
        .header("Authorization", "Bearer $bearer")
        .build()

    private fun isHtmlOrChallenge(response: Response): Boolean {
        val contentType = response.header("Content-Type") ?: response.body.contentType()?.toString().orEmpty()
        return contentType.contains("text/html", ignoreCase = true) ||
            response.header("cf-mitigated")?.equals("challenge", ignoreCase = true) == true
    }

    companion object {
        private const val LOGIN_PATH = "/api/login"
        private val WAF_STATUS_CODES = setOf(403, 429, 503)
    }
}
