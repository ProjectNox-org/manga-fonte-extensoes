package eu.kanade.tachiyomi.extension.pt.mangotoons

import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.preference.EditTextPreference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.call
import keiyoushi.network.fetch
import keiyoushi.network.rateLimit
import keiyoushi.source.KeiSource
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.source.model.SMangaUpdate
import keiyoushi.utils.getLocalStorage
import keiyoushi.utils.getPreferencesLazy
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

@Source
abstract class MangoToons :
    KeiSource(),
    ConfigurableSource {

    private val apiUrl = "https://api.mangotoons.com/api/v1"
    private val preferences by getPreferencesLazy()

    private val sessionManager by lazy {
        MangoToonsSessionManager(
            baseUrl = baseUrl,
            apiUrl = apiUrl,
            credentials = object : MangoToonsCredentialStore {
                override fun getEmail(): String = preferences.getString(PREF_EMAIL, "").orEmpty()
                override fun getPassword(): String = preferences.getString(PREF_PASSWORD, "").orEmpty()
            },
            tokenStore = object : MangoToonsTokenStore {
                @Volatile
                private var inMemory: String? = null

                override fun getToken(): String? = inMemory
                    ?: preferences.getString(PREF_SESSION_TOKEN, null)?.takeIf(String::isNotBlank)?.also { inMemory = it }

                override fun setToken(token: String?) {
                    val clean = token?.trim()?.takeIf(String::isNotEmpty)
                    inMemory = clean
                    preferences.edit().apply {
                        if (clean == null) remove(PREF_SESSION_TOKEN) else putString(PREF_SESSION_TOKEN, clean)
                    }.apply()
                }
            },
            webViewTokenReader = {
                runCatching {
                    getLocalStorage(baseUrl, JWT_STORAGE_KEY)?.trim()?.takeIf(String::isNotEmpty)
                }.getOrNull()
            },
            requestExecutor = { request -> client.call(request, ensureSuccess = false) },
            baseHeadersProvider = { headers },
        )
    }

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == PREF_EMAIL || key == PREF_PASSWORD) {
            sessionManager.onCredentialsChanged()
        }
    }

    init {
        preferences.registerOnSharedPreferenceChangeListener(prefListener)
    }

    // the page manifest answers 429 (Retry-After: 10) from about 12 requests a minute
    override fun OkHttpClient.Builder.configureClient() = rateLimit(1, 5.seconds) { it.encodedPath.endsWith("/manifest") }
        .rateLimit(2)

    override fun getHomeUrl(): String = baseUrl

    override fun getMangaUrl(manga: SManga): String = "$baseUrl/obra/${manga.url.mangaId()}"

    override fun getChapterUrl(chapter: SChapter): String = "$baseUrl/obra/${chapter.url.mangaId()}/capitulo/${chapter.url.chapterNumber()}"

    override suspend fun getPopularMangaList(page: Int): MangasPage = mangaList(page) { addQueryParameter("ordenar", "populares") }

    override suspend fun getLatestMangaList(page: Int): MangasPage = mangaList(page) { addQueryParameter("ordenar", "recentes") }

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage = mangaList(page) {
        query.takeIf { it.isNotBlank() }?.let { addQueryParameter("busca", it) }
    }

    private suspend fun mangaList(page: Int, params: HttpUrl.Builder.() -> Unit): MangasPage {
        val url = "$apiUrl/obras".toHttpUrl().newBuilder()
            .addQueryParameter("pagina", page.toString())
            .addQueryParameter("limite", PAGE_LIMIT.toString())
            .apply(params)
            .build()

        return json.decodeFromString(MangaListDto.serializer(), sessionManager.getJson(url)).toMangasPage(baseUrl)
    }

    // details and chapters come from the same endpoint
    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val dto = json.decodeFromString(
            MangaDto.serializer(),
            sessionManager.getJson("$apiUrl/obras/${manga.url.mangaId()}".toHttpUrl()),
        )

        return SMangaUpdate(dto.toSManga(baseUrl), dto.chapterList())
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val mangaId = chapter.url.mangaId()
        val number = chapter.url.chapterNumber()

        val pages = json.decodeFromString(
            ManifestDto.serializer(),
            sessionManager.getJson("$apiUrl/leitor/obras/$mangaId/capitulos/$number/manifest".toHttpUrl()),
        ).toPageList()
        if (pages.isEmpty()) {
            throw IOException("Nenhuma página encontrada para este capítulo. Verifique se ele requer VIP ou está disponível no site.")
        }
        return pages
    }

    // ============================= Preferences ============================

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        val context = screen.context
        val warning = "⚠️ Os dados inseridos nesta seção serão usados somente para realizar o login automático na fonte."
        val message = "Insira %s para acessar o catálogo e capítulos da sua conta."

        EditTextPreference(context).apply {
            key = PREF_EMAIL
            title = "E-mail"
            summary = "E-mail de acesso"
            dialogMessage = buildString {
                appendLine(message.format("seu e-mail"))
                append("\n$warning")
            }
            setDefaultValue("")
            setOnBindEditTextListener { editText ->
                editText.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            }
            setOnPreferenceChangeListener { _, _ ->
                sessionManager.onCredentialsChanged()
                true
            }
        }.let(screen::addPreference)

        EditTextPreference(context).apply {
            key = PREF_PASSWORD
            title = "Senha"
            summary = "Senha de acesso"
            dialogMessage = buildString {
                appendLine(message.format("sua senha"))
                append("\n$warning")
            }
            setDefaultValue("")
            setOnBindEditTextListener { editText ->
                attachPasswordVisibilityToggle(editText)
            }
            setOnPreferenceChangeListener { _, _ ->
                sessionManager.onCredentialsChanged()
                true
            }
        }.let(screen::addPreference)
    }

    // the library stores /obra/{id} and /obra/{id}/capitulo/{numero}; older entries may carry ?slug=
    private fun String.mangaId(): String = substringAfter("/obra/").substringBefore("/").substringBefore("?")

    private fun String.chapterNumber(): String = substringBefore("?").substringAfterLast("/")

    companion object {
        private const val PAGE_LIMIT = 24
        private const val JWT_STORAGE_KEY = "mangotoons_jwt_token"
        private const val PREF_EMAIL = "mangotoons_email"
        private const val PREF_PASSWORD = "mangotoons_password"
        private const val PREF_SESSION_TOKEN = "mangotoons_session_token"

        private val json = Json { ignoreUnknownKeys = true }
    }
}

internal interface MangoToonsCredentialStore {
    fun getEmail(): String
    fun getPassword(): String
}

internal interface MangoToonsTokenStore {
    fun getToken(): String?
    fun setToken(token: String?)
}

internal class MangoToonsSessionManager(
    private val baseUrl: String,
    private val apiUrl: String,
    private val credentials: MangoToonsCredentialStore,
    private val tokenStore: MangoToonsTokenStore,
    private val webViewTokenReader: suspend () -> String? = { null },
    private val requestExecutor: suspend (Request) -> Response,
    private val baseHeadersProvider: () -> Headers = { Headers.headersOf() },
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val authMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var lastFailedEmail: String = ""

    @Volatile
    private var lastFailedPassword: String = ""

    @Volatile
    private var lastFailureMessage: String? = null

    @Volatile
    private var activeEmail: String? = null

    @Volatile
    private var activePassword: String? = null

    @Volatile
    private var pendingInvalidation: Boolean = false

    @Volatile
    private var transientCooldownUntil: TimeMark? = null

    fun onCredentialsChanged() {
        lastFailedEmail = ""
        lastFailedPassword = ""
        lastFailureMessage = null
        transientCooldownUntil = null
        pendingInvalidation = true
    }

    fun apiHeaders(token: String?): Headers = baseHeadersProvider().newBuilder()
        .set("Accept", "application/json")
        .set("Origin", baseUrl)
        .set("Referer", "$baseUrl/")
        .apply {
            if (!token.isNullOrBlank()) {
                set("Authorization", "Bearer $token")
            } else {
                removeAll("Authorization")
            }
        }
        .build()

    suspend fun getJson(url: HttpUrl): String {
        val token = resolveToken(forceRefresh = false, rejectedToken = null)
        val firstResponse = executeGet(url, token)

        if (!shouldRetryAuth(firstResponse)) {
            return handleResponse(firstResponse)
        }

        firstResponse.close()
        // At most one retry per request to prevent authentication loops.
        val renewedToken = resolveToken(forceRefresh = true, rejectedToken = token)
        val retryResponse = executeGet(url, renewedToken)
        return handleResponse(retryResponse)
    }

    private suspend fun resolveToken(forceRefresh: Boolean, rejectedToken: String?): String = authMutex.withLock {
        syncCredentialStateLocked()

        if (!forceRefresh) {
            tokenStore.getToken()?.takeIf(String::isNotBlank)?.let { return@withLock it }
        } else if (rejectedToken != null) {
            val current = tokenStore.getToken()?.takeIf(String::isNotBlank)
            if (current != null && current != rejectedToken) {
                return@withLock current
            }
            tokenStore.setToken(null)
        }

        val email = credentials.getEmail().trim()
        val password = credentials.getPassword()

        if (email.isNotEmpty() && password.isNotEmpty()) {
            return@withLock loginLocked(email, password)
        }

        val webToken = webViewTokenReader()?.takeIf(String::isNotBlank)
        if (webToken != null && webToken != rejectedToken) {
            tokenStore.setToken(webToken)
            activeEmail = null
            activePassword = null
            return@withLock webToken
        }

        throw IOException(LOGIN_REQUIRED_MESSAGE)
    }

    private fun syncCredentialStateLocked() {
        val email = credentials.getEmail().trim()
        val password = credentials.getPassword()

        if (pendingInvalidation) {
            pendingInvalidation = false
            tokenStore.setToken(null)
            activeEmail = null
            activePassword = null
            return
        }

        if (activeEmail != null && (email != activeEmail || password != activePassword)) {
            tokenStore.setToken(null)
            activeEmail = null
            activePassword = null
            lastFailedEmail = ""
            lastFailedPassword = ""
            lastFailureMessage = null
            transientCooldownUntil = null
        }
    }

    private suspend fun loginLocked(email: String, password: String): String {
        if (email == lastFailedEmail && password == lastFailedPassword) {
            throw IOException(lastFailureMessage ?: INVALID_CREDENTIALS_MESSAGE)
        }
        val cooldown = transientCooldownUntil
        if (cooldown != null && !cooldown.hasPassedNow()) {
            throw IOException(lastFailureMessage ?: "Autenticação temporariamente aguardando nova tentativa.")
        }

        val payload = json.encodeToString(LoginRequestDto.serializer(), LoginRequestDto(email, password))
        val loginHeaders = apiHeaders(token = null).newBuilder()
            .set("Content-Type", "application/json")
            .build()
        val req = Request.Builder()
            .url("$apiUrl/auth/login")
            .headers(loginHeaders)
            .fetch(Fetch.XHR.from("$baseUrl/"))
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val response = try {
            requestExecutor(req)
        } catch (e: IOException) {
            transientCooldownUntil = timeSource.markNow() + TRANSIENT_COOLDOWN
            val msg = "Falha de rede ao autenticar na MangoToons."
            lastFailureMessage = msg
            throw IOException(msg, e)
        }

        return response.use { res ->
            val body = res.body.string()
            if (isCloudflareResponse(res, body)) {
                transientCooldownUntil = timeSource.markNow() + TRANSIENT_COOLDOWN
                lastFailureMessage = CLOUDFLARE_MESSAGE
                throw IOException(CLOUDFLARE_MESSAGE)
            }

            if (res.code == 429) {
                transientCooldownUntil = timeSource.markNow() + TRANSIENT_COOLDOWN
                val msg = RATE_LIMIT_MESSAGE
                lastFailureMessage = msg
                throw IOException(msg)
            }

            val parsed = runCatching { json.decodeFromString(LoginResponseDto.serializer(), body) }.getOrNull()

            if (!res.isSuccessful) {
                val detail = parsed?.detail?.trim()?.takeIf(String::isNotEmpty)
                val passwordPending = res.header("x-password-pending").equals("true", ignoreCase = true) ||
                    parsed?.passwordPending == true ||
                    detail?.contains("migrada", ignoreCase = true) == true
                val msg = when {
                    passwordPending -> detail ?: "Sua conta precisa atualizar a senha no site MangoToons."
                    res.code == 401 || res.code == 400 || res.code == 422 -> detail ?: INVALID_CREDENTIALS_MESSAGE
                    res.code == 403 -> detail ?: "Acesso negado ao autenticar na MangoToons (HTTP 403)."
                    else -> detail ?: "Erro ao autenticar na MangoToons (HTTP ${res.code})."
                }
                if (res.code in setOf(400, 401, 403, 422) || passwordPending) {
                    lastFailedEmail = email
                    lastFailedPassword = password
                    transientCooldownUntil = null
                } else {
                    transientCooldownUntil = timeSource.markNow() + TRANSIENT_COOLDOWN
                }
                lastFailureMessage = msg
                throw IOException(msg)
            }

            if (parsed?.mfaRequired == true) {
                val msg = "Sua conta exige verificação em duas etapas (2FA). Faça login uma vez pelo 'Abrir no WebView' ou desative o 2FA."
                lastFailedEmail = email
                lastFailedPassword = password
                lastFailureMessage = msg
                throw IOException(msg)
            }

            val accessToken = parsed?.token?.accessToken?.trim()?.takeIf(String::isNotEmpty)
                ?: run {
                    transientCooldownUntil = timeSource.markNow() + TRANSIENT_COOLDOWN
                    val msg = "Resposta de login inesperada da MangoToons (token ausente)."
                    lastFailureMessage = msg
                    throw IOException(msg)
                }

            tokenStore.setToken(accessToken)
            activeEmail = email
            activePassword = password
            lastFailedEmail = ""
            lastFailedPassword = ""
            lastFailureMessage = null
            transientCooldownUntil = null
            accessToken
        }
    }

    private suspend fun executeGet(url: HttpUrl, token: String): Response {
        val request = Request.Builder()
            .url(url)
            .headers(apiHeaders(token))
            .fetch(Fetch.XHR.from("$baseUrl/"))
            .get()
            .build()
        return requestExecutor(request)
    }

    private fun shouldRetryAuth(response: Response): Boolean {
        if (response.code == 401) return true
        val finalPath = response.request.url.encodedPath
        return finalPath.equals("/login", ignoreCase = true)
    }

    private fun handleResponse(response: Response): String = response.use { res ->
        val body = res.body.string()
        val contentType = res.header("content-type").orEmpty()
        if (isCloudflareResponse(res, body)) {
            throw IOException(CLOUDFLARE_MESSAGE)
        }

        when (res.code) {
            401 -> {
                tokenStore.setToken(null)
                throw IOException(LOGIN_REQUIRED_MESSAGE)
            }
            403 -> {
                val detail = extractErrorDetail(body)
                if (detail != null && detail.contains("vip", ignoreCase = true)) {
                    throw IOException("Acesso exclusivo para assinantes VIP na MangoToons: $detail")
                }
                throw IOException(detail ?: "Acesso negado pela MangoToons (HTTP 403). Verifique sua conta nas configurações.")
            }
            429 -> throw IOException(RATE_LIMIT_MESSAGE)
        }

        if (!res.isSuccessful) {
            val detail = extractErrorDetail(body)
            throw IOException(detail ?: "Erro da API MangoToons (HTTP ${res.code}).")
        }

        val trimmed = body.trimStart()
        val looksJson = contentType.contains("json", ignoreCase = true) || trimmed.startsWith("{") || trimmed.startsWith("[")
        if (!looksJson) {
            throw IOException("Resposta inesperada da MangoToons (HTTP ${res.code}). Verifique suas credenciais nas configurações.")
        }
        body
    }

    private fun isCloudflareResponse(res: Response, body: String): Boolean = res.header("cf-mitigated") != null ||
        body.contains("Just a moment", ignoreCase = true) ||
        body.contains("cf-challenge-running", ignoreCase = true) ||
        body.contains("id=\"challenge-form\"", ignoreCase = true)

    private fun extractErrorDetail(body: String): String? = runCatching {
        json.decodeFromString(ApiErrorDto.serializer(), body).detail?.trim()?.takeIf(String::isNotEmpty)
    }.getOrNull()

    companion object {
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
        private val TRANSIENT_COOLDOWN = 5.seconds

        const val LOGIN_REQUIRED_MESSAGE =
            "Faça login na MangoToons informando E-mail e Senha nas configurações da extensão (ou via 'Abrir no WebView')."
        const val INVALID_CREDENTIALS_MESSAGE =
            "E-mail ou senha inválidos na MangoToons. Confira seus dados nas configurações da extensão."
        const val RATE_LIMIT_MESSAGE =
            "Muitas requisições na MangoToons (HTTP 429). Aguarde alguns segundos e tente novamente."
        const val CLOUDFLARE_MESSAGE =
            "Cloudflare bloqueou a requisição. Abra a fonte no WebView para continuar (verifique se o Android System WebView está atualizado)."
    }
}

internal fun attachPasswordVisibilityToggle(editText: EditText) {
    editText.inputType = InputType.TYPE_CLASS_TEXT or
        InputType.TYPE_TEXT_VARIATION_PASSWORD or
        InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    editText.transformationMethod = PasswordTransformationMethod.getInstance()
    editText.setSelection(editText.text?.length ?: 0)

    val parent = editText.parent as? ViewGroup ?: return
    if (parent.tag == PASSWORD_CONTAINER_TAG) return

    val context = editText.context
    val density = context.resources.displayMetrics.density
    val iconSize = (40 * density).toInt()
    val iconPad = (8 * density).toInt()
    val eye = MangoToonsEyeDrawable(
        density = density,
        color = (editText.currentTextColor and 0x00FFFFFF) or 0x99000000.toInt(),
    )

    val index = parent.indexOfChild(editText)
    val originalParams = editText.layoutParams
    parent.removeViewAt(index)

    val container = FrameLayout(context).apply {
        tag = PASSWORD_CONTAINER_TAG
        layoutParams = originalParams
    }

    editText.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
    editText.setPaddingRelative(
        editText.paddingStart,
        editText.paddingTop,
        maxOf(editText.paddingEnd, iconSize + iconPad),
        editText.paddingBottom,
    )
    container.addView(editText)

    val toggle = ImageView(context).apply {
        setImageDrawable(eye)
        contentDescription = "Mostrar senha"
        isClickable = true
        isFocusable = true
        setPadding(iconPad, iconPad, iconPad, iconPad)
        setOnClickListener {
            val showPassword = !eye.isPasswordVisible
            eye.isPasswordVisible = showPassword
            contentDescription = if (showPassword) "Ocultar senha" else "Mostrar senha"
            applyPasswordVisibility(editText, showPassword)
        }
    }
    val toggleParams = FrameLayout.LayoutParams(iconSize, iconSize).apply {
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        marginEnd = (4 * density).toInt()
    }
    container.addView(toggle, toggleParams)
    parent.addView(container, index)
}

internal fun applyPasswordVisibility(editText: EditText, visible: Boolean) {
    val start = editText.selectionStart.coerceAtLeast(0)
    val end = editText.selectionEnd.coerceAtLeast(0)
    editText.transformationMethod = if (visible) null else PasswordTransformationMethod.getInstance()
    editText.inputType = InputType.TYPE_CLASS_TEXT or
        InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
        if (visible) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
    val len = editText.text?.length ?: 0
    editText.setSelection(start.coerceIn(0, len), end.coerceIn(0, len))
}

private const val PASSWORD_CONTAINER_TAG = "mangotoons_password_container"

private class MangoToonsEyeDrawable(
    private val density: Float,
    private val color: Int,
) : Drawable() {
    var isPasswordVisible: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidateSelf()
            }
        }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = this@MangoToonsEyeDrawable.color
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val pupilPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = this@MangoToonsEyeDrawable.color
        style = Paint.Style.FILL
    }

    override fun getIntrinsicWidth(): Int = (24 * density).toInt()
    override fun getIntrinsicHeight(): Int = (24 * density).toInt()

    override fun draw(canvas: Canvas) {
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        val w = 18f * density
        val h = 10f * density

        val path = Path().apply {
            moveTo(cx - w / 2, cy)
            quadTo(cx, cy - h, cx + w / 2, cy)
            quadTo(cx, cy + h, cx - w / 2, cy)
            close()
        }
        canvas.drawPath(path, strokePaint)
        canvas.drawCircle(cx, cy, 2.5f * density, pupilPaint)

        if (!isPasswordVisible) {
            canvas.drawLine(cx - w / 2, cy - h / 1.5f, cx + w / 2, cy + h / 1.5f, strokePaint)
        }
    }

    override fun setAlpha(alpha: Int) {
        strokePaint.alpha = alpha
        pupilPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        strokePaint.colorFilter = colorFilter
        pupilPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
