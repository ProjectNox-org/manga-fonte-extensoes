package eu.kanade.tachiyomi.extension.pt.projectnox

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.InputType
import android.text.method.HideReturnsTransformationMethod
import android.text.method.PasswordTransformationMethod
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.util.Locale

class ProjectNoxAuthUi(
    private val baseUrl: String,
    private val loadSession: () -> NoxStoredSession?,
    private val loginWithCredentials: suspend (identifier: String, password: String, totpCode: String?) -> LoginResult,
    private val requestPasswordRecovery: suspend (identifier: String) -> Result<String>,
    private val refreshProfile: suspend () -> Result<NoxStoredSession>,
    private val fetchRanking: suspend () -> Result<NoxRankingResponseDto>,
    private val fetchImageBytes: suspend (url: String) -> ByteArray?,
    private val logout: suspend () -> Unit,
    private val onAuthStateChanged: () -> Unit,
) {
    sealed class LoginResult {
        class Success(val session: NoxStoredSession) : LoginResult()
        class RequiresTwoFactor(val message: String) : LoginResult()
        class Error(val message: String) : LoginResult()
    }

    private val numberFormat = NumberFormat.getIntegerInstance(Locale.forLanguageTag("pt-BR"))

    fun showDirectLoginDialog(context: Context) {
        val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        val root = createDarkContainer(context)

        val brandRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(context, 12))
        }
        val logoDrawable = listOf(
            "eu.kanade.tachiyomi.extension.pt.projectnox",
            "eu.kanade.tachiyomi.extension.pt.projectnox.debug",
        ).firstNotNullOfOrNull { pkg ->
            runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull()
        }
        if (logoDrawable != null) {
            val logoView = ImageView(context).apply {
                setImageDrawable(logoDrawable)
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = "Project Schicksal"
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                layoutParams = LinearLayout.LayoutParams(dp(context, 42), dp(context, 42)).apply {
                    marginEnd = dp(context, 12)
                }
            }
            brandRow.addView(logoView)
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        titleCol.addView(
            createSectionHeader(context, "PROJECT SCHICKSAL", "#60A5FA").apply {
                setPadding(0, 0, 0, dp(context, 2))
            },
        )
        titleCol.addView(
            createBodyText(
                context,
                "Entre com seu e-mail ou @usuário e senha",
                "#D1D5DB",
                13f,
            ),
        )
        brandRow.addView(titleCol)
        root.addView(brandRow)

        fun styleField(edit: EditText) {
            edit.setTextColor(Color.parseColor("#F9FAFB"))
            edit.setHintTextColor(Color.parseColor("#6B7280"))
            edit.setSingleLine(true)
            edit.setPadding(dp(context, 12), dp(context, 11), dp(context, 12), dp(context, 11))
            edit.background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F1E36"))
                setStroke(dp(context, 1), Color.parseColor("#2563EB"))
                cornerRadius = dp(context, 8).toFloat()
            }
        }

        val identifierInput = EditText(context).apply {
            hint = "E-mail ou @usuário"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            styleField(this)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        val passwordRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F1E36"))
                setStroke(dp(context, 1), Color.parseColor("#2563EB"))
                cornerRadius = dp(context, 8).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(context, 10)
            }
        }

        var passwordVisible = false
        val passwordInput = EditText(context).apply {
            hint = "Senha"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            transformationMethod = PasswordTransformationMethod.getInstance()
            setTextColor(Color.parseColor("#F9FAFB"))
            setHintTextColor(Color.parseColor("#6B7280"))
            setSingleLine(true)
            background = null
            setPadding(dp(context, 12), dp(context, 11), dp(context, 6), dp(context, 11))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val togglePasswordBtn = TextView(context).apply {
            text = "Mostrar"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#93C5FD"))
            contentDescription = "Mostrar ou ocultar senha"
            setPadding(dp(context, 10), dp(context, 10), dp(context, 12), dp(context, 10))
            setOnClickListener {
                passwordVisible = !passwordVisible
                passwordInput.transformationMethod = if (passwordVisible) {
                    HideReturnsTransformationMethod.getInstance()
                } else {
                    PasswordTransformationMethod.getInstance()
                }
                passwordInput.setSelection(passwordInput.text?.length ?: 0)
                text = if (passwordVisible) "Ocultar" else "Mostrar"
            }
        }
        passwordRow.addView(passwordInput)
        passwordRow.addView(togglePasswordBtn)

        val totpInput = EditText(context).apply {
            hint = "Código 2FA (6 dígitos ou código de recuperação)"
            inputType = InputType.TYPE_CLASS_TEXT
            styleField(this)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(context, 10)
            }
        }

        val statusText = createBodyText(context, "", "#FCA5A5", 12f).apply {
            visibility = View.GONE
            setPadding(0, dp(context, 8), 0, dp(context, 2))
        }

        val loadingBar = ProgressBar(context).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                dp(context, 26),
                dp(context, 26),
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(context, 8)
            }
        }

        val loginBtn = createActionButton(context, "Entrar", "#2563EB", "#FFFFFF").apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(context, 14)
            }
        }

        val recoverBtn = createActionButton(context, "Esqueci minha senha", "#1E293B", "#93C5FD").apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(context, 8)
            }
        }

        val webRecoverBtn = createActionButton(context, "Abrir recuperação no site", "#0F1E36", "#9CA3AF").apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(context, 6)
            }
        }

        val cancelBtn = createActionButton(context, "Cancelar", "#0F1E36", "#93C5FD").apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(context, 6)
            }
        }

        root.addView(identifierInput)
        root.addView(passwordRow)
        root.addView(totpInput)
        root.addView(statusText)
        root.addView(loadingBar)
        root.addView(loginBtn)
        root.addView(recoverBtn)
        root.addView(webRecoverBtn)
        root.addView(cancelBtn)

        val dialog = AlertDialog.Builder(context)
            .setView(wrapScroll(context, root))
            .create()

        cancelBtn.setOnClickListener { dialog.dismiss() }

        dialog.setOnDismissListener { scope.cancel() }

        fun setBusy(busy: Boolean) {
            loginBtn.isEnabled = !busy
            recoverBtn.isEnabled = !busy
            identifierInput.isEnabled = !busy
            passwordInput.isEnabled = !busy
            totpInput.isEnabled = !busy
            loadingBar.visibility = if (busy) View.VISIBLE else View.GONE
        }

        loginBtn.setOnClickListener {
            val identifier = identifierInput.text?.toString()?.trim().orEmpty()
            val password = passwordInput.text?.toString().orEmpty()
            val totp = totpInput.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }

            if (identifier.isEmpty()) {
                statusText.text = "Informe seu e-mail ou @usuário."
                statusText.setTextColor(Color.parseColor("#FCA5A5"))
                statusText.visibility = View.VISIBLE
                return@setOnClickListener
            }
            if (password.isEmpty()) {
                statusText.text = "Informe sua senha."
                statusText.setTextColor(Color.parseColor("#FCA5A5"))
                statusText.visibility = View.VISIBLE
                return@setOnClickListener
            }
            if (totpInput.visibility == View.VISIBLE && totp == null) {
                statusText.text = "Informe o código 2FA para concluir o login."
                statusText.setTextColor(Color.parseColor("#FCA5A5"))
                statusText.visibility = View.VISIBLE
                return@setOnClickListener
            }

            setBusy(true)
            statusText.text = "Entrando na sua conta..."
            statusText.setTextColor(Color.parseColor("#93C5FD"))
            statusText.visibility = View.VISIBLE

            scope.launch {
                val res = withContext(Dispatchers.IO) { loginWithCredentials(identifier, password, totp) }
                if (!isActive) return@launch
                setBusy(false)
                when (res) {
                    is LoginResult.Success -> {
                        onAuthStateChanged()
                        Toast.makeText(
                            context,
                            "Bem-vindo, ${res.session.displayName.ifBlank { res.session.username }}!",
                            Toast.LENGTH_SHORT,
                        ).show()
                        dialog.dismiss()
                    }
                    is LoginResult.RequiresTwoFactor -> {
                        totpInput.visibility = View.VISIBLE
                        totpInput.requestFocus()
                        statusText.text = res.message
                        statusText.setTextColor(Color.parseColor("#FDE68A"))
                        statusText.visibility = View.VISIBLE
                    }
                    is LoginResult.Error -> {
                        statusText.text = res.message
                        statusText.setTextColor(Color.parseColor("#FCA5A5"))
                        statusText.visibility = View.VISIBLE
                    }
                }
            }
        }

        recoverBtn.setOnClickListener {
            val identifier = identifierInput.text?.toString()?.trim().orEmpty()
            if (identifier.isEmpty()) {
                webRecoverBtn.visibility = View.VISIBLE
                statusText.text = "Digite seu e-mail ou @usuário acima para enviar a recuperação, ou abra o site."
                statusText.setTextColor(Color.parseColor("#FDE68A"))
                statusText.visibility = View.VISIBLE
                identifierInput.requestFocus()
                return@setOnClickListener
            }

            setBusy(true)
            statusText.text = "Enviando instruções de recuperação..."
            statusText.setTextColor(Color.parseColor("#93C5FD"))
            statusText.visibility = View.VISIBLE

            scope.launch {
                val res = withContext(Dispatchers.IO) { requestPasswordRecovery(identifier) }
                if (!isActive) return@launch
                setBusy(false)
                res.onSuccess { msg ->
                    webRecoverBtn.visibility = View.VISIBLE
                    statusText.text = msg
                    statusText.setTextColor(Color.parseColor("#86EFAC"))
                    statusText.visibility = View.VISIBLE
                }.onFailure { err ->
                    webRecoverBtn.visibility = View.VISIBLE
                    statusText.text = err.message ?: "Não foi possível solicitar recuperação agora."
                    statusText.setTextColor(Color.parseColor("#FCA5A5"))
                    statusText.visibility = View.VISIBLE
                }
            }
        }

        webRecoverBtn.setOnClickListener {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$baseUrl/recuperar")))
            }.onFailure {
                Toast.makeText(context, "Não foi possível abrir o navegador.", Toast.LENGTH_SHORT).show()
            }
        }

        dialog.show()
        applyRoundedDarkWindow(dialog)
    }

    fun showRecoverPasswordDialog(context: Context) {
        val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        val root = createDarkContainer(context)
        root.addView(createSectionHeader(context, "RECUPERAR SENHA · PROJECT SCHICKSAL", "#60A5FA"))
        root.addView(
            createBodyText(
                context,
                "Informe seu e-mail ou @usuário cadastrado. Enviaremos o link para redefinir sua senha com segurança.",
                "#D1D5DB",
                13f,
            ),
        )

        val input = EditText(context).apply {
            hint = "E-mail ou @usuário"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setTextColor(Color.parseColor("#F9FAFB"))
            setHintTextColor(Color.parseColor("#6B7280"))
            setSingleLine(true)
            setPadding(dp(context, 12), dp(context, 11), dp(context, 12), dp(context, 11))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F1E36"))
                setStroke(dp(context, 1), Color.parseColor("#2563EB"))
                cornerRadius = dp(context, 8).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(context, 12)
            }
        }

        val statusText = createBodyText(context, "", "#FCA5A5", 12f).apply {
            visibility = View.GONE
            setPadding(0, dp(context, 8), 0, dp(context, 2))
        }

        val openSiteBtn = createActionButton(context, "Abrir projectschicksal.org/recuperar", "#1E293B", "#E5E7EB").apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(context, 10)
            }
        }

        root.addView(input)
        root.addView(statusText)
        root.addView(openSiteBtn)

        val dialog = AlertDialog.Builder(context)
            .setView(wrapScroll(context, root))
            .setPositiveButton("Enviar e-mail", null)
            .setNegativeButton("Fechar", null)
            .create()

        openSiteBtn.setOnClickListener {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$baseUrl/recuperar")))
            }
        }

        dialog.setOnDismissListener { scope.cancel() }
        dialog.show()
        applyRoundedDarkWindow(dialog)

        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            val identifier = input.text?.toString()?.trim().orEmpty()
            if (identifier.isEmpty()) {
                statusText.text = "Informe seu e-mail ou @usuário."
                statusText.setTextColor(Color.parseColor("#FCA5A5"))
                statusText.visibility = View.VISIBLE
                return@setOnClickListener
            }
            statusText.text = "Enviando..."
            statusText.setTextColor(Color.parseColor("#93C5FD"))
            statusText.visibility = View.VISIBLE

            scope.launch {
                val res = withContext(Dispatchers.IO) { requestPasswordRecovery(identifier) }
                if (!isActive) return@launch
                res.onSuccess { msg ->
                    statusText.text = msg
                    statusText.setTextColor(Color.parseColor("#86EFAC"))
                }.onFailure { err ->
                    statusText.text = err.message ?: "Erro ao solicitar recuperação."
                    statusText.setTextColor(Color.parseColor("#FCA5A5"))
                }
            }
        }
    }

    fun showProfileDialog(context: Context) {
        val current = loadSession()
        if (current == null) {
            showDirectLoginDialog(context)
            return
        }

        val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        val root = createDarkContainer(context)
        val statusLabel = createBodyText(context, "Sincronizando perfil...", "#60A5FA", 12f)

        val bannerView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.MATRIX
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(context, 108),
            ).apply {
                bottomMargin = dp(context, 10)
            }
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#172A46"), Color.parseColor("#09111F")),
            ).apply {
                cornerRadius = dp(context, 12).toFloat()
            }
            clipToOutline = true
        }
        var currentBannerBitmap: Bitmap? = null
        var currentBannerCrop = Triple(current.bannerCropX, current.bannerCropY, current.bannerCropZoom)
        fun updateBannerMatrix() {
            val bmp = currentBannerBitmap ?: return
            val w = bannerView.width
            val h = bannerView.height
            if (w <= 0 || h <= 0) {
                bannerView.post {
                    val pw = bannerView.width
                    val ph = bannerView.height
                    if (pw > 0 && ph > 0) {
                        bannerView.imageMatrix = buildCropMatrix(
                            srcW = bmp.width,
                            srcH = bmp.height,
                            dstW = pw,
                            dstH = ph,
                            xPercent = currentBannerCrop.first,
                            yPercent = currentBannerCrop.second,
                            zoom = currentBannerCrop.third,
                        )
                    }
                }
                return
            }
            bannerView.imageMatrix = buildCropMatrix(
                srcW = bmp.width,
                srcH = bmp.height,
                dstW = w,
                dstH = h,
                xPercent = currentBannerCrop.first,
                yPercent = currentBannerCrop.second,
                zoom = currentBannerCrop.third,
            )
        }
        bannerView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateBannerMatrix() }

        val identityRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(context, 12)
            }
        }

        val avatarView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            val size = dp(context, 64)
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginEnd = dp(context, 12)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#0F1E36"))
                setStroke(dp(context, 2), parseFrameColor(current.frameCss))
            }
            setImageBitmap(createInitialAvatarBitmap(current.displayName.ifBlank { current.username }, size))
        }

        val nameCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val displayTitle = TextView(context).apply {
            text = current.displayName.ifBlank { current.username }
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#F9FAFB"))
        }
        val subtitleView = TextView(context).apply {
            text = buildSubtitle(current)
            textSize = 13f
            setTextColor(Color.parseColor("#93C5FD"))
        }
        nameCol.addView(displayTitle)
        nameCol.addView(subtitleView)
        identityRow.addView(avatarView)
        identityRow.addView(nameCol)

        val xpTitle = createBodyText(context, formatLevelLine(current), "#BFDBFE", 14f)
        val xpBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = current.progressPercent.coerceIn(0, 100)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(context, 10),
            ).apply {
                topMargin = dp(context, 6)
                bottomMargin = dp(context, 8)
            }
        }
        val rankLine = createBodyText(context, formatRankLine(current), "#D1D5DB", 13f)
        val detailsBox = createBodyText(context, "", "#9CA3AF", 12f)

        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(context, 14)
            }
        }
        val openProfileBtn = createActionButton(context, "Ver perfil", "#2563EB", "#FFFFFF").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(context, 8)
            }
        }
        val rankingBtn = createActionButton(context, "Ranking", "#1E293B", "#E5E7EB").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        actionsRow.addView(openProfileBtn)
        actionsRow.addView(rankingBtn)

        root.addView(createSectionHeader(context, "PROJECT SCHICKSAL · MINHA CONTA", "#60A5FA"))
        root.addView(bannerView)
        root.addView(identityRow)
        root.addView(xpTitle)
        root.addView(xpBar)
        root.addView(rankLine)
        root.addView(detailsBox)
        root.addView(statusLabel)
        root.addView(actionsRow)

        val isHostV2Session = current.authMode == "host_v2"
        val isMissingToken = current.accessToken.isBlank() && !isHostV2Session
        val reconnectBtn = createActionButton(context, "Entrar / Reconectar na conta", "#2563EB", "#FFFFFF").apply {
            visibility = if (isMissingToken) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(context, 10)
            }
        }
        root.addView(reconnectBtn)

        val logoutBtn = createActionButton(context, "Sair da conta", "#3B1219", "#FCA5A5").apply {
            visibility = if (!isMissingToken) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(context, 8)
            }
        }
        root.addView(logoutBtn)

        val closeBtn = createActionButton(context, "Fechar", "#0F1E36", "#93C5FD").apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(context, 8)
            }
        }
        root.addView(closeBtn)

        val dialog = AlertDialog.Builder(context)
            .setView(wrapScroll(context, root))
            .create()
        reconnectBtn.setOnClickListener {
            dialog.dismiss()
            showDirectLoginDialog(context)
        }
        logoutBtn.setOnClickListener {
            showLogoutConfirmDialog(context) {
                dialog.dismiss()
            }
        }
        closeBtn.setOnClickListener { dialog.dismiss() }

        openProfileBtn.setOnClickListener {
            val userSlug = loadSession()?.username?.takeIf { it.isNotBlank() } ?: current.username
            val url = if (userSlug.isNotBlank()) "$baseUrl/u/$userSlug" else "$baseUrl/perfil"
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        }
        rankingBtn.setOnClickListener {
            dialog.dismiss()
            showRankingDialog(context)
        }

        dialog.setOnDismissListener { scope.cancel() }
        dialog.show()
        applyRoundedDarkWindow(dialog)

        scope.launch {
            val profileResult = withContext(Dispatchers.IO) { refreshProfile() }
            if (!isActive) return@launch
            profileResult.onSuccess { fresh ->
                onAuthStateChanged()
                displayTitle.text = fresh.displayName.ifBlank { fresh.username }
                subtitleView.text = buildSubtitle(fresh)
                xpTitle.text = formatLevelLine(fresh)
                xpBar.progress = fresh.progressPercent.coerceIn(0, 100)
                rankLine.text = formatRankLine(fresh)
                detailsBox.text = buildString {
                    append("Conquistas: ${fresh.unlockedAchievements}/${fresh.totalAchievements}")
                    append(" · Conteúdo +18: ")
                    append(if (fresh.adultEligible) "Elegível" else "Restrito")
                    if (fresh.frameName.isNotBlank()) {
                        append("\nMoldura: ${fresh.frameName}")
                    }
                }
                avatarView.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#0F1E36"))
                    setStroke(dp(context, 2), parseFrameColor(fresh.frameCss))
                }
                statusLabel.text = "Sincronizado com projectschicksal.org"

                if (fresh.avatarUrl.isNotBlank()) {
                    launch {
                        val circled = withContext(Dispatchers.IO) {
                            fetchImageBytes(fresh.avatarUrl)?.let {
                                decodeCircleBitmap(
                                    bytes = it,
                                    cropX = fresh.avatarCropX,
                                    cropY = fresh.avatarCropY,
                                    cropZoom = fresh.avatarCropZoom,
                                )
                            }
                        }
                        if (isActive && circled != null) {
                            avatarView.setImageBitmap(circled)
                        }
                    }
                }
                if (fresh.bannerUrl.isNotBlank()) {
                    currentBannerCrop = Triple(fresh.bannerCropX, fresh.bannerCropY, fresh.bannerCropZoom)
                    launch {
                        val bannerBmp = withContext(Dispatchers.IO) {
                            fetchImageBytes(fresh.bannerUrl)?.let { decodeSampledBitmap(it, 1080, 420) }
                        }
                        if (isActive && bannerBmp != null) {
                            currentBannerBitmap = bannerBmp
                            bannerView.setImageBitmap(bannerBmp)
                            updateBannerMatrix()
                        }
                    }
                }
            }.onFailure { err ->
                statusLabel.text = err.message ?: "Usando dados em cache local."
                statusLabel.setTextColor(Color.parseColor("#FCA5A5"))
                val latest = loadSession()
                val hasActiveNow = latest != null && (latest.accessToken.isNotBlank() || latest.authMode == "host_v2")
                if (!hasActiveNow || (err.message?.contains("Login obrigatório", ignoreCase = true) == true)) {
                    reconnectBtn.visibility = View.VISIBLE
                    logoutBtn.visibility = View.GONE
                    onAuthStateChanged()
                }
            }
        }
    }

    fun showRankingDialog(context: Context) {
        val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        val root = createDarkContainer(context)
        val header = createSectionHeader(context, "PROJECT SCHICKSAL · RANKING DA TEMPORADA", "#60A5FA")
        val statusText = createBodyText(context, "Carregando classificação oficial...", "#D1D5DB")
        val listBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        root.addView(header)
        root.addView(statusText)
        root.addView(listBox)

        val closeRankBtn = createActionButton(context, "Fechar", "#2563EB", "#FFFFFF").apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(context, 12)
            }
        }
        root.addView(closeRankBtn)

        val dialog = AlertDialog.Builder(context)
            .setView(wrapScroll(context, root))
            .create()
        closeRankBtn.setOnClickListener { dialog.dismiss() }

        dialog.setOnDismissListener { scope.cancel() }
        dialog.show()
        applyRoundedDarkWindow(dialog)

        scope.launch {
            val res = withContext(Dispatchers.IO) { fetchRanking() }
            if (!isActive) return@launch
            res.onFailure { err ->
                statusText.text = err.message ?: "Não foi possível carregar o ranking."
                statusText.setTextColor(Color.parseColor("#FCA5A5"))
            }.onSuccess { data ->
                val seasonName = data.season?.name?.takeIf { it.isNotBlank() } ?: "Temporada Atual"
                statusText.text = buildString {
                    append("$seasonName · ${numberFormat.format(data.totalMembers)} leitores")
                    data.me?.let {
                        append("\nSua posição: #${it.rank} · Nível ${it.level} · ${numberFormat.format(it.seasonXp)} XP")
                    }
                }
                listBox.removeAllViews()
                for (entry in data.members.take(25)) {
                    val row = createBodyText(
                        context,
                        "#${entry.rank}  ${entry.displayName.ifBlank { entry.username }}  —  Nv.${entry.level} (${numberFormat.format(entry.seasonXp)} XP)",
                        if (entry.rank <= 3) "#FDE68A" else "#E5E7EB",
                        13f,
                    ).apply {
                        setPadding(0, dp(context, 4), 0, dp(context, 4))
                    }
                    listBox.addView(row)
                }
                if (data.members.isEmpty()) {
                    listBox.addView(createBodyText(context, "Nenhum leitor ranqueado nesta temporada ainda.", "#9CA3AF", 13f))
                }
            }
        }
    }

    fun showXpPolicyDialog(
        context: Context,
        hasSession: Boolean,
        xpEligible: Boolean,
        xpReason: String,
    ) {
        val statusLine = when {
            !hasSession -> "Conta não conectada — entre na sua conta Project Schicksal para verificar a elegibilidade de XP."
            xpEligible -> "Ativo no aplicativo oficial (validado por antifraude no servidor Project Schicksal)."
            else -> {
                val detail = xpReason.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                "Indisponível no Mihon padrão$detail. Apenas o leitor oficial Project Schicksal envia telemetria verificável de leitura real."
            }
        }

        val root = createDarkContainer(context)
        root.addView(createSectionHeader(context, "SISTEMA OFICIAL DE XP", "#60A5FA"))
        root.addView(
            createBodyText(
                context,
                "• Status: $statusLine\n\n" +
                    "• Leitura real obrigatória: o servidor só credita XP após o tempo mínimo real de leitura (30–60s) e avanço de páginas até o final do capítulo.\n\n" +
                    "• Proteção contra abuso: marcar capítulos como lidos em lote (1, 10 ou 50+) ou baixar em massa sincroniza apenas o status/arquivos com 0 XP.\n\n" +
                    "• Idempotência e limites: cada capítulo concede XP uma única vez na vida (+150 XP), com cooldown de 90s e limites unificados de 15 cap/h e 40 cap/dia.",
                "#D1D5DB",
                13f,
            ),
        )

        val okBtn = createActionButton(context, "Entendi", "#2563EB", "#FFFFFF").apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(context, 14)
            }
        }
        root.addView(okBtn)

        val dialog = AlertDialog.Builder(context)
            .setView(wrapScroll(context, root))
            .create()
        okBtn.setOnClickListener { dialog.dismiss() }
        dialog.show()
        applyRoundedDarkWindow(dialog)
    }

    private fun buildSubtitle(session: NoxStoredSession): String = buildString {
        append("@${session.username}")
        if (session.titleName.isNotBlank()) {
            append(" · ${session.titleName}")
        }
    }

    private fun formatLevelLine(session: NoxStoredSession): String {
        val formattedXp = numberFormat.format(session.seasonXp.coerceAtLeast(session.xp))
        return "Nível ${session.level} · $formattedXp XP (${session.progressPercent}% para Nv.${session.level + 1})"
    }

    private fun formatRankLine(session: NoxStoredSession): String = if (session.rankPosition > 0) {
        "Posição no ranking: #${session.rankPosition}"
    } else {
        "Posição no ranking: —"
    }

    private fun parseFrameColor(raw: String): Int = try {
        if (raw.startsWith("#")) Color.parseColor(raw) else Color.parseColor("#60A5FA")
    } catch (_: Throwable) {
        Color.parseColor("#60A5FA")
    }

    private fun decodeSampledBitmap(bytes: ByteArray, reqWidth: Int, reqHeight: Int): Bitmap? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        var sampleSize = 1
        while (boundsOpts.outWidth / sampleSize > reqWidth * 2 ||
            boundsOpts.outHeight / sampleSize > reqHeight * 2
        ) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize.coerceAtLeast(1)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
    }

    fun showLogoutConfirmDialog(context: Context, onConfirmed: (() -> Unit)? = null) {
        val root = createDarkContainer(context)
        root.addView(createSectionHeader(context, "SAIR DA CONTA", "#FCA5A5"))
        root.addView(
            createBodyText(
                context,
                "Deseja realmente sair da sua conta Project Schicksal neste dispositivo? O token será revogado e o acesso ao catálogo exigirá novo login.",
                "#D1D5DB",
                13f,
            ),
        )
        val confirmBtn = createActionButton(context, "Sair da conta", "#DC2626", "#FFFFFF").apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(context, 14)
            }
        }
        val cancelBtn = createActionButton(context, "Cancelar", "#0F1E36", "#93C5FD").apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(context, 8)
            }
        }
        root.addView(confirmBtn)
        root.addView(cancelBtn)

        val confirmDialog = AlertDialog.Builder(context)
            .setView(wrapScroll(context, root))
            .create()
        cancelBtn.setOnClickListener { confirmDialog.dismiss() }
        confirmBtn.setOnClickListener {
            confirmBtn.isEnabled = false
            cancelBtn.isEnabled = false
            confirmBtn.text = "Saindo..."
            val appContext = context.applicationContext
            CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
                logout()
                withContext(Dispatchers.Main) {
                    confirmDialog.dismiss()
                    onConfirmed?.invoke()
                    onAuthStateChanged()
                    Toast.makeText(appContext, "Conta Project Schicksal desconectada.", Toast.LENGTH_SHORT).show()
                }
            }
        }
        confirmDialog.show()
        applyRoundedDarkWindow(confirmDialog)
    }

    private fun decodeCircleBitmap(
        bytes: ByteArray,
        cropX: Float = 50f,
        cropY: Float = 50f,
        cropZoom: Float = 1f,
    ): Bitmap? {
        val source = decodeSampledBitmap(bytes, 512, 512) ?: return null
        val targetSize = minOf(maxOf(source.width, source.height), 512).coerceAtLeast(128)
        val output = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val matrix = buildCropMatrix(
            srcW = source.width,
            srcH = source.height,
            dstW = targetSize,
            dstH = targetSize,
            xPercent = cropX,
            yPercent = cropY,
            zoom = cropZoom,
        )
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(matrix)
            }
        }
        canvas.drawOval(RectF(0f, 0f, targetSize.toFloat(), targetSize.toFloat()), paint)
        source.recycle()
        return output
    }

    private fun buildCropMatrix(
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int,
        xPercent: Float,
        yPercent: Float,
        zoom: Float,
    ): Matrix {
        val t = computeCropTransform(srcW, srcH, dstW, dstH, xPercent, yPercent, zoom)
        return Matrix().apply {
            setScale(t.totalScale, t.totalScale)
            postTranslate(t.translateX, t.translateY)
        }
    }

    private fun createInitialAvatarBitmap(label: String, pxSize: Int): Bitmap {
        val size = pxSize.coerceAtLeast(64)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val initial = label.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "S"
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#BFDBFE")
            textSize = size * 0.44f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val fm = textPaint.fontMetrics
        val yPos = size / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(initial, size / 2f, yPos, textPaint)
        return bmp
    }

    private fun createDarkContainer(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = null
        setPadding(dp(context, 18), dp(context, 18), dp(context, 18), dp(context, 14))
    }

    private fun applyRoundedDarkWindow(dialog: AlertDialog) {
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    }

    private fun createSectionHeader(context: Context, title: String, accentHex: String): TextView = TextView(context).apply {
        text = title
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        letterSpacing = 0.08f
        setTextColor(Color.parseColor(accentHex))
        setPadding(0, 0, 0, dp(context, 10))
    }

    private fun createBodyText(
        context: Context,
        content: String,
        colorHex: String,
        sizeSp: Float = 14f,
    ): TextView = TextView(context).apply {
        text = content
        textSize = sizeSp
        setTextColor(Color.parseColor(colorHex))
        setPadding(0, dp(context, 2), 0, dp(context, 2))
    }

    private fun createActionButton(
        context: Context,
        label: String,
        bgHex: String,
        fgHex: String,
    ): Button = Button(context).apply {
        text = label
        isAllCaps = false
        setTextColor(Color.parseColor(fgHex))
        background = GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            cornerRadius = dp(context, 10).toFloat()
        }
    }

    private fun wrapScroll(context: Context, view: View): ScrollView = ScrollView(context).apply {
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#09111F"))
            cornerRadius = dp(context, 16).toFloat()
            setStroke(dp(context, 1), Color.parseColor("#1E3A5F"))
        }
        clipToOutline = true
        addView(view)
    }

    private fun dp(context: Context, value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        context.resources.displayMetrics,
    ).toInt()

    internal data class CropTransform(
        val totalScale: Float,
        val translateX: Float,
        val translateY: Float,
    )

    internal companion object {
        /**
         * Matches CSS rendering on projectschicksal.org exactly:
         * `object-fit: cover; object-position: x% y%; transform: scale(zoom); transform-origin: center center;`
         */
        internal fun computeCropTransform(
            srcW: Int,
            srcH: Int,
            dstW: Int,
            dstH: Int,
            xPercent: Float,
            yPercent: Float,
            zoom: Float,
        ): CropTransform {
            if (srcW <= 0 || srcH <= 0 || dstW <= 0 || dstH <= 0) {
                return CropTransform(1f, 0f, 0f)
            }
            val safeX = if (xPercent.isFinite()) xPercent.coerceIn(0f, 100f) else 50f
            val safeY = if (yPercent.isFinite()) yPercent.coerceIn(0f, 100f) else 50f
            val safeZoom = if (zoom.isFinite()) zoom.coerceIn(1f, 3f) else 1f

            val coverScale = maxOf(dstW.toFloat() / srcW.toFloat(), dstH.toFloat() / srcH.toFloat())
            val baseW = srcW * coverScale
            val baseH = srcH * coverScale
            val tx0 = (dstW - baseW) * (safeX / 100f)
            val ty0 = (dstH - baseH) * (safeY / 100f)

            val cx = dstW / 2f
            val cy = dstH / 2f
            return CropTransform(
                totalScale = coverScale * safeZoom,
                translateX = (tx0 - cx) * safeZoom + cx,
                translateY = (ty0 - cy) * safeZoom + cy,
            )
        }
    }
}
