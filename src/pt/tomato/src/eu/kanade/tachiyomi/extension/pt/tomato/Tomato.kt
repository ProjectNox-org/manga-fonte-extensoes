package eu.kanade.tachiyomi.extension.pt.tomato

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.source.ConfigurableSource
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
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parseAs
import keiyoushi.utils.toJsonElement
import keiyoushi.utils.toJsonRequestBody
import kotlinx.serialization.json.JsonElement
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

@Source
abstract class Tomato :
    KeiSource(),
    ConfigurableSource {
    private val preferences: SharedPreferences by getPreferencesLazy()
    private val preferencesReady by lazy { migratePreferences() }
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val sessionLock = Any()
    private val serverConfigLock = Any()
    private val popularPager = CatalogPager<SearchMangaDto>(
        idOf = { it.id },
        pageSize = CATALOG_PAGE_SIZE,
        tags = POPULAR_CATALOG_TAGS,
    )
    private val latestPager = CatalogPager<SearchMangaDto>(
        idOf = { it.id },
        pageSize = CATALOG_PAGE_SIZE,
        tags = LATEST_CATALOG_TAGS,
    )

    @Volatile private var configuredApiUrl = PROD_API_URL

    @Volatile private var officialAppVersion = COMPATIBLE_APP_VERSION

    @Volatile private var captchaRequired = true

    @Volatile private var serverConfigLoaded = false

    @Volatile private var validatedToken: String? = null

    @Volatile private var lastFailedRefreshToken: String? = null

    @Volatile private var lastFailedRefreshAtMs: Long = 0L

    override fun OkHttpClient.Builder.configureClient() = rateLimit(3, 1.seconds)
        .addInterceptor { chain ->
            val request = chain.request().withOfficialClientHeaders(officialAppVersion)
            val fallbackRequest = request.fallbackRequest()
            val response = try {
                chain.proceed(request)
            } catch (error: IOException) {
                if (!error.isConnectionFailure() || fallbackRequest == null) throw error
                return@addInterceptor chain.proceed(fallbackRequest)
            }
            if (response.code in 500..599 && fallbackRequest != null) {
                response.close()
                return@addInterceptor chain.proceed(fallbackRequest)
            }
            response
        }
        .addInterceptor { chain ->
            chain.proceed(chain.request()).decodeContentEncoding()
        }

    override fun Headers.Builder.configureHeaders() = set("User-Agent", "tomato-android").set("Accept", "*/*")

    private val userToken: String?
        get() {
            preferencesReady
            return preferences.getString(PREF_TOKEN, null)?.trim()?.removePrefix("Bearer ")?.takeIf(String::isNotEmpty)
        }
    private val savedRefreshToken: String?
        get() {
            preferencesReady
            return preferences.getString(PREF_REFRESH_TOKEN, null)?.trim()?.takeIf(String::isNotEmpty)
        }
    private val tokenExpiresAtMs: Long
        get() {
            preferencesReady
            return preferences.getLong(PREF_TOKEN_EXPIRES_AT, 0L)
        }
    private val userName: String?
        get() {
            preferencesReady
            return preferences.getString(PREF_USER_NAME, null)?.trim()?.takeIf(String::isNotEmpty)
        }

    private fun apiHeaders(token: String = requireValidToken()) = headers.withBearer(token)

    private fun requireValidToken(): String {
        val token = userToken ?: error("Login necessário. Abra as configurações da extensão Tomato e entre com sua conta.")
        if (preferences.getString(PREF_SESSION_VERSION, null) == SESSION_V3) {
            val expiresAt = tokenExpiresAtMs.takeIf { it > 0L } ?: computeTokenExpiresAtMs(null, token)
            if (isRefreshNeeded(expiresAt) && !savedRefreshToken.isNullOrBlank()) {
                return refreshAccessToken(staleToken = token) ?: token
            }
            return token
        }
        if (validatedToken == token) return token
        return synchronized(sessionLock) {
            if (validatedToken != token) check(validateSession(token)) { SESSION_EXPIRED_MESSAGE }
            validatedToken = token
            token
        }
    }

    private fun persistV3Session(
        accessToken: String,
        refreshToken: String?,
        expiresInSeconds: Long?,
        userName: String?,
        sessionId: String? = null,
    ) {
        val expiresAtMs = computeTokenExpiresAtMs(expiresInSeconds, accessToken)
        preferences.edit().apply {
            putString(PREF_TOKEN, accessToken)
            putString(PREF_SESSION_VERSION, SESSION_V3)
            if (!refreshToken.isNullOrBlank()) putString(PREF_REFRESH_TOKEN, refreshToken)
            if (!sessionId.isNullOrBlank()) putString(PREF_SESSION_ID, sessionId)
            if (expiresAtMs > 0L) putLong(PREF_TOKEN_EXPIRES_AT, expiresAtMs) else remove(PREF_TOKEN_EXPIRES_AT)
            if (!userName.isNullOrBlank()) putString(PREF_USER_NAME, userName)
            apply()
        }
        lastFailedRefreshToken = null
        lastFailedRefreshAtMs = 0L
        markSessionValid(accessToken)
    }

    private fun refreshAccessToken(staleToken: String): String? = synchronized(sessionLock) {
        val currentToken = userToken
        if (!currentToken.isNullOrBlank() && currentToken != staleToken) return@synchronized currentToken

        val refreshToken = savedRefreshToken ?: return@synchronized null
        val now = System.currentTimeMillis()
        if (refreshToken == lastFailedRefreshToken && now - lastFailedRefreshAtMs < REFRESH_FAIL_COOLDOWN_MS) {
            return@synchronized null
        }

        val payload = RefreshRequestDto(refreshToken = refreshToken, deviceModel = Auth.deviceModel)
        val request = POST("$configuredApiUrl/v3/auth/refresh", headers.withNativeAuthHeaders(), payload.toJsonRequestBody())
        val outcome = runCatching {
            client.newCall(request).execute().use { res ->
                val rawBody = res.body.string()
                val parsed = runCatching { rawBody.parseAs<AuthResponseDto>() }.getOrNull()
                Triple(res.code, res.isSuccessful, parsed)
            }
        }.getOrNull()

        if (outcome == null) {
            lastFailedRefreshToken = refreshToken
            lastFailedRefreshAtMs = System.currentTimeMillis()
            return@synchronized null
        }

        val (httpCode, isSuccessful, authRes) = outcome
        val newAccessToken = authRes?.resolvedToken
        if (isSuccessful && (authRes?.status == true || authRes?.statusCode == 4) && authRes.resolvedBanned.not() && !newAccessToken.isNullOrBlank()) {
            persistV3Session(
                accessToken = newAccessToken,
                refreshToken = authRes.refreshToken?.takeIf(String::isNotBlank) ?: refreshToken,
                expiresInSeconds = authRes.expiresIn,
                userName = authRes.resolvedUserName,
                sessionId = authRes.sessionId,
            )
            return@synchronized newAccessToken
        }

        validatedToken = null
        lastFailedRefreshToken = refreshToken
        lastFailedRefreshAtMs = System.currentTimeMillis()
        if (isPermanentRefreshError(httpCode, authRes?.error?.code)) {
            preferences.edit().remove(PREF_REFRESH_TOKEN).remove(PREF_TOKEN_EXPIRES_AT).apply()
        }
        null
    }

    private suspend fun <T> executeWithAuthRefresh(
        execute: suspend (String) -> okhttp3.Response,
        parser: (okhttp3.Response) -> T,
    ): T {
        val token = requireValidToken()
        return performWithSingleRefresh(
            initialToken = token,
            execute = execute,
            refresh = ::refreshAccessToken,
        ).use(parser)
    }

    private fun markSessionValid(token: String) {
        validatedToken = token.trim().removePrefix("Bearer ").takeIf(String::isNotEmpty)
    }

    private fun migratePreferences() {
        val current = preferences.getString(PREF_TOKEN, null)?.trim()?.takeIf(String::isNotEmpty)
        val legacy = preferences.getString(LEGACY_TOKEN, null)?.trim()?.removePrefix("Bearer ")?.takeIf(String::isNotEmpty)
        preferences.edit().apply {
            if (current == null && legacy != null) putString(PREF_TOKEN, legacy)
            remove(LEGACY_TOKEN)
            remove(SAVED_EMAIL)
            remove(SAVED_PASSWORD)
            remove(SAVED_USERNAME)
            apply()
        }
    }

    private fun refreshServerConfig() {
        if (serverConfigLoaded) return
        synchronized(serverConfigLock) {
            if (serverConfigLoaded) return
            val (resolvedApiUrl, response) = client.newCall(POST("$PROD_API_URL/checkupdate/", headers.withNativeAuthHeaders(), CheckUpdateRequestDto(COMPATIBLE_APP_VERSION).toJsonRequestBody())).execute().use { res ->
                res.requireSuccess()
                val resolved = res.request.url.let { "${it.scheme}://${it.host}" }
                resolved to res.parseAs<CheckUpdateResponseDto>()
            }
            if (response.statusCode != 4) throw IOException("A Tomato não aceitou a configuração inicial.")
            configuredApiUrl = resolvedApiUrl
            officialAppVersion = response.serverVersion?.takeIf(String::isNotEmpty) ?: COMPATIBLE_APP_VERSION
            captchaRequired = response.requireCaptcha ?: true
            serverConfigLoaded = true
        }
    }

    private fun validateSession(token: String): Boolean {
        refreshServerConfig()
        val result = client.newCall(POST("$configuredApiUrl/tokenlogin/", headers.withNativeAuthHeaders(), TokenLoginRequestDto(token, Auth.deviceFingerprint).toJsonRequestBody())).execute().use { response ->
            if (response.code == 401 || response.code == 403) null else response.requireSuccess().parseAs<TokenLoginResponseDto>()
        }
        if (result?.statusCode != 4) {
            clearSession()
            return false
        }
        result.userName?.let { preferences.edit().putString(PREF_USER_NAME, it).apply() }
        return true
    }

    private fun clearSession() {
        validatedToken = null
        lastFailedRefreshToken = null
        lastFailedRefreshAtMs = 0L
        preferences.edit().remove(PREF_TOKEN).remove(PREF_REFRESH_TOKEN).remove(PREF_SESSION_ID).remove(PREF_TOKEN_EXPIRES_AT).remove(PREF_USER_NAME).remove(PREF_SESSION_VERSION).apply()
    }

    private fun prepareAuthentication(context: Context, next: (Boolean) -> Unit) {
        Thread {
            val result = runCatching {
                refreshServerConfig()
                captchaRequired
            }
            handler.post { result.onSuccess(next).onFailure { Toast.makeText(context, "Não foi possível iniciar a autenticação: ${it.message}", Toast.LENGTH_LONG).show() } }
        }.start()
    }

    private fun performLogin(email: String, pass: String, captcha: String, context: Context, status: Preference) {
        val generatedRefreshToken = Auth.generateRefreshToken()
        val payload = LoginRequestDto(
            email = email,
            password = pass,
            verification = captcha,
            fingerprint = Auth.deviceFingerprint,
            deviceModel = Auth.deviceModel,
            refreshToken = generatedRefreshToken,
        )
        val request = POST("$configuredApiUrl/v3/auth/login", headers.withNativeAuthHeaders(), payload.toJsonRequestBody())
        client.newCall(request).enqueue(authCallback(context, status, false, generatedRefreshToken = generatedRefreshToken))
    }

    private fun performRegister(username: String, email: String, pass: String, captcha: String, context: Context, status: Preference) {
        val generatedRefreshToken = Auth.generateRefreshToken()
        val payload = RegisterRequestDto(
            username = username,
            email = email,
            password = pass,
            verification = captcha,
            fingerprint = Auth.deviceFingerprint,
            deviceModel = Auth.deviceModel,
            refreshToken = generatedRefreshToken,
        )
        val request = POST("$configuredApiUrl/v3/auth/register", headers.withNativeAuthHeaders(), payload.toJsonRequestBody())
        client.newCall(request).enqueue(authCallback(context, status, true, username, generatedRefreshToken))
    }

    private fun authCallback(context: Context, status: Preference, registering: Boolean, fallbackName: String = "Usuário", generatedRefreshToken: String? = null) = object : okhttp3.Callback {
        override fun onFailure(call: okhttp3.Call, error: IOException) {
            handler.post { Toast.makeText(context, "Erro de conexão: ${error.message}", Toast.LENGTH_LONG).show() }
        }
        override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
            val (httpCode, isSuccessful, result) = response.use { res ->
                val parsed = runCatching { res.body.string().parseAs<AuthResponseDto>() }.getOrNull()
                Triple(res.code, res.isSuccessful, parsed)
            }
            handler.post {
                val token = result?.resolvedToken
                val succeeded = isSuccessful && (result?.status == true || result?.statusCode == 4) && result.resolvedBanned.not() && !token.isNullOrBlank()
                if (succeeded && token != null) {
                    val name = result.resolvedUserName ?: fallbackName
                    persistV3Session(
                        accessToken = token,
                        refreshToken = result.refreshToken?.takeIf(String::isNotBlank) ?: generatedRefreshToken,
                        expiresInSeconds = result.expiresIn,
                        userName = name,
                        sessionId = result.sessionId,
                    )
                    status.summary = "Conectado como: $name"
                    Toast.makeText(context, if (registering) "Conta criada e conectada com sucesso!" else "Login realizado com sucesso!", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(context, resolveAuthErrorMessage(result, registering, httpCode), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun validateSavedSession(context: Context, status: Preference) {
        val token = userToken ?: return
        Thread {
            val result = runCatching { validateSession(token) }
            handler.post { result.onSuccess { if (it) status.summary = "Conectado como: ${userName ?: "Usuário"}" else status.summary = "Sessão expirada — faça login novamente" }.onFailure { status.summary = "Sessão expirada — faça login novamente" } }
        }.start()
    }

    override suspend fun getPopularMangaList(page: Int) = catalog(page, 2, popularPager)
    override suspend fun getLatestMangaList(page: Int) = catalog(page, 1, latestPager)
    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        if (userToken == null) return loginRequiredPage()
        val tags = filters.filterIsInstance<CategoryFilter>().firstOrNull()?.selectedNames?.takeIf { it.isNotEmpty() }
        val rawResult = executeWithAuthRefresh(
            execute = { current ->
                client.post(
                    "$configuredApiUrl/v2/content/search",
                    apiHeaders(current),
                    Fetch.NONE,
                    SearchRequestDto(current, query.trim(), page - 1, tags, contentType = "manga").toJsonRequestBody(),
                    ensureSuccess = false,
                )
            },
            parser = { response -> response.parseAs<SearchResponseDto>().result },
        )
        val filtered = rawResult.filter { it.type == "manga" }
        return MangasPage(filtered.map(SearchMangaDto::toSManga), rawResult.size >= CatalogPager.SEARCH_PAGE_SIZE)
    }
    override suspend fun getMangaByUrl(url: okhttp3.HttpUrl): SManga? = url.pathSegments.takeIf { it.size == 3 && it[0] == "v2" && it[1] == "manga" }?.getOrNull(2)?.toLongOrNull()?.let { id -> getMangaUpdate(SManga.create().apply { this.url = mangaUrl(id) }, emptyList(), true, false).manga() }
    override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean): SMangaUpdate {
        if (manga.url == LOGIN_REQUIRED_URL) return SMangaUpdate(manga, emptyList())
        val id = manga.url.substringAfterLast('/').toLongOrNull() ?: error("ID de mangá Tomato inválido")
        val details = executeWithAuthRefresh(
            execute = { current ->
                client.post(
                    "$configuredApiUrl/manga/query/",
                    apiHeaders(current),
                    Fetch.NONE,
                    MangaIdRequestDto(id, current).toJsonRequestBody(),
                    ensureSuccess = false,
                )
            },
            parser = { response -> response.parseAs<MangaDetailsResponseDto>().details },
        )
        val updated = manga.apply {
            if (fetchDetails) {
                title = details.name
                thumbnailUrl = details.cover
                description = details.description
                genres = listOfNotNull(details.genre).flatMap { it.split(",") }.map { it.trim() }.filter { it.isNotEmpty() }
                author = details.author
                status = details.status.toStatus()
                initialized = true
            }
        }
        val result = if (fetchChapters) {
            fetchAllChapters(id)
        } else {
            chapters
        }
        return SMangaUpdate(updated, result)
    }

    private suspend fun fetchAllChapters(mangaId: Long): List<SChapter> {
        val chaptersById = linkedMapOf<Long, ChapterDto>()
        var offset = 0
        while (offset < MAX_CHAPTER_OFFSET) {
            val url = "$configuredApiUrl/v3/mangas/$mangaId/chapters?order=desc&limit=$CHAPTER_PAGE_LIMIT&offset=$offset"
            val page = executeWithAuthRefresh(
                execute = { current -> client.get(url, headers.withMangaNativeHeaders(current), Fetch.NONE, ensureSuccess = false) },
                parser = { response -> response.parseAs<ChaptersResponseDto>() },
            )
            val items = page.resolvedChapters
            if (items.isEmpty()) break
            items.forEach { chaptersById.putIfAbsent(it.id, it) }
            val hasMore = page.pagination?.hasMore == true
            val total = page.pagination?.total
            if (!hasMore || items.size < CHAPTER_PAGE_LIMIT || (total != null && chaptersById.size >= total)) {
                break
            }
            offset += CHAPTER_PAGE_LIMIT
        }
        return chaptersById.values.map(ChapterDto::toSChapter)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> = executeWithAuthRefresh(
        execute = { current ->
            client.get(
                "$configuredApiUrl/manga/pages/query/${chapter.url.substringAfterLast('/')}",
                headers.withMangaNativeHeaders(current),
                Fetch.NONE,
                ensureSuccess = false,
            )
        },
        parser = { response -> response.parseAs<PagesResponseDto>().data.mapIndexed { i, item -> Page(i, imageUrl = item.pageUrl) } },
    )
    override fun getImageRequest(page: Page): Request = Request.Builder()
        .url(page.imageUrl!!)
        .header("Accept", "image/webp,image/png,image/jpeg,*/*;q=0.8")
        .build()
    override val supportsFilterFetching = true
    override suspend fun fetchFilterData(): JsonElement = executeWithAuthRefresh(
        execute = { current ->
            client.get(
                "$configuredApiUrl/v2/content/categories",
                apiHeaders(current),
                Fetch.NONE,
                ensureSuccess = false,
            )
        },
        parser = { response -> response.parseAs<CategoriesResponseDto>().categories.map(CategoryDto::name).toJsonElement() },
    )
    override fun getFilterList(data: JsonElement?) = getFilters(data)
    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        preferencesReady
        val context = screen.context
        val status = createPreference(context).apply {
            key = PREF_ACCOUNT_STATUS
            title = "Status da Conta"
            summary = if (userToken != null) "Conectado como: ${userName ?: "Usuário"}" else "Não conectado — use a ação de login abaixo"
            setEnabled(false)
        }.also(screen::addPreference)
        EditTextPreference(context).apply {
            key = PREF_TOKEN
            title = "Token de Autenticação (Manual)"
            summary = "Toque para colar um token Bearer diretamente"
            setOnPreferenceChangeListener { _, value ->
                val token = (value as? String)?.trim()?.removePrefix("Bearer ")?.takeIf(String::isNotEmpty)
                validatedToken = null
                if (token != null) {
                    preferences.edit().putString(PREF_TOKEN, token).remove(PREF_REFRESH_TOKEN).remove(PREF_SESSION_ID).remove(PREF_TOKEN_EXPIRES_AT).remove(PREF_SESSION_VERSION).apply()
                    validateSavedSession(context, status)
                } else {
                    clearSession()
                }
                false
            }
        }.also(screen::addPreference)
        if (userToken != null && preferences.getString(PREF_SESSION_VERSION, null) != SESSION_V3) validateSavedSession(context, status)
        ListPreference(context).apply {
            key = PREF_AUTH_ACTION
            title = "Ação"
            summary = "Toque para escolher uma ação"
            entries = arrayOf("<Selecione uma Ação>", "Fazer Login", "Registrar nova Conta", "Sair da conta")
            entryValues = arrayOf("none", "login", "register", "logout")
            setDefaultValue("none")
            setOnPreferenceChangeListener { _, value ->
                when (value as? String) {
                    "login" -> Auth.showLoginInputDialog(context) { email, pass -> prepareAuthentication(context) { captcha -> if (captcha) Auth.showCaptchaDialog(context, handler) { performLogin(email, pass, it, context, status) } else performLogin(email, pass, "", context, status) } }
                    "register" -> Auth.showRegisterInputDialog(context) { username, email, pass -> prepareAuthentication(context) { captcha -> if (captcha) Auth.showCaptchaDialog(context, handler) { performRegister(username, email, pass, it, context, status) } else performRegister(username, email, pass, "", context, status) } }
                    "logout" -> {
                        clearSession()
                        status.summary = "Não conectado — use a ação de login abaixo"
                        Toast.makeText(context, "Desconectado com sucesso", Toast.LENGTH_SHORT).show()
                    }
                }
                false
            }
        }.also(screen::addPreference)
    }
    override fun getMangaUrl(manga: SManga) = "$baseUrl${manga.url}"
    override fun getChapterUrl(chapter: SChapter) = "$configuredApiUrl/manga/pages/query/${chapter.url.substringAfterLast('/')}"
    private suspend fun catalog(page: Int, type: Int, pager: CatalogPager<SearchMangaDto>): MangasPage {
        if (userToken == null) return loginRequiredPage()
        if (page <= 1) {
            val section = executeWithAuthRefresh(
                execute = { current -> client.get("$configuredApiUrl/v2/manga/feed", apiHeaders(current), Fetch.NONE, ensureSuccess = false) },
                parser = { response ->
                    response.parseAs<FeedResponseDto>().data.firstOrNull { it.type == type }
                        ?: error("Seção manga não encontrada")
                },
            )
            val seeded = pager.reset(
                section.data.map { SearchMangaDto(id = it.id, name = it.name, type = "manga", image = it.thumbnail) },
            )
            if (seeded.isNotEmpty()) {
                prefetchCatalog(pager)
                return MangasPage(seeded.map(SearchMangaDto::toSManga), pager.hasBufferedItems())
            }
        }
        prefetchCatalog(pager)
        val slice = pager.takeSlice()
        if (slice.isEmpty()) return MangasPage(emptyList(), false)
        if (!pager.hasBufferedItems()) {
            prefetchCatalog(pager)
        }
        return MangasPage(slice.map(SearchMangaDto::toSManga), pager.hasBufferedItems())
    }

    private suspend fun prefetchCatalog(pager: CatalogPager<SearchMangaDto>) {
        var attempts = 0
        while (pager.needsMoreBuffer() && attempts < MAX_PREFETCH_ATTEMPTS) {
            attempts++
            val cursor = pager.cursor()
            val tag = cursor.tag
            if (cursor.exhausted || tag == null) break
            val rawResult = try {
                executeWithAuthRefresh(
                    execute = { current ->
                        client.post(
                            "$configuredApiUrl/v2/content/search",
                            apiHeaders(current),
                            Fetch.NONE,
                            SearchRequestDto(current, "", cursor.apiPage, listOf(tag), contentType = "manga").toJsonRequestBody(),
                            ensureSuccess = false,
                        )
                    },
                    parser = { response -> response.parseAs<SearchResponseDto>().result },
                )
            } catch (e: IOException) {
                if (e.message == SESSION_EXPIRED_MESSAGE) throw e
                pager.skipTag(cursor.generation, cursor.tagIndex)
                break
            }
            val mangaItems = rawResult.filter { it.type == "manga" }
            pager.appendApiPage(
                expectedGeneration = cursor.generation,
                expectedTagIndex = cursor.tagIndex,
                apiPage = cursor.apiPage,
                rawIds = rawResult.map { it.id },
                filteredItems = mangaItems,
            )
        }
    }
    private fun mangaUrl(id: Long) = "/v2/manga/$id"
    private fun loginRequiredPage() = MangasPage(
        listOf(
            SManga.create().apply {
                url = LOGIN_REQUIRED_URL
                title = "🔐 Login necessário"
                description = "Entre na sua conta Tomato pelas configurações da extensão para acessar o catálogo."
            },
        ),
        false,
    )
    private fun createPreference(context: Context): Preference = runCatching {
        Preference::class.java.getConstructor(Context::class.java).newInstance(context)
    }.getOrElse { Preference() }
    private companion object {
        const val COMPATIBLE_APP_VERSION = "1.6.5"
        const val CATALOG_PAGE_SIZE = 20
        const val MAX_PREFETCH_ATTEMPTS = 4
        val POPULAR_CATALOG_TAGS = listOf(
            "Ação",
            "Shounen",
            "Aventura",
            "Fantasia",
            "Comédia",
            "Drama",
            "Romance",
            "Seinen",
            "Sobrenatural",
            "Sci-Fi",
            "Slice Of Life",
            "Escolar",
            "Mistério",
            "Horror",
        )
        val LATEST_CATALOG_TAGS = listOf(
            "Fantasia",
            "Romance",
            "Ação",
            "Comédia",
            "Drama",
            "Aventura",
            "Seinen",
            "Shounen",
            "Sobrenatural",
            "Sci-Fi",
            "Slice Of Life",
            "Escolar",
            "Mistério",
            "Horror",
        )
        const val CHAPTER_PAGE_LIMIT = 100
        const val MAX_CHAPTER_OFFSET = 10_000
        const val SESSION_V3 = "v3"
        const val PREF_SESSION_VERSION = "pref_session_version"
        const val PREF_TOKEN = "pref_user_token"
        const val PREF_REFRESH_TOKEN = "pref_refresh_token"
        const val PREF_SESSION_ID = "pref_session_id"
        const val PREF_TOKEN_EXPIRES_AT = "pref_token_expires_at_ms"
        const val PREF_USER_NAME = "pref_user_name"
        const val PREF_ACCOUNT_STATUS = "pref_account_status"
        const val PREF_AUTH_ACTION = "pref_auth_action"
        const val LEGACY_TOKEN = "tomato_official_session_token_v1"
        const val SAVED_EMAIL = "pref_saved_email"
        const val SAVED_PASSWORD = "pref_saved_password"
        const val SAVED_USERNAME = "pref_saved_username"
        const val LOGIN_REQUIRED_URL = "/login-required"
    }
}
private fun String?.toStatus() = when (this?.lowercase()) {
    "ongoing" -> SManga.Status.ONGOING
    "completed" -> SManga.Status.COMPLETED
    "hiatus" -> SManga.Status.ON_HIATUS
    "cancelled" -> SManga.Status.CANCELLED
    else -> SManga.Status.UNKNOWN
}
