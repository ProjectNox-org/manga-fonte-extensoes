package eu.kanade.tachiyomi.extension.pt.kuromangas

import android.content.SharedPreferences
import android.webkit.CookieManager
import androidx.preference.EditTextPreference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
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
import keiyoushi.utils.getPreferences
import keiyoushi.utils.parseAs
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Cookie
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

@Source
abstract class KuroMangas :
    KeiSource(),
    ConfigurableSource {

    private val apiUrl get() = "$baseUrl/api"

    private val cdnUrl = "https://cdn.kuromangas.com"

    private val authLock = Any()
    private var lastFailedEmail = ""
    private var lastFailedPassword = ""

    @Volatile
    private var forceRelogin = false

    @Volatile
    private var lastAuthFailureMessage: String? = null

    private val authClient: OkHttpClient by lazy {
        network.client.newBuilder()
            .apply {
                interceptors().removeAll {
                    val name = it.javaClass.simpleName
                    name == "CompressionInterceptor" || name == "CloudflareInterceptor"
                }
            }
            .build()
    }

    override fun OkHttpClient.Builder.configureClient() = apply {
        // Strip Tadami's conflicting application interceptors:
        // - CompressionInterceptor adds Accept-Encoding: zstd, br, gzip and runs AFTER
        //   vSecureInterceptor on the response path, passing raw Brotli/Gzip bytes to
        //   vSecureInterceptor and causing "Failed to decrypt".
        // - CloudflareInterceptor interferes with API responses and headless Turnstile challenges.
        interceptors().removeAll {
            val name = it.javaClass.simpleName
            name == "CompressionInterceptor" || name == "CloudflareInterceptor"
        }

        // Conservative rate limit on the API/HTML host (site enforces 2000 req / 900s),
        // without throttling cdn.kuromangas.com image/cover requests.
        rateLimit(2, 1.seconds) { it.host == HOSTNAME_PART }

        // Require active session/login only for API calls
        addInterceptor { chain ->
            val request = chain.request()
            val baseHost = runCatching { baseUrl.toHttpUrl().host }.getOrDefault(HOSTNAME_PART)
            if (request.url.host == baseHost && request.url.encodedPath.startsWith("/api/")) {
                if (!checkLogin()) {
                    throw IOException(lastAuthFailureMessage ?: LOGIN_REQUIRED_MESSAGE)
                }
            }
            chain.proceed(request)
        }

        // Sanitize CDN and image requests: remove Origin and Sec-Fetch-Dest: empty which
        // trigger Cloudflare WAF 403 on cdn.kuromangas.com, and supply clean image headers.
        addInterceptor { chain ->
            val request = chain.request()
            val host = request.url.host
            val baseHost = runCatching { baseUrl.toHttpUrl().host }.getOrDefault(HOSTNAME_PART)
            val isCdn = host == "cdn.kuromangas.com" || (host.endsWith(".kuromangas.com") && host != baseHost)
            val isImage = request.header("Accept")?.contains("image/") == true ||
                request.url.encodedPath.matches(IMAGE_EXT_REGEX)

            if (isCdn || isImage) {
                val newRequest = request.newBuilder()
                    .removeHeader("Origin")
                    .removeHeader(TOKEN_HEADER)
                    .header("Accept", "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8")
                    .header("Referer", "$baseUrl/")
                    .header("Sec-Fetch-Dest", "image")
                    .header("Sec-Fetch-Mode", "no-cors")
                    .header("Sec-Fetch-Site", "same-site")
                    .build()
                return@addInterceptor chain.proceed(newRequest)
            }
            chain.proceed(request)
        }

        addInterceptor(
            KuroMangasDecryptor(
                baseUrl = baseUrl,
                client = authClient,
                relogin = ::login,
                tokenProvider = ::getToken,
                sessionProvider = { getCookieValue(SESSION_COOKIE) },
                reauthenticate = ::reauthenticate,
            ).vSecureInterceptor(),
        )
    }

    override fun Headers.Builder.configureHeaders() = apply {
        set("Accept", "application/json, text/plain, */*")
        set("Accept-Language", "pt-BR,pt;q=0.8,en-US;q=0.5,en;q=0.3")
        set("Origin", baseUrl)
        set("Referer", "$baseUrl/catalogo")
        set("Sec-Fetch-Dest", "empty")
        set("Sec-Fetch-Mode", "cors")
        set("Sec-Fetch-Site", "same-origin")
    }

    // ============================= Popular ================================

    override suspend fun getPopularMangaList(page: Int) = getSearchMangaList(page, "", FilterList())

    // ============================= Latest =================================

    override suspend fun getLatestMangaList(page: Int): MangasPage {
        val url = "$apiUrl/chapters/recent".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("limit", PAGE_LIMIT.toString())
            .addQueryParameter("days", "30")
            .build()

        val result = client.get(url).parseAs<LatestResponse>()
        val mangas = result.data.map { it.toSManga(cdnUrl) }
        return MangasPage(mangas, result.pagination.hasNextPage())
    }

    // ============================= Search =================================

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        url.pathSegments.getOrNull(1)?.toIntOrNull() ?: return null
        return getMangaUpdate(
            SManga.create().apply { this.url = url.encodedPath },
            emptyList(),
            true,
            false,
        ).manga()
    }

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val url = "$apiUrl/mangas".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("limit", PAGE_LIMIT.toString())

        if (query.isNotBlank()) {
            url.addQueryParameter("search", query)
        }

        filters.filterIsInstance<SortFilter>().firstOrNull()?.let { filter ->
            url.addQueryParameter("sort", filter.selectedSort)
            url.addQueryParameter("order", filter.selectedOrder)
        } ?: run {
            url.addQueryParameter("sort", "view_count")
            url.addQueryParameter("order", "DESC")
        }

        filters.filterIsInstance<StatusFilter>().firstOrNull()?.let { filter ->
            if (filter.selected.isNotEmpty()) {
                url.addQueryParameter("status", filter.selected)
            }
        }

        filters.filterIsInstance<TypeFilter>().firstOrNull()?.let { filter ->
            if (filter.selected.isNotEmpty()) {
                url.addQueryParameter("type", filter.selected)
            }
        }

        val result = client.get(url.build()).parseAs<MangaListResponse>()
        val mangas = result.data.map { it.toSManga(cdnUrl) }
        return MangasPage(mangas, result.pagination.hasNextPage())
    }

    // =========================== MangaUpdate ==============================

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ) = coroutineScope {
        val mangaId = manga.url.substringAfterLast("/").toInt()
        val mangaUrl = "$apiUrl/mangas/$mangaId"

        val updatedManga = async {
            if (fetchDetails) {
                client.get(mangaUrl)
                    .parseAs<MangaDetailsResponse>()
                    .manga.toSManga(cdnUrl)
            } else {
                manga
            }
        }

        val updatedChapters = async {
            if (fetchChapters) {
                val firstPage = fetchChapterPage(mangaUrl, 1)
                val extra = (2..(firstPage.pagination.totalPages ?: 0)).map { page ->
                    async { fetchChapterPage(mangaUrl, page).chapters }
                }
                (firstPage.chapters + extra.awaitAll().flatten())
                    .map { it.toSChapter(mangaId) }
                    .sortedByDescending { it.chapterNumber }
            } else {
                chapters
            }
        }

        SMangaUpdate(updatedManga.await(), updatedChapters.await())
    }

    private suspend fun fetchChapterPage(mangaUrl: String, page: Int) = client.get(
        "$mangaUrl/chapters?limit=$CHAPTERS_LIMIT&page=$page",
    ).parseAs<ChaptersResponse>()

    // ============================ Related =================================

    override val supportsRelatedMangas = true

    override suspend fun getRelatedMangaList(manga: SManga) = manga.url.substringAfterLast("/").let { mangaId ->
        client.get("$apiUrl/mangas/$mangaId/similar")
            .parseAs<SimilarResponse>().data.map { it.toSManga(cdnUrl) }
    }

    // ============================= Pages ==================================

    override fun getImageRequest(page: Page): Request {
        val imageHeaders = headers.newBuilder()
            .removeAll("Origin")
            .set("Accept", "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8")
            .set("Referer", "$baseUrl/")
            .set("Sec-Fetch-Dest", "image")
            .set("Sec-Fetch-Mode", "no-cors")
            .set("Sec-Fetch-Site", "same-site")
            .build()
        return GET(page.imageUrl!!, imageHeaders)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterId = chapter.url.substringAfterLast("/")
        val chapterResponse = client.get(
            "$apiUrl/chapters/$chapterId",
        ).parseAs<ChapterPagesResponse>()
        return chapterResponse.pages.mapIndexed { index, pageUrl ->
            val fixedUrl = pageUrl.replaceFirst("^/uploads/".toRegex(), "/")
            val path = if (fixedUrl.startsWith("/")) fixedUrl else "/$fixedUrl"
            val imageUrl = if (fixedUrl.startsWith("http://") || fixedUrl.startsWith("https://")) fixedUrl else "$cdnUrl$path"
            Page(index, imageUrl = imageUrl)
        }
    }

    // ============================= Utils ==================================

    override fun getMangaUrl(manga: SManga): String {
        val mangaId = manga.url.substringAfterLast("/")
        return "$baseUrl/manga/$mangaId"
    }

    override fun getChapterUrl(chapter: SChapter): String {
        // chapter.url format: /chapter/{mangaId}/{chapterId}
        val parts = chapter.url.removePrefix("/chapter/").split("/")
        val mangaId = parts.getOrNull(0) ?: ""
        val chapterId = parts.getOrNull(1) ?: ""
        return "$baseUrl/reader/$mangaId/$chapterId"
    }

    // ============================= Auth ===================================

    private fun getToken(): String? = getCookieValue(TOKEN_COOKIE)

    private fun getCookieValue(name: String): String? {
        val fromJar = client.getCookie(baseUrl, name)
        if (!fromJar.isNullOrBlank()) return fromJar

        val cookieManager = runCatching { CookieManager.getInstance() }.getOrNull() ?: return null
        val cookieStr = cookieManager.getCookie(baseUrl)
            ?: cookieManager.getCookie("$baseUrl/")
            ?: return null

        return extractCookieFromHeader(cookieStr, name)
    }

    private fun checkLogin(): Boolean = synchronized(authLock) {
        if (forceRelogin) {
            forceRelogin = false
            val email = preferences.getString(PREF_EMAIL, "").orEmpty().trim()
            val password = preferences.getString(PREF_PASSWORD, "").orEmpty()
            if (email.isNotEmpty() && password.isNotEmpty()) {
                return login()
            }
        }
        if (hasSession()) return true
        return login()
    }

    private fun reauthenticate(rejectedSession: String?, rejectedToken: String?): Boolean = synchronized(authLock) {
        // First check if the user refreshed their VIP session in WebView (different cookie pair)
        if (syncWebViewCookiesIfChanged(rejectedSession, rejectedToken)) {
            lastAuthFailureMessage = null
            return true
        }
        return login()
    }

    private fun hasClientCookies(): Boolean {
        val session = getCookieValue(SESSION_COOKIE)
        val token = getCookieValue(TOKEN_COOKIE)
        return !session.isNullOrBlank() && !token.isNullOrBlank()
    }

    private fun syncWebViewCookies(): Boolean {
        val httpUrl = baseUrl.toHttpUrl()
        val cookieManager = runCatching { CookieManager.getInstance() }.getOrNull() ?: return false
        val cookieStr = cookieManager.getCookie(baseUrl) ?: cookieManager.getCookie("$baseUrl/").orEmpty()
        if (cookieStr.isBlank()) return false

        val session = extractCookieFromHeader(cookieStr, SESSION_COOKIE)
        val token = extractCookieFromHeader(cookieStr, TOKEN_COOKIE)
        if (session.isNullOrBlank() || token.isNullOrBlank()) return false

        val cookies = listOf(
            Cookie.Builder().domain(httpUrl.host).path("/").secure().name(SESSION_COOKIE).value(session).build(),
            Cookie.Builder().domain(httpUrl.host).path("/").secure().name(TOKEN_COOKIE).value(token).build(),
        )
        client.cookieJar.saveFromResponse(httpUrl, cookies)
        cookieManager.flush()
        return true
    }

    private fun syncWebViewCookiesIfChanged(rejectedSession: String?, rejectedToken: String?): Boolean {
        val httpUrl = baseUrl.toHttpUrl()
        val cookieManager = runCatching { CookieManager.getInstance() }.getOrNull() ?: return false
        val cookieStr = cookieManager.getCookie(baseUrl) ?: cookieManager.getCookie("$baseUrl/").orEmpty()
        if (cookieStr.isBlank()) return false

        val session = extractCookieFromHeader(cookieStr, SESSION_COOKIE)
        val token = extractCookieFromHeader(cookieStr, TOKEN_COOKIE)
        if (session.isNullOrBlank() || token.isNullOrBlank()) return false

        if (session == rejectedSession && token == rejectedToken) return false

        val cookies = listOf(
            Cookie.Builder().domain(httpUrl.host).path("/").secure().name(SESSION_COOKIE).value(session).build(),
            Cookie.Builder().domain(httpUrl.host).path("/").secure().name(TOKEN_COOKIE).value(token).build(),
        )
        client.cookieJar.saveFromResponse(httpUrl, cookies)
        cookieManager.flush()
        return true
    }

    // The site rejects requests carrying a session without its matching token.
    private fun hasSession(): Boolean {
        if (hasClientCookies()) return true
        return syncWebViewCookies()
    }

    // Implicit set-cookie: kuro_session + _sq
    private fun login(): Boolean {
        val email = preferences.getString(PREF_EMAIL, "").orEmpty().trim()
        val password = preferences.getString(PREF_PASSWORD, "").orEmpty()
        if (email.isEmpty() || password.isEmpty()) {
            return false
        }
        if (email == lastFailedEmail && password == lastFailedPassword) {
            return false
        }

        val payload = buildJsonObject {
            put("email", email)
            put("password", password)
            put("rememberMe", true)
        }.toString()
        val requestBody = payload.toRequestBody(JSON_MEDIA_TYPE)
        val loginHeaders = headers.newBuilder()
            .set("Origin", baseUrl)
            .set("Referer", "$baseUrl/login")
            .build()
        val request = POST("$apiUrl/auth/login", loginHeaders, requestBody)

        val success = runCatching {
            authClient.newCall(request).execute().use { response ->
                when {
                    response.isSuccessful -> {
                        val cookieManager = runCatching { CookieManager.getInstance() }.getOrNull()
                        val httpUrl = baseUrl.toHttpUrl()
                        val parsedCookies = mutableListOf<Cookie>()
                        response.headers("Set-Cookie").forEach { header ->
                            cookieManager?.setCookie(baseUrl, header)
                            Cookie.parse(httpUrl, header)?.let { parsedCookies.add(it) }
                        }
                        if (parsedCookies.isNotEmpty()) {
                            client.cookieJar.saveFromResponse(httpUrl, parsedCookies)
                        }
                        cookieManager?.flush()
                        lastFailedEmail = ""
                        lastFailedPassword = ""
                        lastAuthFailureMessage = null
                        true
                    }
                    isLoginRestricted503(response) -> {
                        lastAuthFailureMessage = VIP_REQUIRED_MESSAGE
                        false
                    }
                    response.code == 400 || response.code == 401 || response.code == 403 -> {
                        lastFailedEmail = email
                        lastFailedPassword = password
                        lastAuthFailureMessage = null
                        false
                    }
                    else -> {
                        // Do not permanently blacklist credentials on transient errors (429 / 5xx)
                        false
                    }
                }
            }
        }.getOrDefault(false)

        return success && hasSession()
    }

    // ============================= Preferences ============================

    private val preferences = getPreferences()

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == PREF_EMAIL || key == PREF_PASSWORD) {
            lastFailedEmail = ""
            lastFailedPassword = ""
            lastAuthFailureMessage = null
            val email = preferences.getString(PREF_EMAIL, "").orEmpty().trim()
            val password = preferences.getString(PREF_PASSWORD, "").orEmpty()
            if (email.isNotEmpty() && password.isNotEmpty()) {
                forceRelogin = true
            }
        }
    }

    init {
        preferences.registerOnSharedPreferenceChangeListener(prefListener)
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        val warning = "⚠️ Os dados inseridos nesta seção serão usados somente para realizar o login na fonte"
        val message = "Insira %s para prosseguir com o acesso aos recursos disponíveis na fonte"

        EditTextPreference(screen.context).apply {
            key = PREF_EMAIL
            title = "📧 Email"
            summary = "Email de acesso"
            dialogMessage = buildString {
                appendLine(message.format("seu email"))
                append("\n$warning")
            }
            setDefaultValue("")
        }.let(screen::addPreference)

        EditTextPreference(screen.context).apply {
            key = PREF_PASSWORD
            title = "🔑 Senha"
            summary = "Senha de acesso"
            dialogMessage = buildString {
                appendLine(message.format("sua senha"))
                append("\n$warning")
            }
            setDefaultValue("")
        }.let(screen::addPreference)
    }

    override fun getFilterList(data: JsonElement?) = getFilters()

    private companion object {
        const val PAGE_LIMIT = 24
        const val CHAPTERS_LIMIT = 60
        const val PREF_EMAIL = "kuromangas_email"
        const val PREF_PASSWORD = "kuromangas_password"
        const val SESSION_COOKIE = "kuro_session"
        const val LOGIN_REQUIRED_MESSAGE = "Faça login no WebView ou insira email e senha nas configurações e tente novamente."
        val JSON_MEDIA_TYPE = "application/json".toMediaType()
        val IMAGE_EXT_REGEX = Regex(""".*\.(?:jpe?g|png|webp|gif|avif)(?:\?.*)?$""", RegexOption.IGNORE_CASE)
    }
}

fun OkHttpClient.getCookies(baseUrl: String) = cookieJar.loadForRequest(baseUrl.toHttpUrl())

fun OkHttpClient.getCookie(baseUrl: String, cookie: String): String? = getCookies(baseUrl).firstOrNull { it.name == cookie }?.value?.takeUnless { it.isEmpty() }
