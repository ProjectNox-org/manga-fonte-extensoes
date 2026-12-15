package eu.kanade.tachiyomi.multisrc.aurora

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import keiyoushi.utils.applicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration

/**
 * Suwayomi's CEF WebView reports null URLs for about:srcdoc pages, which crashes the core WebViewClient.
 * This opens the real chapter page and captures the captcha token its own Turnstile widget posts back.
 */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
internal suspend fun solveTurnstileHeadlessWebView(
    url: String,
    siteKey: String,
    action: String? = null,
    cData: String? = null,
    timeout: Duration,
): String = withContext(Dispatchers.Main) {
    withTimeout(timeout) {
        suspendCancellableCoroutine { continuation ->
            val webView = WebView(applicationContext)
            val finished = AtomicBoolean(false)
            val mainHandler = Handler(Looper.getMainLooper())

            fun destroy() {
                mainHandler.post {
                    runCatching {
                        webView.stopLoading()
                        webView.destroy()
                    }
                }
            }

            fun finish(result: Result<String>) {
                if (finished.compareAndSet(false, true)) {
                    destroy()
                    continuation.resumeWith(result)
                }
            }

            webView.settings.javaScriptEnabled = true
            webView.settings.domStorageEnabled = true
            val currentUa = webView.settings.userAgentString.orEmpty()
            webView.settings.userAgentString =
                reducedChromeUserAgent(currentUa) ?: FALLBACK_MOBILE_UA
            runCatching { CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true) }
            webView.webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    view?.evaluateJavascript(CAPTURE_SCRIPT, null)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    view?.evaluateJavascript(CAPTURE_SCRIPT, null)
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: android.webkit.WebResourceRequest?,
                    error: android.webkit.WebResourceError?,
                ) {
                    if (request?.isForMainFrame == true) finish(Result.failure(Exception("Captcha page load failed")))
                }
            }
            webView.addJavascriptInterface(
                object {
                    @JavascriptInterface
                    fun postMessage(message: String) {
                        when {
                            message.startsWith("token:") -> finish(Result.success(message.removePrefix("token:")))
                            message.startsWith("error:") ->
                                finish(Result.failure(Exception("Captcha Failed! ${message.removePrefix("error:")}")))
                            message == "cancel" -> finish(Result.failure(Exception("Captcha cancelled")))
                        }
                    }
                },
                "turnstileBridge",
            )
            continuation.invokeOnCancellation { destroy() }
            webView.loadUrl(url)
        }
    }
}

private const val FALLBACK_MOBILE_UA =
    "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

private const val CAPTURE_SCRIPT = """
(function(){
  if (window.__noxCapture) return;
  window.__noxCapture = true;
  var bridge = window.turnstileBridge || {};
  function report(body){
    try {
      var j = JSON.parse(body);
      var t = j && (j.captchaToken || j.token);
      if (t) bridge.postMessage('token:' + t);
    } catch(e) {}
  }
  var of = window.fetch;
  if (of && !of.__noxWrapped) {
    var wf = function(input, init){
      try { if (init && typeof init.body === 'string') report(init.body); } catch(e) {}
      return of.apply(this, arguments);
    };
    wf.__noxWrapped = true;
    window.fetch = wf;
  }
  var os = XMLHttpRequest.prototype.send;
  if (os && !os.__noxWrapped) {
    var ws = function(body){
      try { if (typeof body === 'string') report(body); } catch(e) {}
      return os.apply(this, arguments);
    };
    ws.__noxWrapped = true;
    XMLHttpRequest.prototype.send = ws;
  }
})();
"""
