package eu.kanade.tachiyomi.multisrc.aurora

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Suwayomi's CloudflareInterceptor treats any 403/503 from a Cloudflare-fronted host as an edge challenge and
 * replaces the response with FlareSolverr's browser HTML. Reader API errors are intentional JSON (captcha_required,
 * gate_disabled, unauthorized), so hide the Cloudflare marker for them before that interceptor sees the response.
 */
internal object AuroraApiJsonInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        val server = response.header("Server")
        val intentionalJsonError = (response.code == 403 || response.code == 503) &&
            request.url.encodedPath.startsWith("/api/") &&
            response.header("Content-Type")?.contains("application/json", ignoreCase = true) == true &&
            server?.contains("cloudflare", ignoreCase = true) == true
        return if (intentionalJsonError) response.newBuilder().removeHeader("Server").build() else response
    }
}
