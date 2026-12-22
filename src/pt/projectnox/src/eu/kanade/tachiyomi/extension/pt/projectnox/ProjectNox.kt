package eu.kanade.tachiyomi.extension.pt.projectnox

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.DEFAULT_CACHE_CONTROL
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
import keiyoushi.utils.toJsonRequestBody
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import okhttp3.CacheControl
import okhttp3.Dispatcher
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.lang.ref.WeakReference
import java.text.NumberFormat
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import java.time.Instant as JavaInstant

@Source
abstract class ProjectNox :
    KeiSource(),
    ConfigurableSource {

    override val supportsFilterFetching: Boolean = true
    override val imageFetch: Fetch = Fetch.IMAGE

    private val preferences by getPreferencesLazy()
    private val vault by lazy { ProjectNoxVault(id) }
    private val baseHost: String? by lazy { baseUrl.toHttpUrlOrNull()?.host }
    private val refreshLock = Any()
    private val releasesCursors = ConcurrentHashMap<String, Pair<String?, String?>>()
    private val feedPageSignatures = ConcurrentHashMap<String, FeedState>()

    private val numberFormat = NumberFormat.getIntegerInstance(Locale.forLanguageTag("pt-BR"))

    private val authUi by lazy {
        ProjectNoxAuthUi(
            baseUrl = baseUrl,
            loadSession = { loadEffectiveSession() },
            loginWithCredentials = { identifier, password, totp ->
                loginWithCredentials(identifier, password, totp)
            },
            requestPasswordRecovery = { identifier -> requestPasswordRecovery(identifier) },
            refreshProfile = { syncAuthenticatedProfile() },
            fetchRanking = { loadSeasonRanking() },
            fetchImageBytes = { url -> downloadBinaryAsset(url) },
            logout = { revokeAndClearSession() },
            onAuthStateChanged = { refreshPreferenceSummaries() },
        )
    }

    private var accountPrefRef: WeakReference<Preference>? = null
    private var secondaryAuthPrefRef: WeakReference<Preference>? = null
    private var xpPrefRef: WeakReference<Preference>? = null
    private var adultSwitchPrefRef: WeakReference<SwitchPreferenceCompat>? = null
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    @Volatile
    private var lastObservedHostEpoch: Long = -1L

    @Volatile
    private var lastObservedCatalogMode: String = ""

    @Volatile
    private var prefsListenerRegistered: Boolean = false

    private val hostPrefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == PREF_ADULT_ENABLED || key == LEGACY_PREF_CATALOG_MODE) {
            migrateLegacyAdultModeIfNeeded()
            clearFeedCaches()
            refreshPreferenceSummaries()
        } else if (key != null && key.startsWith("pref_nox_host_")) {
            syncHostEpochIfChanged()
            refreshPreferenceSummaries()
        }
    }

    // Keep global headers neutral so KeiSource image requests send proper browser Accept image headers.
    override fun Headers.Builder.configureHeaders(): Headers.Builder = this

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = apply {
        dispatcher(
            Dispatcher().apply {
                maxRequests = 48
                maxRequestsPerHost = 12
            },
        )
        connectTimeout(12, TimeUnit.SECONDS)
        readTimeout(20, TimeUnit.SECONDS)
        writeTimeout(15, TimeUnit.SECONDS)
        // Route-isolated rate limits prevent cover/page downloads from stalling metadata API calls.
        rateLimit(10, 1.seconds) { it.encodedPath.startsWith("/api/") }
        rateLimit(25, 1.seconds) { isMediaPath(it.encodedPath) }
        rateLimit(10, 1.seconds)
        addInterceptor(Interceptor { chain -> interceptWithAuth(chain) })
    }

    override fun getHomeUrl(): String = baseUrl

    override fun getMangaUrl(manga: SManga): String = if (manga.url.startsWith("http")) {
        manga.url
    } else {
        "$baseUrl${manga.url}"
    }

    override fun getChapterUrl(chapter: SChapter): String {
        val parts = chapter.url.split("|")
        val chapterId = parts.firstOrNull().orEmpty()
        val slug = parts.getOrNull(1).orEmpty()
        return when {
            slug.isNotBlank() -> "$baseUrl/obra/$slug"
            chapterId.isNotBlank() -> "$baseUrl/ler/$chapterId"
            else -> baseUrl
        }
    }

    override suspend fun getPopularMangaList(page: Int): MangasPage {
        ensureAuthenticatedSession()
        val mode = resolveEffectiveCatalogMode()
        return fetchCatalogPage(
            page = page,
            query = "",
            sort = "views",
            kind = "",
            status = "",
            mode = mode,
            tags = emptyList(),
            feedKey = "popular:$mode",
        )
    }

    override suspend fun getLatestMangaList(page: Int): MangasPage {
        ensureAuthenticatedSession()
        val mode = resolveEffectiveCatalogMode()
        if (mode == "ALL") {
            return fetchCatalogPage(
                page = page,
                query = "",
                sort = "recentes",
                kind = "",
                status = "",
                mode = "ALL",
                tags = emptyList(),
                feedKey = "latest:ALL",
            )
        }

        val releaseMode = "NORMAL"
        val feedKey = "releases:$releaseMode"
        if (page <= 1) {
            releasesCursors.keys.filter { it.startsWith("${releaseMode}_") }.forEach { releasesCursors.remove(it) }
        }

        val urlBuilder = "$baseUrl/api/mihon/v1/releases".toHttpUrl().newBuilder()
            .addQueryParameter("limit", PAGE_SIZE.toString())
            .addQueryParameter("mode", releaseMode)

        if (page > 1) {
            val cursor = releasesCursors["${releaseMode}_$page"] ?: return MangasPage(emptyList(), false)
            cursor.first?.let { urlBuilder.addQueryParameter("cursor_time", it) }
            cursor.second?.let { urlBuilder.addQueryParameter("cursor_id", it) }
        }

        val res = client.get(urlBuilder.build(), Fetch.XHR, cacheControl = CacheControl.FORCE_NETWORK, ensureSuccess = false)
        if (!res.isSuccessful) {
            val code = res.code
            val bodyHint = runCatching { res.body.string() }.getOrDefault("")
            res.close()
            if (code == 401 && isHostV2Active()) {
                requestHostLogoutOnce()
            }
            val adultDenied = shouldReportAdultRestriction(
                code = code,
                hasValidToken = hasConnectedSession(),
                bodyHint = bodyHint,
            )
            throw IOException(classifyErrorMessage(code, requiresAdult = adultDenied, action = "carregar lançamentos"))
        }

        val dto = res.parseAs<NoxReleasesV1ResponseDto>()
        if (dto.hasMore && dto.nextCursorTime != null && dto.nextCursorId != null) {
            releasesCursors["${releaseMode}_${page + 1}"] = dto.nextCursorTime to dto.nextCursorId
        }
        val mangas = dto.works.distinctBy { it.slug }.map { it.toSManga(baseUrl) }
        return applyAntiLoop(feedKey, page, MangasPage(mangas, dto.hasMore && mangas.isNotEmpty()))
    }

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        ensureAuthenticatedSession()
        val sortValue = filters.firstInstanceOrNull<SortFilter>()?.selectedValue ?: "views"
        val kindValue = filters.firstInstanceOrNull<KindFilter>()?.selectedValue ?: ""
        val statusValue = filters.firstInstanceOrNull<StatusFilter>()?.selectedValue ?: ""
        val selectedTags = filters.filterIsInstance<GenreGroupFilter>()
            .flatMap { group -> group.state.filter { it.state }.map { it.slug } }
            .distinct()

        val apiSort = when {
            sortValue == "views" && query.isNotBlank() -> "relevancia"
            sortValue == "recent" -> "recentes"
            sortValue == "newest" -> "first_published"
            sortValue == "title" -> "titulo"
            sortValue == "rating" -> "views"
            else -> sortValue
        }

        val cleanQuery = query.trim()
        val mode = resolveEffectiveCatalogMode()
        val feedKey = "search:$mode:$apiSort:$kindValue:$statusValue:${selectedTags.joinToString(",")}:${cleanQuery.lowercase()}"
        return fetchCatalogPage(
            page = page,
            query = cleanQuery,
            sort = apiSort,
            kind = kindValue,
            status = statusValue,
            mode = mode,
            tags = selectedTags,
            feedKey = feedKey,
        )
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        val segments = url.pathSegments.filter { it.isNotBlank() }
        val obraIndex = segments.indexOf("obra")
        val slug = when {
            obraIndex >= 0 && obraIndex + 1 < segments.size -> segments[obraIndex + 1]
            segments.isNotEmpty() -> segments.last()
            else -> return null
        }
        val stub = SManga(url = "/obra/$slug", title = "")
        val updated = getMangaUpdate(stub, emptyList(), fetchDetails = true, fetchChapters = false)
        return updated.manga()
    }

    override suspend fun fetchFilterData(): JsonElement {
        if (!hasConnectedSession()) return JsonNull
        val mode = resolveEffectiveCatalogMode()
        val url = "$baseUrl/api/mihon/v1/tags".toHttpUrl().newBuilder()
            .addQueryParameter("mode", mode)
            .build()
        val res = client.get(url, Fetch.XHR, cacheControl = CacheControl.FORCE_NETWORK, ensureSuccess = false)
        if (res.isSuccessful) {
            return res.parseAs<JsonElement>()
        }
        res.close()
        return JsonNull
    }

    override fun getFilterList(data: JsonElement?): FilterList {
        val tags = runCatching {
            data?.takeIf { it != JsonNull }?.parseAs<NoxTagsResponseDto>()?.tags
        }.getOrNull().orEmpty()

        return ProjectNoxFilters.buildFilterList(tags)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        ensureAuthenticatedSession()
        val slug = extractWorkSlug(manga.url)
        val res = client.get(
            "$baseUrl/api/mihon/v1/work/$slug",
            Fetch.XHR,
            cacheControl = DEFAULT_CACHE_CONTROL,
            ensureSuccess = false,
        )

        if (!res.isSuccessful) {
            val code = res.code
            val bodyHint = runCatching { res.body.string() }.getOrDefault("")
            res.close()
            if (code == 401 && isHostV2Active()) {
                requestHostLogoutOnce()
            }
            val adultDenied = shouldReportAdultRestriction(
                code = code,
                hasValidToken = hasConnectedSession(),
                bodyHint = bodyHint,
            )
            throw IOException(classifyErrorMessage(code, requiresAdult = adultDenied, action = "carregar os detalhes da obra"))
        }

        val detail = res.parseAs<NoxWorkDetailResponseDto>()
        val updatedManga = if (fetchDetails) detail.toSManga(baseUrl) else manga
        val mappedChapters = if (fetchChapters) {
            detail.chapters.distinctBy { it.id }.map { it.toSChapter(detail.slug.ifBlank { slug }) }
        } else {
            chapters
        }
        return SMangaUpdate(updatedManga, mappedChapters)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        ensureAuthenticatedSession()
        val chapterId = chapter.url.substringBefore("|").trim()
        if (chapterId.isBlank()) {
            throw IOException("Identificador do capítulo inválido.")
        }

        val res = client.get(
            "$baseUrl/api/mihon/v1/chapter/$chapterId/pages",
            Fetch.XHR,
            cacheControl = DEFAULT_CACHE_CONTROL,
            ensureSuccess = false,
        )

        if (!res.isSuccessful) {
            val code = res.code
            val bodyHint = runCatching { res.body.string() }.getOrDefault("")
            res.close()
            if (code == 401 && isHostV2Active()) {
                requestHostLogoutOnce()
            }
            val adultDenied = shouldReportAdultRestriction(
                code = code,
                hasValidToken = hasConnectedSession(),
                bodyHint = bodyHint,
            )
            throw IOException(classifyErrorMessage(code, requiresAdult = adultDenied, action = "carregar páginas do capítulo"))
        }

        val dto = res.parseAs<NoxChapterPagesResponseDto>()
        val ordered = dto.pages.sortedWith(compareBy<NoxPageDto> { it.position }.thenBy { it.index })
        val pages = ordered.mapIndexedNotNull { idx, page ->
            val resolvedUrl = resolveNoxImageUrl(baseUrl, page.url, page.mediaId) ?: return@mapIndexedNotNull null
            Page(idx, imageUrl = resolvedUrl)
        }
        if (pages.isEmpty()) {
            throw IOException("Nenhuma página válida encontrada neste capítulo.")
        }
        return pages
    }

    private fun applyPreferenceMetadata(
        pref: Preference,
        persistent: Boolean,
    ) {
        val cls = Preference::class.java
        // Do NOT call setOrder() here: leaving order as DEFAULT_ORDER lets PreferenceGroup.addPreference()
        // advance mCurrentOrder sequentially (0..9), so host-appended preferences (e.g. Solverr) stay at the bottom.
        runCatching { cls.getMethod("setPersistent", Boolean::class.javaPrimitiveType).invoke(pref, persistent) }
        runCatching { cls.getMethod("setIconSpaceReserved", Boolean::class.javaPrimitiveType).invoke(pref, false) }
        runCatching { cls.getMethod("setSingleLineTitle", Boolean::class.javaPrimitiveType).invoke(pref, false) }
    }

    private fun createPreference(
        context: android.content.Context,
        prefKey: String,
        persistent: Boolean = false,
    ): Preference = runCatching {
        Preference::class.java.getConstructor(android.content.Context::class.java).newInstance(context)
    }.getOrElse { Preference() }.apply {
        key = prefKey
        applyPreferenceMetadata(this, persistent)
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        ensurePrefsListenerRegistered()
        syncHostEpochIfChanged()
        val context = screen.context

        val primaryAccountPref = createPreference(context, PREF_UI_ACCOUNT_PRIMARY).apply {
            setOnPreferenceClickListener { _ ->
                if (hasConnectedSession()) {
                    authUi.showProfileDialog(context)
                } else {
                    authUi.showDirectLoginDialog(context)
                }
                true
            }
        }
        accountPrefRef = WeakReference(primaryAccountPref)
        screen.addPreference(primaryAccountPref)

        val rankingPref = createPreference(context, PREF_UI_RANKING).apply {
            title = "Ranking oficial da temporada"
            summary = "Ver Top leitores e sua posição atual"
            setOnPreferenceClickListener { _ ->
                authUi.showRankingDialog(context)
                true
            }
        }
        screen.addPreference(rankingPref)

        val secondaryAccountPref = createPreference(context, PREF_UI_ACCOUNT_SECONDARY).apply {
            setOnPreferenceClickListener { _ ->
                if (hasConnectedSession()) {
                    authUi.showLogoutConfirmDialog(context)
                } else {
                    authUi.showRecoverPasswordDialog(context)
                }
                true
            }
        }
        secondaryAuthPrefRef = WeakReference(secondaryAccountPref)
        screen.addPreference(secondaryAccountPref)

        migrateLegacyAdultModeIfNeeded()

        val adultSwitchPref = SwitchPreferenceCompat(context).apply {
            key = PREF_ADULT_ENABLED
            applyPreferenceMetadata(this, persistent = true)
            title = "Exibir conteúdo adulto (+18)"
            summary = "Desativado por padrão (exibe apenas obras normais). Ao ativar, exibe obras normais e adultas (+18) juntas. Requer conta Project Schicksal elegível."
            setDefaultValue(false)
        }

        adultSwitchPref.setOnPreferenceChangeListener { _, newValue ->
            val enable = newValue == true
            if (enable && !hasConnectedSession()) {
                Toast.makeText(
                    context,
                    "Entre na sua conta Project Schicksal para habilitar o conteúdo +18.",
                    Toast.LENGTH_SHORT,
                ).show()
                return@setOnPreferenceChangeListener false
            }
            if (enable && !isAdultAccountEligible()) {
                Toast.makeText(
                    context,
                    "Conteúdo +18 bloqueado para contas menores de 18 anos.",
                    Toast.LENGTH_SHORT,
                ).show()
                return@setOnPreferenceChangeListener false
            }
            clearFeedCaches()
            true
        }

        screen.addPreference(adultSwitchPref)
        adultSwitchPrefRef = WeakReference(adultSwitchPref)

        SwitchPreferenceCompat(context).apply {
            key = PREF_SYNC_PROGRESS
            applyPreferenceMetadata(this, persistent = true)
            title = "Sincronizar histórico e progresso"
            summary = "Sincroniza leitura bidirecional (marcar capítulos em lote gera 0 XP)"
            setDefaultValue(true)
        }.also { screen.addPreference(it) }

        val xpPref = createPreference(context, PREF_UI_XP).apply {
            title = "Sistema oficial de XP"
            setOnPreferenceClickListener { _ ->
                val state = resolveXpState()
                authUi.showXpPolicyDialog(context, state.first, state.second, state.third)
                true
            }
        }
        xpPrefRef = WeakReference(xpPref)
        screen.addPreference(xpPref)

        refreshPreferenceSummariesNow()

        addLinkPreference(screen, PREF_UI_SITE, "Site oficial", baseUrl, baseUrl)
        addLinkPreference(screen, PREF_UI_PRIVACY, "Política de privacidade", "$baseUrl/privacidade", "$baseUrl/privacidade")

        createPreference(context, PREF_UI_ABOUT).apply {
            title = "Sobre a extensão"
            summary = "Project Schicksal (pt-BR) · Login obrigatório + Segurança Keystore"
        }.also { screen.addPreference(it) }
    }

    private fun refreshPreferenceSummaries() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            refreshPreferenceSummariesNow()
        } else {
            mainHandler.post { refreshPreferenceSummariesNow() }
        }
    }

    private fun refreshPreferenceSummariesNow() {
        syncHostEpochIfChanged()
        val effective = loadEffectiveSession()
        val accountPref = accountPrefRef?.get()
        val secondaryPref = secondaryAuthPrefRef?.get()
        val xpPref = xpPrefRef?.get()
        val adultSwitch = adultSwitchPrefRef?.get()

        fun setIfChanged(pref: Preference?, newTitle: String, newSummary: String) {
            if (pref == null) return
            if (pref.title?.toString() != newTitle) pref.title = newTitle
            if (pref.summary?.toString() != newSummary) pref.summary = newSummary
        }

        if (effective != null) {
            val formattedXp = numberFormat.format(effective.seasonXp.coerceAtLeast(effective.xp))
            val rankText = if (effective.rankPosition > 0) " · #${effective.rankPosition}" else ""
            setIfChanged(
                accountPref,
                effective.displayName.ifBlank { effective.username },
                "Nível ${effective.level} · $formattedXp XP$rankText · Toque para ver perfil",
            )
            setIfChanged(
                secondaryPref,
                "Sair da conta",
                if (effective.username.isNotBlank()) {
                    "@${effective.username} · Toque para desconectar imediatamente"
                } else {
                    "Toque para desconectar imediatamente"
                },
            )
        } else {
            setIfChanged(
                accountPref,
                "Entrar na minha conta Project Schicksal",
                "Login obrigatório · Toque para entrar com e-mail ou @usuário e senha",
            )
            setIfChanged(
                secondaryPref,
                "Esqueci minha senha",
                "Recupere o acesso à sua conta Project Schicksal por e-mail",
            )
        }

        val adultEnabled = isAdultSettingEnabled() && isAdultAccountEligible()
        if (adultSwitch != null && adultSwitch.isChecked != adultEnabled) {
            adultSwitch.isChecked = adultEnabled
        }

        val xpState = resolveXpState()
        val xpSummary = formatXpPreferenceSummary(hasSession = xpState.first, xpEligible = xpState.second)
        if (xpPref != null && xpPref.summary?.toString() != xpSummary) {
            xpPref.summary = xpSummary
        }
    }

    private fun resolveXpState(): Triple<Boolean, Boolean, String> {
        val effective = loadEffectiveSession()
        if (effective != null) {
            return Triple(true, effective.xpEligible, effective.xpReason)
        }
        return Triple(false, false, "")
    }

    private fun loadEffectiveSession(): NoxStoredSession? {
        syncHostEpochIfChanged()
        if (isHostV2Active()) {
            val username = preferences.getString(PREF_NOX_HOST_USERNAME, "").orEmpty()
            val displayName = preferences.getString(PREF_NOX_HOST_DISPLAY_NAME, "").orEmpty()
            val ageStatus = preferences.getString(PREF_NOX_HOST_AGE_STATUS, "UNKNOWN").orEmpty()
            val xpEligible = preferences.getBoolean(PREF_NOX_HOST_XP_ELIGIBLE, false)
            val xpReason = preferences.getString(PREF_NOX_HOST_XP_REASON, "").orEmpty()
            val seasonXp = preferences.getLong(PREF_NOX_HOST_SEASON_XP, 0L)
            return NoxStoredSession(
                accessToken = "",
                authMode = AUTH_MODE_HOST_V2,
                userId = preferences.getString(PREF_NOX_HOST_USER_ID, "").orEmpty(),
                username = username,
                displayName = displayName.ifBlank { username.ifBlank { "Conta Project Schicksal" } },
                avatarUrl = preferences.getString(PREF_NOX_HOST_AVATAR_URL, "").orEmpty(),
                avatarCropX = preferences.getFloat(PREF_NOX_HOST_AVATAR_CROP_X, 50f),
                avatarCropY = preferences.getFloat(PREF_NOX_HOST_AVATAR_CROP_Y, 50f),
                avatarCropZoom = preferences.getFloat(PREF_NOX_HOST_AVATAR_CROP_ZOOM, 1f),
                bannerUrl = preferences.getString(PREF_NOX_HOST_BANNER_URL, "").orEmpty(),
                bannerCropX = preferences.getFloat(PREF_NOX_HOST_BANNER_CROP_X, 50f),
                bannerCropY = preferences.getFloat(PREF_NOX_HOST_BANNER_CROP_Y, 50f),
                bannerCropZoom = preferences.getFloat(PREF_NOX_HOST_BANNER_CROP_ZOOM, 1f),
                frameName = preferences.getString(PREF_NOX_HOST_FRAME_NAME, "").orEmpty(),
                frameCss = preferences.getString(PREF_NOX_HOST_FRAME_COLOR, "").orEmpty(),
                titleName = preferences.getString(PREF_NOX_HOST_EQUIPPED_TITLE, "").orEmpty(),
                level = preferences.getInt(PREF_NOX_HOST_LEVEL, 1),
                xp = seasonXp,
                seasonXp = seasonXp,
                progressPercent = preferences.getInt(PREF_NOX_HOST_PROGRESS_PERCENT, 0),
                rankPosition = preferences.getInt(PREF_NOX_HOST_RANK, 0),
                unlockedAchievements = preferences.getInt(PREF_NOX_HOST_UNLOCKED_ACH, 0),
                totalAchievements = preferences.getInt(PREF_NOX_HOST_TOTAL_ACH, 0),
                ageStatus = ageStatus,
                adultEligible = !ageStatus.trim().equals("MINOR", ignoreCase = true),
                xpEligible = xpEligible,
                xpReason = xpReason,
            )
        }
        return vault.loadSession()?.takeIf { it.accessToken.isNotBlank() }
    }

    private fun addLinkPreference(
        screen: PreferenceScreen,
        prefKey: String,
        title: String,
        summary: String,
        targetUrl: String,
    ) {
        val context = screen.context
        createPreference(context, prefKey).apply {
            this.title = title
            this.summary = summary
            setOnPreferenceClickListener { _ ->
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)))
                }
                true
            }
        }.also { screen.addPreference(it) }
    }

    private suspend fun fetchCatalogPage(
        page: Int,
        query: String,
        sort: String,
        kind: String,
        status: String,
        mode: String,
        tags: List<String>,
        feedKey: String,
    ): MangasPage {
        val urlBuilder = "$baseUrl/api/mihon/v1/catalog".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.coerceAtLeast(1).toString())
            .addQueryParameter("limit", PAGE_SIZE.toString())
            .addQueryParameter("sort", sort)
            .addQueryParameter("mode", mode)
            .addQueryParameter("compact", "1")

        if (query.isNotEmpty()) urlBuilder.addQueryParameter("query", query)
        if (kind.isNotEmpty()) urlBuilder.addQueryParameter("kind", kind)
        if (status.isNotEmpty()) urlBuilder.addQueryParameter("status", status)
        if (tags.isNotEmpty()) urlBuilder.addQueryParameter("tag", tags.first())

        val res = client.get(urlBuilder.build(), Fetch.XHR, cacheControl = CacheControl.FORCE_NETWORK, ensureSuccess = false)
        if (!res.isSuccessful) {
            val code = res.code
            val bodyHint = runCatching { res.body.string() }.getOrDefault("")
            res.close()
            if (code == 401 && isHostV2Active()) {
                requestHostLogoutOnce()
            }
            val adultDenied = shouldReportAdultRestriction(
                code = code,
                hasValidToken = hasConnectedSession(),
                bodyHint = bodyHint,
            )
            throw IOException(classifyErrorMessage(code, requiresAdult = adultDenied, action = "carregar catálogo"))
        }

        val dto = res.parseAs<NoxCatalogV1ResponseDto>()
        val mangas = dto.works.map { it.toSManga(baseUrl) }
        return applyAntiLoop(feedKey, page, MangasPage(mangas, dto.hasMore && mangas.isNotEmpty()))
    }

    private fun applyAntiLoop(feedKey: String, page: Int, parsed: MangasPage): MangasPage {
        val signature = parsed.mangas.map { it.url }.toSet()
        if (page <= 1) {
            feedPageSignatures[feedKey] = FeedState(firstPage = signature, previousPage = signature, lastPage = 1)
            return if (signature.isEmpty()) MangasPage(emptyList(), false) else parsed
        }
        val state = feedPageSignatures[feedKey]
        if (shouldStopPagination(signature, page, state)) {
            return MangasPage(emptyList(), false)
        }
        feedPageSignatures[feedKey] = FeedState(
            firstPage = state?.firstPage ?: signature,
            previousPage = signature,
            lastPage = page,
        )
        return parsed
    }

    private fun clearFeedCaches() {
        releasesCursors.clear()
        feedPageSignatures.clear()
    }

    private fun ensurePrefsListenerRegistered() {
        if (!prefsListenerRegistered) {
            runCatching {
                preferences.registerOnSharedPreferenceChangeListener(hostPrefsListener)
                prefsListenerRegistered = true
            }
        }
    }

    private fun isHostV2Capable(): Boolean = isHostV2Capable(
        protocolVersion = preferences.getInt(PREF_NOX_HOST_PROTOCOL_VERSION, 0),
        hostBaseUrl = preferences.getString(PREF_NOX_HOST_BASE_URL, null),
        expectedBaseUrl = baseUrl,
    )

    private fun isHostV2Active(): Boolean = isHostV2Active(
        protocolVersion = preferences.getInt(PREF_NOX_HOST_PROTOCOL_VERSION, 0),
        hostBaseUrl = preferences.getString(PREF_NOX_HOST_BASE_URL, null),
        expectedBaseUrl = baseUrl,
        hostSessionActive = preferences.getBoolean(PREF_NOX_HOST_SESSION_ACTIVE, false),
    )

    private fun syncHostEpochIfChanged() {
        if (!isHostV2Capable()) return
        val epoch = preferences.getLong(PREF_NOX_HOST_SESSION_EPOCH, 0L)
        if (epoch != lastObservedHostEpoch) {
            lastObservedHostEpoch = epoch
            // Host session transitioned (login/logout/user switch): drop stale extension caches and token.
            vault.clearSession()
            clearFeedCaches()
        }
    }

    private fun requestHostLogoutOnce() {
        if (!isHostV2Active()) return
        val nextNonce = maxOf(
            preferences.getLong(PREF_NOX_HOST_LOGOUT_NONCE, 0L) + 1L,
            System.currentTimeMillis(),
        )
        preferences.edit()
            .putLong(PREF_NOX_HOST_LOGOUT_NONCE, nextNonce)
            .apply()
        clearFeedCaches()
    }

    private fun ensureAuthenticatedSession() {
        ensurePrefsListenerRegistered()
        syncHostEpochIfChanged()
        if (!hasConnectedSession()) {
            throw IOException(LOGIN_REQUIRED_MESSAGE)
        }
    }

    // Legacy 0.3.7 builds do NOT set pref_nox_host_protocol_version >= 2, so they NEVER deadlock.
    // Unified v2 host builds set protocol=2 + matching baseUrl and inject Bearer in NetworkHelper.
    private fun hasConnectedSession(): Boolean {
        syncHostEpochIfChanged()
        return isSessionConnected(
            extAccessToken = vault.getAccessToken(),
            hostProtocolVersion = preferences.getInt(PREF_NOX_HOST_PROTOCOL_VERSION, 0),
            hostBaseUrl = preferences.getString(PREF_NOX_HOST_BASE_URL, null),
            expectedBaseUrl = baseUrl,
            hostSessionActiveFlag = preferences.getBoolean(PREF_NOX_HOST_SESSION_ACTIVE, false),
        )
    }

    private fun isAdultAccountEligible(): Boolean {
        syncHostEpochIfChanged()
        return isAdultEligibleForSession(
            extSession = vault.loadSession()?.takeIf { it.accessToken.isNotBlank() },
            hostV2Active = isHostV2Active(),
            hostAgeStatus = preferences.getString(PREF_NOX_HOST_AGE_STATUS, "UNKNOWN"),
        )
    }

    private fun migrateLegacyAdultModeIfNeeded() {
        if (!preferences.contains(LEGACY_PREF_CATALOG_MODE)) return
        val legacyValue = preferences.getString(LEGACY_PREF_CATALOG_MODE, null)
        val migratedEnabled = resolveLegacyAdultToggle(
            currentEnabled = preferences.getBoolean(PREF_ADULT_ENABLED, false),
            legacyMode = legacyValue,
        )
        val effectiveEnabled = migratedEnabled && isAdultAccountEligible()
        preferences.edit()
            .putBoolean(PREF_ADULT_ENABLED, effectiveEnabled)
            .remove(LEGACY_PREF_CATALOG_MODE)
            .apply()
    }

    private fun isAdultSettingEnabled(): Boolean {
        migrateLegacyAdultModeIfNeeded()
        return preferences.getBoolean(PREF_ADULT_ENABLED, false)
    }

    private fun resolveEffectiveCatalogMode(): String {
        val resolved = resolveEffectiveCatalogMode(
            adultEnabled = isAdultSettingEnabled(),
            adultEligible = isAdultAccountEligible(),
        )
        if (resolved != lastObservedCatalogMode) {
            lastObservedCatalogMode = resolved
            clearFeedCaches()
        }
        return resolved
    }

    private fun extractWorkSlug(rawUrl: String): String {
        val cleaned = rawUrl.substringBefore("?").substringBefore("#").trimEnd('/')
        return if (cleaned.contains("/obra/")) {
            cleaned.substringAfter("/obra/").substringBefore("/")
        } else {
            cleaned.substringAfterLast("/")
        }
    }

    private suspend fun loginWithCredentials(
        identifier: String,
        password: String,
        totpCode: String?,
    ): ProjectNoxAuthUi.LoginResult {
        val rawModel = Build.MODEL?.trim().orEmpty()
        val deviceName = if (rawModel.isNotEmpty()) "Mihon ($rawModel)" else "Project Schicksal Ext"

        val res = runCatching {
            client.post(
                "$baseUrl/api/mihon/v1/auth/login",
                Fetch.XHR,
                NoxDirectLoginRequestDto(
                    identifier = identifier.trim(),
                    password = password,
                    totpCode = totpCode?.trim()?.takeIf { it.isNotEmpty() },
                    deviceName = deviceName.take(60),
                    clientKind = "mihon_extension",
                ).toJsonRequestBody(),
                ensureSuccess = false,
            )
        }.getOrElse { err ->
            return ProjectNoxAuthUi.LoginResult.Error(err.message ?: "Falha de conexão com o Project Schicksal.")
        }

        val httpCode = res.code
        val dto = runCatching { res.parseAs<NoxTokenResponseDto>() }.getOrNull()
        if (dto == null) {
            return ProjectNoxAuthUi.LoginResult.Error("Resposta inválida do servidor ($httpCode).")
        }

        if (dto.requires2fa) {
            return ProjectNoxAuthUi.LoginResult.RequiresTwoFactor(
                dto.message.ifBlank { "Conta com 2FA ativo. Informe o código de verificação." },
            )
        }

        if (dto.ok && dto.accessToken.isNotBlank()) {
            vault.saveSession(
                NoxStoredSession(
                    accessToken = dto.accessToken,
                    refreshToken = dto.refreshToken,
                    expiresAtEpochMs = parseEpochMs(dto.expiresAt, dto.expiresIn),
                    scopes = dto.scopes,
                    authMode = "direct_credentials",
                    lastSyncedEpochMs = System.currentTimeMillis(),
                ),
            )
            clearFeedCaches()
            val synced = syncAuthenticatedProfile().getOrElse {
                vault.loadSession() ?: NoxStoredSession(accessToken = dto.accessToken)
            }
            return ProjectNoxAuthUi.LoginResult.Success(synced)
        }

        val message = dto.message.ifBlank {
            when (httpCode) {
                401 -> "E-mail/usuário ou senha incorretos."
                403 -> "Sua conta está temporariamente impedida de entrar."
                429 -> "Muitas tentativas seguidas. Aguarde alguns instantes e tente novamente."
                else -> "Não foi possível entrar na sua conta ($httpCode)."
            }
        }
        return ProjectNoxAuthUi.LoginResult.Error(message)
    }

    private suspend fun requestPasswordRecovery(identifier: String): Result<String> = runCatching {
        val clean = identifier.trim()
        require(clean.isNotEmpty()) { "Informe seu e-mail ou @usuário." }
        val res = client.post(
            "$baseUrl/api/mihon/v1/auth/recover",
            Fetch.XHR,
            NoxRecoverRequestDto(identifier = clean).toJsonRequestBody(),
            ensureSuccess = false,
        )
        val httpCode = res.code
        val dto = runCatching { res.parseAs<NoxRecoverResponseDto>() }.getOrNull()
        if (!res.isSuccessful || dto?.ok != true) {
            throw IOException(
                dto?.message?.takeIf { it.isNotBlank() }
                    ?: "Não foi possível solicitar a recuperação agora ($httpCode).",
            )
        }
        dto.message.ifBlank {
            "Se a conta existir e estiver ativa, enviamos as instruções para seu e-mail."
        }
    }

    private suspend fun syncAuthenticatedProfile(): Result<NoxStoredSession> = runCatching {
        syncHostEpochIfChanged()
        val hostMode = isHostV2Active()
        val current = if (hostMode) {
            loadEffectiveSession()
        } else {
            vault.loadSession()?.takeIf { it.accessToken.isNotBlank() }
                ?: throw IOException(LOGIN_REQUIRED_MESSAGE)
        }
        val v1Res = client.get(
            "$baseUrl/api/mihon/v1/me",
            Fetch.XHR,
            cacheControl = CacheControl.FORCE_NETWORK,
            ensureSuccess = false,
        )

        if (v1Res.isSuccessful) {
            val dto = v1Res.parseAs<NoxMeResponseDto>()
            val user = dto.user ?: throw IOException("Perfil indisponível.")
            val normalizedAge = dto.preferences?.ageStatus
                ?.trim()
                ?.uppercase()
                ?.takeIf { it == "ADULT" || it == "MINOR" || it == "UNKNOWN" }
                ?: "UNKNOWN"
            val xpEligible = dto.capabilities?.xpEligible == true
            val xpReason = dto.capabilities?.xpReason.orEmpty()
            val updated = NoxStoredSession(
                accessToken = current?.accessToken.orEmpty(),
                refreshToken = current?.refreshToken.orEmpty(),
                expiresAtEpochMs = current?.expiresAtEpochMs ?: 0L,
                scopes = current?.scopes.orEmpty(),
                authMode = current?.authMode ?: "host_app",
                userId = user.id,
                username = user.username,
                displayName = user.displayName.ifBlank { user.username },
                avatarUrl = user.avatarUrl.orEmpty(),
                avatarCropX = user.avatarCrop?.normalizedX() ?: 50f,
                avatarCropY = user.avatarCrop?.normalizedY() ?: 50f,
                avatarCropZoom = user.avatarCrop?.normalizedZoom() ?: 1f,
                bannerUrl = user.bannerUrl.orEmpty(),
                bannerCropX = user.bannerCrop?.normalizedX() ?: 50f,
                bannerCropY = user.bannerCrop?.normalizedY() ?: 50f,
                bannerCropZoom = user.bannerCrop?.normalizedZoom() ?: 1f,
                frameName = user.avatarFrame?.name.orEmpty(),
                frameCss = user.avatarFrame?.color.orEmpty(),
                titleName = user.equippedTitle.orEmpty(),
                level = dto.progression?.level ?: 1,
                xp = dto.progression?.xp ?: 0L,
                seasonXp = dto.progression?.seasonXp ?: 0L,
                lifetimeXp = dto.progression?.lifetimeXp ?: 0L,
                progressPercent = dto.progression?.progressPercent ?: 0,
                nextLevelXp = dto.progression?.xpNeededForNext ?: 0L,
                rankPosition = dto.ranking?.position ?: 0,
                unlockedAchievements = dto.achievements?.unlockedCount ?: 0,
                totalAchievements = dto.achievements?.totalActive ?: 0,
                ageStatus = normalizedAge,
                adultEligible = dto.preferences?.let { prefs ->
                    prefs.adultAllowed || !normalizedAge.equals("MINOR", ignoreCase = true)
                } ?: true,
                blurNsfw = if (normalizedAge == "MINOR") true else dto.preferences?.blurNsfw != false,
                xpEligible = xpEligible,
                xpReason = xpReason,
                lastSyncedEpochMs = System.currentTimeMillis(),
            )
            if (hostMode) {
                preferences.edit()
                    .putString(PREF_NOX_HOST_USER_ID, updated.userId)
                    .putString(PREF_NOX_HOST_AGE_STATUS, normalizedAge)
                    .putBoolean(PREF_NOX_HOST_XP_ELIGIBLE, xpEligible)
                    .putString(PREF_NOX_HOST_XP_REASON, xpReason)
                    .putString(PREF_NOX_HOST_DISPLAY_NAME, updated.displayName)
                    .putString(PREF_NOX_HOST_USERNAME, updated.username)
                    .putString(PREF_NOX_HOST_AVATAR_URL, updated.avatarUrl)
                    .putFloat(PREF_NOX_HOST_AVATAR_CROP_X, updated.avatarCropX)
                    .putFloat(PREF_NOX_HOST_AVATAR_CROP_Y, updated.avatarCropY)
                    .putFloat(PREF_NOX_HOST_AVATAR_CROP_ZOOM, updated.avatarCropZoom)
                    .putString(PREF_NOX_HOST_BANNER_URL, updated.bannerUrl)
                    .putFloat(PREF_NOX_HOST_BANNER_CROP_X, updated.bannerCropX)
                    .putFloat(PREF_NOX_HOST_BANNER_CROP_Y, updated.bannerCropY)
                    .putFloat(PREF_NOX_HOST_BANNER_CROP_ZOOM, updated.bannerCropZoom)
                    .putString(PREF_NOX_HOST_FRAME_NAME, updated.frameName)
                    .putString(PREF_NOX_HOST_FRAME_COLOR, updated.frameCss)
                    .putString(PREF_NOX_HOST_EQUIPPED_TITLE, updated.titleName)
                    .putInt(PREF_NOX_HOST_LEVEL, updated.level)
                    .putLong(PREF_NOX_HOST_SEASON_XP, updated.seasonXp.coerceAtLeast(updated.xp))
                    .putInt(PREF_NOX_HOST_PROGRESS_PERCENT, updated.progressPercent)
                    .putInt(PREF_NOX_HOST_UNLOCKED_ACH, updated.unlockedAchievements)
                    .putInt(PREF_NOX_HOST_TOTAL_ACH, updated.totalAchievements)
                    .putInt(PREF_NOX_HOST_RANK, updated.rankPosition)
                    .apply()
            } else {
                vault.saveSession(updated)
            }
            return@runCatching updated
        }

        val code = v1Res.code
        v1Res.close()
        if (code == 401 || code == 403) {
            if (hostMode) {
                requestHostLogoutOnce()
            } else {
                vault.clearSession()
            }
            clearFeedCaches()
            throw IOException(LOGIN_REQUIRED_MESSAGE)
        }
        throw IOException("Não foi possível sincronizar o perfil ($code).")
    }

    private suspend fun loadSeasonRanking(): Result<NoxRankingResponseDto> = runCatching {
        ensureAuthenticatedSession()
        val res = client.get(
            "$baseUrl/api/mihon/v1/ranking?page=1",
            Fetch.XHR,
            cacheControl = CacheControl.FORCE_NETWORK,
            ensureSuccess = false,
        )
        if (!res.isSuccessful) {
            val code = res.code
            res.close()
            throw IOException(classifyErrorMessage(code, requiresAdult = false, action = "carregar ranking"))
        }
        res.parseAs<NoxRankingResponseDto>()
    }

    private suspend fun downloadBinaryAsset(url: String): ByteArray? = runCatching {
        val res = client.get(url, Fetch.IMAGE, ensureSuccess = false)
        res.use { if (it.isSuccessful) it.body.bytes() else null }
    }.getOrNull()

    private suspend fun revokeAndClearSession() {
        val hostMode = isHostV2Active()
        if (hostMode) {
            requestHostLogoutOnce()
            vault.clearSession()
            clearFeedCaches()
            return
        }
        runCatching {
            if (vault.getAccessToken() != null) {
                client.post(
                    "$baseUrl/api/mihon/v1/auth/revoke",
                    Fetch.XHR,
                    "{}".toJsonRequestBody(),
                    ensureSuccess = false,
                ).close()
            }
        }
        vault.clearSession()
        clearFeedCaches()
        preferences.edit()
            .putBoolean(PREF_ADULT_ENABLED, false)
            .remove(LEGACY_PREF_CATALOG_MODE)
            .apply()
    }

    private fun interceptWithAuth(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val path = req.url.encodedPath
        val isOwnHttpsHost = req.url.scheme == "https" && req.url.host.equals(baseHost, ignoreCase = true)
        if (!isOwnHttpsHost) {
            return chain.proceed(req)
        }

        // Project Schicksal hooks.server.ts rejects /api/mihon/* POSTs if Origin or Cookie is attached alongside Bearer/auth routes.
        val builder = req.newBuilder()
        if (shouldStripCookieHeader(isOwnHttpsHost, path)) {
            builder.removeHeader("Cookie")
            builder.removeHeader("Origin")
        }

        if (!shouldAttachBearerToken(isOwnHttpsHost, path)) {
            return chain.proceed(builder.build())
        }

        val explicitAuth = req.header("Authorization") != null
        val isRefreshable = !explicitAuth && !isAuthPublicRoute(path)
        var tokenUsed: String? = null

        val outgoing = if (explicitAuth) {
            builder.build()
        } else {
            if (isRefreshable && vault.isExpiringSoon() && vault.getRefreshToken() != null) {
                refreshAccessTokenSynchronized(failedToken = vault.getAccessToken())
            }
            val token = vault.getAccessToken()
            if (token != null) {
                tokenUsed = token
                builder.header("Authorization", "Bearer $token").build()
            } else {
                builder.build()
            }
        }

        val response = chain.proceed(outgoing)
        // Project Schicksal enforces mandatory auth on both /api/mihon/v1/* and /media/ + /midia/.
        if (response.code == 401 && tokenUsed != null && isRefreshable) {
            val freshToken = refreshAccessTokenSynchronized(failedToken = tokenUsed)
            if (freshToken != null) {
                response.close()
                val retryReq = outgoing.newBuilder()
                    .header("Authorization", "Bearer $freshToken")
                    .build()
                return chain.proceed(retryReq)
            }
            vault.clearSession()
            clearFeedCaches()
        }
        return response
    }

    private fun refreshAccessTokenSynchronized(failedToken: String?): String? = synchronized(refreshLock) {
        val latest = vault.loadSession() ?: return null
        if (failedToken != null && latest.accessToken != failedToken && latest.accessToken.isNotBlank()) {
            return latest.accessToken
        }
        val refreshToken = latest.refreshToken
        if (refreshToken.isBlank()) {
            return null
        }

        return runBlocking {
            runCatching {
                val res = client.post(
                    "$baseUrl/api/mihon/v1/auth/refresh",
                    Fetch.XHR,
                    NoxRefreshRequestDto(refreshToken).toJsonRequestBody(),
                    ensureSuccess = false,
                )
                if (!res.isSuccessful) {
                    res.close()
                    return@runCatching null
                }
                val dto = res.parseAs<NoxTokenResponseDto>()
                if (!dto.ok || dto.accessToken.isBlank()) {
                    return@runCatching null
                }
                vault.saveSession(
                    NoxStoredSession(
                        accessToken = dto.accessToken,
                        refreshToken = dto.refreshToken.ifBlank { refreshToken },
                        expiresAtEpochMs = parseEpochMs(dto.expiresAt, dto.expiresIn),
                        scopes = dto.scopes.ifEmpty { latest.scopes },
                        authMode = latest.authMode,
                        userId = latest.userId,
                        username = latest.username,
                        displayName = latest.displayName,
                        avatarUrl = latest.avatarUrl,
                        avatarCropX = latest.avatarCropX,
                        avatarCropY = latest.avatarCropY,
                        avatarCropZoom = latest.avatarCropZoom,
                        bannerUrl = latest.bannerUrl,
                        bannerCropX = latest.bannerCropX,
                        bannerCropY = latest.bannerCropY,
                        bannerCropZoom = latest.bannerCropZoom,
                        frameName = latest.frameName,
                        frameCss = latest.frameCss,
                        titleName = latest.titleName,
                        level = latest.level,
                        xp = latest.xp,
                        seasonXp = latest.seasonXp,
                        lifetimeXp = latest.lifetimeXp,
                        progressPercent = latest.progressPercent,
                        nextLevelXp = latest.nextLevelXp,
                        rankPosition = latest.rankPosition,
                        rankSeasonPosition = latest.rankSeasonPosition,
                        unlockedAchievements = latest.unlockedAchievements,
                        totalAchievements = latest.totalAchievements,
                        ageStatus = latest.ageStatus,
                        adultEligible = !latest.ageStatus.trim().equals("MINOR", ignoreCase = true),
                        blurNsfw = latest.blurNsfw,
                        xpEligible = latest.xpEligible,
                        xpReason = latest.xpReason,
                        lastSyncedEpochMs = latest.lastSyncedEpochMs,
                    ),
                )
                dto.accessToken
            }.getOrNull()
        }
    }

    private fun parseEpochMs(iso: String, expiresInSec: Long): Long {
        if (iso.isNotBlank()) {
            runCatching { return JavaInstant.parse(iso).toEpochMilli() }
        }
        return if (expiresInSec > 0L) {
            System.currentTimeMillis() + expiresInSec * 1000L
        } else {
            0L
        }
    }

    internal data class FeedState(
        val firstPage: Set<String>,
        val previousPage: Set<String>,
        val lastPage: Int,
    )

    internal companion object {
        private const val PAGE_SIZE = 24
        internal const val PREF_ADULT_ENABLED = "pref_show_adult_18"
        private const val LEGACY_PREF_CATALOG_MODE = "pref_catalog_mode"
        private val LEGACY_ADULT_ON_MODES = setOf(
            "adult",
            "only_adult",
            "somente adulto",
            "apenas +18",
            "apenas conteúdo adulto (+18)",
            "all",
            "todos",
        )
        internal const val PREF_SYNC_PROGRESS = "pref_sync_progress"
        internal const val PREF_UI_ACCOUNT_PRIMARY = "pref_ui_account_primary"
        internal const val PREF_UI_RANKING = "pref_ui_ranking"
        internal const val PREF_UI_ACCOUNT_SECONDARY = "pref_ui_account_secondary"
        internal const val PREF_UI_XP = "pref_ui_xp"
        internal const val PREF_UI_SITE = "pref_ui_site"
        internal const val PREF_UI_PRIVACY = "pref_ui_privacy"
        internal const val PREF_UI_ABOUT = "pref_ui_about"
        internal const val AUTH_MODE_HOST_V2 = "host_v2"
        internal const val MIN_HOST_PROTOCOL_VERSION = 2
        internal const val PREF_NOX_HOST_PROTOCOL_VERSION = "pref_nox_host_protocol_version"
        internal const val PREF_NOX_HOST_BASE_URL = "pref_nox_host_base_url"
        internal const val PREF_NOX_HOST_SESSION_EPOCH = "pref_nox_host_session_epoch"
        internal const val PREF_NOX_HOST_LOGOUT_NONCE = "pref_nox_host_logout_nonce"
        internal const val PREF_NOX_HOST_SESSION_ACTIVE = "pref_nox_host_session_active"
        internal const val PREF_NOX_HOST_USER_ID = "pref_nox_host_user_id"
        internal const val PREF_NOX_HOST_AGE_STATUS = "pref_nox_host_age_status"
        internal const val PREF_NOX_HOST_XP_ELIGIBLE = "pref_nox_host_xp_eligible"
        internal const val PREF_NOX_HOST_XP_REASON = "pref_nox_host_xp_reason"
        internal const val PREF_NOX_HOST_DISPLAY_NAME = "pref_nox_host_display_name"
        internal const val PREF_NOX_HOST_USERNAME = "pref_nox_host_username"
        internal const val PREF_NOX_HOST_AVATAR_URL = "pref_nox_host_avatar_url"
        internal const val PREF_NOX_HOST_AVATAR_CROP_X = "pref_nox_host_avatar_crop_x"
        internal const val PREF_NOX_HOST_AVATAR_CROP_Y = "pref_nox_host_avatar_crop_y"
        internal const val PREF_NOX_HOST_AVATAR_CROP_ZOOM = "pref_nox_host_avatar_crop_zoom"
        internal const val PREF_NOX_HOST_BANNER_URL = "pref_nox_host_banner_url"
        internal const val PREF_NOX_HOST_BANNER_CROP_X = "pref_nox_host_banner_crop_x"
        internal const val PREF_NOX_HOST_BANNER_CROP_Y = "pref_nox_host_banner_crop_y"
        internal const val PREF_NOX_HOST_BANNER_CROP_ZOOM = "pref_nox_host_banner_crop_zoom"
        internal const val PREF_NOX_HOST_FRAME_NAME = "pref_nox_host_frame_name"
        internal const val PREF_NOX_HOST_FRAME_COLOR = "pref_nox_host_frame_color"
        internal const val PREF_NOX_HOST_EQUIPPED_TITLE = "pref_nox_host_equipped_title"
        internal const val PREF_NOX_HOST_LEVEL = "pref_nox_host_level"
        internal const val PREF_NOX_HOST_SEASON_XP = "pref_nox_host_season_xp"
        internal const val PREF_NOX_HOST_PROGRESS_PERCENT = "pref_nox_host_progress_percent"
        internal const val PREF_NOX_HOST_UNLOCKED_ACH = "pref_nox_host_unlocked_ach"
        internal const val PREF_NOX_HOST_TOTAL_ACH = "pref_nox_host_total_ach"
        internal const val PREF_NOX_HOST_RANK = "pref_nox_host_rank"

        // Single source of truth for all extension preference keys (every row has a unique, explicit key).
        internal val ALL_PREFERENCE_KEYS = listOf(
            PREF_UI_ACCOUNT_PRIMARY,
            PREF_UI_RANKING,
            PREF_UI_ACCOUNT_SECONDARY,
            PREF_ADULT_ENABLED,
            PREF_SYNC_PROGRESS,
            PREF_UI_XP,
            PREF_UI_SITE,
            PREF_UI_PRIVACY,
            PREF_UI_ABOUT,
        )

        internal fun isHostV2Capable(
            protocolVersion: Int,
            hostBaseUrl: String?,
            expectedBaseUrl: String,
        ): Boolean = protocolVersion >= MIN_HOST_PROTOCOL_VERSION &&
            hostBaseUrl?.trim()?.trimEnd('/').equals(expectedBaseUrl.trim().trimEnd('/'), ignoreCase = true)

        internal fun isHostV2Active(
            protocolVersion: Int,
            hostBaseUrl: String?,
            expectedBaseUrl: String,
            hostSessionActive: Boolean,
        ): Boolean = hostSessionActive && isHostV2Capable(protocolVersion, hostBaseUrl, expectedBaseUrl)

        // Legacy host flags (e.g. app 0.3.7 without protocol v2) must NEVER count as connected without a real extension token.
        internal fun isSessionConnected(
            extAccessToken: String?,
            hostProtocolVersion: Int = 0,
            hostBaseUrl: String? = null,
            expectedBaseUrl: String = "https://projectschicksal.org",
            hostSessionActiveFlag: Boolean = false,
        ): Boolean = !extAccessToken.isNullOrBlank() ||
            isHostV2Active(hostProtocolVersion, hostBaseUrl, expectedBaseUrl, hostSessionActiveFlag)

        internal fun isAdultEligibleForSession(
            extSession: NoxStoredSession?,
            hostV2Active: Boolean,
            hostAgeStatus: String?,
        ): Boolean {
            if (hostV2Active) {
                return !hostAgeStatus.orEmpty().trim().equals("MINOR", ignoreCase = true)
            }
            if (extSession != null) {
                return !extSession.ageStatus.trim().equals("MINOR", ignoreCase = true)
            }
            return false
        }

        internal fun resolveLegacyAdultToggle(
            currentEnabled: Boolean,
            legacyMode: String?,
        ): Boolean {
            val normalized = legacyMode?.trim()?.lowercase().orEmpty()
            return if (normalized in LEGACY_ADULT_ON_MODES) true else currentEnabled
        }

        internal fun resolveEffectiveCatalogMode(
            adultEnabled: Boolean,
            adultEligible: Boolean,
        ): String = if (adultEnabled && adultEligible) "ALL" else "NORMAL"

        // Only report adult (+18) restriction when authenticated AND the server explicitly denied adult access.
        internal fun shouldReportAdultRestriction(
            code: Int,
            hasValidToken: Boolean,
            bodyHint: String,
        ): Boolean = code == 403 && hasValidToken && isAdultDenialBody(bodyHint)

        internal fun formatXpPreferenceSummary(hasSession: Boolean, xpEligible: Boolean): String = when {
            !hasSession -> "Entre na sua conta para verificar elegibilidade de XP · Toque para detalhes"
            xpEligible -> "Ativo (validado por antifraude no servidor) · Toque para detalhes"
            else -> "Indisponível no Mihon padrão (requer leitor oficial Project Schicksal) · Toque para detalhes"
        }

        internal const val LOGIN_REQUIRED_MESSAGE =
            "Login obrigatório no Project Schicksal. Abra as configurações da extensão (três pontinhos → Configurações → Entrar na minha conta Project Schicksal) para entrar na sua conta e tente novamente."

        internal const val ADULT_RESTRICTED_MESSAGE =
            "Conteúdo adulto (+18) restrito para esta conta Project Schicksal (requer conta elegível)."

        internal fun isAuthPublicRoute(path: String): Boolean = path.startsWith("/api/mihon/v1/auth/login") ||
            path.startsWith("/api/mihon/v1/auth/recover") ||
            path.startsWith("/api/mihon/v1/auth/device") ||
            path.startsWith("/api/mihon/v1/auth/token") ||
            path.startsWith("/api/mihon/v1/auth/refresh")

        internal fun isMediaPath(path: String): Boolean = path.startsWith("/media/") || path.startsWith("/midia/")

        internal fun shouldAttachBearerToken(isOwnHttpsHost: Boolean, path: String): Boolean {
            if (!isOwnHttpsHost) return false
            if (isAuthPublicRoute(path)) return false
            return true
        }

        internal fun shouldStripCookieHeader(isOwnHttpsHost: Boolean, path: String): Boolean = isOwnHttpsHost && path.startsWith("/api/mihon/")

        internal fun isAdultDenialBody(body: String): Boolean {
            val lower = body.lowercase()
            return lower.contains("adult") || lower.contains("+18") || lower.contains("maior de idade") || lower.contains("minor")
        }

        internal fun classifyErrorMessage(
            code: Int,
            requiresAdult: Boolean,
            action: String,
        ): String = when (code) {
            401 -> LOGIN_REQUIRED_MESSAGE
            403 -> if (requiresAdult) ADULT_RESTRICTED_MESSAGE else LOGIN_REQUIRED_MESSAGE
            404 -> "Recurso não encontrado no Project Schicksal (404) ao $action."
            429 -> "Limite de requisições atingido (429) ao $action. Aguarde alguns instantes e tente novamente."
            else -> "Erro HTTP $code ao $action no Project Schicksal."
        }

        internal fun shouldStopPagination(
            signature: Set<String>,
            page: Int,
            state: FeedState?,
        ): Boolean = signature.isEmpty() ||
            (state != null && (signature == state.firstPage || (page == state.lastPage + 1 && signature == state.previousPage)))
    }
}
