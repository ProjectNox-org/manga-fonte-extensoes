@file:OptIn(keiyoushi.utils.NativeWebViewApi::class)

package eu.kanade.tachiyomi.extension.pt.yomumangas

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebView
import keiyoushi.utils.runWebViewBlocking
import keiyoushi.utils.ui.topActivity
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Passes YomuMangas' Cloudflare check in a hidden WebView with the same browser User-Agent
 * OkHttp sends. The host interceptor opens the engine's default WebView UA, which Cloudflare
 * keeps in the challenge, so the challenge never completes; replacing it here also makes the
 * issued cf_clearance valid for the following requests. No overlay is shown.
 */
internal class YomuCloudflareInterceptor : Interceptor {

    private val lock = Any()

    @Volatile
    private var passes = 0

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val passesBefore = passes
        val response = chain.proceed(request)
        if (!response.isChallenge()) return response
        response.close()
        synchronized(lock) {
            if (passes == passesBefore) {
                pass(chain, request)
                passes++
            }
        }
        return chain.proceed(request)
    }

    private fun pass(chain: Interceptor.Chain, request: Request) {
        val origin = "${request.url.scheme}://${request.url.host}"
        val targetUrl = challengeNavigationUrl(request, origin)
        try {
            val previous = clearance(origin)
            var hostDialog: Dialog? = null
            try {
                runWebViewBlocking<Unit>(chain.call(), TIMEOUT) {
                    userAgent = request.header("User-Agent").orEmpty()
                    withNativeWebView { view ->
                        hostDialog = attachHiddenWindow(view)
                    }
                    poll(POLL_INTERVAL) {
                        val current = clearance(origin)
                        if (current != null && current != previous) {
                            resolve(Unit)
                        }
                    }
                    loadUrl(targetUrl)
                }
            } finally {
                val dialog = hostDialog
                if (dialog != null) {
                    Handler(Looper.getMainLooper()).post {
                        runCatching { dialog.dismiss() }
                    }
                }
            }
            CookieManager.getInstance().flush()
            if (clearance(origin) == null) {
                throw IOException("O Yomu Mangás recusou a verificação do Cloudflare. Verifique a conexão e tente novamente.")
            }
        } catch (e: UnsupportedOperationException) {
            throw IOException("Atualize o Android System WebView para passar pela verificação do Cloudflare.", e)
        } catch (e: IOException) {
            throw e
        } catch (e: Throwable) {
            throw IOException("Abra o Yomu Mangás no WebView do aplicativo para passar pela verificação do Cloudflare.", e)
        }
    }

    private fun attachHiddenWindow(webView: WebView): Dialog? = runCatching {
        val activity = topActivity()
        (webView.parent as? ViewGroup)?.removeView(webView)
        val dialog = Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar).apply {
            window?.apply {
                setLayout(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                )
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                addFlags(
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                )
                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                attributes = attributes.apply { alpha = 0f }
            }
            setContentView(webView)
        }
        webView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        dialog.show()
        dialog
    }.getOrNull()

    private fun challengeNavigationUrl(request: Request, origin: String): String {
        val path = request.url.encodedPath.lowercase()
        val isImage = path.endsWith(".jpg") ||
            path.endsWith(".jpeg") ||
            path.endsWith(".png") ||
            path.endsWith(".webp") ||
            path.endsWith(".avif") ||
            path.endsWith(".gif")
        if (!isImage) return request.url.toString()
        val referer = request.header("Referer")?.trim()
        return if (!referer.isNullOrEmpty() && referer.startsWith(origin)) referer else "$origin/"
    }

    private fun clearance(origin: String): String? = CookieManager.getInstance().getCookie(origin)
        ?.split("; ")
        ?.firstOrNull { it.startsWith("cf_clearance=") }

    private fun Response.isChallenge(): Boolean {
        if (code != 403 && code != 503) return false
        if (header("cf-mitigated")?.equals("challenge", ignoreCase = true) == true) return true
        val snippet = try {
            peekBody(8192).string()
        } catch (_: IOException) {
            ""
        }
        return snippet.contains("_cf_chl_opt") ||
            snippet.contains("cf-turnstile") ||
            snippet.contains("/cdn-cgi/challenge-platform") ||
            snippet.contains("Just a moment") ||
            snippet.contains("Um momento") ||
            snippet.contains("Executando verificação de segurança")
    }

    companion object {
        private val TIMEOUT = 60.seconds
        private val POLL_INTERVAL = 250.milliseconds
    }
}
