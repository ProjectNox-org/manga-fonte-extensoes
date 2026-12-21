package eu.kanade.tachiyomi.extension.pt.xxxyaoi

import android.webkit.CookieManager
import android.webkit.WebResourceResponse
import keiyoushi.utils.runWebView
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * In-memory TTL cache for runtime metadata (custom `X-*` image headers, Turnstile siteKey, and
 * dynamic gate config) discovered by either static decoding or Layer 3 hidden WebView capture.
 * Includes reactive invalidation and per-chapter WebView self-heal cooldown to prevent storms.
 */
internal class ChapterRuntimeCache(
    private val ttlMs: Long = 30L * 60 * 1000,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private class Entry(val images: ReaderImages, val storedAt: Long)

    private val entries = ConcurrentHashMap<String, Entry>()
    private val healAttempts = ConcurrentHashMap<String, Long>()
    private val healLock = Any()

    @Volatile
    private var lastOriginHealAt = 0L

    @Volatile
    private var lastOriginGate: Pair<Long, GateConfig>? = null

    @Volatile
    private var lastOriginHeaders: Pair<Long, Map<String, String>>? = null

    fun put(chapterUrl: String, images: ReaderImages) {
        val now = clock()
        val key = normalizeKey(chapterUrl)
        entries[key] = Entry(images, now)
        lastOriginGate = now to images.gate
        if (images.headers.isNotEmpty()) {
            lastOriginHeaders = now to images.headers
        }
    }

    fun get(chapterUrl: String): ReaderImages? {
        val now = clock()
        val key = normalizeKey(chapterUrl)
        val entry = entries[key]
        if (entry != null) {
            if (now - entry.storedAt <= ttlMs) return entry.images
            entries.remove(key)
        }
        return null
    }

    /** Removes stale chapter metadata and clears origin fallback headers if they matched [failedHeaders]. */
    fun invalidate(chapterUrl: String, failedHeaders: Map<String, String> = emptyMap()) {
        val key = normalizeKey(chapterUrl)
        val removed = entries.remove(key)
        val originHdrs = lastOriginHeaders?.second
        if (originHdrs != null && ((failedHeaders.isNotEmpty() && originHdrs == failedHeaders) || removed?.images?.headers == originHdrs)) {
            lastOriginHeaders = null
        }
        if (removed != null && lastOriginGate?.second == removed.images.gate) {
            lastOriginGate = null
        }
    }

    /** Allows at most one Layer 3 WebView self-heal per chapter ([cooldownMs]) and per origin ([originCooldownMs]). */
    fun tryAcquireWebViewHeal(
        chapterUrl: String,
        cooldownMs: Long = 60_000L,
        originCooldownMs: Long = 30_000L,
    ): Boolean = synchronized(healLock) {
        val now = clock()
        if (lastOriginHealAt > 0L && now - lastOriginHealAt < originCooldownMs) return false
        val key = normalizeKey(chapterUrl)
        val prev = healAttempts[key]
        if (prev != null && now - prev < cooldownMs) return false
        healAttempts[key] = now
        lastOriginHealAt = now
        true
    }

    fun getFallbackHeaders(): Map<String, String> {
        val now = clock()
        val cached = lastOriginHeaders ?: return emptyMap()
        return if (now - cached.first <= ttlMs) cached.second else emptyMap()
    }

    fun getFallbackGate(): GateConfig? {
        val now = clock()
        val cached = lastOriginGate ?: return null
        return if (now - cached.first <= ttlMs) cached.second else null
    }

    private fun normalizeKey(url: String): String = url.toHttpUrlOrNull()?.newBuilder()?.fragment(null)?.build()?.toString() ?: url.substringBefore('#')
}

/**
 * Layer 3 — Hidden background WebView runtime fallback.
 *
 * When static/QuickJS decoders fail or cached headers rotate mid-session, this executes the site's
 * own JavaScript inside a real Chromium WebView while hooking:
 * - `Element.prototype.attachShadow` (captures closed shadow roots + observes mutations inside),
 * - `URL.createObjectURL` / `URL.revokeObjectURL` (tracks blobs & delays premature revocation),
 * - `MutationObserver` on `document.documentElement` (catches late-rendered `<img>`/bg images),
 * - `window.fetch` / `XMLHttpRequest` (captures real image URLs, custom `X-*` headers, and POST gate),
 * - `window.turnstile.render` (captures siteKey),
 * - `interceptRequest` (captures network image requests + headers, responding with a valid
 *   32x32 RGBA PNG > 4 KB so anti-decoy size/dimension checks pass cleanly).
 */
internal class WebViewReaderFallback(
    private val baseUrl: () -> String,
    private val userAgent: () -> String?,
    private val cleanClient: () -> OkHttpClient,
    private val cache: ChapterRuntimeCache,
    private val circuitBreaker: OriginCircuitBreaker = OriginCircuitBreaker(),
) {
    suspend fun extractPages(
        chapterUrl: String,
        timeout: Duration = 60.seconds,
    ): ReaderExtraction? {
        circuitBreaker.checkOpen()
        val siteOrigin = origin(baseUrl())
        val siteHost = baseUrl().toHttpUrlOrNull()?.host ?: return null
        val capturedImageUrls = CopyOnWriteArrayList<String>()
        val capturedHeaders = ConcurrentHashMap<String, String>()
        val capturedPosts = CopyOnWriteArrayList<String>()
        val stubPng = STUB_PNG_32X32
        val capKey = "_" + List(12) { ('a'..'z').random() }.joinToString("")
        val captureScript = buildCaptureHookScript(capKey)
        val pollScript = buildReaderPollScript(capKey)

        return try {
            runWebView<ReaderExtraction?>(timeout = timeout) {
                val cleanUa = sanitizeBrowserUserAgent(this@WebViewReaderFallback.userAgent(), this.userAgent)
                cleanUa?.let { this.userAgent = it }

                val headerSupported = originMatchedHeaderSupported

                injectAtDocumentStart(captureScript, setOf(siteOrigin))

                interceptRequest { request ->
                    val urlStr = request.url.toString()
                    val reqHost = request.url.host.orEmpty()
                    val path = request.url.path.orEmpty()

                    if (request.method == "POST" && reqHost.equals(siteHost, ignoreCase = true)) {
                        if (!path.contains("/cdn-cgi/", ignoreCase = true) &&
                            !path.endsWith(".php", ignoreCase = true) &&
                            !urlStr.contains("hit.php", true)
                        ) {
                            capturedPosts += urlStr
                        }
                        return@interceptRequest null
                    }

                    val isImageReq = request.method == "GET" &&
                        (path.contains(IMAGE_PATH, ignoreCase = true) || IMAGE_PATH_EXT.containsMatchIn(path))
                    if (isImageReq && !isPlaceholderImage(urlStr)) {
                        var hasCustomHeader = false
                        request.requestHeaders.forEach { (name, value) ->
                            if (name.startsWith("X-", ignoreCase = true) &&
                                !name.equals("X-Requested-With", ignoreCase = true) &&
                                value.isNotBlank()
                            ) {
                                hasCustomHeader = true
                                capturedHeaders[name] = value
                            }
                        }
                        if (path.contains(IMAGE_PATH, ignoreCase = true) || hasCustomHeader) {
                            capturedImageUrls.addIfAbsent(urlStr)
                            return@interceptRequest WebResourceResponse(
                                "image/png",
                                null,
                                200,
                                "OK",
                                mapOf("Content-Type" to "image/png", "Cache-Control" to "no-store"),
                                ByteArrayInputStream(stubPng),
                            )
                        }
                    }

                    if (request.method == "GET" && reqHost.equals(siteHost, ignoreCase = true)) {
                        return@interceptRequest proxyRequest(request, cleanClient()) {
                            removeHeader("X-Requested-With")
                        }
                    }
                    null
                }

                var challengeSince: TimeMark? = null
                var readySince: TimeMark? = null
                var lastChangeAt: TimeMark = TimeSource.Monotonic.markNow()
                var lastNetCount = 0
                var lastDomCount = 0
                var scrollStep = 0
                var shown = false
                var kicked = false

                poll(750.milliseconds) {
                    evaluateJs(pollScript) { raw ->
                        val info = parseJsonOrNull(raw) as? JsonObject ?: return@evaluateJs
                        val permanentBan = (info["permanentBan"] as? JsonPrimitive)?.booleanOrNull == true
                        val wafBlocked = (info["wafBlocked"] as? JsonPrimitive)?.booleanOrNull == true
                        val siteRestricted = (info["siteRestricted"] as? JsonPrimitive)?.booleanOrNull == true
                        val challenge = (info["challenge"] as? JsonPrimitive)?.booleanOrNull == true
                        val ready = (info["ready"] as? JsonPrimitive)?.contentOrNull == "complete"

                        if (permanentBan) {
                            reject(circuitBreaker.tripPermanentBan())
                            return@evaluateJs
                        }

                        if (wafBlocked || siteRestricted) {
                            val tripped = if (wafBlocked) {
                                circuitBreaker.tripWafBlock()
                            } else {
                                circuitBreaker.tripSiteRestricted()
                            }
                            reject(if (!headerSupported) IOException(WEBVIEW_UPDATE_REQUIRED) else tripped)
                            return@evaluateJs
                        }

                        if (challenge) {
                            val since = challengeSince ?: TimeSource.Monotonic.markNow().also { challengeSince = it }
                            if (!shown && since.elapsedNow() > 8.seconds) {
                                SafeLog.d("webview-runtime: interactive challenge detected; showing overlay")
                                shown = showToUser(CHALLENGE_AREA)
                            }
                            return@evaluateJs
                        }
                        challengeSince = null

                        if (ready && readySince == null) {
                            readySince = TimeSource.Monotonic.markNow()
                        }

                        if (ready && !kicked) {
                            kicked = true
                            evaluateJs(SCROLL_STEP_SCRIPT.replace("__Y__", "400"))
                        } else if (ready && scrollStep < 12) {
                            scrollStep++
                            evaluateJs(SCROLL_STEP_SCRIPT.replace("__Y__", (scrollStep * 900).toString()))
                        }

                        val netUrls = LinkedHashSet<String>()
                        capturedImageUrls.forEach { normalizePageUrl(it, chapterUrl)?.let(netUrls::add) }
                        (info["netUrls"] as? JsonArray)?.forEach { el ->
                            (el as? JsonPrimitive)?.contentOrNull?.let { normalizePageUrl(it, chapterUrl) }?.let(netUrls::add)
                        }
                        val scopedDomUrls = LinkedHashSet<String>()
                        (info["domUrls"] as? JsonArray)?.forEach { el ->
                            (el as? JsonPrimitive)?.contentOrNull?.let { normalizePageUrl(it, chapterUrl) }?.let(scopedDomUrls::add)
                        }

                        val headers = LinkedHashMap<String, String>(capturedHeaders)
                        (info["headers"] as? JsonObject)?.forEach { (k, v) ->
                            val value = (v as? JsonPrimitive)?.contentOrNull
                            if (k.startsWith("X-", ignoreCase = true) &&
                                !k.equals("X-Requested-With", ignoreCase = true) &&
                                !value.isNullOrBlank()
                            ) {
                                headers.putIfAbsent(k, value)
                            }
                        }

                        val siteKey = (info["siteKey"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                        val gateEndpoint = (info["gateEndpoint"] as? JsonPrimitive)?.contentOrNull
                            ?.takeIf { it.startsWith("/") && !it.contains("/cdn-cgi/", ignoreCase = true) }
                            ?: capturedPosts.firstOrNull()?.toHttpUrlOrNull()?.encodedPath
                                ?.takeIf { !it.endsWith(".php", true) && !it.contains("/cdn-cgi/", ignoreCase = true) }
                            ?: GateConfig.DEFAULT_ENDPOINT
                        val tokenField = (info["tokenField"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                            ?: GateConfig.DEFAULT_TOKEN_FIELD
                        val fallbackField = (info["fallbackField"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                            ?: GateConfig.DEFAULT_FALLBACK_FIELD

                        if (netUrls.size != lastNetCount) {
                            lastNetCount = netUrls.size
                            lastChangeAt = TimeSource.Monotonic.markNow()
                        } else if (netUrls.isEmpty() && scopedDomUrls.size != lastDomCount) {
                            lastDomCount = scopedDomUrls.size
                            lastChangeAt = TimeSource.Monotonic.markNow()
                        }

                        val readyElapsed = readySince?.elapsedNow() ?: Duration.ZERO
                        val netStabilized = netUrls.isNotEmpty() && ready && lastChangeAt.elapsedNow() >= 3000.milliseconds
                        val hasRealDomPages = scopedDomUrls.any { it.contains(IMAGE_PATH, ignoreCase = true) } || scopedDomUrls.size >= 2
                        val domStabilized = netUrls.isEmpty() &&
                            hasRealDomPages &&
                            ready &&
                            readyElapsed >= 15.seconds &&
                            lastChangeAt.elapsedNow() >= 2500.milliseconds

                        if (netStabilized || domStabilized) {
                            val finalUrls = if (netStabilized) netUrls else scopedDomUrls
                            val gate = GateConfig(
                                endpoint = gateEndpoint,
                                tokenField = tokenField,
                                fallbackField = fallbackField,
                                sessionCookie = cache.getFallbackGate()?.sessionCookie ?: GateConfig.DEFAULT_SESSION_COOKIE,
                            )
                            val images = ReaderImages(siteKey = siteKey, headers = headers, gate = gate)
                            cache.put(chapterUrl, images)
                            val blobsSeen = (info["blobCount"] as? JsonPrimitive)?.contentOrNull ?: "0"
                            val mode = if (netStabilized) "net" else "dom"
                            SafeLog.d("webview-runtime: captured ${finalUrls.size} pages ($mode), headers=${headers.keys}, gate=${gate.endpoint}, blobs=$blobsSeen")
                            resolve(
                                ReaderExtraction(
                                    urls = finalUrls.toList(),
                                    siteKey = siteKey,
                                    headers = headers,
                                    format = "webview-runtime",
                                    gate = gate,
                                ),
                            )
                        } else if (ready && netUrls.isEmpty() && scopedDomUrls.isEmpty() && readyElapsed >= 28.seconds) {
                            resolve(null)
                        }
                    }
                }
                loadUrl(chapterUrl)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw e
        } catch (e: Throwable) {
            SafeLog.w("webview-runtime: failed (${e.javaClass.simpleName})")
            null
        } finally {
            runCatching { CookieManager.getInstance().flush() }
        }
    }

    /** Optional Layer 3 fallback for series pages when static/QuickJS chapter decoders fail. */
    suspend fun extractRenderedHtml(url: String): String? {
        circuitBreaker.checkOpen()
        val siteHost = baseUrl().toHttpUrlOrNull()?.host ?: return null
        return try {
            runWebView<String?>(timeout = 35.seconds) {
                val cleanUa = sanitizeBrowserUserAgent(this@WebViewReaderFallback.userAgent(), this.userAgent)
                cleanUa?.let { this.userAgent = it }
                val headerSupported = originMatchedHeaderSupported
                interceptRequest { request ->
                    if (request.method == "GET" && request.url.host.equals(siteHost, ignoreCase = true)) {
                        proxyRequest(request, cleanClient()) {
                            removeHeader("X-Requested-With")
                        }
                    } else {
                        null
                    }
                }
                var waited: TimeMark? = null
                poll(700.milliseconds) {
                    evaluateJs(SERIES_HTML_POLL_SCRIPT) { raw ->
                        val info = parseJsonOrNull(raw) as? JsonObject ?: return@evaluateJs
                        val ready = (info["ready"] as? JsonPrimitive)?.contentOrNull == "complete"
                        val permanentBan = (info["permanentBan"] as? JsonPrimitive)?.booleanOrNull == true
                        val wafBlocked = (info["wafBlocked"] as? JsonPrimitive)?.booleanOrNull == true
                        val siteRestricted = (info["siteRestricted"] as? JsonPrimitive)?.booleanOrNull == true
                        val challenge = (info["challenge"] as? JsonPrimitive)?.booleanOrNull == true
                        val hydrated = (info["hydrated"] as? JsonPrimitive)?.booleanOrNull == true
                        val html = (info["html"] as? JsonPrimitive)?.contentOrNull
                        if (permanentBan) {
                            reject(circuitBreaker.tripPermanentBan())
                            return@evaluateJs
                        }
                        if (wafBlocked || siteRestricted) {
                            val tripped = if (wafBlocked) {
                                circuitBreaker.tripWafBlock()
                            } else {
                                circuitBreaker.tripSiteRestricted()
                            }
                            reject(if (!headerSupported) IOException(WEBVIEW_UPDATE_REQUIRED) else tripped)
                            return@evaluateJs
                        }
                        if (challenge || !ready) return@evaluateJs
                        if (hydrated && !html.isNullOrBlank()) {
                            resolve(html)
                            return@evaluateJs
                        }
                        val since = waited ?: TimeSource.Monotonic.markNow().also { waited = it }
                        if (since.elapsedNow() > 4.seconds) resolve(html)
                    }
                }
                loadUrl(url)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw e
        } catch (e: Throwable) {
            SafeLog.w("webview-series-fallback: failed (${e.javaClass.simpleName})")
            null
        } finally {
            runCatching { CookieManager.getInstance().flush() }
        }
    }

    companion object {
        private const val CHALLENGE_AREA =
            """#challenge-form, #cf-challenge-running, div:has(> input[name="cf-turnstile-response"]), .cf-turnstile"""

        private val IMAGE_PATH_EXT = Regex("""\.(jpe?g|png|webp|avif|gif)$""", RegexOption.IGNORE_CASE)

        /** Valid 32x32 RGBA PNG (>4 KB) satisfying anti-decoy `blob.size` and `naturalWidth/Height` checks. */
        internal val STUB_PNG_32X32: ByteArray by lazy { buildValidStubPng(32, 32) }

        internal val STUB_PNG_16X16: ByteArray by lazy { buildValidStubPng(16, 16) }

        internal fun buildValidStubPng(width: Int, height: Int): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            fun writeChunk(type: String, data: ByteArray) {
                fun writeInt(v: Int) {
                    out.write((v ushr 24) and 0xFF)
                    out.write((v ushr 16) and 0xFF)
                    out.write((v ushr 8) and 0xFF)
                    out.write(v and 0xFF)
                }
                val typeBytes = type.toByteArray(Charsets.US_ASCII)
                writeInt(data.size)
                out.write(typeBytes)
                out.write(data)
                val crc = CRC32().apply {
                    update(typeBytes)
                    update(data)
                }.value.toInt()
                writeInt(crc)
            }
            val ihdr = ByteArray(13).apply {
                this[3] = width.toByte()
                this[7] = height.toByte()
                this[8] = 8
                this[9] = 6
            }
            writeChunk("IHDR", ihdr)
            val raw = ByteArray(height * (1 + width * 4))
            var p = 0
            for (y in 0 until height) {
                raw[p++] = 0
                for (x in 0 until width) {
                    raw[p++] = ((x * 17 + y * 31) and 0xFF).toByte()
                    raw[p++] = ((x * 53 + y * 11) and 0xFF).toByte()
                    raw[p++] = ((x * 97 + y * 73) and 0xFF).toByte()
                    raw[p++] = 0xFF.toByte()
                }
            }
            val deflater = Deflater(Deflater.NO_COMPRESSION)
            deflater.setInput(raw)
            deflater.finish()
            val idatOut = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) idatOut.write(buf, 0, n)
            }
            deflater.end()
            writeChunk("IDAT", idatOut.toByteArray())
            writeChunk("IEND", ByteArray(0))
            return out.toByteArray()
        }

        private fun buildCaptureHookScript(capKey: String): String = """
            (() => {
                if (Object.prototype.hasOwnProperty.call(window, '$capKey')) return;
                const cap = {
                    netUrls: [],
                    domObserved: [],
                    blobs: [],
                    headers: {},
                    siteKey: '',
                    gateEndpoint: '',
                    tokenField: '',
                    fallbackField: '',
                    shadows: []
                };
                Object.defineProperty(window, '$capKey', {
                    value: cap,
                    configurable: true,
                    writable: false,
                    enumerable: false
                });
                const hookedObjects = new WeakSet();
                const pushUrl = (list, u) => {
                    if (typeof u === 'string' && u.length > 0 && /^https?:\/\//i.test(u) && !list.includes(u)) {
                        list.push(u);
                    }
                };
                const isImageNetUrl = (u) => {
                    if (typeof u !== 'string' || !/^https?:\/\//i.test(u)) return false;
                    if (/cdn\.jsdelivr\.net|challenges\.cloudflare\.com/i.test(u)) return false;
                    if (/temos[-_]?vagas|\/vagas|banner|\/logo|wp-content\/themes|avatar|\/icons?\//i.test(u)) return false;
                    if (/\.(css|js|php|json|html?|svg)(\?|$)/i.test(u)) return false;
                    return /\/wp-manga\/data\//i.test(u) || /\.(jpe?g|png|webp|avif|gif|bmp)(\?|$)/i.test(u);
                };
                const isChromeEl = (el) => !!(el && el.closest && el.closest('header, nav, footer, aside'));
                const scanNode = (root, isShadow) => {
                    if (!root || !root.querySelectorAll) return;
                    const scope = isShadow ? [root] : Array.from(root.querySelectorAll('.reading-content, .read-container, [id$="_r"], .page-break'));
                    scope.forEach((container) => {
                        if (!isShadow && isChromeEl(container)) return;
                        container.querySelectorAll('img').forEach((img) => {
                            if (!isShadow && isChromeEl(img)) return;
                            const s = img.getAttribute('data-src') || img.getAttribute('data-lazy-src') ||
                                img.getAttribute('data-original') || img.currentSrc || img.src || '';
                            if (isImageNetUrl(s)) pushUrl(cap.domObserved, s);
                        });
                        container.querySelectorAll('[style*="background-image"]').forEach((el) => {
                            if (!isShadow && isChromeEl(el)) return;
                            const m = (el.getAttribute('style') || '').match(/url\(['"]?(https?:\/\/[^'")]+)['"]?\)/i);
                            if (m && isImageNetUrl(m[1])) pushUrl(cap.domObserved, m[1]);
                        });
                    });
                };
                const attachObserver = (target, isShadow) => {
                    try {
                        if (!window.MutationObserver || !target) return;
                        const mo = new MutationObserver(() => scanNode(target, isShadow));
                        mo.observe(target, { childList: true, subtree: true, attributes: true, attributeFilter: ['src', 'data-src', 'style'] });
                    } catch (e) {}
                };
                if (typeof window.IntersectionObserver === 'function') {
                    const OrigIO = window.IntersectionObserver;
                    window.IntersectionObserver = function(cb, opts) {
                        const inst = new OrigIO(cb, opts);
                        const origObserve = inst.observe.bind(inst);
                        inst.observe = function(target) {
                            setTimeout(() => {
                                try {
                                    cb([{ isIntersecting: true, intersectionRatio: 1, target }], inst);
                                } catch (e) {}
                            }, 40);
                            return origObserve(target);
                        };
                        return inst;
                    };
                }
                const origAttach = Element.prototype.attachShadow;
                if (origAttach) {
                    Element.prototype.attachShadow = function(init) {
                        const root = origAttach.call(this, init);
                        cap.shadows.push(root);
                        attachObserver(root, true);
                        return root;
                    };
                }
                if (window.URL && typeof window.URL.createObjectURL === 'function') {
                    const origCreateObj = window.URL.createObjectURL.bind(window.URL);
                    window.URL.createObjectURL = function(obj) {
                        const bUrl = origCreateObj(obj);
                        try { cap.blobs.push(bUrl); } catch (e) {}
                        return bUrl;
                    };
                    // Delay revocation while capturing so late-polled images stay inspectable
                    const origRevoke = window.URL.revokeObjectURL;
                    if (origRevoke) {
                        window.URL.revokeObjectURL = function(u) {
                            if (cap.blobs.includes(u)) return;
                            return origRevoke.call(window.URL, u);
                        };
                    }
                }
                const origFetch = window.fetch;
                if (origFetch) {
                    window.fetch = function(input, init) {
                        try {
                            const url = typeof input === 'string' ? input : (input && input.url ? input.url : '');
                            const method = ((init && init.method) || 'GET').toUpperCase();
                            if (method === 'POST' && init && typeof init.body === 'string' && init.body.trim().startsWith('{')) {
                                try {
                                    const b = JSON.parse(init.body);
                                    const keys = Object.keys(b);
                                    if (keys.length >= 1 && !/\.php/i.test(url) && !/\/cdn-cgi\//i.test(url)) {
                                        cap.gateEndpoint = url.replace(/^https?:\/\/[^/]+/, '');
                                        keys.forEach((k) => {
                                            if (b[k] === 1 || b[k] === true) cap.fallbackField = k;
                                            else if (typeof b[k] === 'string') cap.tokenField = k;
                                        });
                                    }
                                } catch (e) {}
                            } else {
                                if (url && !/^data:|^blob:/i.test(url) && isImageNetUrl(url)) pushUrl(cap.netUrls, url);
                                if (init && init.headers) {
                                    const h = init.headers;
                                    if (h instanceof Headers) {
                                        h.forEach((v, k) => {
                                            if (/^x-/i.test(k) && !/^x-requested-with$/i.test(k)) cap.headers[k] = v;
                                        });
                                    } else if (typeof h === 'object') {
                                        Object.keys(h).forEach((k) => {
                                            if (/^x-/i.test(k) && !/^x-requested-with$/i.test(k)) cap.headers[k] = String(h[k]);
                                        });
                                    }
                                }
                            }
                        } catch (e) {}
                        return origFetch.apply(this, arguments);
                    };
                }
                const origOpen = XMLHttpRequest.prototype.open;
                const origSetHdr = XMLHttpRequest.prototype.setRequestHeader;
                XMLHttpRequest.prototype.open = function(method, url) {
                    const reqMethod = String(method || 'GET').toUpperCase();
                    if (reqMethod === 'GET' && typeof url === 'string' && !/^data:|^blob:/i.test(url) && isImageNetUrl(url)) {
                        pushUrl(cap.netUrls, url);
                    }
                    return origOpen.apply(this, arguments);
                };
                XMLHttpRequest.prototype.setRequestHeader = function(k, v) {
                    if (/^x-/i.test(k) && !/^x-requested-with$/i.test(k)) cap.headers[k] = String(v);
                    return origSetHdr.apply(this, arguments);
                };
                let _ts;
                Object.defineProperty(window, 'turnstile', {
                    configurable: true,
                    get() { return _ts; },
                    set(v) {
                        _ts = v;
                        if (v && typeof v.render === 'function' && !hookedObjects.has(v)) {
                            hookedObjects.add(v);
                            const origRender = v.render.bind(v);
                            v.render = function(el, opts) {
                                if (opts && opts.sitekey) cap.siteKey = String(opts.sitekey);
                                return origRender(el, opts);
                            };
                        }
                    }
                });
                if (document.documentElement) attachObserver(document.documentElement, false);
                else document.addEventListener('DOMContentLoaded', () => attachObserver(document.documentElement, false), { once: true });
            })();
        """.trimIndent()

        private val SCROLL_STEP_SCRIPT = """
            (() => {
                try {
                    window.scrollTo(0, __Y__);
                    window.dispatchEvent(new Event('scroll'));
                    window.dispatchEvent(new MouseEvent('mousemove', { bubbles: true }));
                } catch (e) {}
            })()
        """.trimIndent()

        private fun buildReaderPollScript(capKey: String): String = """
            (() => {
                const cap = window['$capKey'] || { netUrls: [], domObserved: [], blobs: [], headers: {}, siteKey: '', shadows: [] };
                const t = document.title || '';
                const text = document.body ? (document.body.innerText || '') : '';
                const html = document.documentElement ? document.documentElement.outerHTML : '';
                const lower = (text + '\n' + html).toLowerCase();
                const permanentBan = lower.includes('acesso permanentemente banido') ||
                    lower.includes('sistema antifraude') ||
                    lower.includes('permanentemente na lista de bloqueio');
                const wafBlocked = !permanentBan && (
                    /Attention Required/i.test(t) ||
                    /Sorry,\s*you have been blocked/i.test(text) ||
                    /You are unable to access/i.test(text)
                );
                const siteRestricted = !permanentBan && (
                    text.includes('Acesso Restrito') ||
                    text.includes('Conexão barrada') ||
                    html.includes('PROTEÇÃO 3X YAOI')
                );
                const challenge = !permanentBan && !wafBlocked && (
                    /Just a moment|Um momento/i.test(t) ||
                    html.includes('_cf_chl_opt') ||
                    !!document.querySelector('#challenge-form, #cf-challenge-running, .cf-browser-verification')
                );
                const isImageNetUrl = (u) => {
                    if (typeof u !== 'string' || !/^https?:\/\//i.test(u)) return false;
                    if (/cdn\.jsdelivr\.net|challenges\.cloudflare\.com/i.test(u)) return false;
                    if (/temos[-_]?vagas|\/vagas|banner|\/logo|wp-content\/themes|avatar|\/icons?\//i.test(u)) return false;
                    if (/\.(css|js|php|json|html?|svg)(\?|$)/i.test(u)) return false;
                    return /\/wp-manga\/data\//i.test(u) || /\.(jpe?g|png|webp|avif|gif|bmp)(\?|$)/i.test(u);
                };
                const isChromeEl = (el) => !!(el && el.closest && el.closest('header, nav, footer, aside'));
                const domUrls = (cap.domObserved || []).slice();
                const scanRoot = (root, isShadow) => {
                    if (!root || !root.querySelectorAll) return;
                    const scope = isShadow ? [root] : Array.from(root.querySelectorAll('.reading-content, .read-container, [id$="_r"], .page-break'));
                    scope.forEach((container) => {
                        if (!isShadow && isChromeEl(container)) return;
                        container.querySelectorAll('img').forEach((img) => {
                            if (!isShadow && isChromeEl(img)) return;
                            const s = img.getAttribute('data-src') || img.getAttribute('data-lazy-src') ||
                                img.getAttribute('data-original') || img.currentSrc || img.src || '';
                            if (s && isImageNetUrl(s) && !domUrls.includes(s)) domUrls.push(s);
                        });
                        container.querySelectorAll('[style*="background-image"]').forEach((el) => {
                            if (!isShadow && isChromeEl(el)) return;
                            const m = (el.getAttribute('style') || '').match(/url\(['"]?(https?:\/\/[^'")]+)['"]?\)/i);
                            if (m && isImageNetUrl(m[1]) && !domUrls.includes(m[1])) domUrls.push(m[1]);
                        });
                    });
                };
                scanRoot(document, false);
                (cap.shadows || []).forEach((sr) => scanRoot(sr, true));
                return {
                    ready: document.readyState,
                    permanentBan,
                    wafBlocked,
                    siteRestricted,
                    challenge,
                    netUrls: cap.netUrls || [],
                    domUrls,
                    blobCount: (cap.blobs || []).length,
                    headers: cap.headers || {},
                    siteKey: cap.siteKey || '',
                    gateEndpoint: cap.gateEndpoint || '',
                    tokenField: cap.tokenField || '',
                    fallbackField: cap.fallbackField || ''
                };
            })()
        """.trimIndent()

        private val SERIES_HTML_POLL_SCRIPT = """
            (() => {
                const t = document.title || '';
                const text = document.body ? (document.body.innerText || '') : '';
                const html = document.documentElement ? document.documentElement.outerHTML : '';
                const lower = (text + '\n' + html).toLowerCase();
                const permanentBan = lower.includes('acesso permanentemente banido') ||
                    lower.includes('sistema antifraude') ||
                    lower.includes('permanentemente na lista de bloqueio');
                const wafBlocked = !permanentBan && (
                    /Attention Required/i.test(t) ||
                    /Sorry,\s*you have been blocked/i.test(text) ||
                    /You are unable to access/i.test(text)
                );
                const siteRestricted = !permanentBan && (
                    text.includes('Acesso Restrito') ||
                    text.includes('Conexão barrada') ||
                    html.includes('PROTEÇÃO 3X YAOI')
                );
                const challenge = !permanentBan && !wafBlocked && (
                    /Just a moment|Um momento/i.test(t) ||
                    html.includes('_cf_chl_opt') ||
                    !!document.querySelector('#challenge-form, #cf-challenge-running')
                );
                const links = [...document.querySelectorAll('a.xyaoi-chapter-row')];
                const hydrated = links.some((a) => {
                    const h = a.getAttribute('href') || '';
                    return h && h !== '#cap' && /\/bl\/[^/]+\/[^/]+/.test(h);
                });
                return {
                    ready: document.readyState,
                    permanentBan,
                    wafBlocked,
                    siteRestricted,
                    challenge,
                    hydrated,
                    html: (document.readyState === 'complete' && !challenge && !permanentBan && !wafBlocked && !siteRestricted) ? html : ''
                };
            })()
        """.trimIndent()
    }
}

private fun origin(url: String): String = url.toHttpUrlOrNull()?.let { parsed ->
    val port = if (parsed.port == HttpUrl.defaultPort(parsed.scheme)) "" else ":${parsed.port}"
    "${parsed.scheme}://${parsed.host}$port"
} ?: url.trimEnd('/')
