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
import java.util.concurrent.atomic.AtomicBoolean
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

/** Snapshot reported by the WebView clearance probe script. */
internal data class ClearanceProbeState(
    val title: String = "",
    val href: String = "",
    val ready: Boolean = false,
    val challenge: Boolean = false,
    val wafBlocked: Boolean = false,
    val siteRestricted: Boolean = false,
    val plain403: Boolean = false,
)

/**
 * Chooses an actionable error message for a failed clearance probe state. Never blames the
 * extension when the root cause is an old WebView, a Cloudflare WAF block, or site restrictions.
 */
internal fun classifyClearanceBlock(
    state: ClearanceProbeState,
    originMatchedHeaderSupported: Boolean,
): String? = when {
    !originMatchedHeaderSupported && (state.plain403 || state.wafBlocked || state.siteRestricted) ->
        WEBVIEW_UPDATE_REQUIRED
    state.wafBlocked -> CLOUDFLARE_WAF_BLOCKED
    state.siteRestricted -> SITE_RESTRICTED
    state.plain403 -> CLOUDFLARE_WAF_BLOCKED
    else -> null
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
 * Passes the site's managed Cloudflare challenge in a background WebView and primes the shared
 * WebView profile on the very first request so even users migrating from `1.6.83` (which set
 * `X-Requested-With: ""`) immediately switch to `X-Requested-With: XMLHttpRequest` before opening
 * any manual WebView.
 *
 * Critical finding (Issue #239, 2026-12-20):
 * - Sending the app package name in `X-Requested-With` returns plain `403 Forbidden`.
 * - Sending an **empty** `X-Requested-With: ""` triggers Cloudflare's hard WAF block
 *   (`Attention Required! | Sorry, you have been blocked`) and poisons the app's WebView profile.
 * - Sending `X-Requested-With: XMLHttpRequest` with a clean Chrome UA passes through to the
 *   normal, solvable managed challenge.
 *
 * On older WebViews (< Chromium 142) without `CUSTOM_REQUEST_HEADERS`, same-host GET requests
 * are proxied through OkHttp (which sends no `X-Requested-With`) before giving up with a clear
 * message asking the user to update Android System WebView (never the extension).
 */
internal class CloudflareClearance(
    private val baseUrl: () -> String,
    private val userAgent: () -> String?,
    private val cookieJar: () -> CookieJar,
    private val cleanClient: (() -> OkHttpClient)? = null,
) {
    private val mutex = Mutex()
    private val profilePrimed = AtomicBoolean(false)

    suspend fun ensure(force: Boolean = false) {
        mutex.withLock {
            if (!profilePrimed.get()) {
                primeWebViewProfile()
            }
            if (!force && hasClearance()) return
            if (force) clearClearanceCookie()
            passChallenge()
        }
    }

    /**
     * Applies `X-Requested-With: XMLHttpRequest` on the WebView profile without fetching any remote
     * URL, so manual WebView opens are protected even when a valid `cf_clearance` already exists.
     */
    private suspend fun primeWebViewProfile() {
        val siteOrigin = origin(baseUrl())
        try {
            runWebView<Unit>(timeout = 5.seconds) {
                val cleanUa = sanitizeBrowserUserAgent(this@CloudflareClearance.userAgent(), this.userAgent)
                cleanUa?.let { this.userAgent = it }
                if (originMatchedHeaderSupported) {
                    setOriginMatchedHeader("X-Requested-With", SAFE_XRW_VALUE, setOf(siteOrigin))
                    SafeLog.d("clearance: primed WebView profile header ($SAFE_XRW_VALUE) for $siteOrigin")
                } else {
                    SafeLog.w("clearance: CUSTOM_REQUEST_HEADERS unsupported during profile prime (WebView < 142)")
                }
                profilePrimed.set(true)
                resolve(Unit)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            SafeLog.w("clearance: profile prime skipped (${e.javaClass.simpleName})")
        }
    }

    fun hasClearance(): Boolean {
        val url = baseUrl().toHttpUrlOrNull() ?: return false
        val cookie = cookieJar().loadForRequest(url).firstOrNull { it.name == CLEARANCE_COOKIE } ?: return false
        return cookie.expiresAt <= 0L || cookie.expiresAt > System.currentTimeMillis() + 30_000L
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

                val headerSupported = originMatchedHeaderSupported
                if (headerSupported) {
                    setOriginMatchedHeader("X-Requested-With", SAFE_XRW_VALUE, setOf(siteOrigin))
                    profilePrimed.set(true)
                    SafeLog.d("clearance: set X-Requested-With=$SAFE_XRW_VALUE for $siteOrigin")
                } else {
                    SafeLog.w("clearance: CUSTOM_REQUEST_HEADERS unsupported; using proxy fallback for same-host GETs")
                    val proxyOkHttp = cleanClient?.invoke()
                    if (proxyOkHttp != null && siteHost != null) {
                        interceptRequest { request ->
                            if (request.method == "GET" && request.url.host.equals(siteHost, ignoreCase = true)) {
                                proxyRequest(request, proxyOkHttp)
                            } else {
                                null
                            }
                        }
                    }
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
                            wafBlocked = (info["wafBlocked"] as? JsonPrimitive)?.booleanOrNull == true,
                            siteRestricted = (info["siteRestricted"] as? JsonPrimitive)?.booleanOrNull == true,
                            plain403 = (info["plain403"] as? JsonPrimitive)?.booleanOrNull == true,
                        )

                        val blockError = classifyClearanceBlock(state, headerSupported)
                        if (blockError != null) {
                            val since = blockSince ?: TimeSource.Monotonic.markNow().also { blockSince = it }
                            if (since.elapsedNow() > BLOCK_CONFIRM_DELAY) {
                                SafeLog.w("clearance: blocked (waf=${state.wafBlocked}, restricted=${state.siteRestricted}, plain403=${state.plain403}, xrwSupported=$headerSupported)")
                                reject(IOException(blockError))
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

                        if (state.ready && (state.href.startsWith(siteOrigin) || state.href.isEmpty()) && hasClearance()) {
                            SafeLog.d("clearance: cf_clearance acquired")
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
        const val SAFE_XRW_VALUE = "XMLHttpRequest"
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
                const wafBlocked = /Attention Required/i.test(t) ||
                    /Sorry,\s*you have been blocked/i.test(text) ||
                    /You are unable to access/i.test(text);
                const challenge = !wafBlocked && (
                    /Just a moment|Um momento/i.test(t) ||
                    html.includes('_cf_chl_opt') ||
                    !!document.querySelector('#challenge-form, #cf-challenge-running, .cf-browser-verification')
                );
                const siteRestricted = text.includes('Acesso Restrito') ||
                    text.includes('Conexão barrada') ||
                    html.includes('PROTEÇÃO 3X YAOI');
                const plain403 = /^403\s*Forbidden$/i.test(trimmed) || (trimmed.length <= 40 && /\b403\b/.test(trimmed));
                return {
                    title: t,
                    href: location.href,
                    ready: document.readyState,
                    challenge,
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
