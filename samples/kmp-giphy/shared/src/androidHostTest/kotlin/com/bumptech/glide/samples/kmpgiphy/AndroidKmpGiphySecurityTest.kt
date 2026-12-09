package com.bumptech.glide.samples.kmpgiphy

import android.content.Context
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.samples.kmpgiphy.data.AndroidGiphyPlatformContext
import com.bumptech.glide.samples.kmpgiphy.data.GiphyGifBytes
import com.bumptech.glide.samples.kmpgiphy.data.GiphyImage
import com.bumptech.glide.samples.kmpgiphy.data.GiphyPlatformContext
import com.bumptech.glide.samples.kmpgiphy.data.GiphyRequestTracker
import com.bumptech.glide.samples.kmpgiphy.data.GiphyResult
import com.bumptech.glide.samples.kmpgiphy.data.GiphyUrlSet
import com.bumptech.glide.samples.kmpgiphy.data.HttpsPolicyHttpClientEngineTest
import com.bumptech.glide.samples.kmpgiphy.data.createAndroidLiveHttpClientEngine
import com.bumptech.glide.samples.kmpgiphy.data.createGiphyGlideCore
import com.bumptech.glide.samples.kmpgiphy.data.createPlatformHttpClient
import com.bumptech.glide.samples.kmpgiphy.data.createPlatformHttpClientEngine
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okio.IOException
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val KEYSTORE_TYPE = "PKCS12"
private const val KEYSTORE_PASSWORD = "loopback-test-password"
private const val TLS_PROTOCOL = "TLS"
private const val HTTP_OK = 200
private const val HTTP_FOUND = 302
private const val ENGINE_CLOSE_TIMEOUT_MS = 5_000L

internal class LoopbackTlsContext(val sslContext: SSLContext, val trustManager: X509TrustManager)

internal fun createLoopbackTlsContext(): LoopbackTlsContext {
    val tempDir = Files.createTempDirectory("kmp-giphy-tls-").toFile()
    val keystoreFile = File(tempDir, "loopback.p12")
    val passwordChars = KEYSTORE_PASSWORD.toCharArray()
    try {
        val keytoolPath =
            File(System.getProperty("java.home"), "bin/keytool").takeIf { it.isFile }?.absolutePath
                ?: "keytool"
        val process =
            ProcessBuilder(
                    keytoolPath,
                    "-genkeypair",
                    "-alias",
                    "loopback",
                    "-keyalg",
                    "RSA",
                    "-keysize",
                    "2048",
                    "-validity",
                    "1",
                    "-storetype",
                    KEYSTORE_TYPE,
                    "-keystore",
                    keystoreFile.absolutePath,
                    "-storepass",
                    KEYSTORE_PASSWORD,
                    "-keypass",
                    KEYSTORE_PASSWORD,
                    "-dname",
                    "CN=127.0.0.1",
                    "-ext",
                    "SAN=IP:127.0.0.1",
                )
                .redirectErrorStream(true)
                .start()
        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()
        check(exitCode == 0) { "keytool failed with exit code $exitCode: $output" }
        val keyStore = KeyStore.getInstance(KEYSTORE_TYPE)
        keystoreFile.inputStream().use { input -> keyStore.load(input, passwordChars) }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(keyStore, passwordChars)
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(keyStore)
        val sslContext = SSLContext.getInstance(TLS_PROTOCOL)
        sslContext.init(kmf.keyManagers, tmf.trustManagers, null)
        val trustManager = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
        return LoopbackTlsContext(sslContext = sslContext, trustManager = trustManager)
    } finally {
        tempDir.deleteRecursively()
    }
}

private fun nextTestPlatformContext(): AndroidGiphyPlatformContext {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val cacheId = securityCacheCounter.incrementAndGet()
    return AndroidGiphyPlatformContext(
        context = context,
        diskCacheDirectoryName = "kmp_giphy_security_test_$cacheId",
    )
}

private val securityCacheCounter = AtomicInteger(0)

/** Executes [HttpsPolicyHttpClientEngineTest] under Robolectric SDK 34. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidHttpsPolicyHttpClientEngineTest : HttpsPolicyHttpClientEngineTest() {
    override fun createPlatformContext(): GiphyPlatformContext = nextTestPlatformContext()
}

/**
 * Verifies Android KMP Giphy cleartext blocking across real Ktor `CIO` loopback servers (initial
 * `http://` and `https:// -> http://` 302 downgrade redirects) and `KmpGiphyApp` fullscreen
 * loading.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidKmpGiphySecurityTest {
    @Test
    fun androidLiveEngineRejectsInitialHttpAndHttpsToHttpRedirectOverRealCioLoopback() =
        runBlocking {
            val gifBytes =
                assertNotNull(GiphyGifBytes.payloadForUrlPath("/gifs/neon-pulse/original.gif"))
                    .first
            val httpHits = AtomicInteger(0)
            val httpsHits = AtomicInteger(0)
            val httpServer = startHttpLoopbackServer(gifBytes, httpHits)
            val tlsContext = createLoopbackTlsContext()
            val httpsServer =
                startHttpsLoopbackServer(
                    gifBytes = gifBytes,
                    tlsContext = tlsContext,
                    httpTargetPort = httpServer.address.port,
                    httpsHits = httpsHits,
                )
            try {
                verifyDefaultPlatformClientBlocksInitialHttp(
                    httpUrl = "http://127.0.0.1:${httpServer.address.port}/live.gif",
                    httpHits = httpHits,
                )
                verifyTlsCioEngineBlocksDowngradeAndAllowsHttpsRedirect(
                    tlsContext = tlsContext,
                    httpsBaseUrl = "https://127.0.0.1:${httpsServer.address.port}",
                    httpHits = httpHits,
                    httpsHits = httpsHits,
                )
            } finally {
                httpServer.stop(0)
                httpsServer.stop(0)
            }
        }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun androidFullscreenUiRejectsHttpsToHttpDowngradeWithAndroidLiveEngine() = runComposeUiTest {
        val httpsHopHits = AtomicInteger(0)
        val httpTargetHits = AtomicInteger(0)
        val tracker = GiphyRequestTracker()
        val liveEngine =
            createAndroidLiveHttpClientEngine(
                createDowngradeMockEngine(httpsHopHits, httpTargetHits, tracker)
            )
        val platformContext = nextTestPlatformContext()
        val core =
            createGiphyGlideCore(
                platformContext = platformContext,
                httpClient = HttpClient(liveEngine),
                closeClientOnShutdown = true,
            )
        val manager = GlideRequestManager(core)
        val downgradeItem =
            GiphyResult(
                id = "downgrade-gif",
                title = "Downgrade GIF",
                tags = listOf("security"),
                images =
                    GiphyUrlSet(
                        original = GiphyImage(HTTPS_DOWNGRADE_ORIG_URL, GIF_W, GIF_H),
                        fixedWidth = GiphyImage(HTTPS_DOWNGRADE_FW_URL, GIF_W, GIF_H),
                        fixedHeight = GiphyImage(HTTPS_DOWNGRADE_FH_URL, GIF_H, GIF_W),
                    ),
            )
        try {
            setContent {
                KmpGiphyApp(
                    requestManager = manager,
                    tracker = tracker,
                    initialFeed = listOf(downgradeItem),
                )
            }
            onNodeWithTag(KmpGiphyTestTags.feedItem(downgradeItem.id)).assertIsDisplayed()
            onNodeWithTag(KmpGiphyTestTags.feedItem(downgradeItem.id)).performClick()

            waitUntil(timeoutMillis = GIPHY_WAIT_TIMEOUT_MS) {
                onAllNodesWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE, useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            onNodeWithTag(KmpGiphyTestTags.FULLSCREEN_STATE_FAILURE).assertIsDisplayed()
            assertTrue(httpsHopHits.get() >= 1)
            assertEquals(0, httpTargetHits.get())
        } finally {
            runBlocking { withContext(NonCancellable) { core.clearDiskCache() } }
            core.shutdown()
            liveEngine.close()
        }
    }

    private suspend fun verifyDefaultPlatformClientBlocksInitialHttp(
        httpUrl: String,
        httpHits: AtomicInteger,
    ) {
        val defaultClient = createPlatformHttpClient()
        try {
            assertFailsWith<IOException> { defaultClient.get(httpUrl) }
            assertEquals(0, httpHits.get())
        } finally {
            defaultClient.close()
        }

        val defaultEngine = createPlatformHttpClientEngine()
        val platformContext = nextTestPlatformContext()
        val core =
            createGiphyGlideCore(
                platformContext = platformContext,
                httpClient = HttpClient(defaultEngine),
                closeClientOnShutdown = true,
            )
        try {
            assertIs<GlideResult.Failure>(core.execute(ImageRequest(httpUrl, PlatformImage::class)))
            assertEquals(0, httpHits.get())
        } finally {
            withContext(NonCancellable) { core.clearDiskCache() }
            core.shutdown()
            defaultEngine.close()
        }
        withTimeout(ENGINE_CLOSE_TIMEOUT_MS) { defaultEngine.coroutineContext[Job]?.join() }
        assertFalse(defaultEngine.coroutineContext[Job]?.isActive == true)
    }

    private suspend fun verifyTlsCioEngineBlocksDowngradeAndAllowsHttpsRedirect(
        tlsContext: LoopbackTlsContext,
        httpsBaseUrl: String,
        httpHits: AtomicInteger,
        httpsHits: AtomicInteger,
    ) {
        val tlsEngine: HttpClientEngine =
            createAndroidLiveHttpClientEngine(
                CIO.create { https { trustManager = tlsContext.trustManager } }
            )
        val client = HttpClient(tlsEngine)
        val permissiveRedirectClient =
            HttpClient(tlsEngine) { install(HttpRedirect) { allowHttpsDowngrade = true } }
        val platformContext = nextTestPlatformContext()
        val core =
            createGiphyGlideCore(
                platformContext = platformContext,
                httpClient = client,
                closeClientOnShutdown = true,
            )
        try {
            assertIs<GlideResult.Failure>(
                core.execute(ImageRequest("$httpsBaseUrl/downgrade.gif", PlatformImage::class))
            )
            assertEquals(0, httpHits.get())

            val directResponse = client.get("$httpsBaseUrl/downgrade.gif")
            assertEquals(HttpStatusCode.Found, directResponse.status)
            assertEquals(0, httpHits.get())

            assertFailsWith<IOException> {
                permissiveRedirectClient.get("$httpsBaseUrl/downgrade.gif")
            }
            assertEquals(0, httpHits.get())

            val upgradeResult =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(ImageRequest("$httpsBaseUrl/upgrade.gif", PlatformImage::class))
                )
            upgradeResult.use { success ->
                assertEquals(CoreDataSource.REMOTE, success.dataSource)
                val decoder = assertNotNull(CoreGifDecoder.fromPlatformImage(success.value))
                try {
                    assertTrue(decoder.frameCount > 1)
                } finally {
                    decoder.clear()
                }
            }
            assertEquals(0, httpHits.get())
            assertTrue(httpsHits.get() >= 1)
        } finally {
            withContext(NonCancellable) { core.clearDiskCache() }
            core.shutdown()
            permissiveRedirectClient.close()
            tlsEngine.close()
        }
        withTimeout(ENGINE_CLOSE_TIMEOUT_MS) { tlsEngine.coroutineContext[Job]?.join() }
        assertFalse(tlsEngine.coroutineContext[Job]?.isActive == true)
    }

    private fun startHttpLoopbackServer(gifBytes: ByteArray, httpHits: AtomicInteger): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/live.gif") { exchange ->
                httpHits.incrementAndGet()
                exchange.responseHeaders.add("Content-Type", GiphyGifBytes.CONTENT_TYPE_GIF)
                exchange.sendResponseHeaders(HTTP_OK, gifBytes.size.toLong())
                exchange.responseBody.use { it.write(gifBytes) }
            }
            start()
        }

    private fun startHttpsLoopbackServer(
        gifBytes: ByteArray,
        tlsContext: LoopbackTlsContext,
        httpTargetPort: Int,
        httpsHits: AtomicInteger,
    ): HttpsServer =
        HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            httpsConfigurator = HttpsConfigurator(tlsContext.sslContext)
            createContext("/live.gif") { exchange ->
                httpsHits.incrementAndGet()
                exchange.responseHeaders.add("Content-Type", GiphyGifBytes.CONTENT_TYPE_GIF)
                exchange.sendResponseHeaders(HTTP_OK, gifBytes.size.toLong())
                exchange.responseBody.use { it.write(gifBytes) }
            }
            createContext("/downgrade.gif") { exchange ->
                httpsHits.incrementAndGet()
                exchange.responseHeaders.add(
                    "Location",
                    "http://127.0.0.1:$httpTargetPort/live.gif",
                )
                exchange.sendResponseHeaders(HTTP_FOUND, -1)
                exchange.close()
            }
            createContext("/upgrade.gif") { exchange ->
                httpsHits.incrementAndGet()
                exchange.responseHeaders.add(
                    "Location",
                    "https://127.0.0.1:${address.port}/live.gif",
                )
                exchange.sendResponseHeaders(HTTP_FOUND, -1)
                exchange.close()
            }
            start()
        }

    private fun createDowngradeMockEngine(
        httpsHopHits: AtomicInteger,
        httpTargetHits: AtomicInteger,
        tracker: GiphyRequestTracker,
    ): MockEngine = MockEngine { request ->
        val url = request.url.toString()
        when (url) {
            HTTPS_DOWNGRADE_ORIG_URL,
            HTTPS_DOWNGRADE_FW_URL,
            HTTPS_DOWNGRADE_FH_URL -> {
                httpsHopHits.incrementAndGet()
                tracker.record(url, succeeded = false)
                respond(
                    content = ByteArray(0),
                    status = HttpStatusCode.Found,
                    headers = headersOf(HttpHeaders.Location, HTTP_CLEARTEXT_TARGET_URL),
                )
            }
            else -> {
                httpTargetHits.incrementAndGet()
                tracker.record(url, succeeded = true)
                val gifBytes =
                    assertNotNull(GiphyGifBytes.payloadForUrlPath("/gifs/neon-pulse/original.gif"))
                        .first
                respond(
                    content = gifBytes,
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, GiphyGifBytes.CONTENT_TYPE_GIF),
                )
            }
        }
    }

    private companion object {
        private const val HTTPS_DOWNGRADE_ORIG_URL = "https://giphy.security.test/original.gif"
        private const val HTTPS_DOWNGRADE_FW_URL = "https://giphy.security.test/fixed_width.gif"
        private const val HTTPS_DOWNGRADE_FH_URL = "https://giphy.security.test/fixed_height.gif"
        private const val HTTP_CLEARTEXT_TARGET_URL = "http://giphy.security.test/cleartext.gif"
        private const val GIF_W = 96
        private const val GIF_H = 72
    }
}
