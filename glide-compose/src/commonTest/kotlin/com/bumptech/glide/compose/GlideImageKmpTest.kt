package com.bumptech.glide.compose

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import com.bumptech.glide.core.registry.MutableTypeHierarchy
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class GlideImageKmpTest {
    @Test
    fun requestBuilder_isImmutableAndStructurallyEqual() {
        val core = GlideCore.builder().build()
        try {
            val manager = GlideRequestManager(core)
            val base = manager.load("https://example.com/a.png")
            val configuredA =
                base
                    .override(120, 80)
                    .centerCrop()
                    .diskCacheStrategy(CoreDiskCacheStrategy.ALL)
                    .priority(CorePriority.HIGH)
                    .signature(CoreObjectKey("v1"))
                    .skipMemoryCache(true)
                    .onlyRetrieveFromCache(false)
                    .sizeMultiplier(0.5f)
                    .clearOnStop(true)
            val configuredB =
                base
                    .override(120, 80)
                    .centerCrop()
                    .diskCacheStrategy(CoreDiskCacheStrategy.ALL)
                    .priority(CorePriority.HIGH)
                    .signature(CoreObjectKey("v1"))
                    .skipMemoryCache(true)
                    .onlyRetrieveFromCache(false)
                    .sizeMultiplier(0.5f)
                    .clearOnStop(true)

            assertEquals(configuredA, configuredB)
            assertEquals(configuredA.hashCode(), configuredB.hashCode())
            assertNotEquals(base, configuredA)
            assertFalse(base.clearOnStop)
            assertTrue(configuredA.clearOnStop)
            assertFalse(configuredA.config.isMemoryCacheable)
            assertEquals(CoreDiskCacheStrategy.ALL, configuredA.config.diskCacheStrategy)
            assertEquals(CorePriority.HIGH, configuredA.config.priority)
            assertEquals(0.5f, configuredA.config.sizeMultiplier)
            assertEquals(
                CoreDownsampleStrategy.CENTER_OUTSIDE,
                configuredA.config.options.get(CoreDownsampleStrategy.OPTION),
            )

            val noTransform = configuredA.dontTransform()
            assertFalse(noTransform.config.isTransformationAllowed)
            assertEquals(
                CoreDownsampleStrategy.NONE,
                noTransform.config.options.get(CoreDownsampleStrategy.OPTION),
            )
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun applyContentScale_mapsCropAndFitAndInside() {
        val core = GlideCore.builder().build()
        try {
            val base = GlideRequestManager(core).load("img")
            assertEquals(
                CoreDownsampleStrategy.CENTER_OUTSIDE,
                base
                    .applyContentScale(ContentScale.Crop)
                    .config
                    .options
                    .get(CoreDownsampleStrategy.OPTION),
            )
            assertEquals(
                CoreDownsampleStrategy.CENTER_INSIDE,
                base
                    .applyContentScale(ContentScale.Fit)
                    .config
                    .options
                    .get(CoreDownsampleStrategy.OPTION),
            )
            assertEquals(
                CoreDownsampleStrategy.CENTER_INSIDE,
                base
                    .applyContentScale(ContentScale.Inside)
                    .config
                    .options
                    .get(CoreDownsampleStrategy.OPTION),
            )
            assertEquals(base, base.applyContentScale(ContentScale.None))
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun placeholders_supportPainterColorAndComposable() {
        val colorPlaceholderA = placeholder(Color.Red)
        val colorPlaceholderB = placeholder(Color.Red)
        assertEquals(colorPlaceholderA, colorPlaceholderB)
        assertIs<ColorPainter>(colorPlaceholderA.maybePainter())
        assertNull(colorPlaceholderA.maybeComposable())

        val customPainter = ColorPainter(Color.Blue)
        val painterPlaceholder = placeholder(customPainter)
        assertSame(customPainter, painterPlaceholder.maybePainter())
        assertNull(painterPlaceholder.maybeComposable())

        val composablePlaceholder = placeholder {}
        assertNull(composablePlaceholder.maybePainter())
        assertNotNull(composablePlaceholder.maybeComposable())
    }

    @Test
    fun glidePainter_transitionsLoadingToSuccessAndReleasesOnForgotten() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val testScope = CoroutineScope(dispatcher + SupervisorJob())
        val tracker = FakeImageTracker()
        val core = createTestGlideCore(dispatcher, tracker)
        try {
            val manager = GlideRequestManager(core)
            val loadingPainter = ColorPainter(Color.Gray)
            val failurePainter = ColorPainter(Color.Red)
            val lifecycle = GlideLifecycleState(GlideLifecycleStatus.STARTED)
            val painter =
                GlidePainter(
                    requestBuilder =
                        manager
                            .load(FakeModel("ok", width = 40, height = 20))
                            .skipMemoryCache(true),
                    size = ImmediateGlideSize(GlideSize(40, 20)),
                    scope = testScope,
                    lifecycleState = lifecycle,
                    loadingPainter = loadingPainter,
                    failurePainter = failurePainter,
                )

            assertEquals(GlidePainterStatus.CLEARED, painter.status)
            assertNull(painter.currentImage)

            painter.onRemembered()
            advanceUntilIdle()

            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            val loaded = assertNotNull(painter.currentImage)
            assertEquals(40, loaded.width)
            assertEquals(20, loaded.height)
            assertEquals(Size(40f, 20f), painter.intrinsicSize)
            assertEquals(0, tracker.recycledCount)

            painter.onForgotten()
            advanceUntilIdle()

            assertEquals(GlidePainterStatus.CLEARED, painter.status)
            assertNull(painter.currentImage)
            assertEquals(Size.Unspecified, painter.intrinsicSize)
            assertEquals(1, tracker.recycledCount)
        } finally {
            testScope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun glidePainter_transitionsToFailedAndShowsFailurePainter() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val testScope = CoroutineScope(dispatcher + SupervisorJob())
        val tracker = FakeImageTracker()
        val core = createTestGlideCore(dispatcher, tracker)
        try {
            val manager = GlideRequestManager(core)
            val loadingPainter = ColorPainter(Color.Gray)
            val failurePainter = ColorPainter(Color.Red)
            val painter =
                GlidePainter(
                    requestBuilder = manager.load(FakeModel("fail", shouldFail = true)),
                    size = ImmediateGlideSize(GlideSize(32, 32)),
                    scope = testScope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                    loadingPainter = loadingPainter,
                    failurePainter = failurePainter,
                )

            painter.onRemembered()
            advanceUntilIdle()

            assertEquals(GlidePainterStatus.FAILED, painter.status)
            assertNull(painter.currentImage)
            assertSame(failurePainter, painter.activeDelegatePainter)

            painter.onAbandoned()
            assertEquals(GlidePainterStatus.CLEARED, painter.status)
            assertNull(painter.activeDelegatePainter)
        } finally {
            testScope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun glidePainter_honorsClearOnStopAndReloadsOnRestart() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val testScope = CoroutineScope(dispatcher + SupervisorJob())
        val tracker = FakeImageTracker()
        val core = createTestGlideCore(dispatcher, tracker)
        try {
            val manager = GlideRequestManager(core)
            val lifecycle = GlideLifecycleState(GlideLifecycleStatus.STARTED)
            val painter =
                GlidePainter(
                    requestBuilder =
                        manager
                            .load(FakeModel("lifecycle", width = 64, height = 32))
                            .skipMemoryCache(true)
                            .clearOnStop(true),
                    size = ImmediateGlideSize(GlideSize(64, 32)),
                    scope = testScope,
                    lifecycleState = lifecycle,
                )

            painter.onRemembered()
            advanceUntilIdle()
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertEquals(1, tracker.decodeCount)
            assertEquals(0, tracker.recycledCount)

            lifecycle.stop()
            advanceUntilIdle()
            assertEquals(GlidePainterStatus.CLEARED, painter.status)
            assertNull(painter.currentImage)
            assertEquals(1, tracker.recycledCount)

            lifecycle.start()
            advanceUntilIdle()
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertNotNull(painter.currentImage)
            assertEquals(2, tracker.decodeCount)

            painter.onForgotten()
            advanceUntilIdle()
            assertEquals(2, tracker.recycledCount)
        } finally {
            testScope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun glidePainter_waitsForAsyncGlideSizeBeforeDecoding() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val testScope = CoroutineScope(dispatcher + SupervisorJob())
        val tracker = FakeImageTracker()
        val core = createTestGlideCore(dispatcher, tracker)
        try {
            val sizeObserver = SizeObserver()
            val loadingPainter = ColorPainter(Color.LightGray)
            val painter =
                GlidePainter(
                    requestBuilder = GlideRequestManager(core).load(FakeModel("async", 10, 10)),
                    size = AsyncGlideSize(sizeObserver::getSize),
                    scope = testScope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                    loadingPainter = loadingPainter,
                )

            painter.onRemembered()
            advanceUntilIdle()

            assertEquals(GlidePainterStatus.RUNNING, painter.status)
            assertSame(loadingPainter, painter.activeDelegatePainter)
            assertEquals(0, tracker.decodeCount)

            sizeObserver.setSize(GlideSize(150, 90))
            advanceUntilIdle()

            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertEquals(1, tracker.decodeCount)
            assertEquals(150 to 90, tracker.lastRequestedSize)

            painter.onForgotten()
        } finally {
            testScope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun glidePainter_cancelsChildSupervisorJobOnForgottenAndAbandonedAndSupportsReRemember() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val testScope = CoroutineScope(dispatcher + SupervisorJob())
            val tracker = FakeImageTracker()
            val core = createTestGlideCore(dispatcher, tracker)
            try {
                val painter =
                    GlidePainter(
                        requestBuilder =
                            GlideRequestManager(core)
                                .load(FakeModel("no-leak", width = 24, height = 24))
                                .skipMemoryCache(true),
                        size = ImmediateGlideSize(GlideSize(24, 24)),
                        scope = testScope,
                        lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                    )

                assertTrue(testScope.coroutineContext.job.children.toList().isEmpty())

                painter.onRemembered()
                advanceUntilIdle()
                assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
                assertEquals(1, testScope.coroutineContext.job.children.toList().size)

                painter.onForgotten()
                advanceUntilIdle()
                assertEquals(GlidePainterStatus.CLEARED, painter.status)
                assertTrue(testScope.coroutineContext.job.children.toList().isEmpty())

                // Re-remembering after onForgotten() must create a fresh child job and reload.
                painter.onRemembered()
                advanceUntilIdle()
                assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
                assertEquals(2, tracker.decodeCount)
                assertEquals(1, testScope.coroutineContext.job.children.toList().size)

                painter.onAbandoned()
                advanceUntilIdle()
                assertEquals(GlidePainterStatus.CLEARED, painter.status)
                assertTrue(testScope.coroutineContext.job.children.toList().isEmpty())
            } finally {
                testScope.coroutineContext[Job]?.cancel()
                core.shutdown()
            }
        }

    @Test
    fun animatedFramesPainter_advancesPausesResumesAndRespectsLoopCount() = runTest {
        val frame0 = AnimatedImageFrame(ColorPainter(Color.Red), durationMillis = 100L)
        val frame1 = AnimatedImageFrame(ColorPainter(Color.Green), durationMillis = 100L)
        val painter =
            AnimatedFramesPainter(
                frames = listOf(frame0, frame1),
                scope = backgroundScope,
                loopCount = 1,
            )

        assertEquals(0, painter.currentFrameIndex)
        assertFalse(painter.isAnimationRunning)

        painter.onRemembered()
        assertTrue(painter.isAnimationRunning)

        advanceTimeBy(100L)
        testScheduler.runCurrent()
        assertEquals(1, painter.currentFrameIndex)

        painter.stopAnimation()
        assertFalse(painter.isAnimationRunning)
        advanceTimeBy(500L)
        testScheduler.runCurrent()
        assertEquals(1, painter.currentFrameIndex)

        painter.startAnimation()
        assertTrue(painter.isAnimationRunning)
        advanceTimeBy(150L)
        testScheduler.runCurrent()
        assertFalse(painter.isAnimationRunning)
    }

    private data class FakeModel(
        val id: String,
        val width: Int = 16,
        val height: Int = 16,
        val shouldFail: Boolean = false,
    )

    private data class FakePlatformImage(
        override val width: Int,
        override val height: Int,
        override val byteSize: Int = width * height * 4,
    ) : PlatformImage

    private class FakeImageTracker {
        var decodeCount: Int = 0
        var recycledCount: Int = 0
        var lastRequestedSize: Pair<Int, Int>? = null
    }

    private fun createTestGlideCore(
        dispatcher: TestDispatcher,
        tracker: FakeImageTracker,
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
            .mainFrameScheduler { action -> action() }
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
                                                    if (model.shouldFail) {
                                                        callback.onLoadFailed(
                                                            IllegalStateException(
                                                                "Simulated failure for ${model.id}"
                                                            )
                                                        )
                                                    } else {
                                                        callback.onDataReady(model)
                                                    }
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
                            tracker.decodeCount++
                            tracker.lastRequestedSize = width to height
                            val image = FakePlatformImage(source.width, source.height)
                            return object : CoreResource<FakePlatformImage> {
                                override val resourceClass: KClass<FakePlatformImage> =
                                    FakePlatformImage::class
                                override val size: Int = image.byteSize

                                override fun get(): FakePlatformImage = image

                                override fun recycle() {
                                    tracker.recycledCount++
                                }
                            }
                        }
                    },
                )
            }
            .build()
}
