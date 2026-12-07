package com.bumptech.glide.samples.kmpgallery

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
import com.bumptech.glide.core.load.CoreDataSource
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
 * Executes the shared offline Compose UI test suite under Robolectric and validates the full
 * `withAndroidDefaults` + Ktor `MockEngine` decode pipeline for PNG, JPEG, and animated GIF.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidKmpGalleryUiTest : KmpGalleryUiTest() {
    override fun createPlatformContext(): GalleryPlatformContext {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cacheId = cacheCounter.incrementAndGet()
        return AndroidGalleryPlatformContext(
            context = context,
            diskCacheDirectoryName = "kmp_gallery_android_test_$cacheId",
        )
    }

    @Test
    fun androidPipelineDecodesEmbeddedPngJpegAndGifThroughWithAndroidDefaults() = runBlocking {
        val platformContext = createPlatformContext()
        val tracker = GalleryRequestTracker()
        val client = createOfflineHttpClient(tracker = tracker)
        val core =
            createSampleGlideCore(
                platformContext = platformContext,
                httpClient = client,
                closeClientOnShutdown = true,
            )
        try {
            val catalog = SampleFixtures.defaultCatalog()
            val targetIds =
                listOf(
                    SampleFixtures.PRIMARY_PNG_ITEM_ID,
                    SampleFixtures.PRIMARY_JPEG_ITEM_ID,
                    SampleFixtures.ANIMATED_GIF_ITEM_ID,
                )
            for (itemId in targetIds) {
                val item = catalog.first { it.id == itemId }
                val request = ImageRequest(model = item.url, transcodeClass = PlatformImage::class)
                val firstResult = core.execute(request)
                val firstSuccess = assertIs<GlideResult.Success<PlatformImage>>(firstResult)
                firstSuccess.use {
                    val androidImage = assertIs<AndroidPlatformImage>(it.value)
                    assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, androidImage.width)
                    assertEquals(SampleFixtures.FIXTURE_DIMENSION_PX, androidImage.height)
                    assertEquals(CoreDataSource.REMOTE, it.dataSource)
                }

                val cachedResult = core.execute(request)
                val cachedSuccess = assertIs<GlideResult.Success<PlatformImage>>(cachedResult)
                cachedSuccess.use { assertEquals(CoreDataSource.MEMORY_CACHE, it.dataSource) }
            }
            assertEquals(targetIds.size, tracker.totalRequests)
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
            val tracker = GalleryRequestTracker()
            val client = createOfflineHttpClient(tracker = tracker)
            val core =
                createSampleGlideCore(
                    platformContext = platformContext,
                    httpClient = client,
                    closeClientOnShutdown = true,
                )
            val manager = GlideRequestManager(core)
            val items = SampleFixtures.defaultCatalog()
            var hostView: View? = null
            try {
                setContent {
                    hostView = LocalView.current
                    KmpGalleryApp(items = items, requestManager = manager, requestTracker = tracker)
                }

                awaitGalleryUiCondition {
                    tracker.totalRequests > 0 &&
                        onAllNodesWithTag(
                                KmpGalleryTestTags.COMPOSE_RESOURCE_STATUS,
                                useUnmergedTree = true,
                            )
                            .fetchSemanticsNodes()
                            .any { node ->
                                node.config.getOrNull(SemanticsProperties.Text)?.any {
                                    it.text.startsWith("Compose Res: Loaded")
                                } == true
                            }
                }
                assertRootTestTagsAndAccessibilityIds(hostView)
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }
        }

    @OptIn(ExperimentalTestApi::class)
    private fun ComposeUiTest.assertRootTestTagsAndAccessibilityIds(hostView: View?) {
        val rootNode = onNodeWithTag(KmpGalleryTestTags.ROOT).fetchSemanticsNode()
        assertEquals(
            true,
            rootNode.config.getOrNull(SemanticsPropertiesAndroid.TestTagsAsResourceId),
        )

        val gridNode =
            onNodeWithTag(KmpGalleryTestTags.GRID).assertIsDisplayed().fetchSemanticsNode()
        val primaryItemTag = KmpGalleryTestTags.gridItem(SampleFixtures.PRIMARY_PNG_ITEM_ID)
        val primaryItemNode = onNodeWithTag(primaryItemTag).assertIsDisplayed().fetchSemanticsNode()
        val composeCardNode =
            onNodeWithTag(KmpGalleryTestTags.COMPOSE_RESOURCES_CARD, useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val composeStatusNode =
            onNodeWithTag(KmpGalleryTestTags.COMPOSE_RESOURCE_STATUS, useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()

        val subtreeNodes =
            listOf(
                gridNode to KmpGalleryTestTags.GRID,
                primaryItemNode to primaryItemTag,
                composeCardNode to KmpGalleryTestTags.COMPOSE_RESOURCES_CARD,
                composeStatusNode to KmpGalleryTestTags.COMPOSE_RESOURCE_STATUS,
            )
        for ((node, _) in subtreeNodes) {
            assertIsDescendantOf(node, rootNode)
        }

        val provider =
            assertNotNull(
                hostView?.accessibilityNodeProvider,
                "Expected AndroidComposeView AccessibilityNodeProvider",
            )
        for ((node, expectedTag) in listOf(rootNode to KmpGalleryTestTags.ROOT) + subtreeNodes) {
            val nodeInfo =
                assertNotNull(
                    provider.createAccessibilityNodeInfo(node.id),
                    "Expected AccessibilityNodeInfo for $expectedTag (id=${node.id})",
                )
            assertEquals(expectedTag, nodeInfo.viewIdResourceName)
        }

        val statusNodeInfo =
            assertNotNull(provider.createAccessibilityNodeInfo(composeStatusNode.id))
        assertTrue(
            statusNodeInfo.text?.toString()?.startsWith("Compose Res: Loaded") == true,
            "Expected Compose resource status AccessibilityNodeInfo text to start with " +
                "'Compose Res: Loaded', got: ${statusNodeInfo.text}",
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
        private val cacheCounter = AtomicInteger(0)
    }
}
