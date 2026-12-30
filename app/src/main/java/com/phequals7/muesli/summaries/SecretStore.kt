package com.phequals7.muesli.summaries

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware/AndroidKeyStore-backed secret storage.
 *
 * Encrypts secret values with an AES-256-GCM key stored in AndroidKeyStore
 * (alias [KEY_ALIAS]) and persists them as `Base64(iv):Base64(ciphertext)`
 * inside dedicated `muesli_secrets` SharedPreferences (excluded from backup).
 *
 * On first read, transparently migrates legacy plaintext `openrouter_api_key`
 * from `muesli_prefs` and legacy tokens from `muesli_chatgpt_auth`, then
 * deletes the plaintext copies.
 */
class SecretStore(context: Context) {

    private val appContext = context.applicationContext
    private val secretsPrefs: SharedPreferences =
        appContext.getSharedPreferences(SECRETS_PREFS_NAME, Context.MODE_PRIVATE)
    private val legacyPrefs: SharedPreferences =
        appContext.getSharedPreferences(LEGACY_MAIN_PREFS_NAME, Context.MODE_PRIVATE)
    private val legacyChatGptPrefs: SharedPreferences =
        appContext.getSharedPreferences(LEGACY_CHATGPT_PREFS_NAME, Context.MODE_PRIVATE)

    companion object {
        private const val TAG = "SecretStore"
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val KEY_ALIAS = "muesli_secrets_key"
        const val SECRETS_PREFS_NAME = "muesli_secrets"
        private const val LEGACY_MAIN_PREFS_NAME = "muesli_prefs"
        private const val LEGACY_CHATGPT_PREFS_NAME = "muesli_chatgpt_auth"
        private const val GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128

        const val KEY_OPENROUTER_API_KEY = "openrouter_api_key"
        const val KEY_OPENAI_API_KEY = "openai_api_key"
        const val KEY_ANTHROPIC_API_KEY = "anthropic_api_key"
        const val KEY_CUSTOM_LLM_API_KEY = "custom_llm_api_key"
        const val KEY_CUSTOM_LLM_HEADERS = "custom_llm_headers"
        const val KEY_CHATGPT_SESSION = "chatgpt_session"

        private const val LEGACY_OPENROUTER_KEY = "openrouter_api_key"
        private const val LEGACY_ACCESS_TOKEN = "access_token"
        private const val LEGACY_REFRESH_TOKEN = "refresh_token"
        private const val LEGACY_EXPIRES_AT = "expires_at"
        private const val LEGACY_ACCOUNT_ID = "account_id"

        private val lock = Any()

        @Volatile
        private var migrationChecked = false
    }

    fun getString(key: String): String? {
        ensureMigrated()
        val encoded = secretsPrefs.getString(key, null) ?: return null
        return decrypt(encoded)
    }

    fun putString(key: String, value: String) {
        ensureMigrated()
        val encrypted = encrypt(value)
        secretsPrefs.edit().putString(key, encrypted).apply()
    }

    fun remove(key: String) {
        ensureMigrated()
        secretsPrefs.edit().remove(key).apply()
    }

    // ── typed helpers ────────────────────────────────────────────────────

    fun getApiKey(backendId: String): String = when (backendId) {
        "openrouter" -> getString(KEY_OPENROUTER_API_KEY).orEmpty()
        "openai" -> getString(KEY_OPENAI_API_KEY).orEmpty()
        "anthropic" -> getString(KEY_ANTHROPIC_API_KEY).orEmpty()
        "custom_llm" -> getString(KEY_CUSTOM_LLM_API_KEY).orEmpty()
        else -> ""
    }

    fun putApiKey(backendId: String, apiKey: String) {
        val key = when (backendId) {
            "openrouter" -> KEY_OPENROUTER_API_KEY
            "openai" -> KEY_OPENAI_API_KEY
            "anthropic" -> KEY_ANTHROPIC_API_KEY
            "custom_llm" -> KEY_CUSTOM_LLM_API_KEY
            else -> return
        }
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) {
            remove(key)
        } else {
            putString(key, trimmed)
        }
    }

    var openRouterApiKey: String
        get() = getApiKey("openrouter")
        set(value) = putApiKey("openrouter", value)

    var openAiApiKey: String
        get() = getApiKey("openai")
        set(value) = putApiKey("openai", value)

    var anthropicApiKey: String
        get() = getApiKey("anthropic")
        set(value) = putApiKey("anthropic", value)

    var customLlmApiKey: String
        get() = getApiKey("custom_llm")
        set(value) = putApiKey("custom_llm", value)

    fun getCustomLlmHeaders(): List<CustomLlmRequestHeader> {
        val raw = getString(KEY_CUSTOM_LLM_HEADERS) ?: return emptyList()
        return CustomLlmHeaders.decodeHeaders(raw)
    }

    fun putCustomLlmHeaders(headers: List<CustomLlmRequestHeader>) {
        if (headers.isEmpty()) {
            remove(KEY_CUSTOM_LLM_HEADERS)
        } else {
            putString(KEY_CUSTOM_LLM_HEADERS, CustomLlmHeaders.encodeHeaders(headers))
        }
    }

    fun getChatGptSession(): String? = getString(KEY_CHATGPT_SESSION)

    fun putChatGptSession(sessionJson: String) {
        putString(KEY_CHATGPT_SESSION, sessionJson)
    }

    fun clearChatGptSession() {
        remove(KEY_CHATGPT_SESSION)
        legacyChatGptPrefs.edit().clear().apply()
    }

    // ── migration from legacy plaintext SharedPreferences ────────────────

    private fun ensureMigrated() {
        if (migrationChecked) return
        synchronized(lock) {
            if (migrationChecked) return
            migrateLegacyOpenRouterKey()
            migrateLegacyChatGptTokens()
            migrationChecked = true
        }
    }

    private fun migrateLegacyOpenRouterKey() {
        if (!legacyPrefs.contains(LEGACY_OPENROUTER_KEY)) return
        try {
            val legacyKey = legacyPrefs.getString(LEGACY_OPENROUTER_KEY, null)?.trim().orEmpty()
            if (legacyKey.isNotEmpty() && !secretsPrefs.contains(KEY_OPENROUTER_API_KEY)) {
                secretsPrefs.edit().putString(KEY_OPENROUTER_API_KEY, encrypt(legacyKey)).commit()
            }
            legacyPrefs.edit().remove(LEGACY_OPENROUTER_KEY).apply()
        } catch (e: Exception) {
            Log.w(TAG, "Failed migrating legacy openrouter_api_key: ${e.message}")
        }
    }

    private fun migrateLegacyChatGptTokens() {
        val hasLegacy = legacyChatGptPrefs.contains(LEGACY_ACCESS_TOKEN) ||
            legacyChatGptPrefs.contains(LEGACY_REFRESH_TOKEN) ||
            legacyChatGptPrefs.contains(LEGACY_EXPIRES_AT) ||
            legacyChatGptPrefs.contains(LEGACY_ACCOUNT_ID)
        if (!hasLegacy) return
        try {
            val access = legacyChatGptPrefs.getString(LEGACY_ACCESS_TOKEN, null).orEmpty()
            if (access.isNotEmpty() && !secretsPrefs.contains(KEY_CHATGPT_SESSION)) {
                val refresh = legacyChatGptPrefs.getString(LEGACY_REFRESH_TOKEN, null).orEmpty()
                val expiresAt = legacyChatGptPrefs.getLong(LEGACY_EXPIRES_AT, 0L)
                val accountId = legacyChatGptPrefs.getString(LEGACY_ACCOUNT_ID, null).orEmpty()
                val json = buildJsonObject {
                    put("access_token", access)
                    put("refresh_token", refresh)
                    put("expires_at", expiresAt)
                    put("account_id", accountId)
                }.toString()
                secretsPrefs.edit().putString(KEY_CHATGPT_SESSION, encrypt(json)).commit()
            }
            legacyChatGptPrefs.edit().clear().apply()
        } catch (e: Exception) {
            Log.w(TAG, "Failed migrating legacy ChatGPT auth tokens: ${e.message}")
        }
    }

    // ── AndroidKeyStore AES-256-GCM ──────────────────────────────────────

    private fun getOrCreateKey(): SecretKey {
        synchronized(lock) {
            val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
            val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) return existing

            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            generator.init(spec)
            return generator.generateKey()
        }
    }

    private fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
        val ctB64 = Base64.encodeToString(ciphertext, Base64.NO_WRAP)
        return "$ivB64:$ctB64"
    }

    private fun decrypt(encoded: String): String? {
        val separator = encoded.indexOf(':')
        if (separator <= 0 || separator >= encoded.lastIndex) return null
        return try {
            val iv = Base64.decode(encoded.substring(0, separator), Base64.NO_WRAP)
            val ciphertext = Base64.decode(encoded.substring(separator + 1), Base64.NO_WRAP)
            val cipher = Cipher.getInstance(GCM_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to decrypt secret entry: ${e.message}")
            null
        }
    }
}
