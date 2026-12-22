package eu.kanade.tachiyomi.extension.pt.projectnox

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import keiyoushi.utils.getPreferences
import keiyoushi.utils.parseAs
import keiyoushi.utils.toJsonString
import kotlinx.serialization.Serializable
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable
class NoxStoredSession(
    val accessToken: String = "",
    val refreshToken: String = "",
    val expiresAtEpochMs: Long = 0L,
    val scopes: List<String> = emptyList(),
    val authMode: String = "device",
    val userId: String = "",
    val username: String = "",
    val displayName: String = "",
    val avatarUrl: String = "",
    val avatarCropX: Float = 50f,
    val avatarCropY: Float = 50f,
    val avatarCropZoom: Float = 1f,
    val bannerUrl: String = "",
    val bannerCropX: Float = 50f,
    val bannerCropY: Float = 50f,
    val bannerCropZoom: Float = 1f,
    val frameName: String = "",
    val frameCss: String = "",
    val titleName: String = "",
    val level: Int = 1,
    val xp: Long = 0L,
    val seasonXp: Long = 0L,
    val lifetimeXp: Long = 0L,
    val progressPercent: Int = 0,
    val nextLevelXp: Long = 100L,
    val rankPosition: Int = 0,
    val rankSeasonPosition: Int = 0,
    val unlockedAchievements: Int = 0,
    val totalAchievements: Int = 0,
    val ageStatus: String = "UNKNOWN",
    val adultEligible: Boolean = false,
    val blurNsfw: Boolean = true,
    val xpEligible: Boolean = false,
    val xpReason: String = "",
    val lastSyncedEpochMs: Long = 0L,
)

class PkcePair(
    val verifier: String,
    val challenge: String,
)

class ProjectNoxVault(
    private val sourceId: Long,
) {
    private val prefs by lazy {
        getPreferences(sourceId)
    }

    private val keyAlias = "project_nox_vault_aes_$sourceId"

    @Volatile
    private var cachedSession: NoxStoredSession? = null

    @Synchronized
    fun loadSession(): NoxStoredSession? {
        cachedSession?.let { return it }
        val encoded = prefs.getString(KEY_ENCRYPTED_SESSION, null)
            ?: prefs.getString(LEGACY_KEY_ENCRYPTED_SESSION, null)?.also { legacy ->
                // Migrate legacy key away from backupable preferences namespace
                prefs.edit()
                    .putString(KEY_ENCRYPTED_SESSION, legacy)
                    .remove(LEGACY_KEY_ENCRYPTED_SESSION)
                    .apply()
            }
            ?: return null
        return try {
            val decrypted = decrypt(encoded)
            decrypted.parseAs<NoxStoredSession>().also {
                if (it.accessToken.isBlank()) {
                    cachedSession = null
                    return null
                }
                cachedSession = it
            }
        } catch (_: Throwable) {
            cachedSession = null
            null
        }
    }

    @Synchronized
    fun saveSession(session: NoxStoredSession) {
        val raw = session.toJsonString()
        val encrypted = encrypt(raw)
        prefs.edit()
            .putString(KEY_ENCRYPTED_SESSION, encrypted)
            .remove(LEGACY_KEY_ENCRYPTED_SESSION)
            .apply()
        cachedSession = session
    }

    @Synchronized
    fun clearSession() {
        cachedSession = null
        prefs.edit()
            .remove(KEY_ENCRYPTED_SESSION)
            .remove(LEGACY_KEY_ENCRYPTED_SESSION)
            .apply()
    }

    fun getAccessToken(): String? = loadSession()?.accessToken?.takeIf { it.isNotBlank() }

    fun getRefreshToken(): String? = loadSession()?.refreshToken?.takeIf { it.isNotBlank() }

    fun isExpiringSoon(windowMs: Long = 120_000L): Boolean {
        val session = loadSession() ?: return false
        if (session.expiresAtEpochMs <= 0L) return false
        return System.currentTimeMillis() + windowMs >= session.expiresAtEpochMs
    }

    fun generatePkcePair(): PkcePair {
        val bytes = ByteArray(48)
        SecureRandom().nextBytes(bytes)
        val verifier = Base64.encodeToString(
            bytes,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = Base64.encodeToString(
            digest,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        return PkcePair(verifier = verifier, challenge = challenge)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val packed = ByteBuffer.allocate(4 + iv.size + ciphertext.size)
            .putInt(iv.size)
            .put(iv)
            .put(ciphertext)
            .array()
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val packed = Base64.decode(encoded, Base64.NO_WRAP)
        val buffer = ByteBuffer.wrap(packed)
        val ivLen = buffer.int
        require(ivLen in 12..32) { "Invalid IV length" }
        val iv = ByteArray(ivLen)
        buffer.get(iv)
        val ciphertext = ByteArray(buffer.remaining())
        buffer.get(ciphertext)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_ENCRYPTED_SESSION = "__APP_STATE_nox_enc_session_v1"
        private const val LEGACY_KEY_ENCRYPTED_SESSION = "__PRIVATE_nox_enc_session_v1"
    }
}
