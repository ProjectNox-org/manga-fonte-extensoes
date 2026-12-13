package eu.kanade.tachiyomi.extension.pt.projectnox

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.preference.ListPreference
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

    @Volatile
    private var cachedV1Supported: Boolean? = null

    @Volatile
    private var cachedV1CheckedAtMs: Long = 0L

    private val numberFormat = NumberFormat.getIntegerInstance(Locale.forLanguageTag("pt-BR"))

    private val authUi by lazy {
        ProjectNoxAuthUi(
            baseUrl = baseUrl,
            loadSession = { vault.loadSession() },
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

    private var accountPrefRef: Preference? = null
    private var secondaryAuthPrefRef: Preference? = null

    // Keep global headers neutral so KeiSource image requests send proper browser Accept image headers.
    override fun Headers.Builder.configureHeaders(): Headers.Builder = this

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = apply {
        dispatcher(
            Dispatcher().apply {
                maxRequests = 64
                maxRequestsPerHost = 16
            },
        )
        connectTimeout(12, TimeUnit.SECONDS)
        readTimeout(20, TimeUnit.SECONDS)
        writeTimeout(15, TimeUnit.SECONDS)
        // Route-isolated rate limits prevent cover/page downloads from stalling metadata API calls.
        rateLimit(15, 1.seconds) { it.encodedPath.startsWith("/api/") }
        rateLimit(30, 1.seconds) { it.encodedPath.startsWith("/media/") || it.encodedPath.startsWith("/midia/") }
        rateLimit(15, 1.seconds)
        addInterceptor(Interceptor { chain -> interceptWithNoxAuth(chain) })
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
        val mode = resolveEffectiveCatalogMode()
        return if (hasV1Support()) {
            fetchV1Catalog(
                page = page,
                query = "",
                sort = "views",
                kind = "",
                status = "",
                mode = mode,
                tags = emptyList(),
            )
        } else {
            fetchLegacyCatalog(page = page, query = "", sort = "views", kind = "", status = "", tags = emptyList())
        }
    }

    override suspend fun getLatestMangaList(page: Int): MangasPage {
        val mode = resolveEffectiveCatalogMode()
        if (mode == "ALL") {
            return if (hasV1Support()) {
                fetchV1Catalog(
                    page = page,
                    query = "",
                    sort = "recentes",
                    kind = "",
                    status = "",
                    mode = "ALL",
                    tags = emptyList(),
                )
            } else {
                fetchLegacyCatalog(page = page, query = "", sort = "recentes", kind = "", status = "", tags = emptyList())
            }
        }

        val releaseMode = if (mode == "ADULT") "ADULT" else "NORMAL"
        if (page <= 1) {
            releasesCursors.keys.filter { it.startsWith("${releaseMode}_") }.forEach { releasesCursors.remove(it) }
        }

        if (hasV1Support()) {
            val urlBuilder = "$baseUrl/api/mihon/v1/releases".toHttpUrl().newBuilder()
                .addQueryParameter("limit", PAGE_SIZE.toString())
                .addQueryParameter("mode", releaseMode)

            if (page > 1) {
                val cursor = releasesCursors["${releaseMode}_$page"]
                cursor?.first?.let { urlBuilder.addQueryParameter("cursor_time", it) }
                cursor?.second?.let { urlBuilder.addQueryParameter("cursor_id", it) }
            }

            val cacheControl = if (releaseMode == "ADULT") CacheControl.FORCE_NETWORK else RELEASES_CACHE_CONTROL
            val res = client.get(urlBuilder.build(), Fetch.XHR, cacheControl = cacheControl, ensureSuccess = false)
            if (res.code == 401 || res.code == 403) {
                res.close()
                throw Exception("Conteúdo adulto (+18) requer conta Project Nox conectada e elegível.")
            }
            if (!res.isSuccessful) {
                val code = res.code
                res.close()
                if (code == 404) {
                    markV1Unavailable()
                    return getLatestMangaList(page)
                }
                throw Exception("Erro ao carregar lançamentos ($code).")
            }

            val dto = res.parseAs<NoxReleasesV1ResponseDto>()
            if (dto.hasMore && dto.nextCursorTime != null && dto.nextCursorId != null) {
                releasesCursors["${releaseMode}_${page + 1}"] = dto.nextCursorTime to dto.nextCursorId
            }
            val mangas = dto.works.distinctBy { it.slug }.map { it.toSManga(baseUrl) }
            return MangasPage(mangas, dto.hasMore && mangas.isNotEmpty())
        }

        return fetchLegacyReleases(page)
    }

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val sortValue = filters.firstInstanceOrNull<SortFilter>()?.selectedValue ?: "views"
        val kindValue = filters.firstInstanceOrNull<KindFilter>()?.selectedValue ?: ""
        val statusValue = filters.firstInstanceOrNull<StatusFilter>()?.selectedValue ?: ""
        val modeOverride = filters.firstInstanceOrNull<CatalogModeFilter>()?.selectedValue ?: "default"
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

        val mode = resolveEffectiveCatalogMode(modeOverride)
        return if (hasV1Support()) {
            fetchV1Catalog(
                page = page,
                query = query.trim(),
                sort = apiSort,
                kind = kindValue,
                status = statusValue,
                mode = mode,
                tags = selectedTags,
            )
        } else {
            fetchLegacyCatalog(
                page = page,
                query = query.trim(),
                sort = apiSort,
                kind = kindValue,
                status = statusValue,
                tags = selectedTags,
            )
        }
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
        if (hasV1Support()) {
            val res = client.get("$baseUrl/api/mihon/v1/tags", Fetch.XHR, ensureSuccess = false)
            if (res.isSuccessful) {
                return res.parseAs<JsonElement>()
            }
            res.close()
        }
        val fallbackRes = client.get("$baseUrl/api/catalog/tags", Fetch.XHR, ensureSuccess = false)
        if (fallbackRes.isSuccessful) {
            return fallbackRes.parseAs<JsonElement>()
        }
        fallbackRes.close()
        return JsonNull
    }

    override fun getFilterList(data: JsonElement?): FilterList {
        val tags = runCatching {
            data?.takeIf { it != JsonNull }?.parseAs<NoxTagsResponseDto>()?.tags
        }.getOrNull().orEmpty()

        val adultAllowed = isAdultSettingEnabled() && isAdultAccountEligible()
        return ProjectNoxFilters.buildFilterList(tags, adultAllowed)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val slug = extractWorkSlug(manga.url)
        // Server enforces private, no-store on adult works and ETag/public max-age on normal works.
        val cacheControl = DEFAULT_CACHE_CONTROL

        var usedLegacy = false
        var res = if (hasV1Support()) {
            client.get(
                "$baseUrl/api/mihon/v1/work/$slug",
                Fetch.XHR,
                cacheControl = cacheControl,
                ensureSuccess = false,
            )
        } else {
            usedLegacy = true
            client.get(
                "$baseUrl/api/mihon/work/$slug",
                Fetch.XHR,
                cacheControl = cacheControl,
                ensureSuccess = false,
            )
        }

        if (res.code == 404 && !usedLegacy) {
            res.close()
            usedLegacy = true
            res = client.get(
                "$baseUrl/api/mihon/work/$slug",
                Fetch.XHR,
                cacheControl = cacheControl,
                ensureSuccess = false,
            )
        }

        if (res.code == 401 || res.code == 403) {
            res.close()
            throw Exception("Esta obra (+18) exige conta Project Nox conectada e elegível.")
        }
        if (!res.isSuccessful) {
            val code = res.code
            res.close()
            throw Exception("Não foi possível carregar os detalhes da obra ($code).")
        }

        val detail = res.parseAs<NoxWorkDetailResponseDto>()
        val updatedManga = if (fetchDetails) detail.toSManga(baseUrl) else manga
        val mappedChapters = if (fetchChapters) {
            val rawChapters = if (usedLegacy) detail.chapters.asReversed() else detail.chapters
            rawChapters.distinctBy { it.id }.map { it.toSChapter(detail.slug.ifBlank { slug }) }
        } else {
            chapters
        }
        return SMangaUpdate(updatedManga, mappedChapters)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterId = chapter.url.substringBefore("|").trim()
        if (chapterId.isBlank()) {
            throw Exception("Identificador do capítulo inválido.")
        }

        val cacheControl = DEFAULT_CACHE_CONTROL
        var res = if (hasV1Support()) {
            client.get(
                "$baseUrl/api/mihon/v1/chapter/$chapterId/pages",
                Fetch.XHR,
                cacheControl = cacheControl,
                ensureSuccess = false,
            )
        } else {
            client.get(
                "$baseUrl/api/mihon/chapter/$chapterId/pages",
                Fetch.XHR,
                cacheControl = cacheControl,
                ensureSuccess = false,
            )
        }

        if (res.code == 404) {
            res.close()
            res = client.get(
                "$baseUrl/api/mihon/chapter/$chapterId/pages",
                Fetch.XHR,
                cacheControl = cacheControl,
                ensureSuccess = false,
            )
        }

        if (res.code == 401 || res.code == 403) {
            res.close()
            throw Exception("Capítulo restrito (+18). Entre na sua conta Project Nox nas configurações.")
        }
        if (!res.isSuccessful) {
            val code = res.code
            res.close()
            throw Exception("Erro ao carregar páginas do capítulo ($code).")
        }

        val dto = res.parseAs<NoxChapterPagesResponseDto>()
        val ordered = dto.pages.sortedWith(compareBy<NoxPageDto> { it.position }.thenBy { it.index })
        return ordered.mapIndexedNotNull { idx, page ->
            val resolvedUrl = resolveNoxImageUrl(baseUrl, page.url, page.mediaId) ?: return@mapIndexedNotNull null
            Page(idx, imageUrl = resolvedUrl)
        }
    }

    private fun createPreference(context: android.content.Context): Preference = runCatching {
        Preference::class.java.getConstructor(android.content.Context::class.java).newInstance(context)
    }.getOrElse { Preference() }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        val context = screen.context

        val primaryAccountPref = createPreference(context).apply {
            key = "pref_ui_account_primary"
            setOnPreferenceClickListener { _ ->
                if (vault.getAccessToken() != null) {
                    authUi.showProfileDialog(context)
                } else {
                    authUi.showDirectLoginDialog(context)
                }
                true
            }
        }
        accountPrefRef = primaryAccountPref
        screen.addPreference(primaryAccountPref)

        val rankingPref = createPreference(context).apply {
            title = "Ranking oficial da temporada"
            summary = "Ver Top leitores e sua posição atual"
            setOnPreferenceClickListener { _ ->
                authUi.showRankingDialog(context)
                true
            }
        }
        screen.addPreference(rankingPref)

        val secondaryAccountPref = createPreference(context).apply {
            key = "pref_ui_account_secondary"
            setOnPreferenceClickListener { _ ->
                if (vault.getAccessToken() != null) {
                    authUi.showProfileDialog(context)
                } else {
                    authUi.showRecoverPasswordDialog(context)
                }
                true
            }
        }
        secondaryAuthPrefRef = secondaryAccountPref
        screen.addPreference(secondaryAccountPref)

        refreshPreferenceSummaries()

        val adultSwitchPref = SwitchPreferenceCompat(context).apply {
            key = PREF_ADULT_ENABLED
            title = "Exibir conteúdo adulto (+18)"
            summary = "Desativado por padrão. Requer conta Project Nox conectada (bloqueado para menores de 18 anos)."
            setDefaultValue(false)
        }

        val catalogModePref = ListPreference(context).apply {
            key = PREF_CATALOG_MODE
            title = "Modo de catálogo padrão"
            summary = "%s"
            entries = arrayOf(
                "Apenas conteúdo normal",
                "Apenas conteúdo adulto (+18)",
                "Todos os conteúdos permitidos",
            )
            entryValues = arrayOf("normal", "adult", "all")
            setDefaultValue("normal")
        }

        var syncingAdultPrefs = false
        adultSwitchPref.setOnPreferenceChangeListener { _, newValue ->
            if (syncingAdultPrefs) return@setOnPreferenceChangeListener true
            val enable = newValue == true
            if (enable && !hasConnectedSession()) {
                Toast.makeText(
                    context,
                    "Entre na sua conta Project Nox para habilitar o conteúdo +18.",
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
            syncingAdultPrefs = true
            try {
                if (!enable) {
                    if (catalogModePref.value != "normal") {
                        catalogModePref.value = "normal"
                    }
                } else if (catalogModePref.value == "normal" || catalogModePref.value.isNullOrBlank()) {
                    catalogModePref.value = "all"
                }
            } finally {
                syncingAdultPrefs = false
            }
            true
        }

        catalogModePref.setOnPreferenceChangeListener { _, newValue ->
            if (syncingAdultPrefs) return@setOnPreferenceChangeListener true
            val mode = newValue?.toString() ?: "normal"
            val wantsAdult = mode == "adult" || mode == "all"
            if (wantsAdult && !hasConnectedSession()) {
                Toast.makeText(
                    context,
                    "Entre na sua conta Project Nox para habilitar o conteúdo +18.",
                    Toast.LENGTH_SHORT,
                ).show()
                return@setOnPreferenceChangeListener false
            }
            if (wantsAdult && !isAdultAccountEligible()) {
                Toast.makeText(
                    context,
                    "Conteúdo +18 bloqueado para contas menores de 18 anos.",
                    Toast.LENGTH_SHORT,
                ).show()
                return@setOnPreferenceChangeListener false
            }
            syncingAdultPrefs = true
            try {
                val targetChecked = wantsAdult
                if (adultSwitchPref.isChecked != targetChecked) {
                    adultSwitchPref.isChecked = targetChecked
                }
            } finally {
                syncingAdultPrefs = false
            }
            true
        }

        screen.addPreference(adultSwitchPref)
        screen.addPreference(catalogModePref)

        SwitchPreferenceCompat(context).apply {
            key = PREF_SYNC_PROGRESS
            title = "Sincronizar histórico e progresso"
            summary = "Controla a sincronização bidirecional de leitura no app oficial Nox (sem XP automático)"
            setDefaultValue(true)
        }.also { screen.addPreference(it) }

        createPreference(context).apply {
            title = "Sistema oficial de XP"
            summary = "Desativado no Mihon por proteção antifraude · Toque para detalhes"
            setOnPreferenceClickListener { _ ->
                authUi.showXpPolicyDialog(context)
                true
            }
        }.also { screen.addPreference(it) }

        addLinkPreference(screen, "Site oficial", baseUrl, baseUrl)
        addLinkPreference(screen, "Discord oficial", "Entrar na comunidade do Project Nox", DISCORD_URL)
        addLinkPreference(screen, "Política de privacidade", "$baseUrl/privacidade", "$baseUrl/privacidade")

        createPreference(context).apply {
            title = "Sobre a extensão"
            summary = "Project Nox Oficial (pt-BR) · Catálogo v1 + Segurança Keystore"
        }.also { screen.addPreference(it) }
    }

    private fun refreshPreferenceSummaries() {
        val session = vault.loadSession()
        val accountPref = accountPrefRef
        val secondaryPref = secondaryAuthPrefRef

        if (session == null) {
            accountPref?.title = "Entrar na minha conta Project Nox"
            accountPref?.summary = "Entre com e-mail ou @usuário e senha para liberar perfil, +18 e ranking"
            secondaryPref?.title = "Esqueci minha senha"
            secondaryPref?.summary = "Recupere o acesso à sua conta Project Nox por e-mail"
        } else {
            val formattedXp = numberFormat.format(session.seasonXp.coerceAtLeast(session.xp))
            val rankText = if (session.rankPosition > 0) " · #${session.rankPosition}" else ""
            accountPref?.title = session.displayName.ifBlank { session.username }
            accountPref?.summary = "Nível ${session.level} · $formattedXp XP$rankText · Toque para ver perfil"
            secondaryPref?.title = "Gerenciar sessão e cosméticos"
            secondaryPref?.summary = "@${session.username} · Toque para abrir perfil completo ou desconectar"
        }
    }

    private fun addLinkPreference(screen: PreferenceScreen, title: String, summary: String, targetUrl: String) {
        val context = screen.context
        createPreference(context).apply {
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

    private suspend fun fetchV1Catalog(
        page: Int,
        query: String,
        sort: String,
        kind: String,
        status: String,
        mode: String,
        tags: List<String>,
    ): MangasPage {
        val urlBuilder = "$baseUrl/api/mihon/v1/catalog".toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("limit", PAGE_SIZE.toString())
            .addQueryParameter("sort", sort)
            .addQueryParameter("mode", mode)
            .addQueryParameter("compact", "1")

        if (query.isNotEmpty()) urlBuilder.addQueryParameter("query", query)
        if (kind.isNotEmpty()) urlBuilder.addQueryParameter("kind", kind)
        if (status.isNotEmpty()) urlBuilder.addQueryParameter("status", status)
        if (tags.isNotEmpty()) urlBuilder.addQueryParameter("tag", tags.first())

        val cacheControl = if (mode != "NORMAL") CacheControl.FORCE_NETWORK else CATALOG_CACHE_CONTROL
        val res = client.get(urlBuilder.build(), Fetch.XHR, cacheControl = cacheControl, ensureSuccess = false)

        if (res.code == 401 || res.code == 403) {
            res.close()
            throw Exception("Conteúdo adulto (+18) requer conta Project Nox conectada e elegível.")
        }
        if (!res.isSuccessful) {
            val code = res.code
            res.close()
            if (code == 404) {
                markV1Unavailable()
                return fetchLegacyCatalog(page, query, sort, kind, status, tags)
            }
            throw Exception("Erro ao carregar catálogo Project Nox ($code).")
        }

        val dto = res.parseAs<NoxCatalogV1ResponseDto>()
        val mangas = dto.works.map { it.toSManga(baseUrl) }
        return MangasPage(mangas, dto.hasMore && mangas.isNotEmpty())
    }

    private suspend fun fetchLegacyCatalog(
        page: Int,
        query: String,
        sort: String,
        kind: String,
        status: String,
        tags: List<String>,
    ): MangasPage {
        val urlBuilder = "$baseUrl/api/works".toHttpUrl().newBuilder()
            .addQueryParameter("pagina", page.toString())
            .addQueryParameter("limit", PAGE_SIZE.toString())
            .addQueryParameter("sort", sort)

        if (query.isNotEmpty()) urlBuilder.addQueryParameter("q", query)
        if (kind.isNotEmpty()) urlBuilder.addQueryParameter("kind", kind)
        if (status.isNotEmpty()) urlBuilder.addQueryParameter("status", status)
        if (tags.isNotEmpty()) urlBuilder.addQueryParameter("tag", tags.first())

        val res = client.get(urlBuilder.build(), Fetch.XHR, ensureSuccess = false)
        if (!res.isSuccessful) {
            val code = res.code
            res.close()
            throw Exception("Erro ao consultar catálogo ($code).")
        }

        val dto = res.parseAs<NoxLegacyWorksResponseDto>()
        val works = dto.works.ifEmpty { dto.data }
        val filtered = if (isAdultSettingEnabled() && vault.getAccessToken() != null) {
            works
        } else {
            works.filterNot { it.isAdult || it.contentRating.equals("ADULT_18", ignoreCase = true) }
        }
        val mangas = filtered.map { it.toSManga(baseUrl) }
        val hasMore = dto.hasMore || (works.size >= PAGE_SIZE && page * PAGE_SIZE < dto.total)
        return MangasPage(mangas, hasMore && mangas.isNotEmpty())
    }

    private suspend fun fetchLegacyReleases(page: Int): MangasPage {
        if (page <= 1) {
            releasesCursors.keys.filter { it.startsWith("LEGACY_") }.forEach { releasesCursors.remove(it) }
        }
        val urlBuilder = "$baseUrl/api/releases".toHttpUrl().newBuilder()
            .addQueryParameter("limit", PAGE_SIZE.toString())
        if (page > 1) {
            val cursor = releasesCursors["LEGACY_$page"]
            cursor?.first?.let { urlBuilder.addQueryParameter("cursorTime", it) }
            cursor?.second?.let { urlBuilder.addQueryParameter("cursorId", it) }
        }

        val res = client.get(urlBuilder.build(), Fetch.XHR, ensureSuccess = false)
        if (!res.isSuccessful) {
            val code = res.code
            res.close()
            throw Exception("Erro ao carregar lançamentos recentes ($code).")
        }
        val dto = res.parseAs<NoxLegacyReleasesResponseDto>()
        if (dto.hasMore && dto.nextCursorTime != null && dto.nextCursorId != null) {
            releasesCursors["LEGACY_${page + 1}"] = dto.nextCursorTime to dto.nextCursorId
        }
        val items = dto.releases
            .filterNot { it.isAdult }
            .distinctBy { it.workSlug }
            .map { rel ->
                SManga(
                    url = "/obra/${rel.workSlug}",
                    title = rel.workTitle,
                ).apply {
                    thumbnailUrl = resolveNoxCoverUrl(baseUrl, null, rel.coverId, width = 325)
                    genre = formatKindLabel(rel.kind)
                }
            }
        return MangasPage(items, dto.hasMore && items.isNotEmpty())
    }

    private suspend fun hasV1Support(): Boolean {
        val cached = cachedV1Supported ?: return true
        return cached || (System.currentTimeMillis() - cachedV1CheckedAtMs >= V1_NEGATIVE_TTL_MS)
    }

    private fun markV1Unavailable() {
        cachedV1Supported = false
        cachedV1CheckedAtMs = System.currentTimeMillis()
    }

    private fun hasConnectedSession(): Boolean = vault.loadSession() != null || preferences.getBoolean(PREF_NOX_HOST_SESSION_ACTIVE, false)

    private fun isAdultAccountEligible(): Boolean {
        val hostActive = preferences.getBoolean(PREF_NOX_HOST_SESSION_ACTIVE, false)
        val hostAge = preferences.getString(PREF_NOX_HOST_AGE_STATUS, "UNKNOWN") ?: "UNKNOWN"
        val hostIsMinor = hostActive && hostAge.trim().equals("MINOR", ignoreCase = true)

        vault.loadSession()?.let { session ->
            val sessionIsMinor = session.ageStatus.trim().equals("MINOR", ignoreCase = true)
            return !sessionIsMinor && !hostIsMinor
        }
        if (hostActive) {
            return !hostIsMinor
        }
        return false
    }

    private fun isAdultSettingEnabled(): Boolean = preferences.getBoolean(PREF_ADULT_ENABLED, false)

    private fun resolveEffectiveCatalogMode(filterOverride: String = "default"): String {
        if (!isAdultSettingEnabled() || !isAdultAccountEligible()) return "NORMAL"
        val requested = if (filterOverride == "default") {
            preferences.getString(PREF_CATALOG_MODE, "normal") ?: "normal"
        } else {
            filterOverride
        }
        return when (requested.lowercase()) {
            "adult" -> "ADULT"
            "all" -> "ALL"
            "normal" -> if (filterOverride == "default") "ALL" else "NORMAL"
            else -> "ALL"
        }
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
        val deviceName = if (rawModel.isNotEmpty()) "Mihon ($rawModel)" else "Mihon Extension"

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
            return ProjectNoxAuthUi.LoginResult.Error(err.message ?: "Falha de conexão com o Project Nox.")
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
            throw Exception(
                dto?.message?.takeIf { it.isNotBlank() }
                    ?: "Não foi possível solicitar a recuperação agora ($httpCode).",
            )
        }
        dto.message.ifBlank {
            "Se a conta existir e estiver ativa, enviamos as instruções para seu e-mail."
        }
    }

    private suspend fun syncAuthenticatedProfile(): Result<NoxStoredSession> = runCatching {
        val current = vault.loadSession() ?: throw Exception("Nenhuma conta conectada.")
        val v1Res = client.get(
            "$baseUrl/api/mihon/v1/me",
            Fetch.XHR,
            cacheControl = CacheControl.FORCE_NETWORK,
            ensureSuccess = false,
        )

        if (v1Res.isSuccessful) {
            val dto = v1Res.parseAs<NoxMeResponseDto>()
            val user = dto.user ?: throw Exception("Perfil indisponível.")
            val normalizedAge = dto.preferences?.ageStatus
                ?.trim()
                ?.uppercase()
                ?.takeIf { it == "ADULT" || it == "MINOR" || it == "UNKNOWN" }
                ?: "UNKNOWN"
            val updated = NoxStoredSession(
                accessToken = current.accessToken,
                refreshToken = current.refreshToken,
                expiresAtEpochMs = current.expiresAtEpochMs,
                scopes = current.scopes,
                authMode = current.authMode,
                userId = user.id,
                username = user.username,
                displayName = user.displayName.ifBlank { user.username },
                avatarUrl = user.avatarUrl.orEmpty(),
                bannerUrl = user.bannerUrl.orEmpty(),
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
                lastSyncedEpochMs = System.currentTimeMillis(),
            )
            vault.saveSession(updated)
            return@runCatching updated
        }

        val v1Code = v1Res.code
        v1Res.close()
        if (v1Code == 401 || v1Code == 403) {
            vault.clearSession()
            throw Exception("Sessão expirada ou revogada.")
        }

        val legacyRes = client.get(
            "$baseUrl/api/mihon/token",
            Fetch.XHR,
            cacheControl = CacheControl.FORCE_NETWORK,
            ensureSuccess = false,
        )
        if (!legacyRes.isSuccessful) {
            val code = legacyRes.code
            legacyRes.close()
            if (code == 401 || code == 403) vault.clearSession()
            throw Exception("Token inválido ou expirado ($code).")
        }

        val legacy = legacyRes.parseAs<NoxLegacyTokenProfileDto>()
        if (!legacy.authenticated || legacy.user == null) {
            vault.clearSession()
            throw Exception("Token inválido ou revogado.")
        }

        val user = legacy.user
        val legacyAge = legacy.ageStatus
            .trim()
            .uppercase()
            .takeIf { it == "ADULT" || it == "MINOR" || it == "UNKNOWN" }
            ?: "UNKNOWN"
        val updated = NoxStoredSession(
            accessToken = current.accessToken,
            refreshToken = current.refreshToken,
            expiresAtEpochMs = current.expiresAtEpochMs,
            scopes = current.scopes,
            authMode = current.authMode,
            userId = user.id,
            username = user.username,
            displayName = user.displayName ?: user.username,
            avatarUrl = resolveNoxImageUrl(baseUrl, null, user.avatarId).orEmpty(),
            bannerUrl = resolveNoxImageUrl(baseUrl, null, user.bannerId).orEmpty(),
            xp = user.xp,
            seasonXp = user.seasonXp,
            lifetimeXp = user.lifetimeXp,
            ageStatus = legacyAge,
            adultEligible = !legacyAge.equals("MINOR", ignoreCase = true),
            lastSyncedEpochMs = System.currentTimeMillis(),
        )
        vault.saveSession(updated)
        updated
    }

    private suspend fun loadSeasonRanking(): Result<NoxRankingResponseDto> = runCatching {
        val res = client.get(
            "$baseUrl/api/mihon/v1/ranking?page=1",
            Fetch.XHR,
            cacheControl = CacheControl.FORCE_NETWORK,
            ensureSuccess = false,
        )
        if (!res.isSuccessful) {
            val code = res.code
            res.close()
            throw Exception("Ranking indisponível ($code).")
        }
        res.parseAs<NoxRankingResponseDto>()
    }

    private suspend fun downloadBinaryAsset(url: String): ByteArray? = runCatching {
        val res = client.get(url, Fetch.IMAGE, ensureSuccess = false)
        res.use { if (it.isSuccessful) it.body.bytes() else null }
    }.getOrNull()

    private suspend fun revokeAndClearSession() {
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
        preferences.edit()
            .putBoolean(PREF_ADULT_ENABLED, false)
            .putString(PREF_CATALOG_MODE, "normal")
            .apply()
    }

    private fun interceptWithNoxAuth(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val isOwnHttpsHost = req.url.scheme == "https" && req.url.host.equals(baseHost, ignoreCase = true)
        if (!isOwnHttpsHost) {
            return chain.proceed(req)
        }

        val path = req.url.encodedPath
        val isAuthRoute = path.startsWith("/api/mihon/v1/auth/login") ||
            path.startsWith("/api/mihon/v1/auth/recover") ||
            path.startsWith("/api/mihon/v1/auth/device") ||
            path.startsWith("/api/mihon/v1/auth/token") ||
            path.startsWith("/api/mihon/v1/auth/refresh")

        if (isAuthRoute) {
            return chain.proceed(req)
        }

        // Public CDN media never needs Authorization unless adult mode is active, avoiding token bloat & blocking refreshes.
        val isMediaPath = path.startsWith("/media/") || path.startsWith("/midia/")
        if (isMediaPath && !isAdultSettingEnabled()) {
            return chain.proceed(req)
        }

        val explicitAuth = req.header("Authorization") != null
        var tokenUsed: String? = null
        val outgoing = if (explicitAuth) {
            req
        } else {
            if (!isMediaPath && vault.isExpiringSoon() && vault.getRefreshToken() != null) {
                refreshAccessTokenSynchronized(failedToken = vault.getAccessToken())
            }
            val token = vault.getAccessToken()
            if (token != null) {
                tokenUsed = token
                req.newBuilder().header("Authorization", "Bearer $token").build()
            } else {
                req
            }
        }

        val response = chain.proceed(outgoing)
        if (response.code == 401 && tokenUsed != null && !explicitAuth && !isMediaPath) {
            val freshToken = refreshAccessTokenSynchronized(failedToken = tokenUsed)
            if (freshToken != null) {
                response.close()
                return chain.proceed(req.newBuilder().header("Authorization", "Bearer $freshToken").build())
            }
            vault.clearSession()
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
                        bannerUrl = latest.bannerUrl,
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

    companion object {
        private const val PAGE_SIZE = 24
        private const val V1_NEGATIVE_TTL_MS = 60_000L
        private const val DISCORD_URL = "https://discord.com/invite/qNAMYUEmGj"

        private val CATALOG_CACHE_CONTROL = CacheControl.Builder().maxAge(60, TimeUnit.SECONDS).build()
        private val RELEASES_CACHE_CONTROL = CacheControl.Builder().maxAge(30, TimeUnit.SECONDS).build()

        private const val PREF_ADULT_ENABLED = "pref_show_adult_18"
        private const val PREF_CATALOG_MODE = "pref_catalog_mode"
        private const val PREF_SYNC_PROGRESS = "pref_sync_progress"
        private const val PREF_NOX_HOST_SESSION_ACTIVE = "pref_nox_host_session_active"
        private const val PREF_NOX_HOST_AGE_STATUS = "pref_nox_host_age_status"
    }
}
