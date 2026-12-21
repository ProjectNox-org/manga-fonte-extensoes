package eu.kanade.tachiyomi.extension.pt.xxxyaoi

import android.webkit.CookieManager
import keiyoushi.utils.WebViewTimeoutException
import keiyoushi.utils.runWebView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal const val WEBVIEW_UPDATE_REQUIRED =
    "Atualize o Android System WebView (versão 142 ou superior) nas configurações do aparelho para passar pela verificação do site"

internal const val CLOUDFLARE_WAF_BLOCKED =
    "O Cloudflare bloqueou o acesso pelo WebView (Attention Required). Desative VPN/DNS privado, reinicie o app e tente novamente"

internal const val SITE_RESTRICTED =
    "O site bloqueou o acesso pelo WebView (Acesso Restrito). Desative VPN/DNS privado ou bloqueadores e tente novamente"

internal enum class OriginBlockKind {
    PERMANENT_BAN,
    WAF_BLOCKED,
    SITE_RESTRICTED,
    RATE_LIMITED,
}

/**
 * Thread-safe circuit breaker scoped to the source origin. Immediately short-circuits subsequent
 * OkHttp requests and WebView launches once a hard block, permanent ban, restriction, or long 429
 * is observed so the extension stops hammering the site and feeding anti-fraud rules.
 */
internal class OriginCircuitBreaker(
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()

    @Volatile
    private var activeBlock: BlockState? = null

    private data class BlockState(
        val kind: OriginBlockKind,
        val expiresAtMs: Long,
        val error: IOException,
    )

    fun checkOpen() {
        val current = activeBlock ?: return
        if (clock() < current.expiresAtMs) throw current.error
        synchronized(lock) {
            val latest = activeBlock ?: return
            if (clock() < latest.expiresAtMs) throw latest.error
            activeBlock = null
        }
    }

    fun isOpen(): Boolean {
        val current = activeBlock ?: return false
        return clock() < current.expiresAtMs
    }

    fun reset() {
        synchronized(lock) {
            activeBlock = null
        }
    }

    fun tripPermanentBan(cooldownMs: Long = PERMANENT_BAN_COOLDOWN_MS): IOException = trip(OriginBlockKind.PERMANENT_BAN, cooldownMs, SITE_PERMANENT_BAN)

    fun tripWafBlock(cooldownMs: Long = WAF_BLOCK_COOLDOWN_MS): IOException = trip(OriginBlockKind.WAF_BLOCKED, cooldownMs, CLOUDFLARE_WAF_BLOCKED)

    fun tripSiteRestricted(cooldownMs: Long = WAF_BLOCK_COOLDOWN_MS): IOException = trip(OriginBlockKind.SITE_RESTRICTED, cooldownMs, SITE_RESTRICTED)

    fun tripRateLimit(retryAfterSeconds: Long?): IOException {
        val seconds = (retryAfterSeconds ?: DEFAULT_RATE_LIMIT_SECONDS).coerceIn(5L, MAX_RATE_LIMIT_SECONDS)
        return trip(OriginBlockKind.RATE_LIMITED, seconds * 1000L, RATE_LIMITED)
    }

    fun tripFromBodyIfBlocked(body: String): IOException? = when {
        isPermanentBanBody(body) -> tripPermanentBan()
        isCloudflareWafBlockBody(body) -> tripWafBlock()
        isSiteRestrictedBody(body) -> tripSiteRestricted()
        else -> null
    }

    private fun trip(kind: OriginBlockKind, cooldownMs: Long, message: String): IOException = synchronized(lock) {
        val now = clock()
        val existing = activeBlock
        // Never downgrade a permanent ban to a shorter transient block.
        if (existing != null && existing.kind == OriginBlockKind.PERMANENT_BAN && now < existing.expiresAtMs && kind != OriginBlockKind.PERMANENT_BAN) {
            return existing.error
        }
        val error = IOException(message)
        val expiresAt = now + cooldownMs
        val newExpiresAt = if (existing != null && existing.kind == kind && existing.expiresAtMs > expiresAt) {
            existing.expiresAtMs
        } else {
            expiresAt
        }
        activeBlock = BlockState(kind, newExpiresAt, error)
        SafeLog.w("circuit-breaker: tripped kind=$kind cooldown=${cooldownMs / 1000}s")
        error
    }

    companion object {
        const val PERMANENT_BAN_COOLDOWN_MS = 5L * 60 * 1000
        const val WAF_BLOCK_COOLDOWN_MS = 60_000L
        const val DEFAULT_RATE_LIMIT_SECONDS = 15L
        const val MAX_RATE_LIMIT_SECONDS = 120L
    }
}

/** Snapshot reported by the WebView clearance probe script. */
internal data class ClearanceProbeState(
    val title: String = "",
    val href: String = "",
    val ready: Boolean = false,
    val challenge: Boolean = false,
    val permanentBan: Boolean = false,
    val wafBlocked: Boolean = false,
    val siteRestricted: Boolean = false,
    val plain403: Boolean = false,
)

/**
 * Chooses an actionable error message for a failed clearance probe state. Permanent bans always
 * take precedence over WebView update hints; hard WAF blocks and restrictions stop immediately.
 */
internal fun classifyClearanceBlock(
    state: ClearanceProbeState,
    originMatchedHeaderSupported: Boolean,
): String? = when {
    state.permanentBan -> SITE_PERMANENT_BAN
    !originMatchedHeaderSupported && (state.plain403 || state.wafBlocked || state.siteRestricted) ->
        WEBVIEW_UPDATE_REQUIRED
    state.wafBlocked -> CLOUDFLARE_WAF_BLOCKED
    state.siteRestricted -> SITE_RESTRICTED
    state.plain403 -> CLOUDFLARE_WAF_BLOCKED
    else -> null
}

/**
 * Returns true only for a solvable/transient Cloudflare challenge error. Permanent bans, WAF hard
 * blocks, site restrictions, and HTTP 429 rate limits must NEVER trigger a clearance retry loop.
 */
internal fun isRetryableCloudflareError(error: Throwable): Boolean {
    var hasRetryable = false
    for (cause in generateSequence(error) { it.cause }) {
        val msg = cause.message
        if (msg == SITE_PERMANENT_BAN ||
            msg == CLOUDFLARE_WAF_BLOCKED ||
            msg == SITE_RESTRICTED ||
            msg == RATE_LIMITED ||
            msg == WEBVIEW_UPDATE_REQUIRED
        ) {
            return false
        }
        if (cause is WebViewTimeoutException || msg == CLOUDFLARE_BLOCKED) {
            hasRetryable = true
        }
    }
    return hasRetryable
}

/**
 * Strips Android WebView markers (`; wv`, `Version/4.0`) from a User-Agent string so WebView and
 * OkHttp present the same clean Chrome identity to Cloudflare.
 */
internal fun sanitizeBrowserUserAgent(raw: String?, engineFallback: String? = null): String? {
    val candidate = raw?.trim()?.takeIf { it.isNotEmpty() }
        ?: engineFallback?.trim()?.takeIf { it.isNotEmpty() }
        ?: return null
    val cleaned = candidate
        .replace(Regex("""\s*;\s*wv\b""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\bVersion/\d+(?:\.\d+)*\s*""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s{2,}"""), " ")
        .trim()
    return cleaned.ifEmpty { candidate }
}

/**
 * Passes the site's managed Cloudflare challenge in a background WebView without poisoning the
 * global WebView profile with `setOriginMatchedHeader("X-Requested-With", ...)`.
 *
 * Precedent: `core/src/main/kotlin/keiyoushi/utils/WebView.kt` (`setOriginMatchedHeader` persists
 * across the entire app profile until restart, and `clearOriginMatchedHeader(name, value)` only
 * clears the exact `(name, value)` pair — calling `"XMLHttpRequest"` after `""` sends BOTH values
 * comma-separated on every HTML document navigation, triggering Cloudflare `Attention Required!`).
 *
 * Following `src/zh/bookwalkertw/.../WafInterceptor.kt` (and Keiyoushi PR #20735 / #20985), all
 * same-host GET requests in the hidden WebView are proxied through a clean OkHttp client with
 * `removeHeader("X-Requested-With")`, working identically on WebView `< 142` and `>= 142` without
 * altering the app's global WebView profile.
 */
internal class CloudflareClearance(
    private val baseUrl: () -> String,
    private val userAgent: () -> String?,
    private val cookieJar: () -> CookieJar,
    private val cleanClient: (() -> OkHttpClient)? = null,
    private val circuitBreaker: OriginCircuitBreaker = OriginCircuitBreaker(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val minRefreshIntervalMs: Long = 20_000L,
) {
    private val mutex = Mutex()

    @Volatile
    private var lastChallengeAt = 0L

    suspend fun ensure(force: Boolean = false) {
        circuitBreaker.checkOpen()
        mutex.withLock {
            circuitBreaker.checkOpen()
            if (!force && hasClearance()) return
            val now = clock()
            if (force && lastChallengeAt > 0L && now - lastChallengeAt < minRefreshIntervalMs) {
                if (hasClearance()) return
                SafeLog.w("clearance: refresh throttled (cooldown active)")
                throw IOException(CLOUDFLARE_BLOCKED)
            }
            if (force) clearClearanceCookie()
            lastChallengeAt = now
            passChallenge()
        }
    }

    fun hasClearance(): Boolean {
        val url = baseUrl().toHttpUrlOrNull() ?: return false
        val cookie = cookieJar().loadForRequest(url).firstOrNull { it.name == CLEARANCE_COOKIE } ?: return false
        return cookie.expiresAt <= 0L || cookie.expiresAt > clock() + 30_000L
    }

    private fun clearClearanceCookie() {
        runCatching {
            CookieManager.getInstance().setCookie(origin(baseUrl()), "$CLEARANCE_COOKIE=; Max-Age=0; Path=/")
        }
    }

    private suspend fun passChallenge() {
        val home = baseUrl().trimEnd('/') + "/biblioteca/"
        val siteOrigin = origin(baseUrl())
        val siteHost = baseUrl().toHttpUrlOrNull()?.host
        try {
            runWebView<Boolean>(timeout = 90.seconds) {
                val cleanUa = sanitizeBrowserUserAgent(this@CloudflareClearance.userAgent(), this.userAgent)
                cleanUa?.let { this.userAgent = it }
                blockImages = true

                val headerSupported = originMatchedHeaderSupported
                val proxyOkHttp = cleanClient?.invoke()
                if (proxyOkHttp != null && siteHost != null) {
                    interceptRequest { request ->
                        if (request.method == "GET" && request.url.host.equals(siteHost, ignoreCase = true)) {
                            proxyRequest(request, proxyOkHttp) {
                                removeHeader("X-Requested-With")
                            }
                        } else {
                            null
                        }
                    }
                    SafeLog.d("clearance: proxying same-host GETs cleanly without X-Requested-With (customHeaders=$headerSupported)")
                } else {
                    SafeLog.w("clearance: clean proxy client unavailable (customHeaders=$headerSupported)")
                }

                var challengeSince: TimeMark? = null
                var normalSince: TimeMark? = null
                var blockSince: TimeMark? = null
                var shown = false

                poll(700.milliseconds) {
                    evaluateJs(PROBE_SCRIPT) { raw ->
                        val info = parseJsonOrNull(raw) as? JsonObject ?: return@evaluateJs
                        val state = ClearanceProbeState(
                            title = (info["title"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                            href = (info["href"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                            ready = (info["ready"] as? JsonPrimitive)?.contentOrNull == "complete",
                            challenge = (info["challenge"] as? JsonPrimitive)?.booleanOrNull == true,
                            permanentBan = (info["permanentBan"] as? JsonPrimitive)?.booleanOrNull == true,
                            wafBlocked = (info["wafBlocked"] as? JsonPrimitive)?.booleanOrNull == true,
                            siteRestricted = (info["siteRestricted"] as? JsonPrimitive)?.booleanOrNull == true,
                            plain403 = (info["plain403"] as? JsonPrimitive)?.booleanOrNull == true,
                        )

                        if (state.permanentBan) {
                            SafeLog.w("clearance: permanent ban detected; tripping circuit breaker immediately")
                            reject(circuitBreaker.tripPermanentBan())
                            return@evaluateJs
                        }

                        val blockError = classifyClearanceBlock(state, headerSupported)
                        if (blockError != null) {
                            val since = blockSince ?: TimeSource.Monotonic.markNow().also { blockSince = it }
                            if (since.elapsedNow() > BLOCK_CONFIRM_DELAY) {
                                SafeLog.w("clearance: blocked (waf=${state.wafBlocked}, restricted=${state.siteRestricted}, plain403=${state.plain403}, xrwSupported=$headerSupported)")
                                val tripped = when {
                                    state.wafBlocked || state.plain403 -> circuitBreaker.tripWafBlock()
                                    state.siteRestricted -> circuitBreaker.tripSiteRestricted()
                                    else -> IOException(blockError)
                                }
                                reject(if (blockError == WEBVIEW_UPDATE_REQUIRED) IOException(WEBVIEW_UPDATE_REQUIRED) else tripped)
                            }
                            return@evaluateJs
                        }
                        blockSince = null

                        if (state.challenge) {
                            normalSince = null
                            val since = challengeSince ?: TimeSource.Monotonic.markNow().also { challengeSince = it }
                            if (!shown && since.elapsedNow() > SHOW_AFTER_DELAY) {
                                SafeLog.d("clearance: interactive challenge detected; showing overlay")
                                shown = showToUser(CHALLENGE_AREA)
                            }
                            return@evaluateJs
                        }
                        challengeSince = null

                        if (!state.challenge &&
                            !state.permanentBan &&
                            !state.wafBlocked &&
                            !state.siteRestricted &&
                            (state.href.startsWith(siteOrigin) || state.href.isEmpty()) &&
                            hasClearance()
                        ) {
                            SafeLog.d("clearance: cf_clearance acquired (ready=${state.ready})")
                            resolve(true)
                            return@evaluateJs
                        }
                        if (state.ready &&
                            !state.title.contains("Just a moment", true) &&
                            !state.title.contains("Um momento", true)
                        ) {
                            val since = normalSince ?: TimeSource.Monotonic.markNow().also { normalSince = it }
                            if (since.elapsedNow() > 4.seconds) {
                                resolve(hasClearance())
                            }
                        }
                    }
                }
                loadUrl(home)
            }
            if (!hasClearance()) throw IOException(CLOUDFLARE_BLOCKED)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw e
        } catch (e: WebViewTimeoutException) {
            throw IOException(CLOUDFLARE_BLOCKED, e)
        } catch (e: UnsupportedOperationException) {
            throw IOException(WEBVIEW_UPDATE_REQUIRED, e)
        } catch (e: Throwable) {
            throw IOException(e.message ?: CLOUDFLARE_BLOCKED, e)
        } finally {
            runCatching { CookieManager.getInstance().flush() }
        }
    }

    companion object {
        private const val CLEARANCE_COOKIE = "cf_clearance"
        private val BLOCK_CONFIRM_DELAY = 1500.milliseconds
        private val SHOW_AFTER_DELAY = 8.seconds
        private const val CHALLENGE_AREA =
            """#challenge-form, #cf-challenge-running, div:has(> input[name="cf-turnstile-response"]), .cf-turnstile"""

        internal val PROBE_SCRIPT = """
            (() => {
                const t = document.title || '';
                const html = document.documentElement ? document.documentElement.outerHTML : '';
                const text = document.body ? (document.body.innerText || '') : '';
                const trimmed = text.trim();
                const lower = (text + '\n' + html).toLowerCase();
                const permanentBan = lower.includes('acesso permanentemente banido') ||
                    lower.includes('sistema antifraude') ||
                    lower.includes('permanentemente na lista de bloqueio');
                const wafBlocked = !permanentBan && (
                    /Attention Required/i.test(t) ||
                    /Sorry,\s*you have been blocked/i.test(text) ||
                    /You are unable to access/i.test(text)
                );
                const challenge = !permanentBan && !wafBlocked && (
                    /Just a moment|Um momento/i.test(t) ||
                    html.includes('_cf_chl_opt') ||
                    !!document.querySelector('#challenge-form, #cf-challenge-running, .cf-browser-verification')
                );
                const siteRestricted = !permanentBan && (
                    text.includes('Acesso Restrito') ||
                    text.includes('Conexão barrada') ||
                    html.includes('PROTEÇÃO 3X YAOI')
                );
                const plain403 = !permanentBan && (
                    /^403\s*Forbidden$/i.test(trimmed) || (trimmed.length <= 40 && /\b403\b/.test(trimmed))
                );
                return {
                    title: t,
                    href: location.href,
                    ready: document.readyState,
                    challenge,
                    permanentBan,
                    wafBlocked,
                    siteRestricted,
                    plain403
                };
            })()
        """.trimIndent()
    }
}

private fun origin(url: String): String = url.toHttpUrlOrNull()?.let { parsed ->
    val port = if (parsed.port == okhttp3.HttpUrl.defaultPort(parsed.scheme)) "" else ":${parsed.port}"
    "${parsed.scheme}://${parsed.host}$port"
} ?: url.trimEnd('/')
