package eu.kanade.tachiyomi.extension.pt.xxxyaoi

import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.fetch
import keiyoushi.network.get
import keiyoushi.network.post
import keiyoushi.network.rateLimit
import keiyoushi.source.KeiSource
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.source.model.SMangaUpdate
import keiyoushi.utils.MarkdownDescription
import keiyoushi.utils.asJsoup
import keiyoushi.utils.attrOrNull
import keiyoushi.utils.firstInstance
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.getStringOrNull
import keiyoushi.utils.getTurnstileToken
import keiyoushi.utils.textOrNull
import keiyoushi.utils.tryParseDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Cookie
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

/**
 * Multi-layer page extraction pipeline:
 * 1. `vault-structural` (zero hardcoded identifiers, arbitrary chunk permutations, CSS z-index/--*, 4/5/6+ coeffs & rot)
 * 2. `vault-quickjs` (runs the site's inline JS against a hardened virtual DOM with 4s timeout)
 * 3. `legacy-inline` / `legacy-list` (prior site generations)
 * 4. `vault-external` (up to 2 same-origin external reader scripts, if inline layers miss)
 * 5. `webview-runtime` (hidden background WebView capturing network/DOM/closed ShadowDOM/blobs/headers)
 * 6. `html-fallback` (broad lazy-load & inline script scan with strict decoy rejection)
 */
internal class PageExtractionPipeline(
    private val baseUrl: String,
    private val jsEvaluator: JsEvaluator = defaultQuickJsEvaluator,
    private val fetchExternalScript: (suspend (scriptUrl: String) -> String?)? = null,
    private val webViewFallback: suspend (chapterUrl: String) -> ReaderExtraction? = { null },
) {
    suspend fun extract(document: Document, chapterUrl: String): ReaderExtraction {
        val (staticResult, diagnostics) = decodeReaderPagesWithDiagnostics(document, baseUrl, jsEvaluator)
        val nonHtmlStatic = staticResult?.takeIf { it.format != "html-fallback" }
        if (nonHtmlStatic != null) {
            SafeLog.d("pages: resolved by ${nonHtmlStatic.format} (${nonHtmlStatic.urls.size} pages, headers=${nonHtmlStatic.headers.keys}, gate=${nonHtmlStatic.gate.endpoint})")
            return nonHtmlStatic
        }

        if (document.selectFirst("iframe[src*=player]") != null) {
            throw IOException(VIDEO_CHAPTER)
        }

        val allDiagnostics = diagnostics.toMutableList()

        // Optional external same-origin reader script layer (max 2 candidate scripts)
        if (fetchExternalScript != null) {
            val candidates = extractExternalScriptCandidates(document, baseUrl)
            for (scriptUrl in candidates) {
                val scriptText = runCatching { fetchExternalScript(scriptUrl) }.getOrNull()
                if (scriptText.isNullOrBlank()) {
                    allDiagnostics += "vault-external:empty"
                    continue
                }
                val extResult = decodeReaderPagesFromScript(document, scriptText, baseUrl, jsEvaluator)
                if (extResult != null && extResult.urls.isNotEmpty()) {
                    SafeLog.d("pages: resolved by ${extResult.format} (${extResult.urls.size} pages, headers=${extResult.headers.keys})")
                    return ReaderExtraction(
                        urls = extResult.urls,
                        siteKey = extResult.siteKey,
                        headers = extResult.headers,
                        format = extResult.format,
                        gate = extResult.gate,
                        diagnostics = allDiagnostics + extResult.diagnostics,
                    )
                }
            }
            if (candidates.isNotEmpty()) allDiagnostics += "vault-external:miss(${candidates.size})"
        }

        // Layer 3: Hidden WebView runtime fallback when static/QuickJS/external decoders cannot parse
        SafeLog.w("pages: static/QuickJS layers missed (${allDiagnostics.joinToString()}); trying webview-runtime")
        val runtimeResult = try {
            webViewFallback(chapterUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            allDiagnostics += "webview-runtime:error(${e.message?.take(60)})"
            throw e
        } catch (e: Throwable) {
            allDiagnostics += "webview-runtime:error(${e.javaClass.simpleName})"
            null
        }
        if (runtimeResult != null && runtimeResult.urls.isNotEmpty()) {
            SafeLog.d("pages: resolved by ${runtimeResult.format} (${runtimeResult.urls.size} pages, headers=${runtimeResult.headers.keys}, gate=${runtimeResult.gate.endpoint})")
            return ReaderExtraction(
                urls = runtimeResult.urls,
                siteKey = runtimeResult.siteKey,
                headers = runtimeResult.headers,
                format = runtimeResult.format,
                gate = runtimeResult.gate,
                diagnostics = allDiagnostics + "webview-runtime:ok(${runtimeResult.urls.size})",
            )
        }
        allDiagnostics += "webview-runtime:miss"

        // Layer 4: Keep HTML fallback only if Layer 3 also missed AND it looks like real chapter pages
        // (never accept a lone non-WP-manga/data banner/recruitment image).
        val usableHtmlFallback = staticResult?.takeIf { res ->
            res.urls.size >= 2 || res.urls.any { it.contains(IMAGE_PATH, ignoreCase = true) }
        }
        if (usableHtmlFallback != null) {
            SafeLog.d("pages: resolved by ${usableHtmlFallback.format} (${usableHtmlFallback.urls.size} pages)")
            return ReaderExtraction(
                urls = usableHtmlFallback.urls,
                siteKey = usableHtmlFallback.siteKey,
                headers = usableHtmlFallback.headers,
                format = usableHtmlFallback.format,
                gate = usableHtmlFallback.gate,
                diagnostics = allDiagnostics,
            )
        }

        if (document.selectFirst("#wp-manga-current-chap") == null && document.selectFirst(".reading-content") == null) {
            throw IOException(CHAPTER_UNAVAILABLE)
        }
        SafeLog.e("pages: all layers failed (${allDiagnostics.joinToString()})")
        throw IOException("$READER_CHANGED [${allDiagnostics.joinToString(", ")}]")
    }
}

@Source
abstract class XXXYaoi : KeiSource() {

    override val supportsFilterFetching = true

    override val supportsRelatedMangas = true

    private val circuitBreaker = OriginCircuitBreaker()

    private val transientRetry by lazy {
        TransientRetryInterceptor(circuitBreaker = circuitBreaker)
    }

    private val imageRecovery by lazy {
        ImageRecoveryInterceptor(
            baseUrl = { baseUrl },
            cache = runtimeCache,
            refreshClearance = { runBlocking { clearance.ensure(force = true) } },
            renewGate = { chain, chapter -> ensureGate(chain, chapter, currentSessionExpiry(chapter.gate.sessionCookie)) },
            healViaWebView = { chapterUrl -> runBlocking { webViewFallback.extractPages(chapterUrl, timeout = 35.seconds) } },
            circuitBreaker = circuitBreaker,
        )
    }

    private val cleanProxyClient: OkHttpClient by lazy {
        buildCleanProxyClient(
            baseClient = client,
            imageRecovery = imageRecovery,
            transientRetry = transientRetry,
        )
    }

    override fun Headers.Builder.configureHeaders() = apply {
        sanitizeBrowserUserAgent(get("User-Agent"))?.let { set("User-Agent", it) }
        removeAll("X-Requested-With")
    }

    override fun OkHttpClient.Builder.configureClient() = apply {
        // Remove the host CloudflareInterceptor: it launches WebView with `; wv` UA and the app's
        // package name in X-Requested-With, triggering Cloudflare hard blocks on 3xyaoi.com.
        interceptors().removeAll { it.javaClass.simpleName == "CloudflareInterceptor" }
        addInterceptor(transientRetry)
        addInterceptor(ImageContentInterceptor())
        addInterceptor(imageRecovery)
        rateLimit(1, 1.seconds)
    }

    @Volatile
    private var libraryConfig: LibraryConfig? = null

    private val runtimeCache = ChapterRuntimeCache()

    private val clearance by lazy {
        CloudflareClearance(
            baseUrl = { baseUrl },
            userAgent = { headers["User-Agent"] },
            cookieJar = { client.cookieJar },
            cleanClient = { cleanProxyClient },
            circuitBreaker = circuitBreaker,
        )
    }

    private val webViewFallback by lazy {
        WebViewReaderFallback(
            baseUrl = { baseUrl },
            userAgent = { headers["User-Agent"] },
            cleanClient = { cleanProxyClient },
            cache = runtimeCache,
            circuitBreaker = circuitBreaker,
        )
    }

    private val gateLock = Any()

    @Volatile
    private var gateExpiry = 0L

    @Volatile
    private var failedGate: Pair<Long, IOException>? = null

    override fun getHomeUrl() = "$baseUrl/biblioteca/"

    override suspend fun getPopularMangaList(page: Int): MangasPage = libraryPage(page)

    override suspend fun getLatestMangaList(page: Int): MangasPage = libraryPage(page, orderby = "latest")

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage = libraryPage(
        page = page,
        orderby = filters.firstInstance<SortFilter>().value,
        search = query.trim(),
        status = filters.firstInstance<StatusFilter>().value,
        genre = filters.firstInstanceOrNull<GenreFilter>()?.value,
    )

    private suspend fun libraryPage(
        page: Int,
        orderby: String? = null,
        search: String = "",
        status: String? = null,
        genre: String? = null,
    ): MangasPage {
        val home = getHomeUrl().toHttpUrl()
        val canUseServerPage = page == 1 && orderby == null && status == null
        // Reuse cached AJAX config on Latest/page 2+ to avoid a redundant GET /biblioteca/ per page.
        val cachedConfig = if (!canUseServerPage) libraryConfig else null
        if (cachedConfig != null) {
            try {
                return postLibrary(cachedConfig, home, page, orderby, search, status, genre)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                if (shouldStopLibraryRetry(e)) throw e
                libraryConfig = null
            } catch (e: Exception) {
                libraryConfig = null
            }
        }
        val initialUrl = home.newBuilder().apply {
            if (search.isNotBlank()) addQueryParameter("search", search)
            if (!genre.isNullOrBlank()) addQueryParameter("genre", genre)
        }.build()
        val document = fetchDocument(initialUrl.toString())
        val totalPages = totalPages(document)
        val cards = parseCatalogCards(document)
        if (canUseServerPage) {
            if (cards.isEmpty() && !hasLibraryMarkup(document) && search.isBlank() && genre.isNullOrBlank()) {
                throw IOException(LIBRARY_CHANGED)
            }
            return MangasPage(cards, totalPages > page)
        }

        val ajax = fetchLibraryAjax(document, home, page, orderby, search, status, genre)
        if (ajax != null) return ajax

        val pageParam = extractPaginationParam(document)
        val fallbackUrl = home.newBuilder().apply {
            if (page > 1) addQueryParameter(pageParam, page.toString())
            if (!orderby.isNullOrBlank()) addQueryParameter("orderby", orderby)
            if (search.isNotBlank()) addQueryParameter("search", search)
            if (!status.isNullOrBlank()) addQueryParameter("status", status)
            if (!genre.isNullOrBlank()) addQueryParameter("genre", genre)
        }.build()
        val fallback = if (fallbackUrl == initialUrl) document else fetchDocument(fallbackUrl.toString())
        val fallbackCards = parseCatalogCards(fallback)
        val resolved = resolvePaginationFallback(page, cards, fallbackCards, totalPages(fallback))
        if (resolved != null) return resolved
        if (fallbackCards.isEmpty() && !hasLibraryMarkup(fallback) && search.isBlank() && genre.isNullOrBlank() && status.isNullOrBlank()) {
            throw IOException(LIBRARY_CHANGED)
        }
        return MangasPage(fallbackCards, totalPages(fallback) > page)
    }

    private suspend fun fetchLibraryAjax(
        document: Document,
        libraryUrl: HttpUrl,
        page: Int,
        orderby: String?,
        search: String,
        status: String?,
        genre: String?,
    ): MangasPage? {
        var sourceDocument = document
        repeat(2) { attempt ->
            val config = libraryConfig ?: decodeLibraryConfig(sourceDocument)?.also {
                libraryConfig = it
                SafeLog.d("library: decoded config (action=${it.ajaxAction}, endpoint=${it.ajaxEndpoint})")
            }
            if (config == null) {
                SafeLog.w("library: could not decode library config on attempt $attempt")
                return null
            }
            try {
                return postLibrary(config, libraryUrl, page, orderby, search, status, genre)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (shouldStopLibraryRetry(e)) throw e
                libraryConfig = null
                if (attempt == 1) {
                    SafeLog.w("library: AJAX failed after retry (${e.message})")
                    throw e
                }
                sourceDocument = fetchDocument(getHomeUrl())
            }
        }
        return null
    }

    private suspend fun postLibrary(
        config: LibraryConfig,
        libraryUrl: HttpUrl,
        page: Int,
        orderby: String?,
        search: String,
        status: String?,
        genre: String?,
    ): MangasPage {
        circuitBreaker.checkOpen()
        clearance.ensure()
        val ajaxPath = config.ajaxEndpoint.trimStart('/')
        val ajaxUrl = baseUrl.toHttpUrl().newBuilder().encodedPath("/$ajaxPath").build()
        client.cookieJar.saveFromResponse(
            ajaxUrl,
            listOf(
                Cookie.Builder()
                    .hostOnlyDomain(ajaxUrl.host)
                    .path("/")
                    .name(config.cookieName)
                    .value(config.cookieValue)
                    .expiresAt(System.currentTimeMillis() + COOKIE_TTL_MS)
                    .build(),
            ),
        )
        val statusValue = status.orEmpty()
        val genreValue = genre.orEmpty()
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("action", config.ajaxAction)
            .addFormDataPart(config.tokenName, config.tokenValue)
            .addFormDataPart(config.checksumName, config.checksum(page, search, statusValue, genreValue).toString())
            .addFormDataPart("search", search)
            .addFormDataPart("status", statusValue)
            .addFormDataPart("genre", genreValue)
            .addFormDataPart("orderby", orderby ?: "latest")
            .addFormDataPart("criador", "0")
            .addFormDataPart("page", page.toString())
            .build()
        // Use ensureSuccess=false to read response.code directly without calling HttpException.getCode(),
        // which throws NoSuchMethodError on Project Nox v0.3.7 and some Mihon forks.
        var (code, cfMitigated, retryAfter, text) = try {
            client.post(ajaxUrl, Fetch.XHR.from(libraryUrl.toString()), body, ensureSuccess = false).use { response ->
                Quad(
                    response.code,
                    response.header("cf-mitigated"),
                    response.header("Retry-After")?.trim()?.toLongOrNull(),
                    response.body.string(),
                )
            }
        } catch (e: IOException) {
            if (shouldStopLibraryRetry(e)) throw e
            throw IOException(LIBRARY_REFUSED, e)
        }
        circuitBreaker.tripFromBodyIfBlocked(text)?.let { throw it }
        if (cfMitigated.equals("challenge", ignoreCase = true) || isCloudflareChallengeBody(text)) {
            throw IOException(CLOUDFLARE_BLOCKED)
        }
        // Fallback to GET if server returns 405 Method Not Allowed on the AJAX endpoint
        if (code == 405) {
            val getUrl = ajaxUrl.newBuilder()
                .addQueryParameter("action", config.ajaxAction)
                .addQueryParameter(config.tokenName, config.tokenValue)
                .addQueryParameter(config.checksumName, config.checksum(page, search, statusValue, genreValue).toString())
                .addQueryParameter("search", search)
                .addQueryParameter("status", statusValue)
                .addQueryParameter("genre", genreValue)
                .addQueryParameter("orderby", orderby ?: "latest")
                .addQueryParameter("criador", "0")
                .addQueryParameter("page", page.toString())
                .build()
            val getResult = client.get(getUrl, Fetch.XHR.from(libraryUrl.toString()), ensureSuccess = false).use { response ->
                Quad(
                    response.code,
                    response.header("cf-mitigated"),
                    response.header("Retry-After")?.trim()?.toLongOrNull(),
                    response.body.string(),
                )
            }
            code = getResult.code
            cfMitigated = getResult.cfMitigated
            retryAfter = getResult.retryAfter
            text = getResult.body
            circuitBreaker.tripFromBodyIfBlocked(text)?.let { throw it }
            if (cfMitigated.equals("challenge", ignoreCase = true) || isCloudflareChallengeBody(text)) {
                throw IOException(CLOUDFLARE_BLOCKED)
            }
        }
        if (code == 429) throw circuitBreaker.tripRateLimit(retryAfter)
        if (code !in 200..299) {
            SafeLog.w("library: AJAX HTTP $code")
            throw IOException("$LIBRARY_REFUSED (HTTP $code)")
        }
        val json = parseJsonOrNull(text) as? JsonObject ?: throw IOException(LIBRARY_REFUSED)
        val success = (json["success"] as? JsonPrimitive)?.booleanOrNull == true
        val data = json["data"] as? JsonObject
        if (!success || data == null) throw IOException(LIBRARY_REFUSED)
        val html = (data["html"] as? JsonPrimitive)?.contentOrNull ?: throw IOException(LIBRARY_REFUSED)
        val currentPage = (data["current_page"] as? JsonPrimitive)?.intOrNull ?: page
        val total = (data["total_pages"] as? JsonPrimitive)?.intOrNull ?: currentPage
        val mangas = parseCatalogCards(html.asJsoup(libraryUrl.toString()))
        SafeLog.d("library: AJAX page=$currentPage/$total count=${mangas.size}")
        return MangasPage(mangas, currentPage < total)
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val url = getMangaUrl(manga)
        val document = fetchDocument(url)
        val details = parseMangaDetails(document).apply { this.url = manga.url }
        val parsedChapters = try {
            parseChapters(document)
        } catch (e: IOException) {
            if (e.message == CLOUDFLARE_BLOCKED || e.isHardBlockError()) throw e
            SafeLog.w("chapters: static/QuickJS parse failed (${e.message}); trying hidden WebView")
            val rendered = webViewFallback.extractRenderedHtml(url) ?: throw e
            parseChapters(rendered.asJsoup(url))
        }
        return SMangaUpdate(details, parsedChapters)
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        val baseHost = baseUrl.toHttpUrl().host
        if (url.host != baseHost || url.pathSegments.firstOrNull() != "bl" || url.pathSegments.size < 2) return null
        val seriesUrl = url.newBuilder().encodedPath("/").addPathSegment("bl").addPathSegment(url.pathSegments[1])
            .addPathSegment("").query(null).build()
        return parseMangaDetails(fetchDocument(seriesUrl.toString())).apply { initialized = true }
    }

    override fun getChapterUrl(chapter: SChapter): String = resolveChapterUrl(baseUrl, chapter)

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterUrl = getChapterUrl(chapter).toHttpUrlOrNull() ?: throw IOException(CHAPTER_UNAVAILABLE)
        val fetch = Fetch.DOCUMENT.from(seriesUrl(chapter).toString())
        val document = fetchDocument(chapterUrl.toString(), fetch)
        if (document.isPermanentBan()) throw circuitBreaker.tripPermanentBan()
        if (document.isCloudflareWafBlock()) throw circuitBreaker.tripWafBlock()
        if (document.isSiteRestricted()) throw circuitBreaker.tripSiteRestricted()
        if (document.isCloudflareChallenge()) throw IOException(CLOUDFLARE_BLOCKED)

        val pipeline = PageExtractionPipeline(
            baseUrl = baseUrl,
            fetchExternalScript = { scriptUrl -> fetchSameOriginScript(scriptUrl, chapterUrl.toString()) },
            webViewFallback = { url -> webViewFallback.extractPages(url) },
        )
        val extraction = pipeline.extract(document, chapterUrl.toString())
        val imagesMeta = ReaderImages(
            siteKey = extraction.siteKey,
            headers = extraction.headers,
            gate = extraction.gate,
        )
        runtimeCache.put(chapterUrl.toString(), imagesMeta)
        val meta = encodeReaderImages(imagesMeta)
        val pageUrl = chapterUrl.newBuilder().fragment(meta).build().toString()
        return extraction.urls.mapIndexed { index, imageUrl -> Page(index, url = pageUrl, imageUrl = imageUrl) }
    }

    override fun getImageRequest(page: Page): Request {
        val pageUrl = page.url.toHttpUrlOrNull()
        val chapterUrl = pageUrl?.newBuilder()?.fragment(null)?.build()
        val images = decodeReaderImages(pageUrl?.fragment)
            ?: chapterUrl?.let { runtimeCache.get(it.toString()) }
        val mergedHeaders = buildMap {
            putAll(runtimeCache.getFallbackHeaders())
            images?.headers?.let(::putAll)
        }
        val gate = images?.gate ?: runtimeCache.getFallbackGate() ?: GateConfig()
        val request = buildImageRequest(page, headers["User-Agent"], mergedHeaders)
        val hasCustomXHeader = mergedHeaders.keys.any {
            it.startsWith("X-", ignoreCase = true) && !it.equals("X-Requested-With", ignoreCase = true)
        }
        val refererPage = chapterUrl?.toString() ?: page.url
        val builder = request.newBuilder()
            .fetch(if (hasCustomXHeader) Fetch.XHR.from(refererPage) else Fetch.IMAGE.from(refererPage))
        if (chapterUrl != null) {
            builder.tag(
                ReaderChapter::class.java,
                ReaderChapter(chapterUrl.toString(), images?.siteKey.orEmpty(), gate),
            )
        }
        return builder.build()
    }

    private suspend fun fetchSameOriginScript(scriptUrl: String, refererUrl: String): String? {
        val target = scriptUrl.toHttpUrlOrNull() ?: return null
        val siteHost = baseUrl.toHttpUrlOrNull()?.host ?: return null
        if (!target.host.equals(siteHost, ignoreCase = true)) return null
        return runCatching {
            client.get(target, Fetch.SCRIPT.from(refererUrl), ensureSuccess = false).use { response ->
                if (response.code in 200..299) response.body.string() else null
            }
        }.getOrNull()
    }

    private fun ensureGate(chain: Interceptor.Chain, chapter: ReaderChapter, rejected: Long?) {
        circuitBreaker.checkOpen()
        val gate = chapter.gate
        synchronized(gateLock) {
            circuitBreaker.checkOpen()
            val now = System.currentTimeMillis() / 1000
            val current = currentSessionExpiry(gate.sessionCookie)
            if (current != null && current != rejected && current > now + SESSION_MARGIN_SECONDS) return
            failedGate?.takeIf { now - it.first < 10L }?.let { throw it.second }
            try {
                runBlocking { clearance.ensure() }
                val token = runBlocking { getTurnstileToken(chapter.url, chapter.siteKey) }
                val expiry = postGate(chain, chapter, buildJsonObject { put(gate.tokenField, token) })
                gateExpiry = expiry
                if ((currentSessionExpiry(gate.sessionCookie) ?: expiry) <= now) throw IOException(GATE_REFUSED)
                failedGate = null
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (e.isHardBlockError()) throw e
                val fallback = try {
                    postGate(chain, chapter, buildJsonObject { put(gate.fallbackField, 1) })
                } catch (fe: Exception) {
                    if (fe.isHardBlockError()) throw fe
                    null
                }
                if (fallback != null) {
                    gateExpiry = fallback
                    failedGate = null
                    return
                }
                val error = e as? IOException ?: IOException(GATE_REFUSED, e)
                failedGate = now to error
                throw error
            }
        }
    }

    private fun postGate(chain: Interceptor.Chain, chapter: ReaderChapter, payload: JsonObject): Long {
        circuitBreaker.checkOpen()
        val endpoint = chapter.gate.endpoint.let { if (it.startsWith("/")) it else "/$it" }
        val gateRequest = Request.Builder()
            .url("$baseUrl$endpoint")
            .headers(headers)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .fetch(Fetch.XHR.from(chapter.url))
            .build()
        return chain.proceed(gateRequest).use { response ->
            val body = response.body.string()
            circuitBreaker.tripFromBodyIfBlocked(body)?.let { throw it }
            if (response.code == 429) {
                throw circuitBreaker.tripRateLimit(response.header("Retry-After")?.trim()?.toLongOrNull())
            }
            if (!response.isSuccessful) {
                SafeLog.w("gate: $endpoint returned HTTP ${response.code}")
                throw IOException("$GATE_REFUSED (HTTP ${response.code})")
            }
            val json = parseJsonOrNull(body) as? JsonObject
            val ok = (json?.get("ok") as? JsonPrimitive)?.booleanOrNull == true
            if (!ok) throw IOException(GATE_REFUSED)
            (json["exp"] as? JsonPrimitive)?.longOrNull
                ?: currentSessionExpiry(chapter.gate.sessionCookie)
                ?: (System.currentTimeMillis() / 1000 + DEFAULT_GATE_SECONDS)
        }
    }

    private fun currentSessionExpiry(cookieName: String): Long? = listOfNotNull(
        sessionExpiryCookie(cookieName),
        sessionExpiryCookie(GateConfig.DEFAULT_SESSION_COOKIE),
        gateExpiry.takeIf { it > 0 },
    ).maxOrNull()

    private fun sessionExpiryCookie(cookieName: String): Long? = client.cookieJar.loadForRequest(baseUrl.toHttpUrl())
        .firstOrNull { it.name == cookieName }
        ?.value
        ?.toLongOrNull()

    override suspend fun getRelatedMangaList(manga: SManga): List<SManga> {
        val document = fetchDocument(getMangaUrl(manga))
        val sameCreators = document.select(".related-manga .related-reading-wrap").mapNotNull { item ->
            val link = item.selectFirst(".widget-title a") ?: item.selectFirst("a[href]") ?: return@mapNotNull null
            val path = link.seriesPath() ?: return@mapNotNull null
            val title = link.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                ?: item.selectFirst("img")?.attrOrNull("alt")?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            SManga(url = path, title = title, thumbnailUrl = item.selectFirst("img")?.cover())
        }
        val scanWorks = document.select("a.xyaoi-scan-work-item").mapNotNull { link ->
            val path = link.seriesPath() ?: return@mapNotNull null
            val title = link.attrOrNull("title")?.takeIf { it.isNotBlank() }
                ?: link.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            SManga(url = path, title = title, thumbnailUrl = link.selectFirst("img")?.cover())
        }
        return (sameCreators + scanWorks).distinctBy { it.url }
    }

    override fun getFilterList(data: JsonElement?): FilterList {
        val genres = (data as? JsonArray)?.mapNotNull { entry ->
            val obj = entry as? JsonObject ?: return@mapNotNull null
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val slug = (obj["slug"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Genre(name, slug)
        }.orEmpty()
        return FilterList(
            buildList {
                add(SortFilter())
                add(StatusFilter())
                if (genres.isNotEmpty()) add(GenreFilter(genres))
            },
        )
    }

    override suspend fun fetchFilterData(): JsonElement {
        val document = fetchDocument(getHomeUrl())
        if (document.isPermanentBan()) throw circuitBreaker.tripPermanentBan()
        if (document.isCloudflareWafBlock()) throw circuitBreaker.tripWafBlock()
        if (document.isSiteRestricted()) throw circuitBreaker.tripSiteRestricted()
        if (document.isCloudflareChallenge()) throw IOException(CLOUDFLARE_BLOCKED)
        return buildJsonArray {
            document.select("[data-genre]").mapNotNull { element ->
                val slug = element.attrOrNull("data-genre")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val name = element.selectFirst("span:not(.xyaoi-genre-count)")?.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: element.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return@mapNotNull null
                Genre(name, slug)
            }.distinctBy { it.slug }.forEach { genre ->
                add(
                    buildJsonObject {
                        put("name", genre.name)
                        put("slug", genre.slug)
                    },
                )
            }
        }
    }

    private suspend fun fetchDocument(url: String, fetch: Fetch = Fetch.DOCUMENT): Document {
        circuitBreaker.checkOpen()
        clearance.ensure()
        return try {
            fetchDocumentAttempt(url, fetch)
        } catch (e: IOException) {
            if (!isRetryableCloudflareError(e)) throw e
            clearance.ensure(force = true)
            fetchDocumentAttempt(url, fetch)
        }
    }

    private suspend fun fetchDocumentAttempt(url: String, fetch: Fetch): Document {
        // Read response.code directly (ensureSuccess=false) to avoid HttpException.getCode()
        // NoSuchMethodError across Project Nox and Mihon forks.
        val (code, cfMitigated, retryAfter, body) = client.get(url, fetch, ensureSuccess = false).use { response ->
            listOf(response.code, response.header("cf-mitigated"), response.header("Retry-After"), response.body.string())
        }.let { Quad(it[0] as Int, it[1] as String?, (it[2] as String?)?.trim()?.toLongOrNull(), it[3] as String) }
        circuitBreaker.tripFromBodyIfBlocked(body)?.let { throw it }
        if (code == 429) throw circuitBreaker.tripRateLimit(retryAfter)
        if (cfMitigated.equals("challenge", ignoreCase = true) || isCloudflareChallengeBody(body)) {
            throw IOException(CLOUDFLARE_BLOCKED)
        }
        if (code == 403 || code == 503) throw IOException(CLOUDFLARE_BLOCKED)
        if (code !in 200..299) throw IOException("Erro HTTP $code ao acessar o site")
        val document = body.asJsoup(url)
        if (document.isPermanentBan()) throw circuitBreaker.tripPermanentBan()
        if (document.isCloudflareWafBlock()) throw circuitBreaker.tripWafBlock()
        if (document.isSiteRestricted()) throw circuitBreaker.tripSiteRestricted()
        if (document.isCloudflareChallenge()) throw IOException(CLOUDFLARE_BLOCKED)
        return document
    }

    private data class Quad(val code: Int, val cfMitigated: String?, val retryAfter: Long?, val body: String)

    private fun Throwable.isHardBlockError(): Boolean = generateSequence(this) { it.cause }.any { cause ->
        val msg = cause.message
        msg == SITE_PERMANENT_BAN ||
            msg == CLOUDFLARE_WAF_BLOCKED ||
            msg == SITE_RESTRICTED ||
            msg == RATE_LIMITED ||
            msg == WEBVIEW_UPDATE_REQUIRED
    }

    private fun seriesUrl(chapter: SChapter): HttpUrl {
        val mangaPath = chapter.memo.getStringOrNull("mangaPath") ?: return baseUrl.toHttpUrl()
        return baseUrl.toHttpUrl().newBuilder().encodedPath(mangaPath).build()
    }

    internal class ReaderChapter(val url: String, val siteKey: String, val gate: GateConfig)

    companion object {
        private const val SESSION_MARGIN_SECONDS = 120L
        private const val DEFAULT_GATE_SECONDS = 3600L
        private const val COOKIE_TTL_MS = 7L * 24 * 60 * 60 * 1000
        private const val LIBRARY_REFUSED = "A biblioteca do site recusou o pedido, tente novamente"
        private const val GATE_REFUSED = "O site não liberou as imagens do capítulo, tente novamente"
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
    }
}

internal fun buildCleanProxyClient(
    baseClient: OkHttpClient,
    imageRecovery: Interceptor? = null,
    transientRetry: Interceptor? = null,
): OkHttpClient = baseClient.newBuilder().apply {
    // Keep TaggingInterceptor and RateLimitInterceptor so hidden WebView proxied GETs still obey 1/1s.
    interceptors().removeAll {
        (imageRecovery != null && it === imageRecovery) ||
            (transientRetry != null && it === transientRetry) ||
            it is ImageRecoveryInterceptor ||
            it is TransientRetryInterceptor ||
            it is ImageContentInterceptor
    }
}.build()

internal fun shouldStopLibraryRetry(error: Throwable): Boolean = generateSequence(error) { it.cause }.any { cause ->
    val msg = cause.message
    msg == SITE_PERMANENT_BAN ||
        msg == CLOUDFLARE_WAF_BLOCKED ||
        msg == SITE_RESTRICTED ||
        msg == RATE_LIMITED ||
        msg == WEBVIEW_UPDATE_REQUIRED ||
        msg == CLOUDFLARE_BLOCKED
}

internal fun parseCatalogCards(document: Document): List<SManga> {
    val preferred = document.select("a.xyaoi-card-thumb-link, a.xyaoi-card-link")
    val links = preferred.ifEmpty { document.select("a[href]:has(img)") }
    return links.mapNotNull { link ->
        val path = link.seriesPath() ?: return@mapNotNull null
        val image = link.selectFirst("img") ?: return@mapNotNull null
        val title = image.attrOrNull("alt")?.takeIf { it.isNotBlank() }
            ?: link.parent()?.selectFirst("a[href]:not(.xyaoi-card-thumb-link)")?.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            ?: link.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            ?: return@mapNotNull null
        SManga(
            url = path,
            title = title,
            thumbnailUrl = image.cover(),
            status = (link.selectFirst("[class*=status]")?.text()).toStatus(),
        )
    }.distinctBy { it.url }
}

internal fun resolvePaginationFallback(
    page: Int,
    firstPageCards: List<SManga>,
    fallbackCards: List<SManga>,
    totalPages: Int,
): MangasPage? {
    if (page > 1 && firstPageCards.isNotEmpty() && fallbackCards.map { it.url } == firstPageCards.map { it.url }) {
        SafeLog.w("library: fallback GET ignored page param for page=$page (duplicate page 1); stopping pagination")
        return MangasPage(emptyList(), false)
    }
    if (page > 1 && fallbackCards.isEmpty() && totalPages <= page) {
        return MangasPage(emptyList(), false)
    }
    return null
}

internal fun parseMangaDetails(document: Document): SManga {
    val location = document.location().toHttpUrlOrNull()
        ?: document.baseUri().toHttpUrlOrNull()
        ?: throw IOException("Não foi possível identificar a obra (layout alterado)")
    val title = document.selectFirst("h1")?.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        ?: document.selectFirst("meta[property=og:title]")?.attrOrNull("content")?.trim()?.takeIf { it.isNotEmpty() }
        ?: throw IOException("Não foi possível ler os detalhes da obra (layout alterado)")
    val synopsis = document.selectFirst(".xyaoi-synopsis-text, .summary_content, .entry-content")
    return SManga(
        url = location.encodedPath,
        title = title,
        author = document.select("a[href*=/author/]").eachText().joinToString().trim().ifEmpty { null },
        artist = document.select("a[href*=/artist/]").eachText().joinToString().trim().ifEmpty { null },
        status = document.property("STATUS").toStatus(),
        thumbnailUrl = document.selectFirst(".xyaoi-cover-img, meta[property=og:image]")?.let { element ->
            if (element.tagName() == "meta") element.attrOrNull("content") else element.cover()
        },
        description = MarkdownDescription.Builder()
            .description(synopsis)
            .field("Lançamento", document.property("LANÇAMENTO"))
            .field("Classificação", document.property("CLASSIFICAÇÃO"))
            .field("Info", document.property("INFO"))
            .altTitles(
                document.selectFirst("#xyaoi-alt-content, .xyaoi-alt-titles-body")?.text()
                    ?.split(ALT_TITLE_SEPARATOR)?.map(String::trim)?.filter(String::isNotEmpty).orEmpty(),
                "Nomes alternativos",
            )
            .build(),
        genres = buildList {
            document.property("TIPO")?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
            addAll(document.select("a[rel=tag][href*='?genre=']").eachText().map(String::trim).filter(String::isNotEmpty))
        }.distinct(),
    )
}

internal fun parseChapters(
    document: Document,
    jsEvaluator: JsEvaluator = defaultQuickJsEvaluator,
): List<SChapter> {
    if (document.isPermanentBan()) throw IOException(SITE_PERMANENT_BAN)
    if (document.isCloudflareWafBlock()) throw IOException(CLOUDFLARE_WAF_BLOCKED)
    if (document.isSiteRestricted()) throw IOException(SITE_RESTRICTED)
    if (document.isCloudflareChallenge()) throw IOException(CLOUDFLARE_BLOCKED)

    val mangaUrl = document.location().toHttpUrlOrNull()
        ?: document.baseUri().toHttpUrlOrNull()
        ?: return emptyList()
    val mangaPath = mangaUrl.encodedPath
    val scan = document.property("SCAN")?.trim()?.takeIf { it.isNotEmpty() }

    // Tiered exclusive selection: NEVER mix sort/control links inside `.xyaoi-chapters-wrapper`
    // with real chapter rows (fixes "Inverter Ordem" overriding "Capítulo 16" in Ballerino).
    val tier1 = document.select("a.xyaoi-chapter-row")
    val tier2 = if (tier1.isEmpty()) {
        document.select(
            ".wp-manga-chapter a, .chapter-item a, a.xyaoi-chap-link, [class*=chapter-list] a, [id*=chapter] a, [data-chapter] a, .xyaoi-chapters-wrapper li a",
        ).filterNot { it.isUiControlElement() }
    } else {
        emptyList()
    }
    val explicitRows = tier1.ifEmpty { tier2 }
    val rows = explicitRows.ifEmpty {
        val directLinks = document.select("a[href]")
            .filter { chapterSlugFromHref(it, mangaUrl, mangaPath) != null && !it.isUiControlElement() }
        val listContainers = directLinks.mapNotNull { it.parent()?.parent() }.toSet()
        val siblingDataLinks = listContainers.flatMap { container ->
            container.select("a[href]").filter { link ->
                !link.isUiControlElement() &&
                    link.attributes().any { attr -> attr.key.startsWith("data-", ignoreCase = true) && attr.value.isNotBlank() }
            }
        }
        (directLinks + siblingDataLinks).distinct()
    }

    val keys = chapterAttributeKeys(document, rows)
    val cbcSpecs = extractChainedXorSpecs(document)
    val allElements by lazy { document.getAllElements() }
    val qjsDecoded by lazy { decodeChapterLinksQuickJs(document, jsEvaluator) }

    val chapters = rows.mapNotNull { row ->
        val decodedItem = decodeChapterItem(row, keys, cbcSpecs)
        val qjsEntry = if (decodedItem == null && chapterSlugFromHref(row, mangaUrl, mangaPath) == null) {
            val rowIdx = allElements.indexOf(row)
            val parentIdx = row.parent()?.let { allElements.indexOf(it) } ?: -1
            qjsDecoded[rowIdx] ?: qjsDecoded[parentIdx]
        } else {
            null
        }
        val slug = chapterSlugFromHref(row, mangaUrl, mangaPath)
            ?: decodedItem?.second?.takeIf { it.isNotBlank() }
            ?: chapterSlugFromAttributes(row, keys, cbcSpecs, mangaUrl, mangaPath)
            ?: qjsEntry?.first?.let { chapterSlugFromUrl(it, mangaUrl, mangaPath) }
            ?: qjsEntry?.second?.takeIf { it.isNotBlank() }
            ?: return@mapNotNull null
        val name = chapterName(row)?.takeUnless(::isUiControlChapterLabel)
            ?: decodedItem?.third?.takeIf { it.isNotBlank() }?.takeUnless(::isUiControlChapterLabel)
            ?: qjsEntry?.third?.takeIf { it.isNotBlank() }?.takeUnless(::isUiControlChapterLabel)
            ?: return@mapNotNull null
        SChapter(
            url = slug,
            name = name,
            number = parseChapterNumber(name, slug).let {
                when {
                    it == -2f -> null
                    !it.isFinite() || it < 0f -> Double.NaN
                    else -> it.toString().toDouble()
                }
            },
            scanlators = listOfNotNull(scan),
            dateUpload = parseDate(row.selectFirst("time")?.textOrNull()?.trim()),
            thumbnail = row.selectFirst(".xyaoi-chapter-thumb-wrapper:not(.has-fallback) img")?.cover()?.let { SChapter.Thumbnail(it) },
            memo = buildJsonObject { put("mangaPath", mangaPath) },
        )
    }.distinctBy { it.url }

    if (explicitRows.isNotEmpty() && chapters.isEmpty()) {
        throw IOException("Não foi possível ler a lista de capítulos do site (${explicitRows.size} linhas encontradas)")
    }
    return chapters
}

private fun chapterAttributeKeys(document: Document, rows: List<Element>): List<String> {
    val keys = LinkedHashSet<String>()
    val containers = buildList {
        document.select(".xyaoi-chapters-wrapper, [class*=chapter]").forEach(::add)
        rows.firstOrNull()?.parents()?.take(4)?.forEach(::add)
    }
    fun collectFrom(el: Element) {
        for (attr in el.attributes()) {
            if (attr.key.startsWith("data-", ignoreCase = true) &&
                attr.value.isNotBlank() &&
                !isHexString(attr.value) &&
                attr.value.length in 6..128
            ) {
                keys += attr.value.trim()
            }
        }
    }
    containers.forEach(::collectFrom)
    // Also scan elements matching any `data-` key referenced via querySelector in inline scripts
    val hasDocKeyLookup = document.select("script:not([src]):not([type=application/ld+json])")
        .any { it.data().contains("querySelector('['") || it.data().contains("querySelector(\"[\"") }
    if (hasDocKeyLookup) {
        document.getAllElements().forEach(::collectFrom)
    }
    return keys.toList()
}

private fun chapterSlugFromHref(row: Element, mangaUrl: HttpUrl, mangaPath: String): String? {
    val href = row.absUrl("href").ifBlank { row.attrOrNull("href").orEmpty() }
    return chapterSlugFromUrl(href, mangaUrl, mangaPath)
}

private fun chapterSlugFromAttributes(
    row: Element,
    keys: List<String>,
    cbcSpecs: List<ChainedXorSpec>,
    mangaUrl: HttpUrl,
    mangaPath: String,
): String? {
    for (attribute in row.attributes()) {
        val value = attribute.value.trim()
        if (value.isEmpty()) continue
        val candidates = buildList {
            if (value.startsWith("/") || value.startsWith("http://", true) || value.startsWith("https://", true)) add(value)
            if (isHexString(value) && keys.isNotEmpty()) {
                decodeChapterHexCandidate(value, keys, cbcSpecs)?.let(::add)
            }
            decodeReversedBase64(value)?.let(::add)
        }
        candidates.firstNotNullOfOrNull { chapterSlugFromUrl(it, mangaUrl, mangaPath) }?.let { return it }
    }
    return null
}

private fun decodeChapterItem(
    row: Element,
    keys: List<String>,
    cbcSpecs: List<ChainedXorSpec>,
): Triple<String?, String?, String?>? {
    if (keys.isEmpty()) return null
    val parent = row.parent()
    val elements = listOfNotNull(parent, row)
    for (element in elements) {
        for (attribute in element.attributes()) {
            if (!attribute.key.startsWith("data-", ignoreCase = true)) continue
            val value = attribute.value.trim()
            if (!isHexString(value) || value.length < 16) continue
            val decoded = decodeChapterHexCandidate(value, keys, cbcSpecs) ?: continue
            val json = parseJsonOrNull(decoded) as? JsonArray ?: continue
            val values = json.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            if (values.size >= 3) return Triple(values[0], values[1], values[2])
        }
    }
    return null
}

private fun chapterSlugFromUrl(value: String, mangaUrl: HttpUrl, mangaPath: String): String? {
    val url = value.trim().toHttpUrlOrNull() ?: return null
    if (url.host != mangaUrl.host) return null
    val path = url.encodedPath
    if (!path.startsWith(mangaPath) || path == mangaPath) return null
    val slug = path.removePrefix(mangaPath).trimEnd('/')
    if (slug.isEmpty() || '/' in slug) return null
    return slug
}

private fun Element.isUiControlElement(): Boolean {
    if (attrOrNull("role")?.equals("button", ignoreCase = true) == true) return true
    val cls = className().lowercase()
    if (UI_CONTROL_CLASS_KEYWORDS.any { it in cls }) return true
    val txt = textOrNull()?.trim().orEmpty()
    return txt.isNotEmpty() && isUiControlChapterLabel(txt)
}

internal fun isUiControlChapterLabel(text: String): Boolean {
    val normalized = text.trim().lowercase()
    if (normalized.isEmpty()) return true
    // Always preserve labels that explicitly carry a chapter marker
    if (CHAPTER_MARKER_REGEX.containsMatchIn(normalized)) return false
    return UI_CONTROL_LABELS.any { normalized == it || normalized.contains(it) }
}

private val UI_CONTROL_CLASS_KEYWORDS = listOf("sort", "order", "filter", "toggle", "btn", "button")
private val UI_CONTROL_LABELS = listOf(
    "inverter ordem",
    "ordem crescente",
    "ordem decrescente",
    "ordenar",
    "filtrar",
    "ler primeiro",
    "ler último",
    "ler ultimo",
    "primeiro",
    "último",
    "ultimo",
    "ver todos",
    "carregar mais",
    "buscar capítulo",
    "buscar capitulo",
    "marcar como lido",
    "anterior",
    "próximo",
    "proximo",
)
private val CHAPTER_MARKER_REGEX = Regex("""\b(cap(?:[ií]tulo)?\.?\s*\d+|ch(?:apter)?\.?\s*\d+|ep(?:is[oó]dio)?\.?\s*\d+|extra|side|pr[oó]logo|especial)\b""")

private fun chapterName(row: Element): String? {
    val spans = row.select("header > span").filterNot { span ->
        span.classNames().any { it.startsWith("xyaoi-chap-") } ||
            span.text().trim().equals("NOVO", true) ||
            span.text().trim().equals("Lido", true) ||
            span.text().trim().contains("Parou aqui", true)
    }
    val fromSpans = spans.joinToString(" ") { it.text().trim() }.trim()
    if (fromSpans.isNotEmpty()) return fromSpans
    return row.selectFirst("header > *")?.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        ?: row.attrOrNull("title")?.trim()?.takeIf { it.isNotEmpty() }
        ?: row.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
}

internal fun parseChapterNumber(name: String?, slug: String?): Float {
    val sources = listOfNotNull(name, slug)
    val labeled = Regex("""(?i)cap[ií]tulo\s*(\d+(?:[.,]\d+)?)""")
    val compact = Regex("""(?i)(?:^|[-_/])cap(?:itulo)?[-_ ]*(\d+(?:[.,]\d+)?)""")
    for (source in sources) {
        labeled.find(source)?.groupValues?.get(1)?.replace(',', '.')?.toFloatOrNull()?.let { return it }
        compact.find(source)?.groupValues?.get(1)?.replace(',', '.')?.toFloatOrNull()?.let { return it }
    }
    return Regex("""\d+(?:\.\d+)?""").find(slug.orEmpty())?.value?.toFloatOrNull() ?: -1.0f
}

internal fun parseDate(date: String?): Long {
    val value = date?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return 0L
    val amount = AGO_REGEX.find(value)?.groupValues?.get(1)?.toLongOrNull() ?: return DATE_FORMAT.tryParseDate(value, SITE_ZONE)
    val unit = when {
        "minuto" in value -> ChronoUnit.MINUTES
        "hora" in value -> ChronoUnit.HOURS
        "dia" in value -> ChronoUnit.DAYS
        else -> return 0L
    }
    return ZonedDateTime.now(ZoneOffset.UTC).minus(amount, unit).toInstant().toEpochMilli()
}

private fun Document.property(label: String): String? = selectFirst(":matchesOwn(^$label$) + *:not(:containsOwn(Não informado))")?.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }

private fun Element.seriesPath(): String? {
    val url = absUrl("href").toHttpUrlOrNull() ?: attrOrNull("href")?.toHttpUrlOrNull() ?: return null
    return url.encodedPath.takeIf { SERIES_PATH.matches(it) }
}

private fun Element.cover(): String? = coverImageUrl()?.replace(RESIZED_REGEX, "")

internal fun String?.toStatus(): SManga.Status {
    val status = this?.lowercase() ?: return SManga.Status.UNKNOWN
    return when {
        "andamento" in status -> SManga.Status.ONGOING
        "conclu" in status -> SManga.Status.COMPLETED
        "hiatus" in status || "hiato" in status -> SManga.Status.ON_HIATUS
        else -> SManga.Status.UNKNOWN
    }
}

internal fun resolveChapterUrl(baseUrl: String, chapter: SChapter): String {
    val rawUrl = chapter.url.trim()
    if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) return rawUrl
    if (rawUrl.startsWith("/")) return baseUrl.trimEnd('/') + rawUrl
    val mangaPath = chapter.memo.getStringOrNull("mangaPath") ?: throw IOException("Atualize a lista de capítulos")
    return baseUrl.toHttpUrl().newBuilder().encodedPath(mangaPath).addPathSegment(rawUrl.trim('/')).addPathSegment("").build().toString()
}

internal fun buildImageRequest(
    page: Page,
    userAgent: String?,
    siteHeaders: Map<String, String> = emptyMap(),
): Request {
    require('\n' !in page.url && '\r' !in page.url) { "XXX Yaoi: referência de capítulo inválida." }
    val rawUrl = page.url.toHttpUrlOrNull()
        ?: throw IllegalArgumentException("XXX Yaoi: referência de capítulo inválida.")
    require(rawUrl.username.isEmpty() && rawUrl.password.isEmpty()) { "XXX Yaoi: referência de capítulo inválida." }
    val chapterUrl = rawUrl.newBuilder().fragment(null).build()
    val rawImageUrl = page.imageUrl?.trim()
        ?.takeIf { it.isNotEmpty() && '\n' !in it && '\r' !in it }
        ?: throw IllegalArgumentException("XXX Yaoi: endereço de imagem inválido.")
    val imageUrl = rawImageUrl.toHttpUrlOrNull()
        ?.takeIf { (it.scheme == "http" || it.scheme == "https") && it.username.isEmpty() && it.password.isEmpty() }
        ?: throw IllegalArgumentException("XXX Yaoi: endereço de imagem inválido.")
    return Request.Builder()
        .url(imageUrl)
        .headers(
            Headers.Builder().apply {
                userAgent?.let { set("User-Agent", it) }
                set("Accept", "image/*")
                set("Referer", chapterUrl.toString())
                siteHeaders.forEach { (name, value) ->
                    if (name.isNotBlank() && '\n' !in name && '\r' !in name && '\n' !in value && '\r' !in value) {
                        add(name, value)
                    }
                }
            }.build(),
        )
        .get()
        .build()
}

internal class TransientRetryInterceptor(
    private val maxRetries: Int = 2,
    private val maxRateLimitRetries: Int = 1,
    private val circuitBreaker: OriginCircuitBreaker? = null,
    private val sleepMs: (Long) -> Unit = { Thread.sleep(it) },
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        circuitBreaker?.checkOpen()
        val request = chain.request()
        var attempt = 0
        var rateLimitAttempts = 0
        var response = chain.proceed(request)
        if (request.method != "GET") return response
        while (attempt < maxRetries && response.code in RETRY_CODES && !chain.call().isCanceled()) {
            if (response.code == 403 || response.code == 503) {
                val snippet = runCatching { response.peekBody(8192).string() }.getOrDefault("")
                circuitBreaker?.tripFromBodyIfBlocked(snippet)?.let {
                    response.close()
                    throw it
                }
            }
            if (response.isCloudflareChallengeResponse()) break
            if (response.code == 429) {
                val retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()
                if (retryAfter != null && retryAfter > MAX_INLINE_RETRY_AFTER_SECONDS) {
                    response.close()
                    throw circuitBreaker?.tripRateLimit(retryAfter) ?: IOException(RATE_LIMITED)
                }
                val allowedForThis429 = if (retryAfter != null) maxRetries else maxRateLimitRetries
                if (rateLimitAttempts >= allowedForThis429) {
                    response.close()
                    throw circuitBreaker?.tripRateLimit(retryAfter) ?: IOException(RATE_LIMITED)
                }
                rateLimitAttempts++
            }
            val waitMs = retryDelayMs(response, attempt)
            response.close()
            attempt++
            sleepMs(waitMs)
            circuitBreaker?.checkOpen()
            if (chain.call().isCanceled()) throw IOException("Request canceled")
            response = chain.proceed(request)
        }
        if (response.code == 403 || response.code == 503) {
            val snippet = runCatching { response.peekBody(8192).string() }.getOrDefault("")
            circuitBreaker?.tripFromBodyIfBlocked(snippet)?.let {
                response.close()
                throw it
            }
        }
        return response
    }

    private fun Response.isCloudflareChallengeResponse(): Boolean {
        if (header("cf-mitigated") == "challenge") return true
        if (code != 403 && code != 503) return false
        val snippet = runCatching { peekBody(4096).string() }.getOrDefault("")
        return "_cf_chl_opt" in snippet || "Just a moment" in snippet
    }

    private fun retryDelayMs(response: Response, attempt: Int): Long {
        val retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()
        if (retryAfter != null && retryAfter in 1..MAX_INLINE_RETRY_AFTER_SECONDS) return retryAfter * 1000L
        return if (attempt == 0) 400L else 900L
    }

    companion object {
        private const val MAX_INLINE_RETRY_AFTER_SECONDS = 10L
        private val RETRY_CODES = setOf(429, 502, 503, 504)
    }
}

internal class ImageRecoveryInterceptor(
    private val baseUrl: () -> String,
    private val cache: ChapterRuntimeCache,
    private val refreshClearance: () -> Unit,
    private val renewGate: (Interceptor.Chain, XXXYaoi.ReaderChapter) -> Unit,
    private val healViaWebView: (String) -> ReaderExtraction?,
    private val circuitBreaker: OriginCircuitBreaker = OriginCircuitBreaker(),
) : Interceptor {
    private val recoveryLock = Any()

    @Volatile
    private var recoveryEpoch = 0L

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val chapter = request.tag(XXXYaoi.ReaderChapter::class.java) ?: return chain.proceed(request)
        circuitBreaker.checkOpen()

        val epochBefore = recoveryEpoch
        var response = try {
            chain.proceed(request)
        } catch (e: IOException) {
            if (!isRetryableCloudflareError(e)) throw e
            synchronized(recoveryLock) {
                circuitBreaker.checkOpen()
                if (recoveryEpoch == epochBefore) {
                    refreshClearance()
                    recoveryEpoch++
                }
            }
            chain.proceed(request)
        }

        val isChallenge = response.header("cf-mitigated")?.equals("challenge", ignoreCase = true) == true
        if (!isChallenge && !needsRecovery(response)) return response

        // Immediately detect permanent ban / WAF hard block / site restriction — ZERO retries/WebViews.
        val snippet = runCatching { response.peekBody(8192).string() }.getOrDefault("")
        circuitBreaker.tripFromBodyIfBlocked(snippet)?.let {
            response.close()
            throw it
        }

        val firstCode = response.code
        response.close()
        val requestCustomHeaders = request.headers.toMultimap()
            .filterKeys { it.startsWith("X-", ignoreCase = true) && !it.equals("X-Requested-With", ignoreCase = true) }
            .mapValues { it.value.firstOrNull().orEmpty() }

        var leaderSucceededResponse: Response? = null
        var leaderUpdatedHeaders = false
        var leaderLastCode = firstCode

        // Single-flight recovery per origin: only ONE thread runs CF/gate/WebView heal; followers
        // wait on recoveryLock and either fail fast (circuit breaker) or reuse freshly learned state.
        synchronized(recoveryLock) {
            circuitBreaker.checkOpen()
            if (recoveryEpoch == epochBefore) {
                try {
                    if (isChallenge) {
                        SafeLog.d("image: CF challenge on ${request.url.encodedPath}; running single-flight clearance")
                        refreshClearance()
                        val retried = chain.proceed(request)
                        if (checkHardBlockAndThrow(retried)) return retried
                        if (retried.header("cf-mitigated")?.equals("challenge", ignoreCase = true) == true) {
                            retried.close()
                            throw IOException(CLOUDFLARE_BLOCKED)
                        }
                        if (!needsRecovery(retried)) {
                            leaderSucceededResponse = retried
                        } else {
                            leaderLastCode = retried.code
                            retried.close()
                        }
                    } else {
                        cache.invalidate(chapter.url, requestCustomHeaders)

                        // Stage 1 (single-flight): Renew dynamic Turnstile gate (1x)
                        if (chapter.siteKey.isNotBlank()) {
                            SafeLog.d("image: HTTP $firstCode on ${request.url.encodedPath}; single-flight gate renew ${chapter.gate.endpoint}")
                            runCatching { renewGate(chain, chapter) }.onFailure { if (it is IOException && it.message in HARD_BLOCK_MESSAGES) throw it }
                            val gateResp = chain.proceed(request)
                            if (checkHardBlockAndThrow(gateResp)) return gateResp
                            if (gateResp.header("cf-mitigated")?.equals("challenge", ignoreCase = true) == true) {
                                gateResp.close()
                                throw IOException(CLOUDFLARE_BLOCKED)
                            }
                            if (!needsRecovery(gateResp)) {
                                leaderSucceededResponse = gateResp
                            } else {
                                leaderLastCode = gateResp.code
                                gateResp.close()
                            }
                        }

                        // Stage 2 (single-flight): Layer 3 WebView self-heal (cooldown per chapter & origin)
                        if (leaderSucceededResponse == null &&
                            leaderLastCode in RECOVERABLE_HTTP_CODES &&
                            cache.tryAcquireWebViewHeal(chapter.url)
                        ) {
                            SafeLog.w("image: HTTP $leaderLastCode persisted; single-flight WebView self-heal for chapter")
                            val healed = try {
                                healViaWebView(chapter.url)
                            } catch (e: IOException) {
                                if (e.message in HARD_BLOCK_MESSAGES) throw e
                                null
                            } catch (_: Throwable) {
                                null
                            }
                            if (healed != null) {
                                cache.put(chapter.url, ReaderImages(healed.siteKey, healed.headers, healed.gate))
                                leaderUpdatedHeaders = healed.headers.isNotEmpty()
                                val healedReq = applyHeaders(
                                    request.newBuilder().header("Referer", "${origin(baseUrl())}/"),
                                    requestCustomHeaders.keys,
                                    healed.headers,
                                ).build()
                                val healedResp = chain.proceed(healedReq)
                                if (checkHardBlockAndThrow(healedResp)) return healedResp
                                if (!needsRecovery(healedResp)) {
                                    leaderSucceededResponse = healedResp
                                } else {
                                    leaderLastCode = healedResp.code
                                    healedResp.close()
                                }
                            }
                        }
                    }
                } finally {
                    recoveryEpoch++
                }
            }
        }

        leaderSucceededResponse?.let { return it }

        // Follower (or leader without healed response): at most ONE retry using updated cache/root Referer.
        circuitBreaker.checkOpen()
        val updatedHeaders = cache.get(chapter.url)?.headers ?: cache.getFallbackHeaders()
        val retryBuilder = request.newBuilder()
        if (!leaderUpdatedHeaders && updatedHeaders.isEmpty()) {
            retryBuilder.header("Referer", "${origin(baseUrl())}/")
        } else {
            applyHeaders(retryBuilder, requestCustomHeaders.keys, updatedHeaders)
        }
        val finalResp = chain.proceed(retryBuilder.build())
        if (checkHardBlockAndThrow(finalResp)) return finalResp
        if (finalResp.header("cf-mitigated")?.equals("challenge", ignoreCase = true) == true) {
            finalResp.close()
            throw IOException(CLOUDFLARE_BLOCKED)
        }
        if (!needsRecovery(finalResp)) return finalResp
        val finalCode = finalResp.code
        finalResp.close()
        SafeLog.w("image: failed after single-flight recovery (HTTP $finalCode)")
        throw IOException("Falha ao carregar imagem (HTTP $finalCode) após recuperação controlada")
    }

    private fun checkHardBlockAndThrow(response: Response): Boolean {
        if (response.code == 403 || response.code == 503 || response.header("Content-Type")?.lowercase().orEmpty().startsWith("text/")) {
            val snippet = runCatching { response.peekBody(8192).string() }.getOrDefault("")
            circuitBreaker.tripFromBodyIfBlocked(snippet)?.let {
                response.close()
                throw it
            }
        }
        return false
    }

    private fun applyHeaders(
        builder: Request.Builder,
        staleKeys: Set<String>,
        newHeaders: Map<String, String>,
    ): Request.Builder {
        staleKeys.forEach { builder.removeHeader(it) }
        newHeaders.forEach { (name, value) ->
            if (name.isNotBlank() && value.isNotBlank() && '\n' !in name && '\r' !in name && '\n' !in value && '\r' !in value) {
                builder.header(name, value)
            }
        }
        return builder
    }

    private fun needsRecovery(response: Response): Boolean {
        if (response.code in RECOVERABLE_HTTP_CODES) return true
        if (!response.isSuccessful) return false
        val contentType = response.header("Content-Type")?.lowercase().orEmpty()
        return contentType.startsWith("text/") || "application/xhtml" in contentType || "application/json" in contentType
    }

    companion object {
        private val RECOVERABLE_HTTP_CODES = setOf(401, 403, 410)
        private val HARD_BLOCK_MESSAGES = setOf(
            SITE_PERMANENT_BAN,
            CLOUDFLARE_WAF_BLOCKED,
            SITE_RESTRICTED,
            RATE_LIMITED,
            WEBVIEW_UPDATE_REQUIRED,
        )
    }
}

internal fun hasValidImageMagicBytes(bytes: ByteArray): Boolean {
    if (bytes.size < 12) return false
    // JPEG: FF D8 FF
    if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) return true
    // PNG: 89 50 4E 47 0D 0A 1A 0A
    if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() &&
        bytes[3] == 0x47.toByte() && bytes[4] == 0x0D.toByte() && bytes[5] == 0x0A.toByte() &&
        bytes[6] == 0x1A.toByte() && bytes[7] == 0x0A.toByte()
    ) {
        return true
    }
    // GIF87a / GIF89a
    if (bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte() &&
        bytes[3] == '8'.code.toByte() && (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
        bytes[5] == 'a'.code.toByte()
    ) {
        return true
    }
    // WebP: RIFF....WEBP
    if (bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte() &&
        bytes[3] == 'F'.code.toByte() && bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
        bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
    ) {
        return true
    }
    // AVIF/HEIF: ....ftyp(avif|avis|heic|mif1)
    if (bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() && bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()) {
        val brand = String(bytes, 8, 4, Charsets.US_ASCII).lowercase()
        if (brand == "avif" || brand == "avis" || brand == "heic" || brand == "mif1") return true
    }
    // BMP: BM
    if (bytes[0] == 'B'.code.toByte() && bytes[1] == 'M'.code.toByte()) return true
    return false
}

internal class ImageContentInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        val expectsImage = request.header("Accept")?.contains("image/", ignoreCase = true) == true
        if (!expectsImage || !response.isSuccessful) return response
        val contentType = response.header("Content-Type")?.lowercase().orEmpty()
        if (contentType.startsWith("text/") || contentType.startsWith("application/xhtml") ||
            contentType.startsWith("application/json") || contentType.startsWith("application/xml")
        ) {
            response.close()
            throw IOException("XXX Yaoi: resposta inesperada ($contentType) ao baixar imagem.")
        }
        // Validate magic bytes when Content-Type is missing or generic (application/octet-stream)
        val isGenericType = contentType.isBlank() || contentType.startsWith("application/octet-stream")
        if (isGenericType) {
            val head = runCatching { response.peekBody(64).bytes() }.getOrDefault(ByteArray(0))
            if (head.size < 64 && !hasValidImageMagicBytes(head)) {
                response.close()
                throw IOException("XXX Yaoi: payload de imagem inválido ou truncado (${head.size} bytes).")
            }
            if (!hasValidImageMagicBytes(head)) {
                response.close()
                throw IOException("XXX Yaoi: assinatura binária não corresponde a uma imagem válida.")
            }
        }
        return response
    }
}

private fun origin(url: String): String = url.toHttpUrlOrNull()?.let { parsed ->
    val port = if (parsed.port == HttpUrl.defaultPort(parsed.scheme)) "" else ":${parsed.port}"
    "${parsed.scheme}://${parsed.host}$port"
} ?: url.trimEnd('/')

private fun totalPages(document: Document): Int {
    document.selectFirst("#xyaoi-pagination-wrap[data-total-pages]")?.attrOrNull("data-total-pages")?.toIntOrNull()
        ?.takeIf { it > 0 }?.let { return it }
    document.selectFirst("[data-total-pages]")?.attrOrNull("data-total-pages")?.toIntOrNull()
        ?.takeIf { it > 0 }?.let { return it }
    return document.select("button[data-page]").mapNotNull { it.attrOrNull("data-page")?.toIntOrNull() }.maxOrNull()?.takeIf { it > 0 } ?: 1
}

private fun hasLibraryMarkup(document: Document): Boolean = document.selectFirst(
    "#xyaoi-cards-container, .xyaoi-grid-wrapper, .xyaoi-filter-box, .xyaoi-cards-grid",
) != null || document.select("a[href]").any { it.seriesPath() != null }

internal fun LibraryConfig.checksum(page: Int, search: String, status: String, genre: String): Int = page * pageFactor +
    search.codePointCount(0, search.length) * searchFactor +
    status.length * statusFactor +
    genre.length * genreFactor +
    checksumBase

private val SERIES_PATH = Regex("""^/bl/[^/]+/$""")
private val RESIZED_REGEX = Regex("""-\d+x\d+(?=\.\w+$)""")
private val AGO_REGEX = Regex("""^(\d+) .+ atrás$""")
private val ALT_TITLE_SEPARATOR = Regex("""[,;]""")
private val SITE_ZONE: ZoneId = ZoneId.of("America/Sao_Paulo")
private val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.ROOT).withZone(SITE_ZONE)
