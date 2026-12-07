package com.bumptech.glide.benchmark.kmp

import com.bumptech.glide.compose.GlideLifecycleState
import com.bumptech.glide.compose.GlideLifecycleStatus
import com.bumptech.glide.compose.GlidePainter
import com.bumptech.glide.compose.GlidePainterStatus
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.GlideSize
import com.bumptech.glide.compose.ImmediateGlideSize
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.compose.inferredGlideSize
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreEngineKey
import com.bumptech.glide.core.load.engine.CoreEngineResource
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import java.util.concurrent.TimeUnit
import kotlin.reflect.KClass
import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.BenchmarkMode
import kotlinx.benchmark.Blackhole
import kotlinx.benchmark.Mode
import kotlinx.benchmark.OutputTimeUnit
import kotlinx.benchmark.Scope
import kotlinx.benchmark.State
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.openjdk.jmh.annotations.Level
import org.openjdk.jmh.annotations.Setup
import org.openjdk.jmh.annotations.TearDown

/**
 * Benchmarks `:glide-compose`'s Compose constraint inference ([inferredGlideSize] / [GlideSize])
 * and synchronous `MEMORY_CACHE` hit path through [GlidePainter] -> `CoreSingleRequest` ->
 * `CoreEngine` -> [LruCoreMemoryCache].
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
open class GlideComposeMemoryHitBenchmark {
    private val boundedConstraint = ComposeConstraintFixtures.bounded(WIDTH_320, HEIGHT_200)
    private val unboundedWidthConstraint = ComposeConstraintFixtures.unboundedWidth(HEIGHT_200)
    private val unboundedHeightConstraint = ComposeConstraintFixtures.unboundedHeight(WIDTH_320)
    private val unboundedBothConstraint = ComposeConstraintFixtures.unboundedBoth()
    private val zeroWidthConstraint = ComposeConstraintFixtures.zeroWidth(HEIGHT_200)
    private val zeroHeightConstraint = ComposeConstraintFixtures.zeroHeight(WIDTH_320)

    private lateinit var memoryCache: LruCoreMemoryCache
    private lateinit var glideCore: GlideCore
    private lateinit var requestManager: GlideRequestManager
    private lateinit var painterScope: CoroutineScope
    private lateinit var lifecycleState: GlideLifecycleState
    private lateinit var glidePainter: GlidePainter

    @Setup(Level.Trial)
    open fun setUp() {
        memoryCache = LruCoreMemoryCache(CACHE_MAX_BYTES)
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
                .mainFrameScheduler { _ -> }
                .build()
        requestManager = GlideRequestManager(glideCore)
        painterScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED)

        val requestBuilder = requestManager.load(HIT_MODEL).override(HIT_WIDTH, HIT_HEIGHT)
        val engineKey =
            CoreEngineKey(
                model = HIT_MODEL,
                signature = requestBuilder.config.signature,
                width = HIT_WIDTH,
                height = HIT_HEIGHT,
                resourceClass = Any::class,
                transcodeClass = PlatformImage::class,
                transformations = requestBuilder.config.transformations,
                options = requestBuilder.config.options,
            )
        val cachedImage = BenchmarkComposePlatformImage(HIT_WIDTH, HIT_HEIGHT)
        val cachedResource =
            CoreEngineResource(
                resource = BenchmarkComposePlatformResource(cachedImage),
                isMemoryCacheable = true,
                isRecyclable = false,
                key = engineKey,
                listener = glideCore.engine,
            )
        memoryCache.put(engineKey, cachedResource)

        glidePainter =
            GlidePainter(
                requestBuilder = requestBuilder,
                size = ImmediateGlideSize(GlideSize(HIT_WIDTH, HIT_HEIGHT)),
                scope = painterScope,
                lifecycleState = lifecycleState,
            )

        // Prime and verify synchronous MEMORY_CACHE hit before measurement trials start.
        glidePainter.onRemembered()
        check(glidePainter.status == GlidePainterStatus.SUCCEEDED) {
            "Expected GlidePainter SUCCEEDED during setup, got ${glidePainter.status}"
        }
        val state = glidePainter.requestState as? RequestState.Success
        check(state != null && state.dataSource == CoreDataSource.MEMORY_CACHE) {
            "Expected synchronous MEMORY_CACHE hit during setup, got ${glidePainter.requestState}"
        }
        glidePainter.onForgotten()
    }

    @TearDown(Level.Trial)
    open fun tearDown() {
        glidePainter.onForgotten()
        painterScope.cancel()
        glideCore.clearMemory()
        glideCore.shutdown()
    }

    @Benchmark
    open fun inferredGlideSizeConstraintInference(bh: Blackhole) {
        // Evaluate all four bounded/unbounded constraint shapes without branch cycling jitter.
        bh.consume(boundedConstraint.inferredGlideSize())
        bh.consume(unboundedWidthConstraint.inferredGlideSize())
        bh.consume(unboundedHeightConstraint.inferredGlideSize())
        bh.consume(unboundedBothConstraint.inferredGlideSize())
    }

    @Benchmark
    open fun inferredGlideSizeZeroConstraints(bh: Blackhole) {
        bh.consume(zeroWidthConstraint.inferredGlideSize())
        bh.consume(zeroHeightConstraint.inferredGlideSize())
    }

    @Benchmark
    open fun glidePainterMemoryCacheHit(bh: Blackhole) {
        glidePainter.onRemembered()
        bh.consume(glidePainter.requestState)
        bh.consume(glidePainter.currentImage)
        glidePainter.onForgotten()
    }

    internal fun triggerPainterHitForSmokeTest(): RequestState {
        glidePainter.onRemembered()
        val state = glidePainter.requestState
        glidePainter.onForgotten()
        return state
    }

    private class BenchmarkComposePlatformImage(
        override val width: Int,
        override val height: Int,
        override val byteSize: Int = HIT_IMAGE_BYTES,
    ) : PlatformImage

    private class BenchmarkComposePlatformResource(
        private val image: BenchmarkComposePlatformImage
    ) : CoreResource<PlatformImage> {
        override val resourceClass: KClass<PlatformImage> = PlatformImage::class
        override val size: Int = image.byteSize

        override fun get(): PlatformImage = image

        override fun recycle() = Unit
    }

    private companion object {
        const val WIDTH_320 = 320
        const val HEIGHT_200 = 200
        const val HIT_WIDTH = 64
        const val HIT_HEIGHT = 64
        const val HIT_IMAGE_BYTES = HIT_WIDTH * HIT_HEIGHT * 4
        const val CACHE_MAX_BYTES = 4L * 1024L * 1024L
        const val HIT_MODEL = "https://example.com/compose-memory-hit.png"
    }
}
