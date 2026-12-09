package com.bumptech.glide.samples.kmpsvg

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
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
    val tempDir = Files.createTempDirectory("kmp-svg-tls-").toFile()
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

/** Executes [HttpsPolicyHttpClientEngineTest] under Robolectric SDK 34. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidHttpsPolicyHttpClientEngineTest : HttpsPolicyHttpClientEngineTest()

/**
 * Verifies Android `LIVE_URL` cleartext blocking across real Ktor `CIO` loopback servers (initial
 * `http://` and `https:// -> http://` 302 redirects) and `KmpSvgAppHost`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidKmpSvgSecurityTest {
    @Test
    fun androidLiveEngineRejectsInitialHttpAndHttpsToHttpRedirectOverRealCioLoopback() =
        runBlocking {
            val svgBytes = SvgFixtures.GEOMETRIC_SVG.encodeToByteArray()
            val httpHits = AtomicInteger(0)
            val httpsHits = AtomicInteger(0)
            val httpServer = startHttpLoopbackServer(svgBytes, httpHits)
            val tlsContext = createLoopbackTlsContext()
            val httpsServer =
                startHttpsLoopbackServer(
                    svgBytes = svgBytes,
                    tlsContext = tlsContext,
                    httpTargetPort = httpServer.address.port,
                    httpsHits = httpsHits,
                )
            try {
                verifyDefaultPlatformClientBlocksInitialHttp(
                    httpUrl = "http://127.0.0.1:${httpServer.address.port}/live.svg",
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
    fun androidLiveModeUiRejectsHttpsToHttpDowngradeInKmpSvgAppHost() = runComposeUiTest {
        val httpTargetHits = AtomicInteger(0)
        val httpsHopHits = AtomicInteger(0)
        val platformContext = createTempPlatformContext()
        val testHooks =
            SvgAppTestHooks(
                platformContextOverride = platformContext,
                liveEngineFactory = {
                    createAndroidLiveHttpClientEngine(
                        createDowngradeMockEngine(httpsHopHits, httpTargetHits)
                    )
                },
            )
        try {
            setContent {
                KmpSvgAppHost(initialRemoteMode = RemoteSvgMode.LIVE_URL, testHooks = testHooks)
            }
            waitUntil(timeoutMillis = DEFAULT_SVG_UI_TIMEOUT_MS) {
                val remoteFailed =
                    onAllNodesWithTag(KmpSvgTestTags.REMOTE_STATE_BADGE, useUnmergedTree = true)
                        .fetchSemanticsNodes()
                        .any { node ->
                            node.config.getOrNull(SemanticsProperties.Text)?.any {
                                it.text == "Failure"
                            } == true
                        }
                remoteFailed && httpsHopHits.get() >= 1
            }
            assertEquals(0, httpTargetHits.get())
        } finally {
            cleanupPlatformContext(platformContext)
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
        val platformContext = createTempPlatformContext()
        val core =
            createSvgGlideCore(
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
            cleanupPlatformContext(platformContext)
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
        val platformContext = createTempPlatformContext()
        val core =
            createSvgGlideCore(
                platformContext = platformContext,
                httpClient = client,
                closeClientOnShutdown = true,
            )
        try {
            assertIs<GlideResult.Failure>(
                core.execute(ImageRequest("$httpsBaseUrl/downgrade.svg", PlatformImage::class))
            )
            assertEquals(0, httpHits.get())

            val directResponse = client.get("$httpsBaseUrl/downgrade.svg")
            assertEquals(HttpStatusCode.Found, directResponse.status)
            assertEquals(0, httpHits.get())

            assertFailsWith<IOException> {
                permissiveRedirectClient.get("$httpsBaseUrl/downgrade.svg")
            }
            assertEquals(0, httpHits.get())

            val upgradeResult =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(ImageRequest("$httpsBaseUrl/upgrade.svg", PlatformImage::class))
                )
            upgradeResult.use { success ->
                assertEquals(CoreDataSource.REMOTE, success.dataSource)
                assertTrue(countNonTransparentPixels(success.value) > 0)
            }
            assertEquals(0, httpHits.get())
            assertTrue(httpsHits.get() >= 1)
        } finally {
            withContext(NonCancellable) { core.clearDiskCache() }
            core.shutdown()
            permissiveRedirectClient.close()
            tlsEngine.close()
            cleanupPlatformContext(platformContext)
        }
        withTimeout(ENGINE_CLOSE_TIMEOUT_MS) { tlsEngine.coroutineContext[Job]?.join() }
        assertFalse(tlsEngine.coroutineContext[Job]?.isActive == true)
    }

    private fun startHttpLoopbackServer(svgBytes: ByteArray, httpHits: AtomicInteger): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/live.svg") { exchange ->
                httpHits.incrementAndGet()
                exchange.responseHeaders.add("Content-Type", "image/svg+xml")
                exchange.sendResponseHeaders(HTTP_OK, svgBytes.size.toLong())
                exchange.responseBody.use { it.write(svgBytes) }
            }
            start()
        }

    private fun startHttpsLoopbackServer(
        svgBytes: ByteArray,
        tlsContext: LoopbackTlsContext,
        httpTargetPort: Int,
        httpsHits: AtomicInteger,
    ): HttpsServer =
        HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            httpsConfigurator = HttpsConfigurator(tlsContext.sslContext)
            createContext("/live.svg") { exchange ->
                httpsHits.incrementAndGet()
                exchange.responseHeaders.add("Content-Type", "image/svg+xml")
                exchange.sendResponseHeaders(HTTP_OK, svgBytes.size.toLong())
                exchange.responseBody.use { it.write(svgBytes) }
            }
            createContext("/downgrade.svg") { exchange ->
                httpsHits.incrementAndGet()
                exchange.responseHeaders.add(
                    "Location",
                    "http://127.0.0.1:$httpTargetPort/live.svg",
                )
                exchange.sendResponseHeaders(HTTP_FOUND, -1)
                exchange.close()
            }
            createContext("/upgrade.svg") { exchange ->
                httpsHits.incrementAndGet()
                exchange.responseHeaders.add(
                    "Location",
                    "https://127.0.0.1:${address.port}/live.svg",
                )
                exchange.sendResponseHeaders(HTTP_FOUND, -1)
                exchange.close()
            }
            start()
        }

    private fun createDowngradeMockEngine(
        httpsHopHits: AtomicInteger,
        httpTargetHits: AtomicInteger,
    ): MockEngine = MockEngine { request ->
        when (request.url.toString()) {
            SvgFixtures.LIVE_CLIKER_URL -> {
                httpsHopHits.incrementAndGet()
                respond(
                    content = ByteArray(0),
                    status = HttpStatusCode.Found,
                    headers =
                        headersOf(
                            HttpHeaders.Location,
                            "http://www.clker.com/cliparts/u/Z/2/b/a/6/android-toy-h.svg",
                        ),
                )
            }
            else -> {
                httpTargetHits.incrementAndGet()
                respond(
                    content = SvgFixtures.GEOMETRIC_SVG,
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "image/svg+xml"),
                )
            }
        }
    }
}
