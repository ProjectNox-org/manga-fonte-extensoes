package eu.kanade.tachiyomi.extension.all.swarm

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class SwarmTest {

    private val json = Json {
        ignoreUnknownKeys = true
    }

    @Test
    fun payloadSecretMatchesLiveBundleConstant() {
        assertEquals("swarm-browser-payload-v1", Swarm.PAYLOAD_SECRET)
        assertNotEquals(
            "e3bca6f9a7e64e369ddc450bb7ff295b3d78e7d4fcb148c10d10ae9385476a5f",
            Swarm.PAYLOAD_SECRET,
        )
    }

    @Test
    fun encryptPayloadRoundTripsWithAesCbcSha256() {
        val iv = ByteArray(16) { it.toByte() }
        val requestJson = json.encodeToString(PageRequestDto("7dlyxrygs"))
        assertEquals("""{"chapterId":"7dlyxrygs"}""", requestJson)

        val payload = Swarm.encryptPayload(requestJson, iv)
        val parts = payload.split(':')
        assertEquals(2, parts.size)

        val ivBytes = parts[0].decodeHex()
        val cipherBytes = parts[1].decodeHex()
        assertEquals(iv.toList(), ivBytes.toList())

        val key = MessageDigest.getInstance("SHA-256")
            .digest(Swarm.PAYLOAD_SECRET.encodeToByteArray())
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ivBytes))
        val decrypted = cipher.doFinal(cipherBytes).decodeToString()

        assertEquals(requestJson, decrypted)
    }

    @Test
    fun pagesPayloadAndResponseDtoSerialization() {
        val body = json.encodeToString(PagesPayloadDto("0011:2233"))
        assertEquals("""{"payload":"0011:2233"}""", body)

        val responseJson = """
            {
              "baseUrl": "/api/secure-proxy/example",
              "chapter": {
                "data": [
                  "https://cash.swarm.ws/noah/c4b9c0d9d87aedd79a3ccda2c8fff2d9/1.webp",
                  "https://cash.swarm.ws/noah/c4b9c0d9d87aedd79a3ccda2c8fff2d9/2.webp"
                ]
              }
            }
        """.trimIndent()

        val parsed = json.decodeFromString<PagesDto>(responseJson)
        assertEquals(
            listOf(
                "https://cash.swarm.ws/noah/c4b9c0d9d87aedd79a3ccda2c8fff2d9/1.webp",
                "https://cash.swarm.ws/noah/c4b9c0d9d87aedd79a3ccda2c8fff2d9/2.webp",
            ),
            parsed.chapter.data,
        )
    }

    private fun String.decodeHex(): ByteArray {
        check(length % 2 == 0) { "Hex string must have even length" }
        return ByteArray(length / 2) { index ->
            substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }
}
