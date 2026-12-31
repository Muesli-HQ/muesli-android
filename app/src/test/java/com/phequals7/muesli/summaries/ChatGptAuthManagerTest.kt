package com.phequals7.muesli.summaries

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class ChatGptAuthManagerTest {

    private lateinit var server: MockWebServer
    private lateinit var storage: FakeChatGptStorage
    private val mainDispatcher = StandardTestDispatcher()

    private class FakeChatGptStorage : ChatGptSessionStorage {
        var session: String? = null
        override fun getChatGptSession(): String? = session
        override fun putChatGptSession(sessionJson: String) {
            session = sessionJson
        }
        override fun clearChatGptSession() {
            session = null
        }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        server = MockWebServer()
        server.start()
        storage = FakeChatGptStorage()
    }

    @After
    fun tearDown() {
        server.shutdown()
        Dispatchers.resetMain()
    }

    private fun buildClient(interceptor: Interceptor? = null): OkHttpClient {
        val builder = OkHttpClient.Builder()
        if (interceptor != null) builder.addInterceptor(interceptor)
        return builder.build()
    }

    private fun buildManager(
        http: OkHttpClient,
        pollSettleOnResumeMs: Long = 10L,
        retryBaseDelayMs: Long = 10L,
    ) = ChatGptAuthManager(
        storage = storage,
        http = http,
        usercodeUrl = server.url("/usercode").toString(),
        deviceTokenUrl = server.url("/device-token").toString(),
        oauthTokenUrl = server.url("/oauth-token").toString(),
        pollSettleOnResumeMs = pollSettleOnResumeMs,
        retryBaseDelayMs = retryBaseDelayMs,
    )

    private fun usercodeJson(intervalSec: Int = 1): String =
        """{"device_auth_id":"dev-123","user_code":"ABCD-EFGH","interval":$intervalSec}"""

    private fun deviceApprovedJson(): String =
        """{"authorization_code":"auth-code-1","code_verifier":"verifier-1"}"""

    private fun tokenResponseJson(): String =
        """{"access_token":"header.eyJjaGF0Z3B0X2FjY291bnRfaWQiOiJhY2MtMSJ9.sig","refresh_token":"ref-1","expires_in":3600}"""

    @Test
    fun `device code poll survives transient UnknownHostException and completes sign in`() = runTest {
        val pollAttempts = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/usercode" -> MockResponse().setResponseCode(200).setBody(usercodeJson(intervalSec = 1))
                "/device-token" -> MockResponse().setResponseCode(200).setBody(deviceApprovedJson())
                "/oauth-token" -> MockResponse().setResponseCode(200).setBody(tokenResponseJson())
                else -> MockResponse().setResponseCode(404)
            }
        }

        val flakyDnsInterceptor = Interceptor { chain ->
            if (chain.request().url.encodedPath == "/device-token") {
                val n = pollAttempts.incrementAndGet()
                if (n <= 2) {
                    throw UnknownHostException("Unable to resolve host \"auth.openai.com\": No address associated with hostname")
                }
            }
            chain.proceed(chain.request())
        }

        val manager = buildManager(buildClient(flakyDnsInterceptor))
        var receivedCode: ChatGptDeviceCode? = null
        val error = manager.signInWithDeviceCode { code -> receivedCode = code }

        assertNull("Expected sign-in to succeed despite transient DNS errors, got: $error", error)
        assertNotNull(receivedCode)
        assertEquals(3, pollAttempts.get())
        assertTrue(manager.isAuthenticated)
        assertEquals("acc-1", ChatGptSession.decodeStored(storage.session)?.accountId)
    }

    @Test
    fun `notifyAppResumed wakes long poll interval immediately`() = runTest {
        val pollAttempts = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/usercode" -> MockResponse().setResponseCode(200).setBody(usercodeJson(intervalSec = 30))
                "/device-token" -> {
                    if (pollAttempts.incrementAndGet() == 1) {
                        MockResponse().setResponseCode(403).setBody("{}")
                    } else {
                        MockResponse().setResponseCode(200).setBody(deviceApprovedJson())
                    }
                }
                "/oauth-token" -> MockResponse().setResponseCode(200).setBody(tokenResponseJson())
                else -> MockResponse().setResponseCode(404)
            }
        }

        val manager = buildManager(buildClient(), pollSettleOnResumeMs = 15L)
        val startNs = System.nanoTime()
        var codeShown = false
        val job = launch(Dispatchers.IO) {
            delay(150L)
            ChatGptAuthManager.notifyAppResumed()
        }

        val error = manager.signInWithDeviceCode { codeShown = true }
        job.join()
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        assertNull(error)
        assertTrue(codeShown)
        assertEquals(2, pollAttempts.get())
        assertTrue("Expected resume wake-up well under 2s, took ${elapsedMs}ms", elapsedMs < 2_000L)
    }

    @Test
    fun `token exchange retries transient UnknownHostException after approval`() = runTest {
        val tokenAttempts = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/usercode" -> MockResponse().setResponseCode(200).setBody(usercodeJson(intervalSec = 1))
                "/device-token" -> MockResponse().setResponseCode(200).setBody(deviceApprovedJson())
                "/oauth-token" -> MockResponse().setResponseCode(200).setBody(tokenResponseJson())
                else -> MockResponse().setResponseCode(404)
            }
        }

        val flakyTokenInterceptor = Interceptor { chain ->
            if (chain.request().url.encodedPath == "/oauth-token" && tokenAttempts.incrementAndGet() == 1) {
                throw UnknownHostException("Unable to resolve host \"auth.openai.com\": No address associated with hostname")
            }
            chain.proceed(chain.request())
        }

        val manager = buildManager(buildClient(flakyTokenInterceptor))
        val error = manager.signInWithDeviceCode { }

        assertNull("Expected token exchange retry to succeed, got: $error", error)
        assertEquals(2, tokenAttempts.get())
        assertTrue(manager.isAuthenticated)
    }

    @Test
    fun `device code poll retries HTTP 429 and 503 until approved`() = runTest {
        val pollAttempts = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/usercode" -> MockResponse().setResponseCode(200).setBody(usercodeJson(intervalSec = 1))
                "/device-token" -> when (pollAttempts.incrementAndGet()) {
                    1 -> MockResponse().setResponseCode(429).setBody("{}")
                    2 -> MockResponse().setResponseCode(503).setBody("{}")
                    else -> MockResponse().setResponseCode(200).setBody(deviceApprovedJson())
                }
                "/oauth-token" -> MockResponse().setResponseCode(200).setBody(tokenResponseJson())
                else -> MockResponse().setResponseCode(404)
            }
        }

        val manager = buildManager(buildClient())
        val error = manager.signInWithDeviceCode { }

        assertNull("Expected poll to retry 429/503 cleanly, got: $error", error)
        assertEquals(3, pollAttempts.get())
        assertTrue(manager.isAuthenticated)
    }
}
