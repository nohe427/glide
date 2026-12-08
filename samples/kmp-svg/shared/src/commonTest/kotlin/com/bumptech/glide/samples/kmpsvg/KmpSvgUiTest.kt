package com.bumptech.glide.samples.kmpsvg

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreDataCacheKey
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.signature.CoreEmptySignature
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineCapability
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.InternalAPI
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runTest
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

    @Test
    fun switchingEngineLazilyCreatesRoutesAndClosesOfflineAndLiveEngines() = runTest {
        val liveUrls = mutableListOf<String>()
        var liveClosed = 0
        verifySwitchingEngineRoutingAndShutdown(
            liveUrl = SvgFixtures.LIVE_CLIKER_URL,
            liveEngineFactory = {
                CloseTrackingHttpClientEngine(
                    delegate = createLiveStubMockEngine(liveUrls),
                    onClose = { liveClosed++ },
                )
            },
            assertLiveHandled = { assertEquals(listOf(SvgFixtures.LIVE_CLIKER_URL), liveUrls) },
            assertPostShutdown = { assertEquals(1, liveClosed) },
        )
    }

    @Test
    fun togglingRemoteModeWithoutInjectedManagerReusesSingleGlideCoreAndRoutesCleanly() =
        runComposeUiTest {
            val tracker = SvgRequestTracker()
            val liveUrls = mutableListOf<String>()
            val managers = mutableListOf<GlideRequestManager>()
            val cores = mutableListOf<GlideCore>()
            val counts = SwitchingEngineCounts()
            var mountApp by mutableStateOf(true)
            val platformContext = createTempPlatformContext()
            val testHooks = createTestHooks(platformContext, liveUrls, counts, managers, cores)

            try {
                setContent {
                    if (mountApp) {
                        KmpSvgAppHost(requestTracker = tracker, testHooks = testHooks)
                    }
                }
                assertFullRemoteModeLifecycleWithSingleCore(
                    tracker = tracker,
                    liveUrls = liveUrls,
                    counts = counts,
                    observedManagers = managers,
                    observedCores = cores,
                )
                mountApp = false
                waitForIdle()
                awaitSvgUiCondition { counts.offlineClosed == 1 && counts.liveClosed == 1 }
            } finally {
                cleanupPlatformContext(platformContext)
            }
        }

    @Test
    fun clearCacheSnapshotsTargetManagerAndCallbackBeforeSuspending() = runComposeUiTest {
        withSvgUiHarness { managerA, trackerA ->
            withSvgUiHarness { managerB, trackerB ->
                val managerAInitialMemoryBytes = preloadManagerMemory(managerA)
                val managerBInitialMemoryBytes = preloadManagerMemory(managerB)
                val clearAEntered = CompletableDeferred<Unit>()
                val releaseClearA = CompletableDeferred<Unit>()
                var clearAFinished = false
                var clearBInvoked = false
                var activeManager by mutableStateOf(managerA)
                var activeTracker by mutableStateOf(trackerA)
                var activeOnClear by
                    mutableStateOf<suspend () -> Unit>({
                        clearAEntered.complete(Unit)
                        releaseClearA.await()
                        clearAFinished = true
                    })

                setContent {
                    KmpSvgApp(
                        requestManager = activeManager,
                        requestTracker = activeTracker,
                        onClearDiskCache = activeOnClear,
                    )
                }
                awaitInitialLoadWithMemory(managerA, managerAInitialMemoryBytes)
                onNodeWithTag(KmpSvgTestTags.CLEAR_CACHE_BUTTON).performClick()
                awaitSvgUiCondition { clearAEntered.isCompleted }

                activeManager = managerB
                activeTracker = trackerB
                activeOnClear = { clearBInvoked = true }
                waitForIdle()
                assertFalse(clearAFinished)

                awaitClearCompletionWithZeroMemory(
                    releaseClearA = releaseClearA,
                    isFinished = { clearAFinished },
                    managerBInitialMemoryBytes = managerBInitialMemoryBytes,
                )
                assertFalse(clearBInvoked)
                assertManagerClearedAndOtherUntouched(
                    managerA,
                    managerB,
                    managerBInitialMemoryBytes,
                )
            }
        }
    }

    protected suspend fun verifySwitchingEngineRoutingAndShutdown(
        liveUrl: String,
        liveEngineFactory: () -> HttpClientEngine,
        assertLiveHandled: () -> Unit = {},
        assertPostShutdown: () -> Unit = {},
    ) {
        val platformContext = createTempPlatformContext()
        val offlineTracker = SvgRequestTracker()
        val counts = SwitchingEngineCounts()
        val switchingEngine =
            SwitchingSvgHttpClientEngine(
                initialUseLiveClient = false,
                offlineEngineFactory = {
                    counts.offlineCreated++
                    CloseTrackingHttpClientEngine(
                        delegate = createOfflineSvgMockEngine(tracker = offlineTracker),
                        onClose = { counts.offlineClosed++ },
                    )
                },
                liveEngineFactory = {
                    counts.liveCreated++
                    liveEngineFactory()
                },
            )
        val core =
            createSvgGlideCore(
                platformContext = platformContext,
                httpClient = HttpClient(switchingEngine),
                closeClientOnShutdown = true,
            )
        core.registerShutdownHook { switchingEngine.close() }
        try {
            assertOfflineLiveOfflineExecution(
                core = core,
                switchingEngine = switchingEngine,
                offlineTracker = offlineTracker,
                counts = counts,
                liveUrl = liveUrl,
                assertLiveHandled = assertLiveHandled,
            )
        } finally {
            withContext(NonCancellable) { core.clearDiskCache() }
            core.shutdown()
            cleanupPlatformContext(platformContext)
        }
        assertEquals(1, counts.offlineClosed)
        assertPostShutdown()
    }

    private suspend fun assertOfflineLiveOfflineExecution(
        core: GlideCore,
        switchingEngine: SwitchingSvgHttpClientEngine,
        offlineTracker: SvgRequestTracker,
        counts: SwitchingEngineCounts,
        liveUrl: String,
        assertLiveHandled: () -> Unit,
    ) {
        assertFalse(switchingEngine.hasCreatedOfflineEngine)
        assertFalse(switchingEngine.hasCreatedLiveEngine)

        executeRemoteSuccess(core, SvgFixtures.REMOTE_VALID_URL)
        assertEquals(1, counts.offlineCreated)
        assertEquals(0, counts.liveCreated)
        assertEquals(1, offlineTracker.totalRequests)

        switchingEngine.setUseLiveClient(true)
        executeRemoteSuccess(core, liveUrl)
        assertEquals(1, counts.offlineCreated)
        assertEquals(1, counts.liveCreated)
        assertEquals(1, offlineTracker.totalRequests)
        assertLiveHandled()

        switchingEngine.setUseLiveClient(false)
        executeRemoteSuccess(core, SvgFixtures.REMOTE_GEOMETRIC_URL)
        assertEquals(1, counts.offlineCreated)
        assertEquals(1, counts.liveCreated)
        assertEquals(EXPECTED_TWO_REQUESTS, offlineTracker.totalRequests)
        assertLiveHandled()
    }

    private suspend fun executeRemoteSuccess(core: GlideCore, url: String) {
        val result =
            assertIs<GlideResult.Success<PlatformImage>>(
                core.execute(ImageRequest(url, PlatformImage::class))
            )
        result.use { success ->
            assertEquals(CoreDataSource.REMOTE, success.dataSource)
            assertTrue(countNonTransparentPixels(success.value) > 0)
        }
    }

    private fun createTestHooks(
        platformContext: SvgPlatformContext,
        liveUrls: MutableList<String>,
        counts: SwitchingEngineCounts,
        observedManagers: MutableList<GlideRequestManager>,
        observedCores: MutableList<GlideCore>,
    ): SvgAppTestHooks =
        SvgAppTestHooks(
            platformContextOverride = platformContext,
            offlineEngineFactory = { activeTracker ->
                counts.offlineCreated++
                CloseTrackingHttpClientEngine(
                    delegate = createOfflineSvgMockEngine(tracker = activeTracker),
                    onClose = { counts.offlineClosed++ },
                )
            },
            liveEngineFactory = {
                counts.liveCreated++
                CloseTrackingHttpClientEngine(
                    delegate = createLiveStubMockEngine(liveUrls),
                    onClose = { counts.liveClosed++ },
                )
            },
            onRequestManagerResolved = { manager ->
                observedManagers.add(manager)
                observedCores.add(manager.glideCore)
            },
        )

    private suspend fun ComposeUiTest.assertFullRemoteModeLifecycleWithSingleCore(
        tracker: SvgRequestTracker,
        liveUrls: MutableList<String>,
        counts: SwitchingEngineCounts,
        observedManagers: List<GlideRequestManager>,
        observedCores: List<GlideCore>,
    ) {
        awaitSvgUiCondition {
            hasBadgeText(KmpSvgTestTags.LOCAL_STATE_BADGE, DATA_SOURCE_LOCAL) &&
                hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, DATA_SOURCE_REMOTE) &&
                tracker.totalRequests >= 1
        }
        assertEquals(1, counts.offlineCreated)
        assertEquals(0, counts.liveCreated)
        assertSingleManagerAndCoreIdentity(observedManagers, observedCores)

        onNodeWithTag(KmpSvgTestTags.REMOTE_MODE_BUTTON).performClick()
        awaitSvgUiCondition {
            hasBadgeText(
                KmpSvgTestTags.REMOTE_MODE_STATUS,
                "Remote: ${RemoteSvgMode.OFFLINE_MALFORMED.label}",
            ) && hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, STATE_FAILURE)
        }
        assertEquals(0, counts.liveCreated)
        assertSingleManagerAndCoreIdentity(observedManagers, observedCores)

        onNodeWithTag(KmpSvgTestTags.REMOTE_MODE_BUTTON).performClick()
        awaitSvgUiCondition {
            hasBadgeText(
                KmpSvgTestTags.REMOTE_MODE_STATUS,
                "Remote: ${RemoteSvgMode.LIVE_URL.label}",
            ) &&
                hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, DATA_SOURCE_REMOTE) &&
                SvgFixtures.LIVE_CLIKER_URL in liveUrls
        }
        assertEquals(1, counts.liveCreated)
        assertSingleManagerAndCoreIdentity(observedManagers, observedCores)

        val liveRequestsAfterLive = liveUrls.size
        onNodeWithTag(KmpSvgTestTags.REMOTE_MODE_BUTTON).performClick()
        awaitOfflineValidRestored()

        val offlineRequestsBeforeClear = tracker.totalRequests
        onNodeWithTag(KmpSvgTestTags.CLEAR_CACHE_BUTTON).performClick()
        awaitSvgUiCondition {
            hasNodeTextContaining(KmpSvgTestTags.CACHE_STATUS, "Clears: 1") &&
                tracker.totalRequests > offlineRequestsBeforeClear &&
                hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, DATA_SOURCE_REMOTE)
        }
        assertEquals(1, counts.offlineCreated)
        assertEquals(1, counts.liveCreated)
        assertEquals(liveRequestsAfterLive, liveUrls.size)
        assertSingleManagerAndCoreIdentity(observedManagers, observedCores)
    }

    private suspend fun ComposeUiTest.awaitOfflineValidRestored() {
        awaitSvgUiCondition {
            hasBadgeText(
                KmpSvgTestTags.REMOTE_MODE_STATUS,
                "Remote: ${RemoteSvgMode.OFFLINE_VALID.label}",
            ) &&
                (hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, DATA_SOURCE_MEMORY_CACHE) ||
                    hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, DATA_SOURCE_DATA_DISK_CACHE) ||
                    hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, DATA_SOURCE_REMOTE))
        }
    }

    private suspend fun preloadManagerMemory(manager: GlideRequestManager): Long {
        val localResult =
            assertIs<GlideResult.Success<PlatformImage>>(
                manager.glideCore.execute(
                    ImageRequest(SvgFixtures.LOCAL_GEOMETRIC_MODEL, PlatformImage::class)
                )
            )
        localResult.release()
        val remoteResult =
            assertIs<GlideResult.Success<PlatformImage>>(
                manager.glideCore.execute(
                    ImageRequest(SvgFixtures.REMOTE_GEOMETRIC_URL, PlatformImage::class)
                )
            )
        remoteResult.release()
        val initialBytes = manager.glideCore.memoryCache.currentSize
        assertTrue(initialBytes > 0L)
        return initialBytes
    }

    private suspend fun ComposeUiTest.awaitInitialLoadWithMemory(
        manager: GlideRequestManager,
        expectedMinMemoryBytes: Long,
    ) {
        awaitSvgUiCondition {
            hasBadgeText(KmpSvgTestTags.LOCAL_STATE_BADGE, DATA_SOURCE_LOCAL) &&
                hasBadgeText(KmpSvgTestTags.REMOTE_STATE_BADGE, DATA_SOURCE_REMOTE) &&
                manager.glideCore.memoryCache.currentSize >= expectedMinMemoryBytes
        }
    }

    private suspend fun ComposeUiTest.awaitClearCompletionWithZeroMemory(
        releaseClearA: CompletableDeferred<Unit>,
        isFinished: () -> Boolean,
        managerBInitialMemoryBytes: Long,
    ) {
        mainClock.autoAdvance = false
        try {
            releaseClearA.complete(Unit)
            awaitSvgUiCondition {
                mainClock.advanceTimeByFrame()
                isFinished() && hasNodeTextContaining(KmpSvgTestTags.CACHE_STATUS, "Clears: 1")
            }
            assertTrue(
                hasNodeTextContaining(KmpSvgTestTags.CACHE_STATUS, "Mem: 0B"),
                "Expected clearCache LaunchedEffect to refresh Mem from snapshotted " +
                    "managerA (0B) rather than swapped managerB " +
                    "(${managerBInitialMemoryBytes}B)",
            )
        } finally {
            mainClock.autoAdvance = true
        }
    }

    private suspend fun assertManagerClearedAndOtherUntouched(
        managerA: GlideRequestManager,
        managerB: GlideRequestManager,
        managerBInitialMemoryBytes: Long,
    ) {
        val managerADiskKey =
            CoreDataCacheKey(CoreGlideUrl(SvgFixtures.REMOTE_VALID_URL), CoreEmptySignature)
        assertNull(managerA.glideCore.diskCache.get(managerADiskKey))

        val managerBDiskKey =
            CoreDataCacheKey(CoreGlideUrl(SvgFixtures.REMOTE_GEOMETRIC_URL), CoreEmptySignature)
        val managerBSnapshot = assertNotNull(managerB.glideCore.diskCache.get(managerBDiskKey))
        managerBSnapshot.close()
        assertTrue(managerB.glideCore.memoryCache.currentSize >= managerBInitialMemoryBytes)
    }

    private fun createLiveStubMockEngine(recordedUrls: MutableList<String>): HttpClientEngine =
        MockEngine { request ->
            val urlString = request.url.toString()
            recordedUrls.add(urlString)
            if (urlString == SvgFixtures.LIVE_CLIKER_URL) {
                respond(
                    content = SvgFixtures.GEOMETRIC_SVG,
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, SVG_CONTENT_TYPE),
                )
            } else {
                respond(
                    content = "Unexpected live URL: $urlString",
                    status = HttpStatusCode.NotFound,
                    headers = headersOf(HttpHeaders.ContentType, TEXT_PLAIN_CONTENT_TYPE),
                )
            }
        }

    private fun assertSingleManagerAndCoreIdentity(
        observedManagers: List<GlideRequestManager>,
        observedCores: List<GlideCore>,
    ) {
        assertTrue(observedManagers.isNotEmpty())
        assertTrue(observedCores.isNotEmpty())
        val expectedManager = observedManagers.first()
        val expectedCore = observedCores.first()
        for (manager in observedManagers) {
            assertSame(expectedManager, manager)
        }
        for (core in observedCores) {
            assertSame(expectedCore, core)
        }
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
        onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().any { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == expectedText } == true
        }

    protected fun ComposeUiTest.hasNodeTextContaining(tag: String, substring: String): Boolean =
        onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().any { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.contains(substring) } ==
                true
        }

    private companion object {
        private const val DATA_SOURCE_LOCAL = "LOCAL"
        private const val DATA_SOURCE_REMOTE = "REMOTE"
        private const val DATA_SOURCE_MEMORY_CACHE = "MEMORY_CACHE"
        private const val DATA_SOURCE_DATA_DISK_CACHE = "DATA_DISK_CACHE"
        private const val STATE_FAILURE = "Failure"
        private const val EXPECTED_TWO_REQUESTS = 2
        private const val SVG_CONTENT_TYPE = "image/svg+xml"
        private const val TEXT_PLAIN_CONTENT_TYPE = "text/plain"
    }
}

private class SwitchingEngineCounts(
    var offlineCreated: Int = 0,
    var offlineClosed: Int = 0,
    var liveCreated: Int = 0,
    var liveClosed: Int = 0,
)

private class CloseTrackingHttpClientEngine(
    private val delegate: HttpClientEngine,
    private val onClose: () -> Unit,
) : HttpClientEngine {
    override val dispatcher: CoroutineDispatcher
        get() = delegate.dispatcher

    override val config: HttpClientEngineConfig
        get() = delegate.config

    override val supportedCapabilities: Set<HttpClientEngineCapability<*>>
        get() = delegate.supportedCapabilities

    override val coroutineContext: CoroutineContext
        get() = delegate.coroutineContext

    @InternalAPI
    override suspend fun execute(data: HttpRequestData): HttpResponseData = delegate.execute(data)

    override fun close() {
        try {
            delegate.close()
        } finally {
            onClose()
        }
    }
}
