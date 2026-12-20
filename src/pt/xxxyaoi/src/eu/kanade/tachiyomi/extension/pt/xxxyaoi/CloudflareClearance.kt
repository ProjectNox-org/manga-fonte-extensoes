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
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Passes the site's managed Cloudflare challenge in a background WebView. Android WebView adds an
 * `X-Requested-With` header that the site blocks with a plain 403 page, so the header is replaced
 * with an empty value for the site's origin before loading the catalog. Cookies stay in the shared
 * CookieManager, so the source's OkHttp client and WebView use the same `cf_clearance` and UA.
 */
internal class CloudflareClearance(
    private val baseUrl: () -> String,
    private val userAgent: () -> String?,
    private val cookieJar: () -> CookieJar,
) {
    private val mutex = Mutex()

    suspend fun ensure(force: Boolean = false) {
        mutex.withLock {
            if (!force && hasClearance()) return
            if (force) clearClearanceCookie()
            passChallenge()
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
        val ua = userAgent()?.trim()?.takeIf { it.isNotEmpty() }
        try {
            runWebView<Boolean>(timeout = 90.seconds) {
                ua?.let { userAgent = it }
                setOriginMatchedHeader("X-Requested-With", "", setOf(siteOrigin))
                var challengeSince: TimeMark? = null
                var normalSince: TimeMark? = null
                var restrictedSince: TimeMark? = null
                var shown = false

                poll(700.milliseconds) {
                    evaluateJs(PROBE_SCRIPT) { raw ->
                        val info = parseJsonOrNull(raw) as? JsonObject ?: return@evaluateJs
                        val title = (info["title"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                        val href = (info["href"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                        val challenge = (info["challenge"] as? JsonPrimitive)?.booleanOrNull == true
                        val restricted = (info["restricted"] as? JsonPrimitive)?.booleanOrNull == true
                        val ready = (info["ready"] as? JsonPrimitive)?.contentOrNull == "complete"

                        if (restricted) {
                            val since = restrictedSince ?: TimeSource.Monotonic.markNow().also { restrictedSince = it }
                            if (since.elapsedNow() > 2.seconds) {
                                reject(IOException(SITE_BLOCKED))
                            }
                            return@evaluateJs
                        }
                        restrictedSince = null

                        if (challenge) {
                            normalSince = null
                            val since = challengeSince ?: TimeSource.Monotonic.markNow().also { challengeSince = it }
                            if (!shown && since.elapsedNow() > 8.seconds) {
                                shown = showToUser(CHALLENGE_AREA)
                            }
                            return@evaluateJs
                        }
                        challengeSince = null

                        if (ready && (href.startsWith(siteOrigin) || href.isEmpty()) && hasClearance()) {
                            resolve(true)
                            return@evaluateJs
                        }
                        if (ready && !title.contains("Just a moment", true) && !title.contains("Um momento", true)) {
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
            throw IOException("Atualize o Android System WebView para passar pela verificação do Cloudflare", e)
        } catch (e: Throwable) {
            throw IOException(e.message ?: CLOUDFLARE_BLOCKED, e)
        } finally {
            runCatching { CookieManager.getInstance().flush() }
        }
    }

    companion object {
        private const val CLEARANCE_COOKIE = "cf_clearance"
        private const val SITE_BLOCKED = "O site bloqueou o acesso pelo WebView (Acesso Restrito). Desative VPN/DNS privado ou bloqueadores e tente novamente."
        private const val CHALLENGE_AREA = """#challenge-form, #cf-challenge-running, div:has(> input[name="cf-turnstile-response"]), .cf-turnstile"""
        private val PROBE_SCRIPT = """
            (() => {
                const t = document.title || '';
                const html = document.documentElement ? document.documentElement.outerHTML : '';
                const text = document.body ? (document.body.innerText || '') : '';
                const challenge = /Just a moment|Um momento|Attention Required/i.test(t) ||
                    html.includes('_cf_chl_opt') ||
                    !!document.querySelector('#challenge-form, #cf-challenge-running, .cf-browser-verification');
                const restricted = text.includes('Acesso Restrito') ||
                    text.includes('Conexão barrada') ||
                    html.includes('PROTEÇÃO 3X YAOI');
                return {
                    title: t,
                    href: location.href,
                    ready: document.readyState,
                    challenge,
                    restricted
                };
            })()
        """.trimIndent()
    }
}

private fun origin(url: String): String = url.toHttpUrlOrNull()?.let { parsed ->
    val port = if (parsed.port == okhttp3.HttpUrl.defaultPort(parsed.scheme)) "" else ":${parsed.port}"
    "${parsed.scheme}://${parsed.host}$port"
} ?: url.trimEnd('/')
