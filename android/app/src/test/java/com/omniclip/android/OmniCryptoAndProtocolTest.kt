package com.omniclip.android

import com.omniclip.android.crypto.OmniCrypto
import com.omniclip.android.data.FirebaseEndpoint
import com.omniclip.android.network.FirebaseClipboardClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class OmniCryptoAndProtocolTest {

    @Test
    fun encryptDecryptRoundTrip() {
        val passphrase = "correct-horse-battery-staple"
        val plaintext = "OmniClip sync 🚀\nLine 2: {\"key\": \"value\"}"
        val encrypted = OmniCrypto.encrypt(plaintext, passphrase)
        val decrypted = OmniCrypto.decrypt(encrypted.cipherBase64, encrypted.ivBase64, passphrase)
        assertEquals(plaintext, decrypted)
    }

    @Test
    fun deterministicVectorMatchesCryptoKitFormat() {
        val passphrase = "omni-shared-secret"
        val plaintext = "Hello from OmniClip!"
        val fixedIv = ByteArray(12) { idx -> (idx + 1).toByte() } // 0102030405060708090a0b0c

        val keySpec = SecretKeySpec(OmniCrypto.deriveKeyBytes(passphrase), "AES")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(128, fixedIv))
        val cipherWithTag = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))

        val ivB64 = Base64.getEncoder().encodeToString(fixedIv)
        val cipherB64 = Base64.getEncoder().encodeToString(cipherWithTag)

        // Expected cross-platform vector:
        // ivB64 = "AQIDBAUGBwgJCgsM"
        // cipherWithTag length = plaintext(20) + tag(16) = 36 bytes
        assertEquals("AQIDBAUGBwgJCgsM", ivB64)
        assertEquals(36, cipherWithTag.size)
        assertEquals(plaintext, OmniCrypto.decrypt(cipherB64, ivB64, passphrase))
    }

    @Test
    fun wrongPassphraseThrowsAeadError() {
        val encrypted = OmniCrypto.encrypt("secret clip", "pass-1")
        assertThrows(AEADBadTagException::class.java) {
            OmniCrypto.decrypt(encrypted.cipherBase64, encrypted.ivBase64, "pass-2")
        }
    }

    @Test
    fun sha256HashDetectsDuplicates() {
        val h1 = OmniCrypto.sha256Hex("hello")
        val h2 = OmniCrypto.sha256Hex("hello")
        val h3 = OmniCrypto.sha256Hex("hello!")
        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", h1)
        assertEquals(h1, h2)
        assertNotEquals(h1, h3)
    }

    @Test
    fun firebaseEndpointUrlFormatting() {
        assertEquals(
            "https://demo-default-rtdb.firebaseio.com/clipboard/latest.json",
            FirebaseEndpoint.buildLatestJsonUrl("https://demo-default-rtdb.firebaseio.com/", "")
        )
        assertEquals(
            "https://demo-default-rtdb.firebaseio.com/clipboard/latest.json?auth=sec%2B123",
            FirebaseEndpoint.buildLatestJsonUrl("https://demo-default-rtdb.firebaseio.com", "sec+123")
        )
    }

    @Test
    fun ssePayloadParsingHandlesValidAndNullData() {
        val client = FirebaseClipboardClient()
        assertNull(client.parseFirebaseSsePayload("""{"path":"/","data":null}"""))

        val parsed = client.parseFirebaseSsePayload(
            """{"path":"/","data":{"cipher":"abc=","iv":"AQIDBAUGBwgJCgsM","sender":"macos","ts":1730000000000}}"""
        )
        assertEquals("macos", parsed?.sender)
        assertEquals(1730000000000L, parsed?.ts)
    }
}
