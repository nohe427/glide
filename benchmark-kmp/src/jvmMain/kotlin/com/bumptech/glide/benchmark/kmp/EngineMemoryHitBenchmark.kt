package com.bumptech.glide.benchmark.kmp

import android.content.Context
import android.graphics.Bitmap
import com.bumptech.glide.BenchmarkGlideContextFactory
import com.bumptech.glide.GlideContext
import com.bumptech.glide.Priority
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.Key
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.Transformation
import com.bumptech.glide.load.engine.BenchmarkEngineSupport
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.Engine
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.load.engine.Resource
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPoolAdapter
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool
import com.bumptech.glide.load.engine.cache.DiskCacheAdapter
import com.bumptech.glide.load.engine.cache.LruResourceCache
import com.bumptech.glide.load.engine.executor.GlideExecutor
import com.bumptech.glide.load.resource.bitmap.BitmapResource
import com.bumptech.glide.request.ResourceCallback
import com.bumptech.glide.signature.ObjectKey
import com.bumptech.glide.util.Executors
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.BenchmarkMode
import kotlinx.benchmark.Blackhole
import kotlinx.benchmark.Mode
import kotlinx.benchmark.OutputTimeUnit
import kotlinx.benchmark.Scope
import kotlinx.benchmark.State
import org.openjdk.jmh.annotations.Level
import org.openjdk.jmh.annotations.Setup
import org.openjdk.jmh.annotations.TearDown

/**
 * Benchmarks Glide's synchronous in-memory hit paths through real [Engine], [ActiveResources],
 * [LruResourceCache], and [GlideContext].
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
open class EngineMemoryHitBenchmark {
    private lateinit var memoryCache: LruResourceCache
    private lateinit var engine: Engine
    private lateinit var glideContext: GlideContext
    private lateinit var directExecutor: Executor
    private lateinit var signature: Key
    private lateinit var emptyTransformations: Map<Class<*>, Transformation<*>>
    private lateinit var options: Options
    private lateinit var activeModel: String
    private lateinit var cacheModel: String
    private lateinit var callback: CaptureCallback
    private var heldActiveResource: Resource<*>? = null

    @Setup(Level.Trial)
    open fun setUp() {
        val context = StubApplicationContext()
        val arrayPool = LruArrayPool()
        val bitmapPool = BitmapPoolAdapter()
        memoryCache = LruResourceCache(16L * 1024L * 1024L)
        engine =
            Engine(
                memoryCache,
                DiskCacheAdapter.Factory(),
                GlideExecutor.newDiskCacheExecutor(),
                GlideExecutor.newSourceExecutor(),
                GlideExecutor.newUnlimitedSourceExecutor(),
                GlideExecutor.newAnimationExecutor(),
                /* isActiveResourceRetentionAllowed= */ true,
            )
        glideContext = BenchmarkGlideContextFactory.create(context, arrayPool, engine)
        directExecutor = Executors.directExecutor()
        signature = ObjectKey("benchmark-signature")
        emptyTransformations = emptyMap()
        options = Options()
        activeModel = "https://example.com/active-hit.png"
        cacheModel = "https://example.com/memory-cache-hit.png"
        callback = CaptureCallback()

        // Seed active-hit entry by loading it once from memoryCache into ActiveResources and
        // retaining the initial hold so acquired stays >= 1 across benchmark iterations.
        val activeEngineKey =
            BenchmarkEngineSupport.buildEngineKey(
                activeModel,
                signature,
                WIDTH,
                HEIGHT,
                Bitmap::class.java,
                Bitmap::class.java,
                emptyTransformations,
                options,
            )
        val activeBitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val activeResource =
            BenchmarkEngineSupport.wrapEngineResource(
                BitmapResource(activeBitmap, bitmapPool),
                /* isMemoryCacheable= */ true,
                /* isRecyclable= */ false,
                activeEngineKey,
                engine,
            )
        memoryCache.put(activeEngineKey, activeResource)
        engine.load(
            glideContext,
            activeModel,
            signature,
            WIDTH,
            HEIGHT,
            Bitmap::class.java,
            Bitmap::class.java,
            Priority.NORMAL,
            DiskCacheStrategy.NONE,
            emptyTransformations,
            /* isTransformationRequired= */ false,
            /* isScaleOnlyOrNoTransform= */ true,
            options,
            /* isMemoryCacheable= */ true,
            /* useUnlimitedSourceExecutorPool= */ false,
            /* useAnimationPool= */ false,
            /* onlyRetrieveFromCache= */ false,
            callback,
            directExecutor,
        )
        heldActiveResource =
            requireNotNull(callback.lastResource) {
                "Failed to prime ActiveResources entry in EngineMemoryHitBenchmark.setUp()"
            }
        callback.lastResource = null
        callback.lastDataSource = null

        // Seed memory-cache-hit entry in LruResourceCache with acquired == 0.
        val cacheEngineKey =
            BenchmarkEngineSupport.buildEngineKey(
                cacheModel,
                signature,
                WIDTH,
                HEIGHT,
                Bitmap::class.java,
                Bitmap::class.java,
                emptyTransformations,
                options,
            )
        val cacheBitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val cacheResource =
            BenchmarkEngineSupport.wrapEngineResource(
                BitmapResource(cacheBitmap, bitmapPool),
                /* isMemoryCacheable= */ true,
                /* isRecyclable= */ false,
                cacheEngineKey,
                engine,
            )
        memoryCache.put(cacheEngineKey, cacheResource)
    }

    @TearDown(Level.Trial)
    open fun tearDown() {
        heldActiveResource?.let { engine.release(it) }
        heldActiveResource = null
        engine.shutdown()
    }

    @Benchmark
    open fun activeResourceHit(bh: Blackhole) {
        callback.lastResource = null
        engine.load(
            glideContext,
            activeModel,
            signature,
            WIDTH,
            HEIGHT,
            Bitmap::class.java,
            Bitmap::class.java,
            Priority.NORMAL,
            DiskCacheStrategy.NONE,
            emptyTransformations,
            /* isTransformationRequired= */ false,
            /* isScaleOnlyOrNoTransform= */ true,
            options,
            /* isMemoryCacheable= */ true,
            /* useUnlimitedSourceExecutorPool= */ false,
            /* useAnimationPool= */ false,
            /* onlyRetrieveFromCache= */ false,
            callback,
            directExecutor,
        )
        val resource = callback.lastResource!!
        bh.consume(resource)
        // Decrements acquired 2 -> 1, keeping the resource inside ActiveResources.
        engine.release(resource)
    }

    @Benchmark
    open fun memoryCacheHit(bh: Blackhole) {
        callback.lastResource = null
        engine.load(
            glideContext,
            cacheModel,
            signature,
            WIDTH,
            HEIGHT,
            Bitmap::class.java,
            Bitmap::class.java,
            Priority.NORMAL,
            DiskCacheStrategy.NONE,
            emptyTransformations,
            /* isTransformationRequired= */ false,
            /* isScaleOnlyOrNoTransform= */ true,
            options,
            /* isMemoryCacheable= */ true,
            /* useUnlimitedSourceExecutorPool= */ false,
            /* useAnimationPool= */ false,
            /* onlyRetrieveFromCache= */ false,
            callback,
            directExecutor,
        )
        val resource = callback.lastResource!!
        bh.consume(resource)
        // Decrements acquired 1 -> 0, returning the EngineResource back into LruResourceCache.
        engine.release(resource)
    }

    internal fun lastDataSource(): DataSource? = callback.lastDataSource

    private class StubApplicationContext : Context() {
        override fun getApplicationContext(): Context = this
    }

    private class CaptureCallback : ResourceCallback {
        @JvmField var lastResource: Resource<*>? = null
        @JvmField var lastDataSource: DataSource? = null

        override fun onResourceReady(
            resource: Resource<*>,
            dataSource: DataSource,
            isLoadedFromAlternateCacheKey: Boolean,
        ) {
            lastResource = resource
            lastDataSource = dataSource
        }

        override fun onLoadFailed(e: GlideException) {
            throw AssertionError("Unexpected load failure in memory hit benchmark", e)
        }

        override fun getLock(): Any = this
    }

    private companion object {
        const val WIDTH = 64
        const val HEIGHT = 64
    }
}
