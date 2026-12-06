package com.bumptech.glide.compose

import androidx.compose.ui.geometry.Size
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.registry.MutableTypeHierarchy
import com.bumptech.glide.core.request.CoreRequest
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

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
                val dynamicItems = mutableListOf(FakeModel("p0"), FakeModel("p1"), FakeModel("p2"))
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
                assertEquals(FakeModel("p0"), item0)
                assertEquals(size, request0.overrideSize())
                preloadData.notifyAccessed(0)
                advanceUntilIdle()

                assertLoadedFromMemoryCache(core, preloadData.buildEntry(1).second)

                // Mutate dataset dynamically by inserting "p-new" at index 2 and advancing to 1.
                dynamicItems.add(2, FakeModel("p-new"))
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
        items: List<FakeModel>,
        size: GlideSize,
        tracker: PreloadWindowTracker<FakeModel>,
    ): PreloadDataImpl<FakeModel> =
        PreloadDataImpl(
            size = items.size,
            dataGetter = items::get,
            requestManager = manager,
            preloadSize = size,
            fixedVisibleItemCount = 1,
            tracker = tracker,
            requestBuilderTransform = { item, builder -> builder.load(item) },
        )

    private suspend fun assertLoadedFromMemoryCache(core: GlideCore, builder: GlideRequestBuilder) {
        val result = core.execute(builder.buildImageRequest())
        val success = assertIs<GlideResult.Success<PlatformImage>>(result)
        assertEquals(CoreDataSource.MEMORY_CACHE, success.dataSource)
        success.release()
    }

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

    private data class FakeModel(val id: String)

    private data class FakePlatformImage(
        override val width: Int = 64,
        override val height: Int = 64,
        override val byteSize: Int = width * height * 4,
    ) : PlatformImage

    private fun createPreloadTestGlideCore(
        dispatcher: TestDispatcher,
        mainFrameScope: CoroutineScope,
    ): GlideCore =
        GlideCore.builder()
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
                    FakePlatformImage::class,
                    PlatformImage::class,
                )
                append(
                    FakeModel::class,
                    FakeModel::class,
                    object : CoreModelLoaderFactory<FakeModel, FakeModel> {
                        override fun build(
                            multiFactory: CoreMultiModelLoaderFactory
                        ): CoreModelLoader<FakeModel, FakeModel> =
                            object : CoreModelLoader<FakeModel, FakeModel> {
                                override fun handles(model: FakeModel): Boolean = true

                                override fun buildLoadData(
                                    model: FakeModel,
                                    width: Int,
                                    height: Int,
                                    options: CoreOptions,
                                ): CoreModelLoader.LoadData<FakeModel> =
                                    CoreModelLoader.LoadData(
                                        sourceKey = CoreObjectKey(model.id),
                                        fetcher =
                                            object : CoreDataFetcher<FakeModel> {
                                                override val dataClass: KClass<FakeModel> =
                                                    FakeModel::class
                                                override val dataSource: CoreDataSource =
                                                    CoreDataSource.LOCAL

                                                override fun loadData(
                                                    priority: CorePriority,
                                                    callback:
                                                        CoreDataFetcher.DataCallback<in FakeModel>,
                                                ) {
                                                    callback.onDataReady(model)
                                                }

                                                override fun cleanup() = Unit

                                                override fun cancel() = Unit
                                            },
                                    )
                            }

                        override fun teardown() = Unit
                    },
                )
                append(
                    FakeModel::class,
                    FakePlatformImage::class,
                    object : CoreResourceDecoder<FakeModel, FakePlatformImage> {
                        override fun handles(source: FakeModel, options: CoreOptions): Boolean =
                            true

                        override fun decode(
                            source: FakeModel,
                            width: Int,
                            height: Int,
                            options: CoreOptions,
                        ): CoreResource<FakePlatformImage> {
                            val image = FakePlatformImage(width, height)
                            return object : CoreResource<FakePlatformImage> {
                                override val resourceClass: KClass<FakePlatformImage> =
                                    FakePlatformImage::class
                                override val size: Int = image.byteSize

                                override fun get(): FakePlatformImage = image

                                override fun recycle() = Unit
                            }
                        }
                    },
                )
            }
            .build()
}
