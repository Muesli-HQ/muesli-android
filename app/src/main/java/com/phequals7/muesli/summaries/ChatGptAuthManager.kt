package com.phequals7.muesli.summaries

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min

/**
 * Device-code challenge returned by `POST /api/accounts/deviceauth/usercode`.
 */
data class ChatGptDeviceCode(
    val userCode: String,
    val deviceAuthId: String,
    val intervalSec: Long,
    val expiresAt: Long,
    val verificationUrl: String = VERIFICATION_URL,
) {
    companion object {
        const val VERIFICATION_URL = "https://auth.openai.com/codex/device"
        private const val CODE_TTL_MS = 900_000L

        fun decode(jsonStr: String, nowMs: Long = System.currentTimeMillis()): ChatGptDeviceCode {
            val obj = Json.parseToJsonElement(jsonStr).jsonObject
            val id = obj["device_auth_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val code = (obj["user_code"] ?: obj["usercode"])?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (id.isEmpty() || code.isEmpty()) {
                throw ChatGptAuthManager.AuthException("ChatGPT returned an unexpected sign-in response.")
            }
            val intervalPrimitive = obj["interval"]?.jsonPrimitive
            val rawInterval = intervalPrimitive?.doubleOrNull
                ?: intervalPrimitive?.contentOrNull?.toDoubleOrNull()
                ?: 5.0
            val clampedInterval = rawInterval.coerceIn(1.0, 60.0).toLong()
            return ChatGptDeviceCode(
                userCode = code,
                deviceAuthId = id,
                intervalSec = clampedInterval,
                expiresAt = nowMs + CODE_TTL_MS,
            )
        }
    }
}

/**
 * Atomic ChatGPT OAuth session stored encrypted in [SecretStore].
 */
data class ChatGptSession(
    val accessToken: String,
    val refreshToken: String,
    val expiresAt: Long,
    val accountId: String,
) {
    fun encode(): String = buildJsonObject {
        put("access_token", accessToken)
        put("refresh_token", refreshToken)
        put("expires_at", expiresAt)
        put("account_id", accountId)
    }.toString()

    companion object {
        fun decodeStored(raw: String?): ChatGptSession? {
            if (raw.isNullOrBlank()) return null
            return try {
                val obj = Json.parseToJsonElement(raw).jsonObject
                val access = obj["access_token"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (access.isEmpty()) return null
                ChatGptSession(
                    accessToken = access,
                    refreshToken = obj["refresh_token"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    expiresAt = obj["expires_at"]?.jsonPrimitive?.longOrNull ?: 0L,
                    accountId = obj["account_id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                )
            } catch (_: Exception) {
                null
            }
        }

        fun decodeTokenResponse(
            raw: String,
            nowMs: Long = System.currentTimeMillis(),
            previous: ChatGptSession? = null,
        ): ChatGptSession {
            val obj = Json.parseToJsonElement(raw).jsonObject
            val access = obj["access_token"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (access.isEmpty()) {
                throw ChatGptAuthManager.AuthException("ChatGPT returned an unexpected sign-in response.")
            }
            val refresh = obj["refresh_token"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotEmpty() }
                ?: previous?.refreshToken.orEmpty()
            if (refresh.isEmpty()) {
                throw ChatGptAuthManager.AuthException("ChatGPT returned an unexpected sign-in response.")
            }
            val expiresInSec = obj["expires_in"]?.jsonPrimitive?.doubleOrNull?.toLong() ?: 3600L
            val extractedAccount = extractAccountId(access)
            return ChatGptSession(
                accessToken = access,
                refreshToken = refresh,
                expiresAt = nowMs + expiresInSec * 1000L,
                accountId = extractedAccount.ifEmpty { previous?.accountId.orEmpty() },
            )
        }

        /** Pure-Kotlin JWT `chatgpt_account_id` claim extraction (API 24+ & JVM safe). */
        internal fun extractAccountId(jwt: String): String {
            val segments = jwt.split('.')
            if (segments.size < 2) return ""
            return try {
                val payloadBytes = decodeBase64Url(segments[1]) ?: return ""
                val json = Json.parseToJsonElement(String(payloadBytes, Charsets.UTF_8)).jsonObject
                val authClaims = json["https://api.openai.com/auth"] as? JsonObject
                authClaims?.get("chatgpt_account_id")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }
                    ?: json["chatgpt_account_id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }
                    ?: json["organizations"]?.jsonArray?.firstOrNull()?.jsonObject
                        ?.get("id")?.jsonPrimitive?.contentOrNull
                    ?: ""
            } catch (_: Exception) {
                ""
            }
        }

        private fun decodeBase64Url(input: String): ByteArray? {
            val clean = input.replace('-', '+').replace('_', '/').trimEnd('=')
            if (clean.isEmpty()) return null
            val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
            val table = IntArray(128) { -1 }
            alphabet.forEachIndexed { idx, ch -> table[ch.code] = idx }
            val out = ByteArray((clean.length * 3) / 4)
            var buffer = 0
            var bits = 0
            var outIdx = 0
            for (ch in clean) {
                val code = ch.code
                if (code >= 128 || table[code] < 0) return null
                buffer = (buffer shl 6) or table[code]
                bits += 6
                if (bits >= 8) {
                    bits -= 8
                    if (outIdx < out.size) {
                        out[outIdx++] = ((buffer shr bits) and 0xFF).toByte()
                    }
                }
            }
            return out.copyOf(outIdx)
        }
    }
}

/** Minimal session storage seam so [ChatGptAuthManager] is unit-testable on the JVM. */
internal interface ChatGptSessionStorage {
    fun getChatGptSession(): String?
    fun putChatGptSession(sessionJson: String)
    fun clearChatGptSession()
}

private class SecretStoreChatGptStorage(context: Context) : ChatGptSessionStorage {
    private val secretStore = SecretStore(context.applicationContext)
    override fun getChatGptSession(): String? = secretStore.getChatGptSession()
    override fun putChatGptSession(sessionJson: String) = secretStore.putChatGptSession(sessionJson)
    override fun clearChatGptSession() = secretStore.clearChatGptSession()
}

/**
 * ChatGPT Codex device-code OAuth manager, ported from muesli-ios `ChatGPTAuthManager.swift`.
 *
 * Avoids a localhost loopback server on Android and tolerates background DNS/network
 * freezing (Android 15/16 & Samsung One UI) while the user completes approval in the
 * browser. Sessions are persisted atomically as encrypted JSON inside [SecretStore].
 * A process-wide generation counter ensures [signOut] immediately invalidates any
 * in-flight sign-in or token refresh.
 */
class ChatGptAuthManager internal constructor(
    private val storage: ChatGptSessionStorage,
    private val http: OkHttpClient,
    private val usercodeUrl: String = DEVICE_USERCODE_URL,
    private val deviceTokenUrl: String = DEVICE_TOKEN_URL,
    private val oauthTokenUrl: String = OAUTH_TOKEN_URL,
    private val pollSettleOnResumeMs: Long = 250L,
    private val retryBaseDelayMs: Long = 500L,
) {

    constructor(context: Context) : this(
        storage = SecretStoreChatGptStorage(context.applicationContext),
        http = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build(),
    )

    companion object {
        const val CLIENT_ID = "app_EMoamEEZ73f0CkXaXp7hrann"
        const val DEVICE_USERCODE_URL = "https://auth.openai.com/api/accounts/deviceauth/usercode"
        const val DEVICE_TOKEN_URL = "https://auth.openai.com/api/accounts/deviceauth/token"
        const val OAUTH_TOKEN_URL = "https://auth.openai.com/oauth/token"
        const val DEVICE_REDIRECT_URI = "https://auth.openai.com/deviceauth/callback"
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
        private const val DNS_ERROR_MESSAGE =
            "Couldn't reach auth.openai.com. Check your internet connection or Private DNS/VPN and try again."

        // Shared across instances in-process so signOut() in Settings cancels
        // an in-flight refresh in MeetingRecorderService/MeetingSummaryClient.
        private val generation = AtomicLong(0L)
        private val activeSignInId = AtomicReference<String?>(null)
        private val refreshMutex = Mutex()
        private val resumeSignals = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

        /**
         * Wakes any active device-code poll immediately when the app returns to
         * the foreground from the browser.
         */
        fun notifyAppResumed() {
            resumeSignals.tryEmit(Unit)
        }
    }

    class AuthException(message: String) : Exception(message)

    val isAuthenticated: Boolean
        get() = loadSession() != null

    fun signOut() {
        generation.incrementAndGet()
        activeSignInId.set(null)
        storage.clearChatGptSession()
    }

    /**
     * Runs the Codex device-code flow. Calls [onCode] on the main thread as soon as
     * the user code is ready, then polls until approval, expiration, or cancellation.
     *
     * Transient DNS/network failures while backgrounded (e.g. `UnknownHostException`
     * on Android 16 / Samsung One UI) are retried transparently until the code expires.
     *
     * @return `null` on success, or a user-facing error message on failure.
     */
    suspend fun signInWithDeviceCode(onCode: (ChatGptDeviceCode) -> Unit): String? = withContext(Dispatchers.IO) {
        val signInId = java.util.UUID.randomUUID().toString()
        if (!activeSignInId.compareAndSet(null, signInId)) {
            return@withContext "A ChatGPT sign-in is already in progress."
        }
        val epoch = generation.get()

        suspend fun checkActive() {
            currentCoroutineContext().ensureActive()
            if (generation.get() != epoch || activeSignInId.get() != signInId) {
                throw CancellationException("ChatGPT sign-in was cancelled.")
            }
        }

        try {
            val codeBody = buildJsonObject {
                put("client_id", CLIENT_ID)
            }.toString()
            val codeRequest = Request.Builder()
                .url(usercodeUrl)
                .post(codeBody.toRequestBody(JSON_MEDIA_TYPE))
                .header("Content-Type", "application/json")
                .build()

            val deviceCode = executeWithNetworkRetry(maxAttempts = 3) {
                checkActive()
                http.newCall(codeRequest).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        if (response.code == 403 || response.code == 404) {
                            throw AuthException("Device code sign-in is unavailable. Enable device code login in your ChatGPT security settings, or ask your workspace administrator.")
                        }
                        throw AuthException("ChatGPT sign-in failed (HTTP ${response.code}). Please try again.")
                    }
                    ChatGptDeviceCode.decode(body, System.currentTimeMillis())
                }
            }

            checkActive()
            withContext(Dispatchers.Main) {
                onCode(deviceCode)
            }

            while (System.currentTimeMillis() < deviceCode.expiresAt) {
                checkActive()
                val pollBody = buildJsonObject {
                    put("device_auth_id", deviceCode.deviceAuthId)
                    put("user_code", deviceCode.userCode)
                }.toString()
                val pollRequest = Request.Builder()
                    .url(deviceTokenUrl)
                    .post(pollBody.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Content-Type", "application/json")
                    .build()

                val pollResult = try {
                    http.newCall(pollRequest).execute().use { response ->
                        Pair(response.code, response.body?.string().orEmpty())
                    }
                } catch (e: IOException) {
                    // Android 15/16 and OEM battery managers frequently block DNS/network
                    // while the user is in the browser; keep polling until approval or expiry.
                    checkActive()
                    http.connectionPool.evictAll()
                    val remaining = (deviceCode.expiresAt - System.currentTimeMillis()).coerceAtLeast(0L)
                    if (remaining <= 0L) {
                        return@withContext "This sign-in code expired. Please try again."
                    }
                    val waitMs = min(deviceCode.intervalSec * 1000L, remaining).coerceAtLeast(100L)
                    awaitPollDelayOrResume(waitMs)
                    continue
                }

                checkActive()
                val now = System.currentTimeMillis()
                if (now >= deviceCode.expiresAt) {
                    return@withContext "This sign-in code expired. Please try again."
                }

                val (status, responseBody) = pollResult
                if (status == 403 || status == 404 || status == 429 || status in 500..599) {
                    val remaining = (deviceCode.expiresAt - now).coerceAtLeast(0L)
                    val waitMs = min(deviceCode.intervalSec * 1000L, remaining).coerceAtLeast(100L)
                    awaitPollDelayOrResume(waitMs)
                    continue
                }
                if (status !in 200..299) {
                    return@withContext "ChatGPT sign-in failed (HTTP $status). Please try again."
                }

                val json = Json.parseToJsonElement(responseBody).jsonObject
                val authCode = json["authorization_code"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val verifier = json["code_verifier"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (authCode.isEmpty() || verifier.isEmpty()) {
                    return@withContext "ChatGPT returned an unexpected sign-in response."
                }

                val tokenRaw = requestToken(
                    mapOf(
                        "grant_type" to "authorization_code",
                        "client_id" to CLIENT_ID,
                        "code" to authCode,
                        "code_verifier" to verifier,
                        "redirect_uri" to DEVICE_REDIRECT_URI,
                    ),
                )
                checkActive()
                val session = ChatGptSession.decodeTokenResponse(tokenRaw, System.currentTimeMillis())
                // Bump epoch before saving so any older in-flight refresh cannot overwrite this account.
                generation.incrementAndGet()
                storage.putChatGptSession(session.encode())
                return@withContext null
            }

            "This sign-in code expired. Please try again."
        } catch (e: CancellationException) {
            throw e
        } catch (e: AuthException) {
            e.message ?: "ChatGPT sign-in failed. Please try again."
        } catch (_: UnknownHostException) {
            DNS_ERROR_MESSAGE
        } catch (e: Exception) {
            "ChatGPT sign-in failed: ${e.message ?: "network error"}"
        } finally {
            activeSignInId.compareAndSet(signInId, null)
        }
    }

    /** Returns a valid `(accessToken, accountId)` pair, refreshing atomically when expired. */
    suspend fun validAccessToken(): Pair<String, String> = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val stored = loadSession() ?: throw AuthException("Sign in to ChatGPT to continue.")
        if (stored.expiresAt > System.currentTimeMillis() + 30_000L) {
            return@withContext stored.accessToken to stored.accountId
        }
        if (stored.refreshToken.isEmpty()) {
            throw AuthException("Sign in to ChatGPT to continue.")
        }

        val epoch = generation.get()
        refreshMutex.withLock {
            currentCoroutineContext().ensureActive()
            if (generation.get() != epoch) {
                throw AuthException("Sign in to ChatGPT to continue.")
            }
            val latest = loadSession() ?: throw AuthException("Sign in to ChatGPT to continue.")
            if (latest.expiresAt > System.currentTimeMillis() + 30_000L) {
                return@withLock latest.accessToken to latest.accountId
            }
            if (latest.refreshToken.isEmpty()) {
                throw AuthException("Sign in to ChatGPT to continue.")
            }

            val tokenRaw = requestToken(
                mapOf(
                    "grant_type" to "refresh_token",
                    "client_id" to CLIENT_ID,
                    "refresh_token" to latest.refreshToken,
                ),
            )
            currentCoroutineContext().ensureActive()
            if (generation.get() != epoch) {
                throw AuthException("Sign in to ChatGPT to continue.")
            }
            val updated = ChatGptSession.decodeTokenResponse(
                raw = tokenRaw,
                nowMs = System.currentTimeMillis(),
                previous = latest,
            )
            storage.putChatGptSession(updated.encode())
            updated.accessToken to updated.accountId
        }
    }

    private suspend fun awaitPollDelayOrResume(waitMs: Long) {
        val resumed = withTimeoutOrNull(waitMs) {
            resumeSignals.first()
            true
        } ?: false
        if (resumed && pollSettleOnResumeMs > 0L) {
            delay(pollSettleOnResumeMs)
        }
    }

    private suspend fun <T> executeWithNetworkRetry(
        maxAttempts: Int = 4,
        block: suspend () -> T,
    ): T {
        var lastError: IOException? = null
        for (attempt in 0 until maxAttempts) {
            currentCoroutineContext().ensureActive()
            try {
                return block()
            } catch (e: IOException) {
                lastError = e
                if (attempt == maxAttempts - 1) throw e
                http.connectionPool.evictAll()
                val backoffMs = retryBaseDelayMs * (1L shl attempt)
                if (backoffMs > 0L) delay(backoffMs)
            }
        }
        throw lastError ?: IOException("Network request failed")
    }

    private fun loadSession(): ChatGptSession? =
        ChatGptSession.decodeStored(storage.getChatGptSession())

    private suspend fun requestToken(params: Map<String, String>): String {
        val formBuilder = FormBody.Builder()
        params.toSortedMap().forEach { (k, v) -> formBuilder.add(k, v) }
        val request = Request.Builder()
            .url(oauthTokenUrl)
            .post(formBuilder.build())
            .build()
        return executeWithNetworkRetry(maxAttempts = 4) {
            http.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw AuthException("ChatGPT sign-in failed (HTTP ${response.code}). Please try again.")
                }
                body
            }
        }
    }
}
