package eu.kanade.tachiyomi.extension.pt.xxxyaoi

import android.util.Log
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
class Genre(val name: String, val slug: String)

/** The library's form token, checksum factors, cookie, and AJAX target, from its encoded config. */
@Serializable
class LibraryConfig(
    @SerialName("f0") val tokenName: String,
    @SerialName("f1") val tokenValue: String,
    @SerialName("f2") val checksumName: String,
    @SerialName("n3") val pageFactor: Int,
    @SerialName("n4") val searchFactor: Int,
    @SerialName("n5") val statusFactor: Int,
    @SerialName("n6") val genreFactor: Int,
    @SerialName("n7") val checksumBase: Int,
    @SerialName("c8") val cookieName: String,
    @SerialName("c9") val cookieValue: String,
    val ajaxAction: String = DEFAULT_LIBRARY_ACTION,
    val ajaxEndpoint: String = DEFAULT_LIBRARY_ENDPOINT,
) {
    companion object {
        const val DEFAULT_LIBRARY_ACTION = "xyaoi_library_filter"
        const val DEFAULT_LIBRARY_ENDPOINT = "/wp-admin/admin-ajax.php"
    }
}

@Serializable
class LibraryResponse(val success: Boolean, val data: LibraryResult?)

@Serializable
class LibraryResult(
    val html: String,
    @SerialName("current_page") val currentPage: Int,
    @SerialName("total_pages") val totalPages: Int,
    @SerialName("total_posts") val totalPosts: Int? = null,
)

@Serializable
class GateResponse(val ok: Boolean = false, val exp: Long? = null)

/** Dynamic configuration for the reader's image unlock gate. */
@Serializable
data class GateConfig(
    val endpoint: String = DEFAULT_ENDPOINT,
    val tokenField: String = DEFAULT_TOKEN_FIELD,
    val fallbackField: String = DEFAULT_FALLBACK_FIELD,
    val sessionCookie: String = DEFAULT_SESSION_COOKIE,
) {
    companion object {
        const val DEFAULT_ENDPOINT = "/xy-gate"
        const val DEFAULT_TOKEN_FIELD = "ts"
        const val DEFAULT_FALLBACK_FIELD = "cf_fb"
        const val DEFAULT_SESSION_COOKIE = "xy_sl_exp"
    }
}

/** What a chapter's image requests need: Turnstile sitekey, per-chapter headers, and gate config. */
@Serializable
class ReaderImages(
    val siteKey: String = "",
    val headers: Map<String, String> = emptyMap(),
    val gate: GateConfig = GateConfig(),
)

/**
 * JVM-safe logger for extension diagnostics. Never throws in unit tests and should only receive
 * non-sensitive metadata (layer names, counts, header/key names, HTTP status codes).
 */
internal object SafeLog {
    private const val TAG = "XXXYaoi"

    fun d(message: String) {
        runCatching { Log.d(TAG, message) }
    }

    fun w(message: String, error: Throwable? = null) {
        runCatching {
            if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
        }
    }

    fun e(message: String, error: Throwable? = null) {
        runCatching {
            if (error != null) Log.e(TAG, message, error) else Log.e(TAG, message)
        }
    }
}
