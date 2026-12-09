package com.bumptech.glide.samples.kmpsvg

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.cache.defaultJvmCacheDir
import com.sun.net.httpserver.HttpServer
import io.ktor.client.engine.HttpClientEngine
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Executes [KmpSvgPipelineTest] on Desktop JVM (`withJvmDefaults` + Java2D rasterization). */
class DesktopKmpSvgPipelineTest : KmpSvgPipelineTest()

/** Executes [HttpsPolicyHttpClientEngineTest] on Desktop JVM. */
class DesktopHttpsPolicyHttpClientEngineTest : HttpsPolicyHttpClientEngineTest()

/**
 * Executes the shared offline Compose UI test suite on Desktop JVM (headless Skiko) and validates
 * `JvmPlatformImage` pixel output for local and remote SVG loads.
 */
class DesktopKmpSvgUiTest : KmpSvgUiTest() {
    @Test
    fun desktopPipelineProducesJvmPlatformImageWithNonTransparentBufferedImagePixels() =
        runBlocking {
            val platformContext = createTempPlatformContext()
            val tracker = SvgRequestTracker()
            val client = createOfflineSvgHttpClient(tracker = tracker)
            val core =
                createSvgGlideCore(
                    platformContext = platformContext,
                    httpClient = client,
                    closeClientOnShutdown = true,
                )
            try {
                val localRequest =
                    ImageRequest.Builder(SvgFixtures.LOCAL_ANDROID_TOY_MODEL, PlatformImage::class)
                        .config { override(OVERRIDE_SIZE, OVERRIDE_SIZE) }
                        .build()
                val localResult =
                    assertIs<GlideResult.Success<PlatformImage>>(core.execute(localRequest))
                localResult.use { success ->
                    assertEquals(CoreDataSource.LOCAL, success.dataSource)
                    val jvmImage = assertIs<JvmPlatformImage>(success.value)
                    assertEquals(EXPECTED_WIDTH, jvmImage.width)
                    assertEquals(EXPECTED_HEIGHT, jvmImage.height)
                    assertTrue(countNonTransparentPixels(jvmImage) > 0)
                }

                val remoteRequest =
                    ImageRequest.Builder(SvgFixtures.REMOTE_VALID_URL, PlatformImage::class)
                        .config { override(OVERRIDE_SIZE, OVERRIDE_SIZE) }
                        .build()
                val remoteResult =
                    assertIs<GlideResult.Success<PlatformImage>>(core.execute(remoteRequest))
                remoteResult.use { success ->
                    assertEquals(CoreDataSource.REMOTE, success.dataSource)
                    val jvmImage = assertIs<JvmPlatformImage>(success.value)
                    assertEquals(EXPECTED_WIDTH, jvmImage.width)
                    assertEquals(EXPECTED_HEIGHT, jvmImage.height)
                    assertTrue(countNonTransparentPixels(jvmImage) > 0)
                }
            } finally {
                core.clearDiskCache()
                core.shutdown()
                cleanupPlatformContext(platformContext)
            }
        }

    @Test
    fun desktopSwitchingEngineExecutesRealCioLoopbackAndClosesCleanly() = runBlocking {
        val svgBytes = SvgFixtures.GEOMETRIC_SVG.encodeToByteArray()
        val serverHits = AtomicInteger(0)
        val server =
            HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                createContext("/live.svg") { exchange ->
                    serverHits.incrementAndGet()
                    exchange.responseHeaders.add("Content-Type", "image/svg+xml")
                    exchange.sendResponseHeaders(HTTP_OK, svgBytes.size.toLong())
                    exchange.responseBody.use { it.write(svgBytes) }
                }
                start()
            }
        var createdLiveEngine: HttpClientEngine? = null
        try {
            verifySwitchingEngineRoutingAndShutdown(
                liveUrl = "http://127.0.0.1:${server.address.port}/live.svg",
                liveEngineFactory = {
                    createPlatformHttpClientEngine().also { createdLiveEngine = it }
                },
                assertLiveHandled = { assertEquals(1, serverHits.get()) },
            )
        } finally {
            server.stop(0)
        }
        val liveEngine = assertNotNull(createdLiveEngine)
        withTimeout(ENGINE_CLOSE_TIMEOUT_MS) { liveEngine.coroutineContext[Job]?.join() }
        assertFalse(liveEngine.coroutineContext[Job]?.isActive == true)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun desktopPublicKmpSvgAppWithoutInjectedManagerRetainsSingleCoreAcrossOfflineToggles() {
        val originalTmpDir = System.getProperty(JAVA_IO_TMPDIR_PROPERTY)
        val isolatedTmpDir = Files.createTempDirectory("kmp-svg-public-app-test-").toFile()
        System.setProperty(JAVA_IO_TMPDIR_PROPERTY, isolatedTmpDir.absolutePath)
        try {
            defaultJvmCacheDir().toFile().deleteRecursively()
            runComposeUiTest {
                val tracker = SvgRequestTracker()
                setContent { KmpSvgApp(requestTracker = tracker) }

                awaitSvgUiCondition {
                    hasBadgeText(KmpSvgTestTags.LOCAL_STATE_BADGE, "LOCAL") &&
                        hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, "REMOTE") &&
                        tracker.totalRequests >= 1
                }

                onNodeWithTag(KmpSvgTestTags.REMOTE_MODE_BUTTON).performClick()
                awaitSvgUiCondition {
                    hasBadgeText(
                        KmpSvgTestTags.REMOTE_MODE_STATUS,
                        "Remote: ${RemoteSvgMode.OFFLINE_MALFORMED.label}",
                    ) && hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, "Failure")
                }

                val requestsBeforeClear = tracker.totalRequests
                onNodeWithTag(KmpSvgTestTags.CLEAR_CACHE_BUTTON).performClick()
                awaitSvgUiCondition {
                    hasNodeTextContaining(KmpSvgTestTags.CACHE_STATUS, "Clears: 1") &&
                        tracker.totalRequests > requestsBeforeClear &&
                        hasBadgeText(KmpSvgTestTags.LOCAL_STATE_BADGE, "LOCAL") &&
                        hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, "Failure")
                }
            }
        } finally {
            try {
                defaultJvmCacheDir().toFile().deleteRecursively()
            } finally {
                if (originalTmpDir != null) {
                    System.setProperty(JAVA_IO_TMPDIR_PROPERTY, originalTmpDir)
                } else {
                    System.clearProperty(JAVA_IO_TMPDIR_PROPERTY)
                }
                isolatedTmpDir.deleteRecursively()
            }
        }
    }

    private companion object {
        private const val JAVA_IO_TMPDIR_PROPERTY = "java.io.tmpdir"
        private const val OVERRIDE_SIZE = 300
        private const val EXPECTED_WIDTH = 200
        private const val EXPECTED_HEIGHT = 300
        private const val HTTP_OK = 200
        private const val ENGINE_CLOSE_TIMEOUT_MS = 5_000L
    }
}
