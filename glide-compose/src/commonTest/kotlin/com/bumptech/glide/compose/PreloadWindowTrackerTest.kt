package com.bumptech.glide.compose

import androidx.compose.ui.geometry.Size
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.MemoryPressure
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreEngineKey
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import com.bumptech.glide.core.registry.MutableTypeHierarchy
import com.bumptech.glide.core.request.CoreRequest
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.math.roundToInt
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okio.BufferedSink

@OptIn(ExperimentalCoroutinesApi::class)
class PreloadWindowTrackerTest {
    @Test
    fun forwardScroll_preloadsBoundedWindowAndPreservesOverlap() {
        val core = GlideCore.builder().build()
        try {
            val items = (0 until 10).map { "item-$it" }
            val harness = FakePreloadHarness()
            val tracker = createTrackedPreloader(core, items, maxPreload = 3, harness = harness)

            tracker.onVisibleRangeChanged(0, 1)
            assertEquals(PreloadScrollDirection.FORWARD, tracker.currentDirection)
            assertEquals(
                setOf(key("item-2"), key("item-3"), key("item-4")),
                tracker.activePreloadKeys,
            )
            assertEquals(listOf("item-2", "item-3", "item-4"), harness.enqueuedModels)
            assertEquals(emptyList(), harness.clearedModels)

            // Scroll forward by 1: item-2 leaves window (cancelled), item-3 & item-4 stay active
            // untouched, item-5 newly enqueued.
            tracker.onVisibleRangeChanged(1, 2)
            assertEquals(
                setOf(key("item-3"), key("item-4"), key("item-5")),
                tracker.activePreloadKeys,
            )
            assertEquals(listOf("item-2"), harness.clearedModels)
            assertEquals(listOf("item-2", "item-3", "item-4", "item-5"), harness.enqueuedModels)
            assertEquals(1, harness.enqueueCount("item-3"))
            assertEquals(1, harness.enqueueCount("item-4"))

            // Scroll to tail of list: bounded safely with zero OOB.
            tracker.onVisibleRangeChanged(8, 9)
            assertTrue(tracker.activePreloadKeys.isEmpty())
            assertEquals(0, tracker.activePreloadCount)
            assertEquals(
                setOf("item-2", "item-3", "item-4", "item-5"),
                harness.clearedModels.toSet(),
            )
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun backwardScroll_preloadsBehindWindowAndPreservesOverlap() {
        val core = GlideCore.builder().build()
        try {
            val items = (0 until 10).map { "item-$it" }
            val harness = FakePreloadHarness()
            val tracker = createTrackedPreloader(core, items, maxPreload = 3, harness = harness)

            // Start near middle (initial direction FORWARD).
            tracker.onVisibleRangeChanged(6, 7)
            assertEquals(setOf(key("item-8"), key("item-9")), tracker.activePreloadKeys)

            // Scroll backward to 5..6: obsolete forward preloads (8, 9) cancelled; preloads 4, 3, 2
            // closest-first.
            tracker.onVisibleRangeChanged(5, 6)
            assertEquals(PreloadScrollDirection.BACKWARD, tracker.currentDirection)
            assertEquals(setOf("item-8", "item-9"), harness.clearedModels.toSet())
            assertEquals(
                setOf(key("item-4"), key("item-3"), key("item-2")),
                tracker.activePreloadKeys,
            )
            assertEquals(
                listOf("item-8", "item-9", "item-4", "item-3", "item-2"),
                harness.enqueuedModels,
            )

            // Continue scrolling backward to 4..5: 3 & 2 preserved without thrashing, 4 cancelled,
            // 1
            // enqueued.
            tracker.onVisibleRangeChanged(4, 5)
            assertEquals(
                setOf(key("item-3"), key("item-2"), key("item-1")),
                tracker.activePreloadKeys,
            )
            assertTrue("item-4" in harness.clearedModels)
            assertEquals(1, harness.enqueueCount("item-3"))
            assertEquals(1, harness.enqueueCount("item-2"))

            // Scroll to start 0..1: empty backward window, zero negative index OOB.
            tracker.onVisibleRangeChanged(0, 1)
            assertTrue(tracker.activePreloadKeys.isEmpty())
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun scrollDirectionReversal_cancelsOnlyOutOfWindowAndRetainsOverlapKeys() {
        val core = GlideCore.builder().build()
        try {
            // Shared key "shared-avatar" appears on both sides of the visible window to verify
            // reversal cancels ONLY keys outside the new desired window without thrashing overlap.
            val items =
                listOf("a-0", "shared-avatar", "a-2", "a-3", "a-4", "shared-avatar", "a-6", "a-7")
            val harness = FakePreloadHarness()
            val tracker = createTrackedPreloader(core, items, maxPreload = 3, harness = harness)

            // Visible 2..4 (FORWARD) -> preloads [5, 6, 7] = {"shared-avatar", "a-6", "a-7"}.
            tracker.onVisibleRangeChanged(2, 4)
            assertEquals(
                setOf(key("shared-avatar"), key("a-6"), key("a-7")),
                tracker.activePreloadKeys,
            )

            // Reverse backward to 2..3 (BACKWARD) -> desired [1, 0] = {"shared-avatar", "a-0"}.
            // Obsolete tail ("a-6", "a-7") must be cancelled, while "shared-avatar" MUST be kept
            // without cancel or re-enqueue!
            tracker.onVisibleRangeChanged(2, 3)
            assertEquals(PreloadScrollDirection.BACKWARD, tracker.currentDirection)
            assertEquals(setOf(key("shared-avatar"), key("a-0")), tracker.activePreloadKeys)
            assertEquals(setOf("a-6", "a-7"), harness.clearedModels.toSet())
            assertFalse("shared-avatar" in harness.clearedModels)
            assertEquals(1, harness.enqueueCount("shared-avatar"))
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun datasetMutation_insertionUpdatesWindowAndPreservesShiftedKeys() {
        val core = GlideCore.builder().build()
        try {
            val items = mutableListOf("A", "B", "C", "D", "E", "F")
            val harness = FakePreloadHarness()
            val tracker = createTrackedPreloader(core, items, maxPreload = 3, harness = harness)

            tracker.onVisibleRangeChanged(0, 1)
            assertEquals(setOf(key("C"), key("D"), key("E")), tracker.activePreloadKeys)
            assertEquals(0L, tracker.dataSetGeneration)

            // Insert "X" at index 3: [A, B, C, X, D, E, F].
            // Desired window [2..4] becomes {C, X, D}.
            // C and D (even though shifted from index 3 -> 4!) must stay active untouched; E must
            // be cancelled; X must be newly enqueued.
            items.add(3, "X")
            tracker.onDataSetChanged(items)

            assertEquals(1L, tracker.dataSetGeneration)
            assertEquals(setOf(key("C"), key("X"), key("D")), tracker.activePreloadKeys)
            assertEquals(listOf("E"), harness.clearedModels)
            assertEquals(1, harness.enqueueCount("C"))
            assertEquals(1, harness.enqueueCount("D"))
            assertEquals(1, harness.enqueueCount("X"))
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun datasetMutation_removalShrinkClearAndRepopulateFixLegacyListPreloaderBug() {
        val core = GlideCore.builder().build()
        try {
            val items = mutableListOf<String>()
            val harness = FakePreloadHarness()
            val tracker = createTrackedPreloader(core, items, maxPreload = 2, harness = harness)

            // Start empty (mirrors RememberGlidePreloadingDataTest.kt:105-160).
            tracker.onVisibleItemsChanged(emptyList())
            assertTrue(tracker.activePreloadKeys.isEmpty())

            // Populate dynamically and scroll.
            items.addAll(listOf("M0", "M1", "M2", "M3", "M4"))
            tracker.onDataSetChanged(items)
            tracker.onVisibleRangeChanged(0, 0)
            assertEquals(setOf(key("M1"), key("M2")), tracker.activePreloadKeys)

            // Scroll to 1 -> preloads M2, M3 (M2 retained!).
            tracker.onVisibleRangeChanged(1, 1)
            assertEquals(setOf(key("M2"), key("M3")), tracker.activePreloadKeys)
            assertEquals(1, harness.enqueueCount("M2"))

            // Shrink dataset to 3 items [M0, M1, M2] while viewing index 1 -> M3 cancelled, M2
            // kept,
            // zero OOB!
            items.subList(3, items.size).clear()
            tracker.onDataSetChanged(items)
            assertEquals(setOf(key("M2")), tracker.activePreloadKeys)
            assertTrue("M3" in harness.clearedModels)
            assertEquals(1, harness.enqueueCount("M2"))

            // Clear dataset completely to empty -> cancels all active preloads immediately.
            items.clear()
            tracker.onDataSetChanged(items)
            assertTrue(tracker.activePreloadKeys.isEmpty())
            assertTrue("M2" in harness.clearedModels)

            // In-place replacement / reordering on repopulated list cancels obsolete keys
            // immediately.
            items.addAll(listOf("R0", "R1", "R2", "R3"))
            tracker.onDataSetChanged(items)
            tracker.onVisibleRangeChanged(0, 0)
            assertEquals(setOf(key("R1"), key("R2")), tracker.activePreloadKeys)

            items[1] = "Z1"
            items[2] = "Z2"
            tracker.onDataSetChanged(items)
            assertEquals(setOf(key("Z1"), key("Z2")), tracker.activePreloadKeys)
            assertTrue("R1" in harness.clearedModels)
            assertTrue("R2" in harness.clearedModels)
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun headerItemCountAndCustomItemIndexMapper_avoidIndexDriftAndOob() {
        val core = GlideCore.builder().build()
        try {
            val items = listOf("img-0", "img-1", "img-2", "img-3")
            val harness = FakePreloadHarness()
            val tracker =
                createTrackedPreloader(
                    core = core,
                    items = items,
                    maxPreload = 2,
                    headerItemCount = 3,
                    harness = harness,
                )

            // Viewport shows only headers [0, 1, 2] -> zero active preloads, no crash.
            tracker.onVisibleItemsChanged(listOf(0, 1, 2))
            assertTrue(tracker.activePreloadKeys.isEmpty())

            // Viewport shows header 2 and first data item at viewport index 3 (data index 0).
            tracker.onVisibleItemsChanged(listOf(2, 3))
            assertEquals(setOf(key("img-1"), key("img-2")), tracker.activePreloadKeys)

            // Scroll to viewport index 4 (data index 1) -> preloads data 2, 3.
            tracker.onVisibleItemsChanged(listOf(4))
            assertEquals(setOf(key("img-2"), key("img-3")), tracker.activePreloadKeys)

            // Viewport shows footer beyond data items (viewport index 7 -> data index 4 OOB).
            tracker.onVisibleItemsChanged(listOf(7))
            assertTrue(tracker.activePreloadKeys.isEmpty())

            // Custom mapper with interleaved dividers (even indices are dividers -> null, odd
            // indices 1,3,5,7 map to data 0,1,2,3).
            val mappedHarness = FakePreloadHarness()
            val mappedTracker =
                createTrackedPreloader(
                    core = core,
                    items = items,
                    maxPreload = 2,
                    itemIndexMapper = { viewportIndex ->
                        if (viewportIndex > 0 && viewportIndex % 2 == 1) {
                            (viewportIndex - 1) / 2
                        } else {
                            null
                        }
                    },
                    harness = mappedHarness,
                )
            // Viewport [0, 1, 2] contains divider 0, data 0 (at 1), divider 2.
            mappedTracker.onVisibleItemsChanged(listOf(0, 1, 2))
            assertEquals(setOf(key("img-1"), key("img-2")), mappedTracker.activePreloadKeys)
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun clear_andConstructorValidation() {
        val core = GlideCore.builder().build()
        try {
            val manager = GlideRequestManager(core)
            assertFailsWith<IllegalArgumentException> {
                PreloadWindowTracker<String>(
                    requestManager = manager,
                    maxPreload = -1,
                    dataSize = 1,
                    dataGetter = { "a" },
                    preloadSizeProvider = { _, _ -> GlideSize(32, 32) },
                    requestBuilderTransform = { item, b -> b.load(item) },
                )
            }
            assertFailsWith<IllegalArgumentException> {
                PreloadWindowTracker<String>(
                    requestManager = manager,
                    maxPreload = 1,
                    dataSize = -1,
                    dataGetter = { "a" },
                    preloadSizeProvider = { _, _ -> GlideSize(32, 32) },
                    requestBuilderTransform = { item, b -> b.load(item) },
                )
            }

            val items = listOf("x0", "x1", "x2")
            val harness = FakePreloadHarness()
            val tracker = createTrackedPreloader(core, items, maxPreload = 2, harness = harness)
            tracker.onVisibleRangeChanged(0, 0)
            assertEquals(2, tracker.activePreloadCount)

            tracker.clear()
            assertEquals(0, tracker.activePreloadCount)
            assertEquals(setOf("x1", "x2"), harness.clearedModels.toSet())
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun glideCoreIntegration_preloadsIntoMemoryCacheAndPreloadDataHandlesDynamicDataset() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val mainFrameScope = CoroutineScope(dispatcher + SupervisorJob())
            val core = createPreloadTestGlideCore(dispatcher, mainFrameScope)
            try {
                val manager = GlideRequestManager(core)
                val size = GlideSize(64, 64)
                val dynamicItems =
                    mutableListOf(PreloadModel("p0"), PreloadModel("p1"), PreloadModel("p2"))
                val tracker =
                    PreloadWindowTracker(
                        requestManager = manager,
                        maxPreload = 1,
                        dataSize = dynamicItems.size,
                        dataGetter = dynamicItems::get,
                        preloadSizeProvider = { _, _ -> size },
                        keyProvider = { item, _ -> item.id },
                        requestBuilderTransform = { item, builder -> builder.load(item) },
                    )
                val preloadData = createPreloadData(manager, dynamicItems, size, tracker)

                // Accessing index 0 triggers preload of index 1 ("p1").
                val (item0, request0) = preloadData.buildEntry(0)
                assertEquals(PreloadModel("p0"), item0)
                assertEquals(size, request0.overrideSize())
                preloadData.notifyAccessed(0)
                advanceUntilIdle()

                assertLoadedFromMemoryCache(core, preloadData.buildEntry(1).second)

                // Mutate dataset dynamically by inserting "p-new" at index 2 and advancing to 1.
                dynamicItems.add(2, PreloadModel("p-new"))
                tracker.onDataSetChanged(dynamicItems)
                val updatedPreloadData = createPreloadData(manager, dynamicItems, size, tracker)
                updatedPreloadData.notifyAccessed(1)
                advanceUntilIdle()

                assertLoadedFromMemoryCache(core, updatedPreloadData.buildEntry(2).second)

                assertEquals(Size(64f, 64f).toGlideSize(), size)
                tracker.clear()
            } finally {
                mainFrameScope.coroutineContext[Job]?.cancel()
                core.shutdown()
            }
        }

    private fun createPreloadData(
        manager: GlideRequestManager,
        items: List<PreloadModel>,
        size: GlideSize,
        tracker: PreloadWindowTracker<PreloadModel>,
    ): PreloadDataImpl<PreloadModel> =
        PreloadDataImpl(
            size = items.size,
            dataGetter = items::get,
            requestManager = manager,
            preloadSize = size,
            fixedVisibleItemCount = 1,
            tracker = tracker,
            requestBuilderTransform = { item, builder -> builder.load(item) },
        )

    private fun key(item: Any, width: Int = 100, height: Int = 100): PreloadKey =
        PreloadKey(itemKey = item, width = width, height = height)

    private fun createTrackedPreloader(
        core: GlideCore,
        items: List<String>,
        maxPreload: Int,
        headerItemCount: Int = 0,
        itemIndexMapper: ((Int) -> Int?)? = null,
        harness: FakePreloadHarness,
    ): PreloadWindowTracker<String> =
        PreloadWindowTracker(
            requestManager = GlideRequestManager(core),
            maxPreload = maxPreload,
            dataSize = items.size,
            dataGetter = items::get,
            preloadSizeProvider = { _, _ -> GlideSize(100, 100) },
            keyProvider = { item, _ -> item },
            headerItemCount = headerItemCount,
            itemIndexMapper = itemIndexMapper,
            requestBuilderTransform = { item, builder -> builder.load(item) },
            preloadLauncher = { builder, _ -> harness.launch(builder.model.toString()) },
        )

    private class FakePreloadHarness {
        val enqueuedModels = mutableListOf<String>()
        val clearedModels = mutableListOf<String>()

        fun enqueueCount(model: String): Int = enqueuedModels.count { it == model }

        fun launch(model: String): CoreRequest {
            enqueuedModels.add(model)
            return object : CoreRequest {
                override var isRunning: Boolean = true
                override var isComplete: Boolean = false
                override var isCleared: Boolean = false
                override var isAnyResourceSet: Boolean = false

                override fun begin() {
                    isRunning = true
                    isCleared = false
                }

                override fun clear() {
                    if (!isCleared) {
                        isCleared = true
                        isRunning = false
                        clearedModels.add(model)
                    }
                }

                override fun pause() {
                    isRunning = false
                }

                override fun isEquivalentTo(other: CoreRequest?): Boolean = this === other
            }
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class PreloadWindowTrackerCoordinatedPreloadTest {
    @Test
    fun thumbnailChain_waitsForFullThenWarmsAllTiersAndCancelsSlowThumbOnFastFull() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mainFrameScope = CoroutineScope(dispatcher + SupervisorJob())
        val fetchTracker = PreloadFetchTracker()
        val core = createPreloadTestGlideCore(dispatcher, mainFrameScope, fetchTracker)
        val gates = ThumbnailTestGates()
        try {
            val manager = GlideRequestManager(core)
            val sig = CoreObjectKey("preload-thumb-sig")
            val tracker = createChainedThumbnailTracker(manager, sig, gates)

            tracker.onVisibleRangeChanged(0, 0)
            testScheduler.runCurrent()

            gates.low.complete(Unit)
            advanceUntilIdle()
            assertFalse("full-chained" in fetchTracker.cancelledModels)
            gates.high.complete(Unit)
            advanceUntilIdle()
            assertFalse("full-chained" in fetchTracker.cancelledModels)

            gates.full.complete(Unit)
            advanceUntilIdle()
            assertChainedTiersCached(core, manager, sig, gates)

            gates.fastFull.complete(Unit)
            advanceUntilIdle()
            assertTrue("slow-thumb" in fetchTracker.cancelledModels)
            assertLoadedFromMemoryCache(
                core,
                manager.load(PreloadModel("fast-full", gate = gates.fastFull)).override(64, 64),
                expectedWidth = 64,
            )
            tracker.clear()
        } finally {
            gates.completeAll()
            mainFrameScope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun thumbnailSizeMultiplierAndRawModel_propagateOptionsAndWarmMemoryCache() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mainFrameScope = CoroutineScope(dispatcher + SupervisorJob())
        val fetchTracker = PreloadFetchTracker()
        val core = createPreloadTestGlideCore(dispatcher, mainFrameScope, fetchTracker)
        try {
            val manager = GlideRequestManager(core)
            val sig = CoreObjectKey("mult-and-model-sig")
            val tracker = createMultiplierAndRawTracker(manager, sig)

            tracker.onVisibleRangeChanged(0, 0)
            advanceUntilIdle()

            assertMultiplierAndRawModelsCached(core, manager, sig, fetchTracker)
            tracker.clear()
        } finally {
            mainFrameScope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun errorFallbackAndCancellation_warmMemoryCacheAndClearInFlightChildren() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mainFrameScope = CoroutineScope(dispatcher + SupervisorJob())
        val fetchTracker = PreloadFetchTracker()
        val core = createPreloadTestGlideCore(dispatcher, mainFrameScope, fetchTracker)
        val cancelThumbGate = CompletableDeferred<Unit>()
        val cancelFullGate = CompletableDeferred<Unit>()
        try {
            val manager = GlideRequestManager(core)
            val tracker =
                createErrorFallbackAndCancelTracker(manager, cancelThumbGate, cancelFullGate)

            tracker.onVisibleRangeChanged(0, 0)
            advanceUntilIdle()
            assertErrorAndFallbackBranchesCached(core, manager, tracker, fetchTracker)

            tracker.onVisibleRangeChanged(1, 1)
            testScheduler.runCurrent()
            assertTrue(fetchTracker.fetchesFor("gated-thumb").isNotEmpty())
            assertTrue(fetchTracker.fetchesFor("gated-full").isNotEmpty())

            tracker.onVisibleRangeChanged(5, 5)
            assertTrue("gated-thumb" in fetchTracker.cancelledModels)
            assertTrue("gated-full" in fetchTracker.cancelledModels)
            tracker.clear()
        } finally {
            cancelThumbGate.complete(Unit)
            cancelFullGate.complete(Unit)
            mainFrameScope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    private fun createChainedThumbnailTracker(
        manager: GlideRequestManager,
        sig: CoreObjectKey,
        gates: ThumbnailTestGates,
    ): PreloadWindowTracker<String> {
        val items = listOf("anchor", "chained", "fast")
        return PreloadWindowTracker(
            requestManager = manager,
            maxPreload = 2,
            dataSize = items.size,
            dataGetter = items::get,
            preloadSizeProvider = { _, _ -> GlideSize(64, 64) },
            requestBuilderTransform = { item, builder ->
                when (item) {
                    "chained" -> buildChainedBuilder(manager, builder, sig, gates)
                    "fast" ->
                        builder
                            .load(PreloadModel("fast-full", gate = gates.fastFull))
                            .thumbnail(PreloadModel("slow-thumb", gate = gates.slowThumb))
                    else -> builder
                }
            },
        )
    }

    private fun buildChainedBuilder(
        manager: GlideRequestManager,
        builder: GlideRequestBuilder,
        sig: CoreObjectKey,
        gates: ThumbnailTestGates,
    ): GlideRequestBuilder =
        builder
            .load(PreloadModel("full-chained", gate = gates.full))
            .centerCrop()
            .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
            .signature(sig)
            .thumbnail(
                listOf(
                    manager
                        .load(PreloadModel("high-thumb", gate = gates.high))
                        .override(32, 32)
                        .centerCrop()
                        .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                        .signature(sig),
                    manager
                        .load(PreloadModel("low-thumb", gate = gates.low))
                        .override(16, 16)
                        .centerCrop()
                        .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                        .signature(sig),
                )
            )

    private suspend fun assertChainedTiersCached(
        core: GlideCore,
        manager: GlideRequestManager,
        sig: CoreObjectKey,
        gates: ThumbnailTestGates,
    ) {
        val tiers =
            listOf(
                Triple(PreloadModel("full-chained", gate = gates.full), 64, 64),
                Triple(PreloadModel("high-thumb", gate = gates.high), 32, 32),
                Triple(PreloadModel("low-thumb", gate = gates.low), 16, 16),
            )
        for ((model, dim, expectedWidth) in tiers) {
            assertLoadedFromMemoryCache(
                core,
                manager
                    .load(model)
                    .override(dim, dim)
                    .centerCrop()
                    .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                    .signature(sig),
                expectedWidth = expectedWidth,
            )
        }
    }

    private fun createMultiplierAndRawTracker(
        manager: GlideRequestManager,
        sig: CoreObjectKey,
    ): PreloadWindowTracker<String> {
        val items = listOf("anchor", "mult", "raw")
        return PreloadWindowTracker(
            requestManager = manager,
            maxPreload = 2,
            dataSize = items.size,
            dataGetter = items::get,
            preloadSizeProvider = { _, _ -> GlideSize(64, 64) },
            requestBuilderTransform = { item, builder ->
                when (item) {
                    "mult" ->
                        builder
                            .load(PreloadModel("mult-item"))
                            .centerCrop()
                            .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                            .signature(sig)
                            .thumbnail(0.25f)
                    "raw" ->
                        builder
                            .load(PreloadModel("raw-full"))
                            .centerCrop()
                            .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                            .signature(sig)
                            .thumbnail(PreloadModel("raw-thumb"))
                    else -> builder
                }
            },
        )
    }

    private suspend fun assertMultiplierAndRawModelsCached(
        core: GlideCore,
        manager: GlideRequestManager,
        sig: CoreObjectKey,
        fetchTracker: PreloadFetchTracker,
    ) {
        val multModel = PreloadModel("mult-item")
        assertLoadedFromMemoryCache(
            core,
            manager
                .load(multModel)
                .override(64, 64)
                .centerCrop()
                .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                .signature(sig)
                .sizeMultiplier(0.25f),
            expectedWidth = 16,
        )
        assertLoadedFromMemoryCache(
            core,
            manager
                .load(multModel)
                .override(64, 64)
                .centerCrop()
                .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                .signature(sig),
            expectedWidth = 64,
        )
        val rawThumbFetch = fetchTracker.fetchesFor("raw-thumb").single()
        assertEquals(
            CoreDownsampleStrategy.CENTER_OUTSIDE,
            rawThumbFetch.options.get(CoreDownsampleStrategy.OPTION),
        )
        for (modelId in listOf("raw-thumb", "raw-full")) {
            assertLoadedFromMemoryCache(
                core,
                manager
                    .load(PreloadModel(modelId))
                    .override(64, 64)
                    .centerCrop()
                    .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                    .signature(sig),
                expectedWidth = 64,
            )
        }
    }

    private fun createErrorFallbackAndCancelTracker(
        manager: GlideRequestManager,
        cancelThumbGate: CompletableDeferred<Unit>,
        cancelFullGate: CompletableDeferred<Unit>,
    ): PreloadWindowTracker<String> {
        val items = listOf("anchor", "err-case", "ok-case", "null-fb", "null-skip", "cancel")
        return PreloadWindowTracker(
            requestManager = manager,
            maxPreload = 4,
            dataSize = items.size,
            dataGetter = items::get,
            preloadSizeProvider = { _, _ -> GlideSize(64, 64) },
            requestBuilderTransform = { item, builder ->
                when (item) {
                    "err-case" ->
                        builder
                            .load(PreloadModel("failing-primary", shouldFail = true))
                            .error(manager.load(PreloadModel("recovered-error")).override(32, 32))
                    "ok-case" ->
                        builder
                            .load(PreloadModel("ok-primary"))
                            .error(manager.load(PreloadModel("unused-error")))
                    "null-fb" ->
                        builder.load(null).centerCrop().fallback(PreloadModel("null-fallback"))
                    "null-skip" -> builder
                    "cancel" ->
                        builder
                            .load(PreloadModel("gated-full", gate = cancelFullGate))
                            .thumbnail(PreloadModel("gated-thumb", gate = cancelThumbGate))
                    else -> builder
                }
            },
        )
    }

    private suspend fun assertErrorAndFallbackBranchesCached(
        core: GlideCore,
        manager: GlideRequestManager,
        tracker: PreloadWindowTracker<String>,
        fetchTracker: PreloadFetchTracker,
    ) {
        assertLoadedFromMemoryCache(
            core,
            manager.load(PreloadModel("recovered-error")).override(32, 32),
            expectedWidth = 32,
        )
        assertLoadedFromMemoryCache(
            core,
            manager.load(PreloadModel("ok-primary")).override(64, 64),
            expectedWidth = 64,
        )
        assertTrue(fetchTracker.fetchesFor("unused-error").isEmpty())
        assertLoadedFromMemoryCache(
            core,
            manager.load(PreloadModel("null-fallback")).override(64, 64).centerCrop(),
            expectedWidth = 64,
        )
        assertFalse(tracker.activePreloadKeys.any { it.itemKey == "null-skip" })
    }

    private class ThumbnailTestGates {
        val low = CompletableDeferred<Unit>()
        val high = CompletableDeferred<Unit>()
        val full = CompletableDeferred<Unit>()
        val fastFull = CompletableDeferred<Unit>()
        val slowThumb = CompletableDeferred<Unit>()

        fun completeAll() {
            low.complete(Unit)
            high.complete(Unit)
            full.complete(Unit)
            fastFull.complete(Unit)
            slowThumb.complete(Unit)
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class PreloadWindowTrackerCoordinatedCleanupTest {
    @Test
    fun thumbnailSucceedsBeforePrimaryFails_releasesThumbnailFromActiveResources() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mainFrameScope = CoroutineScope(dispatcher + SupervisorJob())
        val core = createPreloadTestGlideCore(dispatcher, mainFrameScope)
        val gates = PrimaryFailureGates()
        try {
            val manager = GlideRequestManager(core)
            val tracker = createPrimaryAndMultiplierFailureTracker(manager, gates)
            tracker.onVisibleRangeChanged(0, 0)
            testScheduler.runCurrent()

            val thumbKey =
                buildPreloadEngineKey(manager.load(gates.thumbModel).override(32, 32), 32, 32)
            val multThumbKey =
                buildPreloadEngineKey(
                    manager.load(gates.multModel).override(64, 64).sizeMultiplier(0.25f),
                    64,
                    64,
                )

            gates.thumb.complete(Unit)
            gates.mult.complete(Unit)
            advanceUntilIdle()
            assertNotNull(core.engine.activeResources.get(thumbKey))
            assertNull(core.engine.activeResources.get(multThumbKey))

            gates.full.complete(Unit)
            advanceUntilIdle()
            assertNull(core.engine.activeResources.get(thumbKey))
            assertEquals(2, tracker.activePreloadCount)
            assertLoadedFromMemoryCache(
                core,
                manager.load(gates.thumbModel).override(32, 32),
                expectedWidth = 32,
            )

            core.trimMemory(MemoryPressure.BACKGROUND)
            assertNull(core.engine.tryLoadFromMemory(thumbKey))
            assertNull(core.engine.tryLoadFromMemory(multThumbKey))
            tracker.clear()
        } finally {
            gates.completeAll()
            mainFrameScope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun errorBranchWithThumbnails_waitsForErrorThenReleasesBothWhenErrorFails() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mainFrameScope = CoroutineScope(dispatcher + SupervisorJob())
        val fetchTracker = PreloadFetchTracker()
        val core = createPreloadTestGlideCore(dispatcher, mainFrameScope, fetchTracker)
        val gates = ErrorBranchFailureGates()
        try {
            val manager = GlideRequestManager(core)
            val tracker = createErrorBranchFailureTracker(manager, gates)
            tracker.onVisibleRangeChanged(0, 0)
            testScheduler.runCurrent()

            gates.thumb.complete(Unit)
            advanceUntilIdle()
            gates.full.complete(Unit)
            testScheduler.runCurrent()
            assertTrue(fetchTracker.fetchesFor("err-branch-fail").isNotEmpty())

            gates.errThumb.complete(Unit)
            advanceUntilIdle()
            val thumbKey =
                buildPreloadEngineKey(manager.load(gates.thumbModel).override(32, 32), 32, 32)
            val errThumbKey =
                buildPreloadEngineKey(manager.load(gates.errThumbModel).override(24, 24), 24, 24)
            assertNotNull(core.engine.activeResources.get(thumbKey))
            assertNotNull(core.engine.activeResources.get(errThumbKey))

            gates.err.complete(Unit)
            advanceUntilIdle()
            assertNull(core.engine.activeResources.get(thumbKey))
            assertNull(core.engine.activeResources.get(errThumbKey))
            core.clearMemory()
            assertNull(core.engine.tryLoadFromMemory(thumbKey))
            assertNull(core.engine.tryLoadFromMemory(errThumbKey))
            tracker.clear()
        } finally {
            gates.completeAll()
            mainFrameScope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun chainedThumbnailsFallbackAndEarlyPrimaryFail_releaseActiveThumbnailsOnTerminalFail() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val mainFrameScope = CoroutineScope(dispatcher + SupervisorJob())
            val core = createPreloadTestGlideCore(dispatcher, mainFrameScope)
            val gates = ChainedAndFallbackFailureGates()
            try {
                val manager = GlideRequestManager(core)
                val tracker = createChainedAndFallbackFailureTracker(manager, gates)
                tracker.onVisibleRangeChanged(0, 0)
                testScheduler.runCurrent()

                gates.chainLow.complete(Unit)
                gates.chainHigh.complete(Unit)
                gates.fbThumb.complete(Unit)
                advanceUntilIdle()

                val chainLowKey =
                    buildPreloadEngineKey(
                        manager.load(gates.chainLowModel).override(16, 16),
                        16,
                        16,
                    )
                val fbThumbKey =
                    buildPreloadEngineKey(manager.load(gates.fbThumbModel).override(20, 20), 20, 20)
                assertNotNull(core.engine.activeResources.get(chainLowKey))
                assertNotNull(core.engine.activeResources.get(fbThumbKey))

                gates.chainFull.complete(Unit)
                gates.fb.complete(Unit)
                gates.earlyFull.complete(Unit)
                advanceUntilIdle()
                gates.lateThumb.complete(Unit)
                advanceUntilIdle()

                val lateThumbKey =
                    buildPreloadEngineKey(
                        manager.load(gates.lateThumbModel).override(28, 28),
                        28,
                        28,
                    )
                assertNull(core.engine.activeResources.get(chainLowKey))
                assertNull(core.engine.activeResources.get(fbThumbKey))
                assertNull(core.engine.activeResources.get(lateThumbKey))
                core.clearMemory()
                assertNull(core.engine.tryLoadFromMemory(chainLowKey))
                assertNull(core.engine.tryLoadFromMemory(fbThumbKey))
                tracker.clear()
            } finally {
                gates.completeAll()
                mainFrameScope.coroutineContext[Job]?.cancel()
                core.shutdown()
            }
        }

    @Test
    fun glideCoreShutdown_cancelsCoordinatedLoadScopeAndClearsActiveResources() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mainFrameScope = CoroutineScope(dispatcher + SupervisorJob())
        val fetchTracker = PreloadFetchTracker()
        val diskCache = SuspendingProbeDiskCache()
        val core = createPreloadTestGlideCore(dispatcher, mainFrameScope, fetchTracker, diskCache)
        val thumbGate = CompletableDeferred<Unit>()
        val fullGate = CompletableDeferred<Unit>()
        try {
            val manager = GlideRequestManager(core)
            val thumbModel = PreloadModel("shutdown-thumb-ok", gate = thumbGate)
            val tracker = createShutdownProbeTracker(manager, thumbModel, fullGate)
            tracker.onVisibleRangeChanged(0, 0)
            testScheduler.runCurrent()

            thumbGate.complete(Unit)
            advanceUntilIdle()
            val thumbKey = buildPreloadEngineKey(manager.load(thumbModel).override(32, 32), 32, 32)
            assertNotNull(core.engine.activeResources.get(thumbKey))
            assertTrue(
                diskCache.capturedJobs.isNotEmpty() && diskCache.capturedJobs.all { it.isActive }
            )

            core.shutdown()
            testScheduler.runCurrent()

            assertTrue(diskCache.capturedJobs.all { it.isCancelled })
            assertTrue("shutdown-full-gated" in fetchTracker.cancelledModels)
            assertEquals(0, core.engine.activeJobCount)
            assertNull(core.engine.activeResources.get(thumbKey))

            val fetchCountBefore = fetchTracker.fetches.size
            tracker.onVisibleRangeChanged(0, 0)
            advanceUntilIdle()
            assertEquals(fetchCountBefore, fetchTracker.fetches.size)
            tracker.clear()
        } finally {
            thumbGate.complete(Unit)
            fullGate.complete(Unit)
            mainFrameScope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun clearingCoordinatedPreloadOnWindowExit_preservesSharedEngineJobForCoSubscriber() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mainFrameScope = CoroutineScope(dispatcher + SupervisorJob())
        val fetchTracker = PreloadFetchTracker()
        val core = createPreloadTestGlideCore(dispatcher, mainFrameScope, fetchTracker)
        val fullGate = CompletableDeferred<Unit>()
        val thumbGate = CompletableDeferred<Unit>()
        try {
            val manager = GlideRequestManager(core)
            val sharedFullModel = PreloadModel("shared-full", gate = fullGate)
            val tracker = createCoSubscriberTracker(manager, sharedFullModel, thumbGate)
            tracker.onVisibleRangeChanged(0, 0)
            testScheduler.runCurrent()

            val uiDeferred = async {
                core.execute(manager.load(sharedFullModel).override(64, 64).buildImageRequest())
            }
            testScheduler.runCurrent()
            assertEquals(1, fetchTracker.fetchesFor("shared-full").size)

            tracker.onVisibleRangeChanged(3, 3)
            testScheduler.runCurrent()
            assertTrue("shared-thumb" in fetchTracker.cancelledModels)
            assertFalse("shared-full" in fetchTracker.cancelledModels)

            fullGate.complete(Unit)
            advanceUntilIdle()
            val success = assertIs<GlideResult.Success<PlatformImage>>(uiDeferred.await())
            success.release()
            tracker.clear()
        } finally {
            fullGate.complete(Unit)
            thumbGate.complete(Unit)
            mainFrameScope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    private fun createPrimaryAndMultiplierFailureTracker(
        manager: GlideRequestManager,
        gates: PrimaryFailureGates,
    ): PreloadWindowTracker<String> {
        val items = listOf("anchor", "thumb-fail", "mult-fail")
        return PreloadWindowTracker(
            requestManager = manager,
            maxPreload = 2,
            dataSize = items.size,
            dataGetter = items::get,
            preloadSizeProvider = { _, _ -> GlideSize(64, 64) },
            requestBuilderTransform = { item, builder ->
                when (item) {
                    "thumb-fail" ->
                        builder
                            .load(
                                PreloadModel("primary-fail", shouldFail = true, gate = gates.full)
                            )
                            .thumbnail(manager.load(gates.thumbModel).override(32, 32))
                    "mult-fail" -> builder.load(gates.multModel).thumbnail(0.25f)
                    else -> builder
                }
            },
        )
    }

    private fun createErrorBranchFailureTracker(
        manager: GlideRequestManager,
        gates: ErrorBranchFailureGates,
    ): PreloadWindowTracker<String> {
        val items = listOf("anchor", "err-fail")
        return PreloadWindowTracker(
            requestManager = manager,
            maxPreload = 1,
            dataSize = items.size,
            dataGetter = items::get,
            preloadSizeProvider = { _, _ -> GlideSize(64, 64) },
            requestBuilderTransform = { item, builder ->
                if (item == "err-fail") {
                    builder
                        .load(PreloadModel("err-case-full", shouldFail = true, gate = gates.full))
                        .thumbnail(manager.load(gates.thumbModel).override(32, 32))
                        .error(
                            manager
                                .load(
                                    PreloadModel(
                                        "err-branch-fail",
                                        shouldFail = true,
                                        gate = gates.err,
                                    )
                                )
                                .override(48, 48)
                                .thumbnail(manager.load(gates.errThumbModel).override(24, 24))
                        )
                } else {
                    builder
                }
            },
        )
    }

    private fun createChainedAndFallbackFailureTracker(
        manager: GlideRequestManager,
        gates: ChainedAndFallbackFailureGates,
    ): PreloadWindowTracker<String> {
        val items = listOf("anchor", "chained-fail", "null-fb-fail", "early-fail")
        return PreloadWindowTracker(
            requestManager = manager,
            maxPreload = 3,
            dataSize = items.size,
            dataGetter = items::get,
            preloadSizeProvider = { _, _ -> GlideSize(64, 64) },
            requestBuilderTransform = { item, builder ->
                when (item) {
                    "chained-fail" ->
                        builder
                            .load(
                                PreloadModel(
                                    "chain-full-fail",
                                    shouldFail = true,
                                    gate = gates.chainFull,
                                )
                            )
                            .thumbnail(
                                listOf(
                                    manager
                                        .load(
                                            PreloadModel(
                                                "chain-high-fail",
                                                shouldFail = true,
                                                gate = gates.chainHigh,
                                            )
                                        )
                                        .override(32, 32),
                                    manager.load(gates.chainLowModel).override(16, 16),
                                )
                            )
                    "null-fb-fail" ->
                        builder
                            .load(null)
                            .fallback(
                                manager
                                    .load(
                                        PreloadModel("fb-fail", shouldFail = true, gate = gates.fb)
                                    )
                                    .thumbnail(manager.load(gates.fbThumbModel).override(20, 20))
                            )
                    "early-fail" ->
                        builder
                            .load(
                                PreloadModel(
                                    "early-fail-full",
                                    shouldFail = true,
                                    gate = gates.earlyFull,
                                )
                            )
                            .thumbnail(manager.load(gates.lateThumbModel).override(28, 28))
                    else -> builder
                }
            },
        )
    }

    private fun createShutdownProbeTracker(
        manager: GlideRequestManager,
        thumbModel: PreloadModel,
        fullGate: CompletableDeferred<Unit>,
    ): PreloadWindowTracker<String> {
        val items = listOf("anchor", "gated", "disk-suspended")
        return PreloadWindowTracker(
            requestManager = manager,
            maxPreload = 2,
            dataSize = items.size,
            dataGetter = items::get,
            preloadSizeProvider = { _, _ -> GlideSize(64, 64) },
            requestBuilderTransform = { item, builder ->
                when (item) {
                    "gated" ->
                        builder
                            .load(PreloadModel("shutdown-full-gated", gate = fullGate))
                            .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                            .thumbnail(
                                manager
                                    .load(thumbModel)
                                    .override(32, 32)
                                    .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                            )
                    "disk-suspended" ->
                        builder
                            .load(PreloadModel("shutdown-disk-suspended"))
                            .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                            .thumbnail(
                                manager
                                    .load(PreloadModel("disk-thumb-suspended"))
                                    .override(32, 32)
                                    .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                            )
                    else -> builder
                }
            },
        )
    }

    private fun createCoSubscriberTracker(
        manager: GlideRequestManager,
        sharedFullModel: PreloadModel,
        thumbGate: CompletableDeferred<Unit>,
    ): PreloadWindowTracker<String> {
        val items = listOf("anchor", "shared", "other-1", "other-2", "other-3")
        return PreloadWindowTracker(
            requestManager = manager,
            maxPreload = 1,
            dataSize = items.size,
            dataGetter = items::get,
            preloadSizeProvider = { _, _ -> GlideSize(64, 64) },
            requestBuilderTransform = { item, builder ->
                if (item == "shared") {
                    builder
                        .load(sharedFullModel)
                        .thumbnail(
                            manager
                                .load(PreloadModel("shared-thumb", gate = thumbGate))
                                .override(32, 32)
                        )
                } else {
                    builder
                }
            },
        )
    }

    private class PrimaryFailureGates {
        val thumb = CompletableDeferred<Unit>()
        val full = CompletableDeferred<Unit>()
        val mult = CompletableDeferred<Unit>()
        val thumbModel = PreloadModel("thumb-first-ok", gate = thumb)
        val multModel = PreloadModel("mult-primary-fail", failAtWidths = setOf(64), gate = mult)

        fun completeAll() {
            thumb.complete(Unit)
            full.complete(Unit)
            mult.complete(Unit)
        }
    }

    private class ErrorBranchFailureGates {
        val thumb = CompletableDeferred<Unit>()
        val full = CompletableDeferred<Unit>()
        val err = CompletableDeferred<Unit>()
        val errThumb = CompletableDeferred<Unit>()
        val thumbModel = PreloadModel("err-case-thumb", gate = thumb)
        val errThumbModel = PreloadModel("err-branch-thumb", gate = errThumb)

        fun completeAll() {
            thumb.complete(Unit)
            full.complete(Unit)
            err.complete(Unit)
            errThumb.complete(Unit)
        }
    }

    private class ChainedAndFallbackFailureGates {
        val chainLow = CompletableDeferred<Unit>()
        val chainHigh = CompletableDeferred<Unit>()
        val chainFull = CompletableDeferred<Unit>()
        val fbThumb = CompletableDeferred<Unit>()
        val fb = CompletableDeferred<Unit>()
        val lateThumb = CompletableDeferred<Unit>()
        val earlyFull = CompletableDeferred<Unit>()
        val chainLowModel = PreloadModel("chain-low-ok", gate = chainLow)
        val fbThumbModel = PreloadModel("fb-thumb-ok", gate = fbThumb)
        val lateThumbModel = PreloadModel("late-thumb-ok", gate = lateThumb)

        fun completeAll() {
            chainLow.complete(Unit)
            chainHigh.complete(Unit)
            chainFull.complete(Unit)
            fbThumb.complete(Unit)
            fb.complete(Unit)
            lateThumb.complete(Unit)
            earlyFull.complete(Unit)
        }
    }
}

private suspend fun assertLoadedFromMemoryCache(
    core: GlideCore,
    builder: GlideRequestBuilder,
    expectedWidth: Int? = null,
) {
    val result = core.execute(builder.buildImageRequest())
    val success = assertIs<GlideResult.Success<PlatformImage>>(result, "Unexpected result: $result")
    assertEquals(CoreDataSource.MEMORY_CACHE, success.dataSource)
    if (expectedWidth != null) {
        assertEquals(expectedWidth, success.value.width)
    }
    success.release()
}

private fun buildPreloadEngineKey(
    builder: GlideRequestBuilder,
    width: Int,
    height: Int,
): CoreEngineKey {
    val config =
        if (builder.config === RequestConfig.DEFAULT) {
            builder.glideCore.defaultRequestConfig
        } else {
            builder.config
        }
    val effectiveWidth =
        if (width == CoreTarget.SIZE_ORIGINAL) width
        else (config.sizeMultiplier * width).roundToInt()
    val effectiveHeight =
        if (height == CoreTarget.SIZE_ORIGINAL) height
        else (config.sizeMultiplier * height).roundToInt()
    return CoreEngineKey(
        model = checkNotNull(builder.model),
        signature = config.signature,
        width = effectiveWidth,
        height = effectiveHeight,
        resourceClass = Any::class,
        transcodeClass = PlatformImage::class,
        transformations = config.transformations,
        options = config.options,
    )
}

private data class PreloadModel(
    val id: String,
    val shouldFail: Boolean = false,
    val gate: CompletableDeferred<Unit>? = null,
    val failAtWidths: Set<Int> = emptySet(),
)

private data class PreloadRecordedFetch(
    val modelId: String,
    val width: Int,
    val height: Int,
    val priority: CorePriority,
    val options: CoreOptions,
)

private class PreloadFetchTracker {
    val fetches = mutableListOf<PreloadRecordedFetch>()
    val cancelledModels = mutableListOf<String>()

    fun fetchesFor(modelId: String): List<PreloadRecordedFetch> =
        fetches.filter { it.modelId == modelId }
}

private data class PreloadTestPlatformImage(
    override val width: Int = 64,
    override val height: Int = 64,
    override val byteSize: Int = width * height * 4,
) : PlatformImage

private class PreloadFakeFetcher(
    private val model: PreloadModel,
    private val width: Int,
    private val height: Int,
    private val options: CoreOptions,
    private val fetchTracker: PreloadFetchTracker,
) : CoreDataFetcher<PreloadModel> {
    override val dataClass: KClass<PreloadModel> = PreloadModel::class
    override val dataSource: CoreDataSource = CoreDataSource.LOCAL
    private var isCancelled: Boolean = false

    override fun loadData(
        priority: CorePriority,
        callback: CoreDataFetcher.DataCallback<in PreloadModel>,
    ) {
        fetchTracker.fetches.add(
            PreloadRecordedFetch(
                modelId = model.id,
                width = width,
                height = height,
                priority = priority,
                options = options,
            )
        )
        val deliver: () -> Unit = {
            if (!isCancelled) {
                if (model.shouldFail || width in model.failAtWidths) {
                    callback.onLoadFailed(IllegalStateException("Failed ${model.id}"))
                } else {
                    callback.onDataReady(model)
                }
            }
        }
        val gate = model.gate
        if (gate == null) {
            deliver()
        } else {
            gate.invokeOnCompletion { deliver() }
        }
    }

    override fun cleanup() = Unit

    override fun cancel() {
        isCancelled = true
        fetchTracker.cancelledModels.add(model.id)
    }
}

private class SuspendingProbeDiskCache : CoreDiskCache {
    private val lock = ReentrantLock()
    private val jobs = mutableListOf<Job>()

    val capturedJobs: List<Job>
        get() = lock.withLock { jobs.toList() }

    override suspend fun get(key: CoreKey): CoreDiskCache.Snapshot? {
        val job = currentCoroutineContext()[Job]
        if (job != null) {
            lock.withLock { jobs.add(job) }
        }
        awaitCancellation()
    }

    override suspend fun put(key: CoreKey, writer: suspend (BufferedSink) -> Boolean) = Unit

    override suspend fun delete(key: CoreKey) = Unit

    override suspend fun clear() = Unit
}

private fun createPreloadTestGlideCore(
    dispatcher: TestDispatcher,
    mainFrameScope: CoroutineScope,
    fetchTracker: PreloadFetchTracker = PreloadFetchTracker(),
    diskCache: CoreDiskCache? = null,
): GlideCore =
    GlideCore.builder()
        .apply {
            if (diskCache != null) {
                diskCache(diskCache)
            }
        }
        .dispatchers(
            GlideDispatchers(
                diskDispatcher = dispatcher,
                sourceDispatcher = dispatcher,
                sourceUnlimitedDispatcher = dispatcher,
                animationDispatcher = dispatcher,
            )
        )
        .mainFrameScheduler { action -> mainFrameScope.launch { action() } }
        .components {
            (typeHierarchy as? MutableTypeHierarchy)?.registerSubtype(
                PreloadTestPlatformImage::class,
                PlatformImage::class,
            )
            append(
                PreloadModel::class,
                PreloadModel::class,
                object : CoreModelLoaderFactory<PreloadModel, PreloadModel> {
                    override fun build(
                        multiFactory: CoreMultiModelLoaderFactory
                    ): CoreModelLoader<PreloadModel, PreloadModel> =
                        object : CoreModelLoader<PreloadModel, PreloadModel> {
                            override fun handles(model: PreloadModel): Boolean = true

                            override fun buildLoadData(
                                model: PreloadModel,
                                width: Int,
                                height: Int,
                                options: CoreOptions,
                            ): CoreModelLoader.LoadData<PreloadModel> =
                                CoreModelLoader.LoadData(
                                    sourceKey = CoreObjectKey(model.id),
                                    fetcher =
                                        PreloadFakeFetcher(
                                            model = model,
                                            width = width,
                                            height = height,
                                            options = options,
                                            fetchTracker = fetchTracker,
                                        ),
                                )
                        }

                    override fun teardown() = Unit
                },
            )
            append(PreloadModel::class, PreloadModelEncoder)
            append(
                PreloadModel::class,
                PreloadTestPlatformImage::class,
                object : CoreResourceDecoder<PreloadModel, PreloadTestPlatformImage> {
                    override fun handles(source: PreloadModel, options: CoreOptions): Boolean = true

                    override fun decode(
                        source: PreloadModel,
                        width: Int,
                        height: Int,
                        options: CoreOptions,
                    ): CoreResource<PreloadTestPlatformImage> {
                        val image = PreloadTestPlatformImage(width, height)
                        return object : CoreResource<PreloadTestPlatformImage> {
                            override val resourceClass: KClass<PreloadTestPlatformImage> =
                                PreloadTestPlatformImage::class
                            override val size: Int = image.byteSize

                            override fun get(): PreloadTestPlatformImage = image

                            override fun recycle() = Unit
                        }
                    }
                },
            )
        }
        .build()

private object PreloadModelEncoder : CoreEncoder<PreloadModel> {
    override fun encode(data: PreloadModel, sink: BufferedSink, options: CoreOptions): Boolean {
        sink.writeUtf8(data.id)
        return true
    }
}
