package eu.kanade.tachiyomi.extension.pt.tomato

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.Headers
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream

internal const val PROD_API_URL = "https://prod-api.tomatoanimes.com"
internal const val OFFICIAL_CONNECT_TIMEOUT_MS = 8_000
internal const val REFRESH_SKEW_MS = 60_000L
internal const val REFRESH_FAIL_COOLDOWN_MS = 15_000L
internal const val SESSION_EXPIRED_MESSAGE =
    "Sua sessão da Tomato expirou. Abra as configurações da extensão e faça login novamente."

private val BASE64URL_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

private fun decodeBase64Url(input: String): ByteArray? {
    val clean = input.trim().trimEnd('=')
    if (clean.isEmpty()) return null
    val out = ArrayList<Byte>((clean.length * 3) / 4)
    var buffer = 0
    var bits = 0
    for (ch in clean) {
        val idx = BASE64URL_ALPHABET.indexOf(ch)
        if (idx < 0) return null
        buffer = (buffer shl 6) or idx
        bits += 6
        if (bits >= 8) {
            bits -= 8
            out.add(((buffer shr bits) and 0xFF).toByte())
        }
    }
    return out.toByteArray()
}

internal fun computeTokenExpiresAtMs(
    expiresInSeconds: Long?,
    accessToken: String?,
    nowMs: Long = System.currentTimeMillis(),
): Long {
    if (expiresInSeconds != null && expiresInSeconds > 0L) {
        return nowMs + expiresInSeconds * 1_000L
    }
    val payloadSegment = accessToken
        ?.trim()
        ?.removePrefix("Bearer ")
        ?.split('.')
        ?.getOrNull(1)
        ?: return 0L
    return runCatching {
        val json = decodeBase64Url(payloadSegment)?.toString(Charsets.UTF_8) ?: return 0L
        val exp = (Json.parseToJsonElement(json).jsonObject["exp"] as? JsonPrimitive)
            ?.contentOrNull
            ?.toLongOrNull()
            ?: return 0L
        if (exp > 0L) exp * 1_000L else 0L
    }.getOrDefault(0L)
}

internal fun isRefreshNeeded(
    tokenExpiresAtMs: Long,
    nowMs: Long = System.currentTimeMillis(),
    skewMs: Long = REFRESH_SKEW_MS,
): Boolean = tokenExpiresAtMs > 0L && nowMs + skewMs >= tokenExpiresAtMs

internal fun isPermanentRefreshError(httpCode: Int, errorCode: String?): Boolean = httpCode == 401 && errorCode?.lowercase() in setOf(
    "invalid_refresh_token",
    "session_revoked",
    "account_deleted",
)

internal suspend fun performWithSingleRefresh(
    initialToken: String,
    execute: suspend (String) -> Response,
    refresh: (String) -> String?,
): Response {
    val first = execute(initialToken)
    if (first.code != 401) {
        return first.requireSuccess()
    }
    first.close()
    val renewed = refresh(initialToken) ?: throw IOException(SESSION_EXPIRED_MESSAGE)
    val second = execute(renewed)
    if (second.code == 401) {
        second.close()
        throw IOException(SESSION_EXPIRED_MESSAGE)
    }
    return second.requireSuccess()
}
private const val EDGE_API_HOST = "edge.betomato.com"
private const val PROD_API_HOST = "prod-api.tomatoanimes.com"
private const val OFFICIAL_USER_AGENT = "okhttp/4.11.0"
private const val OFFICIAL_ACCEPT = "application/json, text/plain, */*"
private const val OFFICIAL_ACCEPT_ENCODING = "gzip, deflate"
private const val MAX_ERROR_BODY_BYTES = 256L * 1024L
private val NATIVE_USER_AGENT = System.getProperty("http.agent")?.filter { it.code in 0x20..0x7e }?.takeIf(String::isNotBlank) ?: "Dalvik/2.1.0"
internal fun Headers.withBearer(token: String?): Headers = newBuilder().set("Accept", "application/json").apply { token?.trim()?.removePrefix("Bearer ")?.takeIf(String::isNotEmpty)?.let { set("Authorization", "Bearer $it") } }.build()
internal fun Headers.withMangaNativeHeaders(token: String?): Headers = withBearer(token)
    .newBuilder()
    .set("User-Agent", "tomato-android")
    .set("Accept-Language", "pt-BR,pt;q=0.9,en-US;q=0.8,en;q=0.7")
    .build()
internal fun Headers.withNativeAuthHeaders(): Headers = newBuilder().set("Accept", "application/json").set("User-Agent", NATIVE_USER_AGENT).removeAll("Authorization").build()
internal fun Request.withOfficialClientHeaders(appVersion: String): Request = if (!usesOfficialClientContract()) {
    this
} else {
    newBuilder()
        .header("Accept", OFFICIAL_ACCEPT)
        .header("Accept-Encoding", OFFICIAL_ACCEPT_ENCODING)
        .header("User-Agent", OFFICIAL_USER_AGENT)
        .header("request-time", System.currentTimeMillis().toString())
        .build()
}

internal fun Request.usesOfficialClientContract(): Boolean {
    if (url.host != PROD_API_HOST && url.host != EDGE_API_HOST) return false
    val path = url.encodedPath
    return path == "/v2/content/search" ||
        path == "/v2/content/categories" ||
        path == "/v2/manga/feed" ||
        path == "/manga/query/"
}

internal fun Request.fallbackRequest(): Request? {
    if (url.host !in setOf(PROD_API_HOST, EDGE_API_HOST) || !canRetry()) return null
    val fallbackHost = if (url.host == PROD_API_HOST) EDGE_API_HOST else PROD_API_HOST
    return newBuilder().url(url.newBuilder().host(fallbackHost).build()).build()
}

private fun Request.canRetry(): Boolean {
    if (method == "GET") return true
    val path = url.encodedPath
    return path == "/v2/content/search" ||
        path == "/manga/query/" ||
        path == "/tokenlogin/" ||
        path == "/checkupdate/"
}

internal fun IOException.isConnectionFailure() = this is UnknownHostException || this is ConnectException || this is SocketTimeoutException

internal fun Response.decodeContentEncoding(): Response {
    val encoding = header("Content-Encoding")?.substringBefore(',')?.trim()?.lowercase()
    val decoded = when (encoding) {
        "gzip" -> GZIPInputStream(body.byteStream()).use { it.readBytes() }
        "deflate" -> InflaterInputStream(body.byteStream()).use { it.readBytes() }
        else -> return this
    }
    return newBuilder().removeHeader("Content-Encoding").removeHeader("Content-Length").body(decoded.toResponseBody(body.contentType())).build()
}

internal fun Response.requireSuccess(): Response {
    if (isSuccessful) return this
    val apiMessage = runCatching {
        val raw = peekBody(MAX_ERROR_BODY_BYTES).string()
        val obj = Json.parseToJsonElement(raw).jsonObject
        val nested = (obj["error"] as? JsonObject)?.get("message") as? JsonPrimitive
        sequenceOf(nested, obj["message"], obj["status"], obj["error"], obj["detail"])
            .filterIsInstance<JsonPrimitive>()
            .filter(JsonPrimitive::isString)
            .mapNotNull(JsonPrimitive::contentOrNull)
            .map(String::trim)
            .firstOrNull(String::isNotEmpty)
    }.getOrNull()
    val message = when {
        code == 401 -> SESSION_EXPIRED_MESSAGE
        code == 403 -> {
            val detail = apiMessage?.replace(Regex("[\\r\\n]+"), " ")?.take(200)
            if (!detail.isNullOrBlank()) {
                "Acesso negado pela Tomato (HTTP 403: $detail)."
            } else {
                "Acesso negado pela Tomato (HTTP 403)."
            }
        }
        code == 429 -> "Muitas solicitações à Tomato. Tente novamente em instantes."
        code in 500..599 -> "Servidor Tomato indisponível. Tente novamente mais tarde."
        !apiMessage.isNullOrBlank() -> apiMessage.replace(Regex("[\\r\\n]+"), " ").take(300)
        else -> "A Tomato retornou HTTP $code."
    }
    close()
    throw IOException(message)
}

internal fun resolveAuthErrorMessage(authRes: AuthResponseDto?, registering: Boolean, httpCode: Int = 0): String {
    if (authRes?.resolvedBanned == true) {
        val reason = authRes.resolvedBanReason
        return if (reason != null) "Conta banida: $reason" else "Conta banida na Tomato."
    }
    val errCode = authRes?.error?.code?.lowercase()
    val errMsg = authRes?.error?.message?.takeIf(String::isNotBlank)
    return when {
        httpCode == 404 ->
            if (registering) {
                "Rota de cadastro indisponível no servidor (HTTP 404)."
            } else {
                "Rota de login indisponível no servidor (HTTP 404)."
            }
        httpCode == 423 || errCode == "account_locked" ->
            "Acesso bloqueado pelo servidor (HTTP 423 — verificação do app oficial Tomato necessária)."
        httpCode == 422 || authRes?.statusCode == 30 ->
            "Falha na verificação do hCaptcha. Resolva o desafio novamente."
        httpCode == 409 || authRes?.statusCode == 9 ->
            "Já existe uma conta cadastrada com este e-mail ou usuário."
        httpCode == 401 ->
            "E-mail ou senha inválidos."
        httpCode == 403 ->
            if (registering) {
                "Cadastro negado pelo servidor (HTTP 403)."
            } else {
                "Login negado pelo servidor (HTTP 403)."
            }
        httpCode == 429 ->
            "Muitas tentativas. Aguarde alguns instantes e tente novamente."
        httpCode == 400 || authRes?.statusCode == 1 || authRes?.statusCode == 10 ->
            errMsg ?: if (registering) {
                "Dados inválidos para cadastro (HTTP ${if (httpCode > 0) httpCode else 400})."
            } else {
                "Dados inválidos ou verificação hCaptcha recusada. Verifique e-mail/senha ou use Token Manual."
            }
        httpCode in 500..599 ->
            "Servidor Tomato indisponível (HTTP $httpCode). Tente novamente mais tarde."
        authRes?.statusCode == 8 -> "Erro ao criar conta. Tente novamente mais tarde."
        authRes?.statusCode == 11 || authRes?.statusCode == 12 -> "Nome de usuário inválido."
        !errMsg.isNullOrBlank() -> errMsg
        !authRes?.message.isNullOrBlank() -> authRes.message
        authRes == null && httpCode > 0 ->
            if (registering) {
                "Resposta inválida do servidor ao cadastrar (HTTP $httpCode)."
            } else {
                "Resposta inválida do servidor ao entrar (HTTP $httpCode)."
            }
        authRes?.statusCode != null ->
            if (registering) {
                "Falha ao criar conta (Código: ${authRes.statusCode})."
            } else {
                "Falha na autenticação (Código: ${authRes.statusCode})."
            }
        else ->
            if (registering) {
                "Falha ao criar conta${if (httpCode > 0) " (HTTP $httpCode)" else "."}"
            } else {
                "Falha na autenticação${if (httpCode > 0) " (HTTP $httpCode)" else "."}"
            }
    }
}
