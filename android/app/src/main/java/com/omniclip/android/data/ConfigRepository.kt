package com.omniclip.android.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.net.URLEncoder

data class OmniClipConfig(
    val firebaseDbUrl: String = "",
    val authSecret: String = "",
    val passphrase: String = "",
    val turnUrl: String = "",
    val turnUsername: String = "",
    val turnCredential: String = ""
) {
    val isValid: Boolean
        get() = FirebaseEndpoint.isValidBaseUrl(firebaseDbUrl) && passphrase.isNotBlank()
}

object FirebaseEndpoint {
    fun isValidBaseUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        return trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true)
    }

    fun buildLatestJsonUrl(baseUrl: String, authSecret: String): String {
        return buildPathUrl(baseUrl, "clipboard/latest.json", authSecret)
    }

    fun buildPathUrl(baseUrl: String, relativePath: String, authSecret: String): String {
        val normalized = baseUrl.trim().trimEnd('/')
        val cleanPath = relativePath.trimStart('/')
        val base = "$normalized/$cleanPath"
        val secret = authSecret.trim()
        return if (secret.isEmpty()) {
            base
        } else {
            val encoded = URLEncoder.encode(secret, Charsets.UTF_8.name())
            "$base?auth=$encoded"
        }
    }
}

class ConfigRepository(context: Context) {
    private val prefs: SharedPreferences by lazy {
        val appContext = context.applicationContext
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun load(): OmniClipConfig {
        return OmniClipConfig(
            firebaseDbUrl = prefs.getString(KEY_FIREBASE_URL, "") ?: "",
            authSecret = prefs.getString(KEY_AUTH_SECRET, "") ?: "",
            passphrase = prefs.getString(KEY_PASSPHRASE, "") ?: "",
            turnUrl = prefs.getString(KEY_TURN_URL, "") ?: "",
            turnUsername = prefs.getString(KEY_TURN_USERNAME, "") ?: "",
            turnCredential = prefs.getString(KEY_TURN_CREDENTIAL, "") ?: ""
        )
    }

    fun save(config: OmniClipConfig) {
        prefs.edit()
            .putString(KEY_FIREBASE_URL, config.firebaseDbUrl.trim())
            .putString(KEY_AUTH_SECRET, config.authSecret.trim())
            .putString(KEY_PASSPHRASE, config.passphrase)
            .putString(KEY_TURN_URL, config.turnUrl.trim())
            .putString(KEY_TURN_USERNAME, config.turnUsername.trim())
            .putString(KEY_TURN_CREDENTIAL, config.turnCredential)
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "omniclip_secure_prefs"
        const val KEY_FIREBASE_URL = "firebase_db_url"
        const val KEY_AUTH_SECRET = "auth_secret"
        const val KEY_PASSPHRASE = "encryption_passphrase"
        const val KEY_TURN_URL = "turn_url"
        const val KEY_TURN_USERNAME = "turn_username"
        const val KEY_TURN_CREDENTIAL = "turn_credential"
    }
}
