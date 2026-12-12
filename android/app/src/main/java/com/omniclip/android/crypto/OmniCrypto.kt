package com.omniclip.android.crypto

import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@Serializable
data class ClipboardPayload(
    val cipher: String,
    val iv: String,
    val sender: String,
    val ts: Long
)

data class EncryptedResult(
    val cipherBase64: String,
    val ivBase64: String
)

object OmniCrypto {
    private const val AES_MODE = "AES/GCM/NoPadding"
    private const val IV_LENGTH_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val GCM_TAG_BYTES = 16

    private val secureRandom = SecureRandom()

    fun deriveKeyBytes(passphrase: String): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(passphrase.toByteArray(Charsets.UTF_8))
    }

    fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest(text.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun encrypt(plaintext: String, passphrase: String): EncryptedResult {
        require(passphrase.isNotEmpty()) { "Encryption passphrase must not be empty" }
        val iv = ByteArray(IV_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
        val keySpec = SecretKeySpec(deriveKeyBytes(passphrase), "AES")
        val cipher = Cipher.getInstance(AES_MODE)
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
        val cipherBytesWithTag = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val encoder = Base64.getEncoder()
        return EncryptedResult(
            cipherBase64 = encoder.encodeToString(cipherBytesWithTag),
            ivBase64 = encoder.encodeToString(iv)
        )
    }

    fun decrypt(cipherBase64: String, ivBase64: String, passphrase: String): String {
        require(passphrase.isNotEmpty()) { "Encryption passphrase must not be empty" }
        val decoder = Base64.getDecoder()
        val iv = decoder.decode(ivBase64)
        val cipherBytesWithTag = decoder.decode(cipherBase64)
        require(iv.size == IV_LENGTH_BYTES) { "Invalid IV length: ${iv.size}" }
        require(cipherBytesWithTag.size >= GCM_TAG_BYTES) {
            "Ciphertext too short to contain GCM tag: ${cipherBytesWithTag.size}"
        }
        val keySpec = SecretKeySpec(deriveKeyBytes(passphrase), "AES")
        val cipher = Cipher.getInstance(AES_MODE)
        cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
        val plainBytes = cipher.doFinal(cipherBytesWithTag)
        return String(plainBytes, Charsets.UTF_8)
    }
}
