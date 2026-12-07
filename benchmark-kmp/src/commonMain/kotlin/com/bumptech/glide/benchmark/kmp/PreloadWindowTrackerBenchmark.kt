package com.bumptech.glide.benchmark.kmp

import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.GlideSize
import com.bumptech.glide.compose.PreloadWindowTracker
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.engine.CoreEngineKey
import com.bumptech.glide.core.load.engine.CoreEngineResource
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.signature.CoreEmptySignature
import kotlin.reflect.KClass
import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.BenchmarkMode
import kotlinx.benchmark.BenchmarkTimeUnit
import kotlinx.benchmark.Blackhole
import kotlinx.benchmark.Mode
import kotlinx.benchmark.OutputTimeUnit
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import kotlinx.benchmark.TearDown
import kotlinx.coroutines.Dispatchers

/**
 * Benchmarks [PreloadWindowTracker]'s 1,000-item sliding-window lookahead computation, overlap
 * preservation, and dynamic dataset mutation reconciliation backed by [GlideCore] memory-cached
 * preload hits.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(BenchmarkTimeUnit.NANOSECONDS)
open class PreloadWindowTrackerBenchmark {
    private lateinit var memoryCache: LruCoreMemoryCache
    private lateinit var glideCore: GlideCore
    private lateinit var requestManager: GlideRequestManager
    private lateinit var pendingFrameActions: ArrayDeque<() -> Unit>

    private lateinit var scrollItems: List<String>
    private lateinit var scrollTracker: PreloadWindowTracker<String>
    private var scrollCursor = 0
    private var scrollingForward = true

    private lateinit var mutationItems: MutableList<String>
    private lateinit var mutationTracker: PreloadWindowTracker<String>
    private var mutationToggle = false

    @Setup
    open fun setUp() {
        val preloadSize = GlideSize(PRELOAD_WIDTH, PRELOAD_HEIGHT)
        pendingFrameActions = ArrayDeque(PENDING_QUEUE_CAPACITY)
        val cacheBytes = (ITEM_COUNT.toLong() + MUTATION_RESERVE_COUNT) * IMAGE_BYTE_SIZE * 2L
        memoryCache = LruCoreMemoryCache(cacheBytes)
        val unconfinedDispatchers =
            GlideDispatchers(
                diskDispatcher = Dispatchers.Unconfined,
                sourceDispatcher = Dispatchers.Unconfined,
                sourceUnlimitedDispatcher = Dispatchers.Unconfined,
                animationDispatcher = Dispatchers.Unconfined,
            )
        glideCore =
            GlideCore.builder()
                .dispatchers(unconfinedDispatchers)
                .memoryCache(memoryCache)
                .mainFrameScheduler { action -> pendingFrameActions.addLast(action) }
                .build()
        requestManager = GlideRequestManager(glideCore)

        scrollItems = List(ITEM_COUNT) { index -> "$SCROLL_MODEL_PREFIX$index" }
        mutationItems = MutableList(ITEM_COUNT) { index -> "$MUTATION_MODEL_PREFIX$index" }

        seedModelsIntoMemoryCache(scrollItems, preloadSize)
        seedModelsIntoMemoryCache(mutationItems, preloadSize)
        seedModelsIntoMemoryCache(listOf(MUTATION_ALT_MODEL), preloadSize)

        scrollTracker =
            PreloadWindowTracker(
                requestManager = requestManager,
                maxPreload = MAX_PRELOAD,
                dataSize = scrollItems.size,
                dataGetter = scrollItems::get,
                preloadSizeProvider = { _, _ -> preloadSize },
                keyProvider = { item, _ -> item },
                requestBuilderTransform = { item, builder -> builder.load(item) },
            )
        scrollCursor = 0
        scrollingForward = true
        scrollTracker.onVisibleDataRangeChanged(0, VISIBLE_WINDOW_SIZE - 1)
        drainPendingFrameActions()

        mutationTracker =
            PreloadWindowTracker(
                requestManager = requestManager,
                maxPreload = MAX_PRELOAD,
                dataSize = mutationItems.size,
                dataGetter = mutationItems::get,
                preloadSizeProvider = { _, _ -> preloadSize },
                keyProvider = { item, _ -> item },
                requestBuilderTransform = { item, builder -> builder.load(item) },
            )
        mutationToggle = false
        mutationTracker.onVisibleDataRangeChanged(0, VISIBLE_WINDOW_SIZE - 1)
        drainPendingFrameActions()
    }

    @TearDown
    open fun tearDown() {
        scrollTracker.clear()
        mutationTracker.clear()
        pendingFrameActions.clear()
        glideCore.clearMemory()
        glideCore.shutdown()
    }

    @Benchmark
    open fun slidingWindowScrollStep1000Items(bh: Blackhole) {
        val current = scrollCursor
        if (scrollingForward) {
            if (current + VISIBLE_WINDOW_SIZE >= ITEM_COUNT) {
                scrollingForward = false
                scrollCursor = current - 1
            } else {
                scrollCursor = current + 1
            }
        } else {
            if (current <= 0) {
                scrollingForward = true
                scrollCursor = 1
            } else {
                scrollCursor = current - 1
            }
        }
        val firstVisible = scrollCursor
        scrollTracker.onVisibleDataRangeChanged(
            firstVisible,
            firstVisible + VISIBLE_WINDOW_SIZE - 1,
        )
        drainPendingFrameActions()
        bh.consume(scrollTracker.activePreloadCount)
    }

    @Benchmark
    open fun dataSetMutationReconcile1000Items(bh: Blackhole) {
        mutationToggle = !mutationToggle
        mutationItems[MUTATION_TARGET_INDEX] =
            if (mutationToggle) MUTATION_ALT_MODEL else MUTATION_RESTORED_MODEL
        mutationTracker.onDataSetChanged(
            dataSize = mutationItems.size,
            dataGetter = mutationItems::get,
        )
        drainPendingFrameActions()
        bh.consume(mutationTracker.activePreloadCount)
    }

    internal fun activeScrollPreloadCount(): Int = scrollTracker.activePreloadCount

    internal fun activeMutationPreloadCount(): Int = mutationTracker.activePreloadCount

    private fun seedModelsIntoMemoryCache(models: List<String>, preloadSize: GlideSize) {
        val options = CoreOptions()
        val transformations = emptyMap<KClass<*>, CoreTransformation<*>>()
        for (model in models) {
            val key =
                CoreEngineKey(
                    model = model,
                    signature = CoreEmptySignature,
                    width = preloadSize.width,
                    height = preloadSize.height,
                    resourceClass = Any::class,
                    transcodeClass = PlatformImage::class,
                    transformations = transformations,
                    options = options,
                )
            val image = BenchmarkPreloadImage(preloadSize.width, preloadSize.height)
            val engineResource =
                CoreEngineResource(
                    resource = BenchmarkPreloadResource(image),
                    isMemoryCacheable = true,
                    isRecyclable = false,
                    key = key,
                    listener = glideCore.engine,
                )
            memoryCache.put(key, engineResource)
        }
    }

    private fun drainPendingFrameActions() {
        while (pendingFrameActions.isNotEmpty()) {
            pendingFrameActions.removeFirst().invoke()
        }
    }

    private class BenchmarkPreloadImage(
        override val width: Int,
        override val height: Int,
        override val byteSize: Int = IMAGE_BYTE_SIZE,
    ) : PlatformImage

    private class BenchmarkPreloadResource(private val image: BenchmarkPreloadImage) :
        CoreResource<PlatformImage> {
        override val resourceClass: KClass<PlatformImage> = PlatformImage::class
        override val size: Int = image.byteSize

        override fun get(): PlatformImage = image

        override fun recycle() = Unit
    }

    private companion object {
        const val ITEM_COUNT = 1000
        const val VISIBLE_WINDOW_SIZE = 8
        const val MAX_PRELOAD = 10
        const val PRELOAD_WIDTH = 128
        const val PRELOAD_HEIGHT = 128
        const val IMAGE_BYTE_SIZE = PRELOAD_WIDTH * PRELOAD_HEIGHT * 4
        const val PENDING_QUEUE_CAPACITY = 32
        const val MUTATION_RESERVE_COUNT = 16
        const val MUTATION_TARGET_INDEX = VISIBLE_WINDOW_SIZE + MAX_PRELOAD - 1
        const val SCROLL_MODEL_PREFIX = "https://example.com/preload/scroll-"
        const val MUTATION_MODEL_PREFIX = "https://example.com/preload/mut-"
        const val MUTATION_RESTORED_MODEL = "$MUTATION_MODEL_PREFIX$MUTATION_TARGET_INDEX"
        const val MUTATION_ALT_MODEL = "https://example.com/preload/mut-swapped"
    }
}
