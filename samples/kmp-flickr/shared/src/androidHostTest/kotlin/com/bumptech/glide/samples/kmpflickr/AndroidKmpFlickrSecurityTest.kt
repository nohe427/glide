package com.bumptech.glide.samples.kmpflickr

import android.content.Context
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.compose.GlideRequestStateKey
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.samples.kmpflickr.api.FlickrFixtures
import com.bumptech.glide.samples.kmpflickr.api.FlickrRequestTracker
import com.bumptech.glide.samples.kmpflickr.api.createOfflineFlickrMockEngine
import com.bumptech.glide.samples.kmpflickr.ui.DEFAULT_UI_WAIT_TIMEOUT_MS
import com.bumptech.glide.samples.kmpflickr.ui.KmpFlickrTestTags
import com.bumptech.glide.samples.kmpflickr.ui.awaitTagPresent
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
private const val ANDROID_ROBOLECTRIC_SDK = 34
private const val VALID_IMAGE_PATH = "/65535/5001001_a1b2c3_b.jpg"

internal class LoopbackTlsContext(val sslContext: SSLContext, val trustManager: X509TrustManager)

internal fun createLoopbackTlsContext(): LoopbackTlsContext {
    val tempDir = Files.createTempDirectory("kmp-flickr-tls-").toFile()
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

private val androidSecurityCacheCounter = AtomicInteger(0)

private fun createUniqueAndroidContext(prefix: String): FlickrPlatformContext {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val cacheId = androidSecurityCacheCounter.incrementAndGet()
    return AndroidFlickrPlatformContext(
        context = context,
        diskCacheDirectoryName = "${prefix}_$cacheId",
    )
}

/** Executes [HttpsPolicyHttpClientEngineTest] under Robolectric SDK 34. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ANDROID_ROBOLECTRIC_SDK])
class AndroidHttpsPolicyHttpClientEngineTest : HttpsPolicyHttpClientEngineTest() {
    override fun createPlatformContext(): FlickrPlatformContext =
        createUniqueAndroidContext("kmp_flickr_https_policy_android")
}

/**
 * Verifies Android Live mode cleartext blocking across real Ktor `CIO` loopback servers (initial
 * `http://` and `https:// -> http://` 302 redirects) and `KmpFlickrAppHost`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ANDROID_ROBOLECTRIC_SDK])
class AndroidKmpFlickrSecurityTest {
    @Test
    fun androidLiveEngineRejectsInitialHttpAndHttpsToHttpRedirectOverRealCioLoopback() =
        runBlocking {
            val imageBytes = requireNotNull(FlickrFixtures.imageBytesForPath(VALID_IMAGE_PATH))
            val apiBytes =
                FlickrFixtures.toJsonFlickrApiResponse(listOf(FlickrFixtures.PRIMARY_PHOTO))
                    .encodeToByteArray()
            val httpHits = AtomicInteger(0)
            val httpsHits = AtomicInteger(0)
            val httpServer = startHttpLoopbackServer(imageBytes, apiBytes, httpHits)
            val tlsContext = createLoopbackTlsContext()
            val httpsServer =
                startHttpsLoopbackServer(
                    imageBytes = imageBytes,
                    tlsContext = tlsContext,
                    httpTargetPort = httpServer.address.port,
                    httpsHits = httpsHits,
                )
            try {
                verifyDefaultPlatformClientBlocksInitialHttp(
                    httpBaseUrl = "http://127.0.0.1:${httpServer.address.port}",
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
    fun androidLiveModeUiRejectsHttpsToHttpDowngradeInKmpFlickrAppHost() = runComposeUiTest {
        val httpTargetHits = AtomicInteger(0)
        val httpsSearchHits = AtomicInteger(0)
        val httpsImageHits = AtomicInteger(0)
        val offlineEngine = createOfflineFlickrMockEngine()
        val liveDelegate =
            createLiveDowngradeMockEngine(httpsSearchHits, httpsImageHits, httpTargetHits)
        val liveTracker = FlickrRequestTracker()
        val liveBaseContext = createUniqueAndroidContext("kmp_flickr_live_ui_sec")
        val offlineBaseContext = createUniqueAndroidContext("kmp_flickr_offline_ui_sec")
        try {
            setContent {
                KmpFlickrAppHost(
                    isOfflineByDefault = true,
                    ownedClientFactory = { _, isOfflineMode ->
                        if (isOfflineMode) {
                            FlickrSampleClient.create(
                                platformContext = offlineBaseContext.isolatedForMode(true),
                                isOfflineMode = true,
                                httpClientEngine = offlineEngine,
                            )
                        } else {
                            FlickrSampleClient.create(
                                platformContext = liveBaseContext.isolatedForMode(false),
                                isOfflineMode = false,
                                httpClientEngine = createAndroidLiveHttpClientEngine(liveDelegate),
                                tracker = liveTracker,
                            )
                        }
                    },
                )
            }
            assertLiveToggleAndDowngradeSearchBlocked(
                httpsSearchHits = httpsSearchHits,
                httpsImageHits = httpsImageHits,
                httpTargetHits = httpTargetHits,
            )
        } finally {
            offlineEngine.close()
            liveDelegate.close()
        }
    }

    @OptIn(ExperimentalTestApi::class)
    private fun androidx.compose.ui.test.ComposeUiTest.assertLiveToggleAndDowngradeSearchBlocked(
        httpsSearchHits: AtomicInteger,
        httpsImageHits: AtomicInteger,
        httpTargetHits: AtomicInteger,
    ) {
        awaitTagPresent(KmpFlickrTestTags.photoItem(FlickrFixtures.PRIMARY_AIRPLANE_PHOTO_ID))

        onNodeWithTag(KmpFlickrTestTags.OFFLINE_TOGGLE).performClick()
        val primaryItemTag = KmpFlickrTestTags.photoItem(FlickrFixtures.PRIMARY_AIRPLANE_PHOTO_ID)
        waitUntil(timeoutMillis = DEFAULT_UI_WAIT_TIMEOUT_MS) {
            val itemState =
                onAllNodesWithTag(primaryItemTag)
                    .fetchSemanticsNodes()
                    .firstOrNull()
                    ?.config
                    ?.getOrNull(GlideRequestStateKey)
                    ?.value
            httpsSearchHits.get() >= 1 &&
                httpsImageHits.get() >= 1 &&
                itemState is RequestState.Failure
        }
        assertEquals(0, httpTargetHits.get())

        onNodeWithTag(KmpFlickrTestTags.SEARCH_FIELD).performTextInput(DOWNGRADE_QUERY)
        onNodeWithTag(KmpFlickrTestTags.SEARCH_BUTTON).performClick()
        awaitTagPresent(KmpFlickrTestTags.ERROR_BANNER)
        assertTrue(httpsSearchHits.get() >= EXPECTED_TWO_SEARCH_HOPS)
        assertEquals(0, httpTargetHits.get())
    }

    private suspend fun verifyDefaultPlatformClientBlocksInitialHttp(
        httpBaseUrl: String,
        httpHits: AtomicInteger,
    ) {
        val defaultClient = createPlatformHttpClient()
        try {
            assertFailsWith<IOException> { defaultClient.get("$httpBaseUrl/live.jpg") }
            assertEquals(0, httpHits.get())
            assertFailsWith<IOException> {
                defaultClient.get("$httpBaseUrl/services/rest/?method=flickr.photos.getRecent")
            }
            assertEquals(0, httpHits.get())
        } finally {
            defaultClient.close()
        }

        val defaultEngine = createPlatformHttpClientEngine()
        val core =
            createFlickrGlideCore(
                platformContext = createUniqueAndroidContext("kmp_flickr_cio_http_core"),
                httpClient = HttpClient(defaultEngine),
                closeClientOnShutdown = true,
            )
        try {
            assertIs<GlideResult.Failure>(
                core.execute(ImageRequest("$httpBaseUrl/live.jpg", PlatformImage::class))
            )
            assertEquals(0, httpHits.get())
        } finally {
            withContext(NonCancellable) { core.clearDiskCache() }
            core.shutdown()
            defaultEngine.close()
        }
        withTimeout(ENGINE_CLOSE_TIMEOUT_MS) { defaultEngine.coroutineContext[Job]?.join() }
        assertFalse(defaultEngine.coroutineContext[Job]?.isActive == true)

        val liveClient =
            FlickrSampleClient.create(
                platformContext = createUniqueAndroidContext("kmp_flickr_cio_live_client"),
                isOfflineMode = false,
            )
        try {
            assertFalse(liveClient.isOfflineMode)
            assertIs<GlideResult.Failure>(
                liveClient.requestManager.glideCore.execute(
                    ImageRequest("$httpBaseUrl/live.jpg", PlatformImage::class)
                )
            )
            assertEquals(0, httpHits.get())
        } finally {
            withContext(NonCancellable) { liveClient.clearDiskCache() }
            liveClient.shutdown()
        }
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
        val core =
            createFlickrGlideCore(
                platformContext = createUniqueAndroidContext("kmp_flickr_cio_tls_core"),
                httpClient = client,
                closeClientOnShutdown = true,
            )
        try {
            assertIs<GlideResult.Failure>(
                core.execute(ImageRequest("$httpsBaseUrl/downgrade.jpg", PlatformImage::class))
            )
            assertEquals(0, httpHits.get())

            val directResponse = client.get("$httpsBaseUrl/downgrade.jpg")
            assertEquals(HttpStatusCode.Found, directResponse.status)
            assertEquals(0, httpHits.get())

            assertFailsWith<IOException> {
                permissiveRedirectClient.get("$httpsBaseUrl/downgrade.jpg")
            }
            assertEquals(0, httpHits.get())

            val upgradeResult =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(ImageRequest("$httpsBaseUrl/upgrade.jpg", PlatformImage::class))
                )
            upgradeResult.use { success -> assertEquals(CoreDataSource.REMOTE, success.dataSource) }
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

    private fun startHttpLoopbackServer(
        imageBytes: ByteArray,
        apiBytes: ByteArray,
        httpHits: AtomicInteger,
    ): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/live.jpg") { exchange ->
                httpHits.incrementAndGet()
                exchange.responseHeaders.add("Content-Type", "image/png")
                exchange.sendResponseHeaders(HTTP_OK, imageBytes.size.toLong())
                exchange.responseBody.use { it.write(imageBytes) }
            }
            createContext("/services/rest/") { exchange ->
                httpHits.incrementAndGet()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(HTTP_OK, apiBytes.size.toLong())
                exchange.responseBody.use { it.write(apiBytes) }
            }
            start()
        }

    private fun startHttpsLoopbackServer(
        imageBytes: ByteArray,
        tlsContext: LoopbackTlsContext,
        httpTargetPort: Int,
        httpsHits: AtomicInteger,
    ): HttpsServer =
        HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            httpsConfigurator = HttpsConfigurator(tlsContext.sslContext)
            createContext("/live.jpg") { exchange ->
                httpsHits.incrementAndGet()
                exchange.responseHeaders.add("Content-Type", "image/png")
                exchange.sendResponseHeaders(HTTP_OK, imageBytes.size.toLong())
                exchange.responseBody.use { it.write(imageBytes) }
            }
            createContext("/downgrade.jpg") { exchange ->
                httpsHits.incrementAndGet()
                exchange.responseHeaders.add(
                    "Location",
                    "http://127.0.0.1:$httpTargetPort/live.jpg",
                )
                exchange.sendResponseHeaders(HTTP_FOUND, -1)
                exchange.close()
            }
            createContext("/upgrade.jpg") { exchange ->
                httpsHits.incrementAndGet()
                exchange.responseHeaders.add(
                    "Location",
                    "https://127.0.0.1:${address.port}/live.jpg",
                )
                exchange.sendResponseHeaders(HTTP_FOUND, -1)
                exchange.close()
            }
            start()
        }

    private fun createLiveDowngradeMockEngine(
        httpsSearchHits: AtomicInteger,
        httpsImageHits: AtomicInteger,
        httpTargetHits: AtomicInteger,
    ): MockEngine {
        val validBytes = requireNotNull(FlickrFixtures.imageBytesForPath(VALID_IMAGE_PATH))
        val apiPayload =
            FlickrFixtures.toJsonFlickrApiResponse(listOf(FlickrFixtures.PRIMARY_PHOTO))
        return MockEngine { request ->
            when {
                request.url.protocol.name == "http" -> {
                    httpTargetHits.incrementAndGet()
                    respond(
                        content = validBytes,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "image/png"),
                    )
                }
                request.url.host == "api.flickr.com" -> {
                    httpsSearchHits.incrementAndGet()
                    val query = request.url.parameters["text"].orEmpty()
                    if (query == DOWNGRADE_QUERY) {
                        respond(
                            content = ByteArray(0),
                            status = HttpStatusCode.Found,
                            headers =
                                headersOf(
                                    HttpHeaders.Location,
                                    "http://api.flickr.com/services/rest/" +
                                        "?method=flickr.photos.getRecent",
                                ),
                        )
                    } else {
                        respond(
                            content = apiPayload,
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    }
                }
                else -> {
                    httpsImageHits.incrementAndGet()
                    respond(
                        content = ByteArray(0),
                        status = HttpStatusCode.Found,
                        headers =
                            headersOf(
                                HttpHeaders.Location,
                                "http://${request.url.host}${request.url.encodedPath}",
                            ),
                    )
                }
            }
        }
    }

    private companion object {
        private const val DOWNGRADE_QUERY = "downgrade"
        private const val EXPECTED_TWO_SEARCH_HOPS = 2
    }
}
