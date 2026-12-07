package com.bumptech.glide.samples.kmpsvg

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import com.bumptech.glide.compose.GlideRequestManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Shared offline Compose Multiplatform UI test suite executed across Desktop JVM (`desktopTest`)
 * and Android host tests (`androidHostTest` under Robolectric SDK 34).
 */
@OptIn(ExperimentalTestApi::class)
abstract class KmpSvgUiTest {
    @Test
    fun initialLoadRendersLocalAndRemoteImagesWithExpectedDataSources() = runComposeUiTest {
        withSvgUiHarness { manager, tracker ->
            setContent { KmpSvgApp(requestManager = manager, requestTracker = tracker) }

            onNodeWithTag(KmpSvgTestTags.ROOT).assertIsDisplayed()
            onNodeWithTag(KmpSvgTestTags.DESCRIPTION, useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(KmpSvgTestTags.LOCAL_PANEL, useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(KmpSvgTestTags.REMOTE_PANEL, useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(KmpSvgTestTags.CACHE_STATUS, useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(KmpSvgTestTags.SCALE_STATUS, useUnmergedTree = true)
                .assertTextContains("Scale: ${SvgScaleTypeOption.FIT.label}")
            onNodeWithTag(KmpSvgTestTags.REMOTE_MODE_STATUS, useUnmergedTree = true)
                .assertTextContains("Remote: ${RemoteSvgMode.OFFLINE_VALID.label}")

            awaitSvgUiCondition {
                hasBadgeText(KmpSvgTestTags.LOCAL_STATE_BADGE, DATA_SOURCE_LOCAL) &&
                    hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, DATA_SOURCE_REMOTE) &&
                    tracker.totalRequests >= 1
            }

            onNodeWithTag(KmpSvgTestTags.LOCAL_IMAGE, useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(KmpSvgTestTags.REMOTE_IMAGE, useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(KmpSvgTestTags.LOCAL_STATE_BADGE, useUnmergedTree = true)
                .assertTextContains(DATA_SOURCE_LOCAL)
            onNodeWithTag(KmpSvgTestTags.REMOTE_STATE_BADGE, useUnmergedTree = true)
                .assertTextContains(DATA_SOURCE_REMOTE)
        }
    }

    @Test
    fun reloadButtonTransitionsLocalAndRemoteBadgesToMemoryCache() = runComposeUiTest {
        withSvgUiHarness { manager, tracker ->
            setContent { KmpSvgApp(requestManager = manager, requestTracker = tracker) }

            awaitSvgUiCondition {
                hasBadgeText(KmpSvgTestTags.LOCAL_STATE_BADGE, DATA_SOURCE_LOCAL) &&
                    hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, DATA_SOURCE_REMOTE) &&
                    tracker.totalRequests >= 1
            }

            val requestsBeforeReload = tracker.totalRequests
            onNodeWithTag(KmpSvgTestTags.RELOAD_BUTTON).performClick()

            awaitSvgUiCondition {
                hasBadgeText(KmpSvgTestTags.LOCAL_STATE_BADGE, DATA_SOURCE_MEMORY_CACHE) &&
                    hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, DATA_SOURCE_MEMORY_CACHE)
            }
            assertEquals(requestsBeforeReload, tracker.totalRequests)
            onNodeWithTag(KmpSvgTestTags.LOCAL_IMAGE, useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(KmpSvgTestTags.REMOTE_IMAGE, useUnmergedTree = true).assertIsDisplayed()
        }
    }

    @Test
    fun clearCacheButtonClearsCachesAndReloadsFromLocalAndRemote() = runComposeUiTest {
        withSvgUiHarness { manager, tracker ->
            setContent { KmpSvgApp(requestManager = manager, requestTracker = tracker) }

            awaitSvgUiCondition {
                hasBadgeText(KmpSvgTestTags.LOCAL_STATE_BADGE, DATA_SOURCE_LOCAL) &&
                    hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, DATA_SOURCE_REMOTE) &&
                    tracker.totalRequests >= 1
            }

            onNodeWithTag(KmpSvgTestTags.RELOAD_BUTTON).performClick()
            awaitSvgUiCondition {
                hasBadgeText(KmpSvgTestTags.LOCAL_STATE_BADGE, DATA_SOURCE_MEMORY_CACHE) &&
                    hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, DATA_SOURCE_MEMORY_CACHE)
            }

            val requestsBeforeClear = tracker.totalRequests
            onNodeWithTag(KmpSvgTestTags.CLEAR_CACHE_BUTTON).performClick()

            awaitSvgUiCondition {
                tracker.totalRequests > requestsBeforeClear &&
                    hasBadgeText(KmpSvgTestTags.LOCAL_STATE_BADGE, DATA_SOURCE_LOCAL) &&
                    hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, DATA_SOURCE_REMOTE)
            }
            assertTrue(tracker.totalRequests > requestsBeforeClear)
            onNodeWithTag(KmpSvgTestTags.LOCAL_IMAGE, useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(KmpSvgTestTags.REMOTE_IMAGE, useUnmergedTree = true).assertIsDisplayed()
        }
    }

    @Test
    fun cycleScaleButtonCyclesThroughAllSvgScaleTypeOptions() = runComposeUiTest {
        withSvgUiHarness { manager, tracker ->
            setContent { KmpSvgApp(requestManager = manager, requestTracker = tracker) }

            awaitSvgUiCondition {
                hasBadgeText(KmpSvgTestTags.LOCAL_STATE_BADGE, DATA_SOURCE_LOCAL) &&
                    hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, DATA_SOURCE_REMOTE)
            }

            val expectedOptions =
                listOf(
                    SvgScaleTypeOption.FIT,
                    SvgScaleTypeOption.CROP,
                    SvgScaleTypeOption.INSIDE,
                    SvgScaleTypeOption.FILL_BOUNDS,
                    SvgScaleTypeOption.FIT,
                )
            onNodeWithTag(KmpSvgTestTags.SCALE_STATUS, useUnmergedTree = true)
                .assertTextContains("Scale: ${expectedOptions.first().label}")

            for (nextOption in expectedOptions.drop(1)) {
                onNodeWithTag(KmpSvgTestTags.CYCLE_SCALE_BUTTON).performClick()
                waitForIdle()
                onNodeWithTag(KmpSvgTestTags.SCALE_STATUS, useUnmergedTree = true)
                    .assertTextContains("Scale: ${nextOption.label}")
            }
        }
    }

    @Test
    fun switchingRemoteModeToMalformedShowsFailureStateWithoutCrashing() = runComposeUiTest {
        withSvgUiHarness { manager, tracker ->
            setContent { KmpSvgApp(requestManager = manager, requestTracker = tracker) }

            awaitSvgUiCondition {
                hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, DATA_SOURCE_REMOTE)
            }

            onNodeWithTag(KmpSvgTestTags.REMOTE_MODE_BUTTON).performClick()

            awaitSvgUiCondition {
                hasBadgeText(
                    KmpSvgTestTags.REMOTE_MODE_STATUS,
                    "Remote: ${RemoteSvgMode.OFFLINE_MALFORMED.label}",
                ) && hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, STATE_FAILURE)
            }

            onNodeWithTag(KmpSvgTestTags.REMOTE_MODE_STATUS, useUnmergedTree = true)
                .assertTextContains("Remote: ${RemoteSvgMode.OFFLINE_MALFORMED.label}")
            onNodeWithTag(KmpSvgTestTags.REMOTE_STATE_BADGE, useUnmergedTree = true)
                .assertTextContains(STATE_FAILURE)
            onNodeWithTag(KmpSvgTestTags.REMOTE_IMAGE, useUnmergedTree = true).assertIsDisplayed()
        }
    }

    @Test
    fun launchingWithOfflineMalformedModeRendersFailureStateAndErrorPlaceholder() =
        runComposeUiTest {
            withSvgUiHarness { manager, tracker ->
                setContent {
                    KmpSvgApp(
                        requestManager = manager,
                        initialRemoteMode = RemoteSvgMode.OFFLINE_MALFORMED,
                        requestTracker = tracker,
                    )
                }

                awaitSvgUiCondition {
                    hasBadgeText(KmpSvgTestTags.LOCAL_STATE_BADGE, DATA_SOURCE_LOCAL) &&
                        hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, STATE_FAILURE)
                }

                onNodeWithTag(KmpSvgTestTags.REMOTE_MODE_STATUS, useUnmergedTree = true)
                    .assertTextContains("Remote: ${RemoteSvgMode.OFFLINE_MALFORMED.label}")
                onNodeWithTag(KmpSvgTestTags.REMOTE_STATE_BADGE, useUnmergedTree = true)
                    .assertTextContains(STATE_FAILURE)
                onNodeWithTag(KmpSvgTestTags.REMOTE_IMAGE, useUnmergedTree = true)
                    .assertIsDisplayed()
                onNodeWithTag(KmpSvgTestTags.LOCAL_IMAGE, useUnmergedTree = true)
                    .assertIsDisplayed()
            }
        }

    @Test
    fun localInspectionModeRendersWithoutInitializingGlideCore() = runComposeUiTest {
        setContent { CompositionLocalProvider(LocalInspectionMode provides true) { KmpSvgApp() } }
        waitForIdle()
        onNodeWithTag(KmpSvgTestTags.ROOT).assertIsDisplayed()
        onNodeWithTag(KmpSvgTestTags.LOCAL_PANEL, useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag(KmpSvgTestTags.REMOTE_PANEL, useUnmergedTree = true).assertIsDisplayed()
    }

    protected suspend fun withSvgUiHarness(
        block: suspend (manager: GlideRequestManager, tracker: SvgRequestTracker) -> Unit
    ) {
        val platformContext = createTempPlatformContext()
        val tracker = SvgRequestTracker()
        val client = createOfflineSvgHttpClient(tracker = tracker)
        val core =
            createSvgGlideCore(
                platformContext = platformContext,
                httpClient = client,
                closeClientOnShutdown = true,
            )
        val manager = GlideRequestManager(core)
        try {
            block(manager, tracker)
        } finally {
            withContext(NonCancellable) { core.clearDiskCache() }
            core.shutdown()
            cleanupPlatformContext(platformContext)
        }
    }

    protected fun ComposeUiTest.hasBadgeText(tag: String, expectedText: String): Boolean =
        onAllNodesWithTag(tag, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .any { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any {
                    it.text == expectedText
                } == true
            }

    private companion object {
        private const val DATA_SOURCE_LOCAL = "LOCAL"
        private const val DATA_SOURCE_REMOTE = "REMOTE"
        private const val DATA_SOURCE_MEMORY_CACHE = "MEMORY_CACHE"
        private const val STATE_FAILURE = "Failure"
    }
}
