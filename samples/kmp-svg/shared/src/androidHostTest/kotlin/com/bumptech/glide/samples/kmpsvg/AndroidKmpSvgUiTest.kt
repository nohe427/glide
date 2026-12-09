package com.bumptech.glide.samples.kmpsvg

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsPropertiesAndroid
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runAndroidComposeUiTest
import androidx.compose.ui.test.v2.runComposeUiTest
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import java.net.InetSocketAddress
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val ANDROID_ROBOLECTRIC_SDK = 34

/** Executes [KmpSvgPipelineTest] under Robolectric SDK 34 (`withAndroidDefaults`). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ANDROID_ROBOLECTRIC_SDK])
class AndroidKmpSvgPipelineTest : KmpSvgPipelineTest()

/**
 * Executes the shared offline Compose UI test suite under Robolectric SDK 34 and validates Android
 * `BitmapImage` pixel output, `TestTagsAsResourceId`, `AccessibilityNodeProvider` resource IDs, and
 * `ComponentActivity` hosting.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ANDROID_ROBOLECTRIC_SDK])
class AndroidKmpSvgUiTest : KmpSvgUiTest() {
    @Test
    fun androidPipelineProducesBitmapImageWithNonTransparentPixels() = runBlocking {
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
                val bitmapImage = assertIs<AndroidPlatformImage.BitmapImage>(success.value)
                assertEquals(EXPECTED_WIDTH, bitmapImage.width)
                assertEquals(EXPECTED_HEIGHT, bitmapImage.height)
                assertTrue(countNonTransparentPixels(bitmapImage) > 0)
            }

            val remoteRequest =
                ImageRequest.Builder(SvgFixtures.REMOTE_VALID_URL, PlatformImage::class)
                    .config { override(OVERRIDE_SIZE, OVERRIDE_SIZE) }
                    .build()
            val remoteResult =
                assertIs<GlideResult.Success<PlatformImage>>(core.execute(remoteRequest))
            remoteResult.use { success ->
                assertEquals(CoreDataSource.REMOTE, success.dataSource)
                val bitmapImage = assertIs<AndroidPlatformImage.BitmapImage>(success.value)
                assertEquals(EXPECTED_WIDTH, bitmapImage.width)
                assertEquals(EXPECTED_HEIGHT, bitmapImage.height)
                assertTrue(countNonTransparentPixels(bitmapImage) > 0)
            }
        } finally {
            core.clearDiskCache()
            core.shutdown()
            cleanupPlatformContext(platformContext)
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun androidRootEnablesTestTagsAsResourceIdAndExposesAccessibilityResourceIds() =
        runComposeUiTest {
            withSvgUiHarness { manager, tracker ->
                var hostView: View? = null
                setContent {
                    hostView = LocalView.current
                    KmpSvgApp(requestManager = manager, requestTracker = tracker)
                }

                awaitSvgUiCondition {
                    hasBadgeText(KmpSvgTestTags.LOCAL_STATE_BADGE, "LOCAL") &&
                        hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, "REMOTE")
                }
                assertRootTestTagsAndAccessibilityIds(hostView)
            }
        }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun componentActivityLaunchesAndRendersKmpSvgAppUnderRobolectric() =
        runAndroidComposeUiTest<ComponentActivity> {
            withSvgUiHarness { manager, tracker ->
                val hostActivity = assertNotNull(activity)
                assertFalse(hostActivity.isFinishing)
                setContent { KmpSvgApp(requestManager = manager, requestTracker = tracker) }

                onNodeWithTag(KmpSvgTestTags.ROOT).assertIsDisplayed()
                awaitSvgUiCondition {
                    hasBadgeText(KmpSvgTestTags.LOCAL_STATE_BADGE, "LOCAL") &&
                        hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, "REMOTE")
                }
                onNodeWithTag(KmpSvgTestTags.LOCAL_IMAGE, useUnmergedTree = true)
                    .assertIsDisplayed()
                onNodeWithTag(KmpSvgTestTags.REMOTE_IMAGE, useUnmergedTree = true)
                    .assertIsDisplayed()
            }
        }

    @Test
    fun androidSwitchingEngineExecutesRealCioLoopbackAndClosesCleanly() = runBlocking {
        val svgBytes = SvgFixtures.GEOMETRIC_SVG.encodeToByteArray()
        val serverHits = AtomicInteger(0)
        val tlsContext = createLoopbackTlsContext()
        val server =
            HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
                httpsConfigurator = HttpsConfigurator(tlsContext.sslContext)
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
                liveUrl = "https://127.0.0.1:${server.address.port}/live.svg",
                liveEngineFactory = {
                    createAndroidLiveHttpClientEngine(
                            CIO.create { https { trustManager = tlsContext.trustManager } }
                        )
                        .also { createdLiveEngine = it }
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
    fun androidPublicKmpSvgAppWithoutInjectedManagerRetainsSingleCoreAcrossOfflineToggles() =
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

    @OptIn(ExperimentalTestApi::class)
    private fun ComposeUiTest.assertRootTestTagsAndAccessibilityIds(hostView: View?) {
        val rootNode = onNodeWithTag(KmpSvgTestTags.ROOT).fetchSemanticsNode()
        assertEquals(
            true,
            rootNode.config.getOrNull(SemanticsPropertiesAndroid.TestTagsAsResourceId),
        )

        val subtreeTags =
            listOf(
                KmpSvgTestTags.CLEAR_CACHE_BUTTON,
                KmpSvgTestTags.RELOAD_BUTTON,
                KmpSvgTestTags.CYCLE_SCALE_BUTTON,
                KmpSvgTestTags.SCALE_STATUS,
                KmpSvgTestTags.REMOTE_MODE_BUTTON,
                KmpSvgTestTags.REMOTE_MODE_STATUS,
                KmpSvgTestTags.LOCAL_PANEL,
                KmpSvgTestTags.REMOTE_PANEL,
                KmpSvgTestTags.LOCAL_IMAGE,
                KmpSvgTestTags.REMOTE_IMAGE,
                KmpSvgTestTags.LOCAL_STATE_BADGE,
                KmpSvgTestTags.REMOTE_STATE_BADGE,
            )
        val subtreeNodes =
            subtreeTags.map { tag ->
                onNodeWithTag(tag, useUnmergedTree = true)
                    .assertIsDisplayed()
                    .fetchSemanticsNode() to tag
            }
        for ((node, _) in subtreeNodes) {
            assertIsDescendantOf(node, rootNode)
        }

        val provider =
            assertNotNull(
                hostView?.accessibilityNodeProvider,
                "Expected AndroidComposeView AccessibilityNodeProvider",
            )
        for ((node, expectedTag) in listOf(rootNode to KmpSvgTestTags.ROOT) + subtreeNodes) {
            val nodeInfo =
                assertNotNull(
                    provider.createAccessibilityNodeInfo(node.id),
                    "Expected AccessibilityNodeInfo for $expectedTag (id=${node.id})",
                )
            assertEquals(expectedTag, nodeInfo.viewIdResourceName)
        }

        val remoteBadgeNode =
            subtreeNodes.first { it.second == KmpSvgTestTags.REMOTE_STATE_BADGE }.first
        val remoteBadgeInfo =
            assertNotNull(provider.createAccessibilityNodeInfo(remoteBadgeNode.id))
        assertTrue(
            remoteBadgeInfo.text?.toString()?.contains("REMOTE") == true,
            "Expected REMOTE_STATE_BADGE AccessibilityNodeInfo text to contain 'REMOTE', " +
                "got: ${remoteBadgeInfo.text}",
        )
    }

    private fun assertIsDescendantOf(node: SemanticsNode, ancestor: SemanticsNode) {
        var current: SemanticsNode? = node
        while (current != null) {
            if (current.id == ancestor.id) {
                return
            }
            current = current.parent
        }
        assertTrue(
            false,
            "Expected semantics node id=${node.id} to be inside ancestor id=${ancestor.id}",
        )
    }

    private companion object {
        private const val OVERRIDE_SIZE = 300
        private const val EXPECTED_WIDTH = 200
        private const val EXPECTED_HEIGHT = 300
        private const val HTTP_OK = 200
        private const val ENGINE_CLOSE_TIMEOUT_MS = 5_000L
    }
}
