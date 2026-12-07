package com.bumptech.glide.samples.kmpgiphy

import android.content.Context
import android.view.View
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertiesAndroid
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifHeaderParser
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.samples.kmpgiphy.data.AndroidGiphyPlatformContext
import com.bumptech.glide.samples.kmpgiphy.data.GiphyApi
import com.bumptech.glide.samples.kmpgiphy.data.GiphyPlatformContext
import com.bumptech.glide.samples.kmpgiphy.data.GiphyRequestTracker
import com.bumptech.glide.samples.kmpgiphy.data.createGiphyGlideCore
import com.bumptech.glide.samples.kmpgiphy.data.createGiphyOfflineHttpClient
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Executes the shared offline Compose UI test suite under Robolectric and validates
 * `withAndroidDefaults`, `GiphyGlideModule` decoding, and Android `testTagsAsResourceId`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidKmpGiphyUiTest : KmpGiphyUiTest() {
    override fun createPlatformContext(): GiphyPlatformContext {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cacheId = cacheCounter.incrementAndGet()
        return AndroidGiphyPlatformContext(
            context = context,
            diskCacheDirectoryName = "kmp_giphy_android_test_$cacheId",
        )
    }

    @Test
    fun androidPipelineLoadsGiphyResultAndRawGifBytesThroughWithAndroidDefaults() = runBlocking {
        val platformContext = createPlatformContext()
        val tracker = GiphyRequestTracker()
        val client = createGiphyOfflineHttpClient(tracker = tracker)
        val core =
            createGiphyGlideCore(
                platformContext = platformContext,
                httpClient = client,
                closeClientOnShutdown = true,
            )
        try {
            val validItem =
                GiphyApi.defaultTrendingCatalog().first {
                    !it.isBroken && it.id != GiphyApi.HTTP_ERROR_GIF_ID
                }
            val imageResult =
                core.execute(ImageRequest(model = validItem, transcodeClass = PlatformImage::class))
            val firstSuccess = assertIs<GlideResult.Success<PlatformImage>>(imageResult)
            firstSuccess.use {
                val androidImage = assertIs<AndroidPlatformImage>(it.value)
                assertTrue(androidImage.width > 0 && androidImage.height > 0)
                assertEquals(CoreDataSource.REMOTE, it.dataSource)
            }

            val cachedImageResult =
                core.execute(ImageRequest(model = validItem, transcodeClass = PlatformImage::class))
            val cachedSuccess = assertIs<GlideResult.Success<PlatformImage>>(cachedImageResult)
            cachedSuccess.use { assertEquals(CoreDataSource.MEMORY_CACHE, it.dataSource) }

            val bytesResult =
                core.execute(
                    ImageRequest(
                        model = validItem.images.original.url,
                        transcodeClass = ByteArray::class,
                    )
                )
            val bytesSuccess = assertIs<GlideResult.Success<ByteArray>>(bytesResult)
            bytesSuccess.use { result ->
                val header = CoreGifHeaderParser().setData(result.value).parseHeader()
                assertEquals(CoreGifDecoder.STATUS_OK, header.status)
                assertTrue(header.frameCount > 1)
            }
        } finally {
            core.clearDiskCache()
            core.shutdown()
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun androidRootEnablesTestTagsAsResourceIdAndExposesAccessibilityResourceIds() =
        runComposeUiTest {
            val platformContext = createPlatformContext()
            val tracker = GiphyRequestTracker()
            val client = createGiphyOfflineHttpClient(tracker = tracker)
            val core =
                createGiphyGlideCore(
                    platformContext = platformContext,
                    httpClient = client,
                    closeClientOnShutdown = true,
                )
            val manager = GlideRequestManager(core)
            val catalog = GiphyApi.defaultTrendingCatalog()
            val validItem = catalog.first { !it.isBroken && it.id != GiphyApi.HTTP_ERROR_GIF_ID }
            var hostView: View? = null
            try {
                setContent {
                    hostView = LocalView.current
                    KmpGiphyApp(requestManager = manager, tracker = tracker, initialFeed = catalog)
                }

                awaitGiphyUiCondition {
                    tracker.totalRequests > 0 &&
                        onAllNodesWithTag(
                                KmpGiphyTestTags.COMPOSE_RESOURCE_STATUS,
                                useUnmergedTree = true,
                            )
                            .fetchSemanticsNodes()
                            .any { node ->
                                node.config.getOrNull(SemanticsProperties.Text)?.any {
                                    it.text.startsWith("Compose Res: Loaded")
                                } == true
                            }
                }
                assertRootTestTagsAndAccessibilityIds(hostView, validItem.id)
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }
        }

    @OptIn(ExperimentalTestApi::class)
    private fun ComposeUiTest.assertRootTestTagsAndAccessibilityIds(
        hostView: View?,
        primaryItemId: String,
    ) {
        val rootNode = onNodeWithTag(KmpGiphyTestTags.ROOT).fetchSemanticsNode()
        assertEquals(
            true,
            rootNode.config.getOrNull(SemanticsPropertiesAndroid.TestTagsAsResourceId),
        )

        val feedNode =
            onNodeWithTag(KmpGiphyTestTags.FEED_LIST).assertIsDisplayed().fetchSemanticsNode()
        val primaryItemTag = KmpGiphyTestTags.feedItem(primaryItemId)
        val primaryItemNode = onNodeWithTag(primaryItemTag).assertIsDisplayed().fetchSemanticsNode()
        val composeCardNode =
            onNodeWithTag(KmpGiphyTestTags.COMPOSE_RESOURCES_CARD, useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val composeStatusNode =
            onNodeWithTag(KmpGiphyTestTags.COMPOSE_RESOURCE_STATUS, useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()

        val subtreeNodes =
            listOf(
                feedNode to KmpGiphyTestTags.FEED_LIST,
                primaryItemNode to primaryItemTag,
                composeCardNode to KmpGiphyTestTags.COMPOSE_RESOURCES_CARD,
                composeStatusNode to KmpGiphyTestTags.COMPOSE_RESOURCE_STATUS,
            )
        for ((node, _) in subtreeNodes) {
            assertIsDescendantOf(node, rootNode)
        }

        val provider =
            assertNotNull(
                hostView?.accessibilityNodeProvider,
                "Expected AndroidComposeView AccessibilityNodeProvider",
            )
        for ((node, expectedTag) in listOf(rootNode to KmpGiphyTestTags.ROOT) + subtreeNodes) {
            val nodeInfo =
                assertNotNull(
                    provider.createAccessibilityNodeInfo(node.id),
                    "Expected AccessibilityNodeInfo for $expectedTag (id=${node.id})",
                )
            assertEquals(expectedTag, nodeInfo.viewIdResourceName)
        }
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
        private val cacheCounter = AtomicInteger(0)
    }
}
