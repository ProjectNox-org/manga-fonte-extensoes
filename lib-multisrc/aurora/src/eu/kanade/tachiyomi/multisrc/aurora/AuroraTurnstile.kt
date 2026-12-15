package eu.kanade.tachiyomi.multisrc.aurora

import keiyoushi.utils.applicationContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Suwayomi's Android shim has no Resources, so the core Turnstile helper fails before opening its WebView.
 * Its host does provide a WebView (CEF), so run the same widget headless without the Activity overlay.
 */
internal fun androidCaptchaUiAvailable(): Boolean = runCatching { applicationContext.resources.configuration.uiMode }.isSuccess

internal suspend fun solveTurnstileHeadless(
    url: String,
    siteKey: String,
    action: String? = null,
    cData: String? = null,
    timeout: Duration = 2.minutes,
): String = solveTurnstileHeadlessWebView(url, siteKey, action, cData, timeout)

internal fun turnstileHtml(
    siteKey: String,
    action: String? = null,
    cData: String? = null,
    theme: String = "light",
): String = """
    <!DOCTYPE html>
    <html>
    <head>
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <link rel="icon" href="data:,">
        <style>
            html, body {
                margin: 0;
                padding: 0;
                width: 100%;
                height: 100%;
                background: transparent;
                display: flex;
                justify-content: center;
                align-items: center;
            }
            #challenge {
                display: flex;
                justify-content: center;
                align-items: center;
            }
        </style>
    </head>
    <body>
        <div id="challenge"></div>
        <script>
            function onTurnstileLoad() {
                const options = {
                    sitekey: ${jsString(siteKey)},
                    theme: ${jsString(theme)},
                    appearance: 'interaction-only',
                    callback: function (token) {
                        window.turnstileBridge.postMessage('token:' + token);
                    },
                    'error-callback': function (e) {
                        window.turnstileBridge.postMessage('error:' + String(e || 'unknown'));
                    },
                    'expired-callback': function () {
                        window.turnstileBridge.postMessage('error:expired');
                    },
                    'timeout-callback': function () {
                        window.turnstileBridge.postMessage('error:timeout');
                    },
                };

                const action = ${jsString(action)};
                if (action !== null) options.action = action;

                const cData = ${jsString(cData)};
                if (cData !== null) options.cData = cData;

                turnstile.render('#challenge', options);
            }
        </script>
        <script src="https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit&amp;onload=onTurnstileLoad"
                onerror="window.turnstileBridge.postMessage('error:script_load_failed')"></script>
    </body>
    </html>
""".trimIndent()

internal fun jsString(value: String?): String {
    if (value == null) return "null"
    return buildString {
        append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
        append('"')
    }
}

// The WebView's default UA carries "; wv" and "Version/4.0"; real Chrome sends this reduced form.
internal fun reducedChromeUserAgent(webViewUserAgent: String): String? {
    val major = Regex("""Chrome/(\d+)""").find(webViewUserAgent)?.groupValues?.get(1) ?: return null
    return "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Mobile Safari/537.36"
}
