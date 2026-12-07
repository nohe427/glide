package com.bumptech.glide.compose

import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreEngineKey
import com.bumptech.glide.core.load.engine.CoreEngineResource
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.registry.MutableTypeHierarchy
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("TooManyFunctions")
class GlidePainterMemoryFastPathTest {
    @Test
    fun syncMemoryCacheHit_completesSynchronouslyWithZeroChildJobsAndReleasesCleanly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val parentJob = Job()
        val scope = CoroutineScope(dispatcher + parentJob)
        val tracker = FastPathTracker()
        val core = createFastPathTestCore(dispatcher, tracker)
        try {
            val builder =
                GlideRequestManager(core)
                    .load(FastPathModel("sync-hit", IMG_W, IMG_H))
                    .override(IMG_W, IMG_H)
            val cachedImage = seedMemoryResource(core, builder, IMG_W, IMG_H, tracker)
            val loadingPainter = TrackingObserverPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))
            val states = mutableListOf<RequestState>()
            val successes = mutableListOf<RequestState.Success>()
            val painter =
                GlidePainter(
                    requestBuilder = builder,
                    size = ImmediateGlideSize(GlideSize(IMG_W, IMG_H)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                    loadingPainter = loadingPainter,
                    onStateProvider = mutableStateOf<((RequestState) -> Unit)?>({ states.add(it) }),
                    onSuccessProvider =
                        mutableStateOf<((RequestState.Success) -> Unit)?>({ successes.add(it) }),
                )

            painter.onRemembered()
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertSame(cachedImage, painter.currentImage)
            val success = assertIs<RequestState.Success>(painter.requestState)
            assertEquals(CoreDataSource.MEMORY_CACHE, success.dataSource)
            assertEquals(listOf<RequestState>(success), states)
            assertEquals(listOf(success), successes)
            assertEquals(0, loadingPainter.rememberedCount)
            assertEquals(0, tracker.decodeCount)
            assertTrue(parentJob.children.toList().isEmpty())

            verifyRepeatedCyclesAndAbandon(
                painter,
                cachedImage,
                successes,
                parentJob,
                core,
                tracker,
            )
        } finally {
            parentJob.cancel()
            core.shutdown()
        }
    }

    @Suppress("LongParameterList")
    private fun verifyRepeatedCyclesAndAbandon(
        painter: GlidePainter,
        cachedImage: FastPathPlatformImage,
        successes: List<RequestState.Success>,
        parentJob: Job,
        core: GlideCore,
        tracker: FastPathTracker,
    ) {
        repeat(REPEAT_CYCLES) { cycle ->
            painter.onForgotten()
            assertEquals(GlidePainterStatus.CLEARED, painter.status)
            assertNull(painter.currentImage)
            assertIs<RequestState.Loading>(painter.requestState)
            assertEquals(0, tracker.recycledCount)
            assertTrue(parentJob.children.toList().isEmpty())

            painter.onRemembered()
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertSame(cachedImage, painter.currentImage)
            assertEquals(cycle + 2, successes.size)
            assertTrue(parentJob.children.toList().isEmpty())
        }

        painter.onAbandoned()
        assertEquals(GlidePainterStatus.CLEARED, painter.status)
        assertNull(painter.currentImage)
        assertEquals(0, tracker.recycledCount)

        core.clearMemory()
        assertEquals(1, tracker.recycledCount)
    }

    @Test
    fun syncMemoryCacheHit_clearOnStop_defersWhenInitiallyStopped() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val tracker = FastPathTracker()
        val core = createFastPathTestCore(dispatcher, tracker)
        try {
            val builder =
                GlideRequestManager(core)
                    .load(FastPathModel("clear-deferred", IMG_W, IMG_H))
                    .override(IMG_W, IMG_H)
                    .clearOnStop(true)
            val cachedImage = seedMemoryResource(core, builder, IMG_W, IMG_H, tracker)
            val successes = mutableListOf<RequestState.Success>()
            val lifecycle = GlideLifecycleState(GlideLifecycleStatus.STOPPED)
            val painter =
                GlidePainter(
                    requestBuilder = builder,
                    size = ImmediateGlideSize(GlideSize(IMG_W, IMG_H)),
                    scope = scope,
                    lifecycleState = lifecycle,
                    onSuccessProvider =
                        mutableStateOf<((RequestState.Success) -> Unit)?>({ successes.add(it) }),
                )

            painter.onRemembered()
            advanceUntilIdle()
            assertEquals(GlidePainterStatus.CLEARED, painter.status)
            assertNull(painter.currentImage)
            assertTrue(successes.isEmpty())

            lifecycle.setClearScopeStatus(GlideLifecycleStatus.STARTED)
            advanceUntilIdle()
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertSame(cachedImage, painter.currentImage)
            assertEquals(CoreDataSource.MEMORY_CACHE, successes.single().dataSource)
            assertEquals(0, tracker.decodeCount)

            painter.onForgotten()
            advanceUntilIdle()
            core.clearMemory()
            assertEquals(1, tracker.recycledCount)
        } finally {
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun syncMemoryCacheHit_clearOnStop_clearsOnStopAfterHitAndReloadsFromCache() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val tracker = FastPathTracker()
        val core = createFastPathTestCore(dispatcher, tracker)
        try {
            val builder =
                GlideRequestManager(core)
                    .load(FastPathModel("clear-active", IMG_W, IMG_H))
                    .override(IMG_W, IMG_H)
                    .clearOnStop(true)
            val cachedImage = seedMemoryResource(core, builder, IMG_W, IMG_H, tracker)
            val lifecycle = GlideLifecycleState(GlideLifecycleStatus.STARTED)
            val successes = mutableListOf<RequestState.Success>()
            val painter =
                GlidePainter(
                    requestBuilder = builder,
                    size = ImmediateGlideSize(GlideSize(IMG_W, IMG_H)),
                    scope = scope,
                    lifecycleState = lifecycle,
                    onSuccessProvider =
                        mutableStateOf<((RequestState.Success) -> Unit)?>({ successes.add(it) }),
                )

            painter.onRemembered()
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertSame(cachedImage, painter.currentImage)
            advanceUntilIdle()
            assertEquals(1, successes.size)

            lifecycle.setClearScopeStatus(GlideLifecycleStatus.STOPPED)
            advanceUntilIdle()
            assertEquals(GlidePainterStatus.CLEARED, painter.status)
            assertNull(painter.currentImage)
            assertIs<RequestState.Loading>(painter.requestState)
            assertEquals(0, tracker.recycledCount)

            lifecycle.setClearScopeStatus(GlideLifecycleStatus.STARTED)
            advanceUntilIdle()
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertSame(cachedImage, painter.currentImage)
            assertEquals(2, successes.size)
            assertEquals(0, tracker.decodeCount)

            painter.onForgotten()
            advanceUntilIdle()
            core.clearMemory()
            assertEquals(1, tracker.recycledCount)
        } finally {
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun syncMemoryCacheHit_clearOnStop_immediateStopBeforeRunCurrentStillClears() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val tracker = FastPathTracker()
        val core = createFastPathTestCore(dispatcher, tracker)
        try {
            val builder =
                GlideRequestManager(core)
                    .load(FastPathModel("clear-conflated", IMG_W, IMG_H))
                    .override(IMG_W, IMG_H)
                    .clearOnStop(true)
            seedMemoryResource(core, builder, IMG_W, IMG_H, tracker)
            val lifecycle = GlideLifecycleState(GlideLifecycleStatus.STARTED)
            val painter =
                GlidePainter(
                    requestBuilder = builder,
                    size = ImmediateGlideSize(GlideSize(IMG_W, IMG_H)),
                    scope = scope,
                    lifecycleState = lifecycle,
                )

            painter.onRemembered()
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            lifecycle.setClearScopeStatus(GlideLifecycleStatus.STOPPED)
            advanceUntilIdle()
            assertEquals(GlidePainterStatus.CLEARED, painter.status)
            assertNull(painter.currentImage)

            painter.onForgotten()
            advanceUntilIdle()
            core.clearMemory()
            assertEquals(1, tracker.recycledCount)
        } finally {
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun syncMemoryCacheHit_animatableDelegate_tracksAnimationLifecycleWhenAnimatable() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val parentJob = Job()
        val scope = CoroutineScope(dispatcher + parentJob)
        val tracker = FastPathTracker()
        val core = createFastPathTestCore(dispatcher, tracker)
        try {
            val builder =
                GlideRequestManager(core)
                    .load(FastPathModel("anim-mem", IMG_W, IMG_H))
                    .override(IMG_W, IMG_H)
            seedMemoryResource(core, builder, IMG_W, IMG_H, tracker)
            val animPainter = TrackingAnimatablePainter(Size(IMG_W.toFloat(), IMG_H.toFloat()))
            val lifecycle =
                GlideLifecycleState(GlideLifecycleStatus.STARTED).apply {
                    setAnimationStatus(GlideLifecycleStatus.STOPPED)
                }
            val painter =
                GlidePainter(
                    requestBuilder = builder,
                    size = ImmediateGlideSize(GlideSize(IMG_W, IMG_H)),
                    scope = scope,
                    lifecycleState = lifecycle,
                    transitionFactory = CrossFade(),
                    imageToPainter = { animPainter },
                )

            painter.onRemembered()
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertFalse(animPainter.isAnimationRunning)
            advanceUntilIdle()
            assertEquals(1, parentJob.children.toList().size)

            lifecycle.setAnimationStatus(GlideLifecycleStatus.STARTED)
            advanceUntilIdle()
            assertTrue(animPainter.isAnimationRunning)

            lifecycle.setAnimationStatus(GlideLifecycleStatus.STOPPED)
            advanceUntilIdle()
            assertFalse(animPainter.isAnimationRunning)

            painter.onForgotten()
            advanceUntilIdle()
            assertFalse(animPainter.isAnimationRunning)
            assertEquals(1, animPainter.forgottenCount)
            assertTrue(parentJob.children.toList().isEmpty())

            core.clearMemory()
            assertEquals(1, tracker.recycledCount)
        } finally {
            parentJob.cancel()
            core.shutdown()
        }
    }

    @Test
    fun syncMemoryCacheHit_crossFadeStaticTarget_snapsWithZeroCoroutinesAndDisposesTarget() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val parentJob = Job()
            val scope = CoroutineScope(dispatcher + parentJob)
            val tracker = FastPathTracker()
            val core = createFastPathTestCore(dispatcher, tracker)
            try {
                val builder =
                    GlideRequestManager(core)
                        .load(FastPathModel("xfade-static", IMG_W, IMG_H))
                        .override(IMG_W, IMG_H)
                seedMemoryResource(core, builder, IMG_W, IMG_H, tracker)
                val loadingPainter = TrackingObserverPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))
                val targetPainter = TrackingObserverPainter(Size(IMG_W.toFloat(), IMG_H.toFloat()))
                val painter =
                    GlidePainter(
                        requestBuilder = builder,
                        size = ImmediateGlideSize(GlideSize(IMG_W, IMG_H)),
                        scope = scope,
                        lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                        loadingPainter = loadingPainter,
                        transitionFactory = CrossFade(durationMillis = CROSSFADE_MS),
                        imageToPainter = { targetPainter },
                    )

                painter.onRemembered()
                assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
                val delegate = assertIs<CrossFadePainter>(painter.activeDelegatePainter)
                assertEquals(CoreDataSource.MEMORY_CACHE, delegate.dataSource)
                assertEquals(1f, delegate.progress)
                assertFalse(delegate.isRunning)
                assertEquals(0, loadingPainter.rememberedCount)
                assertEquals(1, targetPainter.rememberedCount)
                assertTrue(parentJob.children.toList().isEmpty())

                painter.onForgotten()
                assertEquals(0, loadingPainter.forgottenCount)
                assertEquals(1, targetPainter.forgottenCount)
                assertTrue(parentJob.children.toList().isEmpty())
            } finally {
                parentJob.cancel()
                core.shutdown()
            }
        }

    @Test
    fun syncMemoryCacheHit_cacheMissOrEvictionFallsBackToAsyncCollectRequest() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val parentJob = Job()
        val scope = CoroutineScope(dispatcher + parentJob)
        val tracker = FastPathTracker()
        val core = createFastPathTestCore(dispatcher, tracker)
        try {
            val painter =
                GlidePainter(
                    requestBuilder =
                        GlideRequestManager(core)
                            .load(FastPathModel("miss-then-hit", IMG_W, IMG_H))
                            .override(IMG_W, IMG_H),
                    size = ImmediateGlideSize(GlideSize(IMG_W, IMG_H)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )

            painter.onRemembered()
            assertEquals(GlidePainterStatus.CLEARED, painter.status)
            assertEquals(1, parentJob.children.toList().size)
            advanceUntilIdle()
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertEquals(1, tracker.decodeCount)
            assertEquals(
                CoreDataSource.LOCAL,
                assertIs<RequestState.Success>(painter.requestState).dataSource,
            )

            painter.onForgotten()
            advanceUntilIdle()
            assertTrue(parentJob.children.toList().isEmpty())

            painter.onRemembered()
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertEquals(
                CoreDataSource.MEMORY_CACHE,
                assertIs<RequestState.Success>(painter.requestState).dataSource,
            )
            assertEquals(1, tracker.decodeCount)
            assertTrue(parentJob.children.toList().isEmpty())

            painter.onForgotten()
            core.clearMemory()
            assertEquals(1, tracker.recycledCount)

            painter.onRemembered()
            assertEquals(1, parentJob.children.toList().size)
            advanceUntilIdle()
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertEquals(2, tracker.decodeCount)

            painter.onForgotten()
            advanceUntilIdle()
        } finally {
            parentJob.cancel()
            core.shutdown()
        }
    }

    @Test
    fun syncMemoryCacheHit_asyncGlideSize_hitsCacheAfterLayoutWithoutDecoding() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val tracker = FastPathTracker()
        val core = createFastPathTestCore(dispatcher, tracker)
        try {
            val builder = GlideRequestManager(core).load(FastPathModel("async-size", IMG_W, IMG_H))
            val cachedImage = seedMemoryResource(core, builder, IMG_W, IMG_H, tracker)
            val loadingPainter = TrackingObserverPainter(Size(PLACEHOLDER_DIM, PLACEHOLDER_DIM))
            val sizeObserver = SizeObserver()
            val states = mutableListOf<RequestState>()
            val painter =
                GlidePainter(
                    requestBuilder = builder,
                    size = AsyncGlideSize(sizeObserver::getSize),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                    loadingPainter = loadingPainter,
                    onStateProvider = mutableStateOf<((RequestState) -> Unit)?>({ states.add(it) }),
                )

            painter.onRemembered()
            runCurrent()
            assertEquals(GlidePainterStatus.RUNNING, painter.status)
            assertEquals(1, loadingPainter.rememberedCount)
            assertEquals(listOf<RequestState>(RequestState.Loading), states)

            sizeObserver.setSize(GlideSize(IMG_W, IMG_H))
            advanceUntilIdle()
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertSame(cachedImage, painter.currentImage)
            assertEquals(1, loadingPainter.forgottenCount)
            assertEquals(0, tracker.decodeCount)
            assertEquals(
                CoreDataSource.MEMORY_CACHE,
                assertIs<RequestState.Success>(painter.requestState).dataSource,
            )

            painter.onForgotten()
            advanceUntilIdle()
            core.clearMemory()
            assertEquals(1, tracker.recycledCount)
        } finally {
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun syncMemoryCacheHit_sizeMultiplierUsesScaledKeySynchronously() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val parentJob = Job()
        val scope = CoroutineScope(dispatcher + parentJob)
        val tracker = FastPathTracker()
        val core = createFastPathTestCore(dispatcher, tracker)
        try {
            val builder =
                GlideRequestManager(core)
                    .load(FastPathModel("mult-hit", HALF_W, HALF_H))
                    .override(IMG_W, IMG_H)
                    .sizeMultiplier(HALF_MULTIPLIER)
            val multImage = seedMemoryResource(core, builder, HALF_W, HALF_H, tracker)
            val painter =
                GlidePainter(
                    requestBuilder = builder,
                    size = ImmediateGlideSize(GlideSize(IMG_W, IMG_H)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )

            painter.onRemembered()
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertSame(multImage, painter.currentImage)
            assertTrue(parentJob.children.toList().isEmpty())
            painter.onForgotten()
            core.clearMemory()
            assertEquals(1, tracker.recycledCount)
        } finally {
            parentJob.cancel()
            core.shutdown()
        }
    }

    @Test
    fun syncMemoryCacheHit_errorBuilderAndNullFallbackPreserveSemantics() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val parentJob = Job()
        val scope = CoroutineScope(dispatcher + parentJob)
        val tracker = FastPathTracker()
        val core = createFastPathTestCore(dispatcher, tracker)
        try {
            val manager = GlideRequestManager(core)
            val primaryErrBuilder =
                manager
                    .load(FastPathModel("err-primary-hit", IMG_W, IMG_H))
                    .override(IMG_W, IMG_H)
                    .error(FastPathModel("err-unused", IMG_W, IMG_H, shouldFail = true))
            val primaryImg = seedMemoryResource(core, primaryErrBuilder, IMG_W, IMG_H, tracker)
            val errPainter =
                GlidePainter(
                    requestBuilder = primaryErrBuilder,
                    size = ImmediateGlideSize(GlideSize(IMG_W, IMG_H)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )
            errPainter.onRemembered()
            assertEquals(GlidePainterStatus.SUCCEEDED, errPainter.status)
            assertSame(primaryImg, errPainter.currentImage)
            assertEquals(0, tracker.decodeCount)
            errPainter.onForgotten()

            val fallbackPainter =
                GlidePainter(
                    requestBuilder =
                        manager
                            .load(null)
                            .override(IMG_W, IMG_H)
                            .fallback(FastPathModel("fallback-ok", IMG_W, IMG_H)),
                    size = ImmediateGlideSize(GlideSize(IMG_W, IMG_H)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )
            fallbackPainter.onRemembered()
            advanceUntilIdle()
            assertEquals(GlidePainterStatus.SUCCEEDED, fallbackPainter.status)
            assertEquals(1, tracker.decodeCount)
            fallbackPainter.onForgotten()
            advanceUntilIdle()
        } finally {
            parentJob.cancel()
            core.shutdown()
        }
    }

    @Test
    fun syncMemoryCacheHit_thumbnailAndReentrantOnForgottenPreserveSemantics() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val parentJob = Job()
        val scope = CoroutineScope(dispatcher + parentJob)
        val tracker = FastPathTracker()
        val core = createFastPathTestCore(dispatcher, tracker)
        try {
            val manager = GlideRequestManager(core)
            val thumbPainter =
                GlidePainter(
                    requestBuilder =
                        manager
                            .load(FastPathModel("full-ok", IMG_W, IMG_H))
                            .override(IMG_W, IMG_H)
                            .thumbnail(
                                manager
                                    .load(FastPathModel("thumb-ok", HALF_W, HALF_H))
                                    .override(HALF_W, HALF_H)
                            ),
                    size = ImmediateGlideSize(GlideSize(IMG_W, IMG_H)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )
            thumbPainter.onRemembered()
            advanceUntilIdle()
            assertEquals(GlidePainterStatus.SUCCEEDED, thumbPainter.status)
            assertEquals(IMG_W, thumbPainter.currentImage?.width)
            thumbPainter.onForgotten()
            advanceUntilIdle()

            val reentrantBuilder =
                manager.load(FastPathModel("reentrant", IMG_W, IMG_H)).override(IMG_W, IMG_H)
            seedMemoryResource(core, reentrantBuilder, IMG_W, IMG_H, tracker)
            var reentrantTarget: GlidePainter? = null
            val reentrantPainter =
                GlidePainter(
                    requestBuilder = reentrantBuilder,
                    size = ImmediateGlideSize(GlideSize(IMG_W, IMG_H)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                    onSuccessProvider =
                        mutableStateOf<((RequestState.Success) -> Unit)?>({
                            reentrantTarget?.onForgotten()
                        }),
                )
            reentrantTarget = reentrantPainter
            reentrantPainter.onRemembered()
            assertEquals(GlidePainterStatus.CLEARED, reentrantPainter.status)
            assertNull(reentrantPainter.currentImage)
            assertTrue(parentJob.children.toList().isEmpty())

            core.clearMemory()
            assertEquals(3, tracker.recycledCount)
        } finally {
            parentJob.cancel()
            core.shutdown()
        }
    }

    @Test
    fun syncMemoryCacheHit_customTransitionAndMismatchedResourceTypeHandledCleanly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val parentJob = Job()
        val scope = CoroutineScope(dispatcher + parentJob)
        val tracker = FastPathTracker()
        val core = createFastPathTestCore(dispatcher, tracker)
        try {
            val manager = GlideRequestManager(core)
            var customJobCancelled = false
            val customTransition = createDelayingTransition { customJobCancelled = true }
            val customBuilder =
                manager.load(FastPathModel("custom-xfade", IMG_W, IMG_H)).override(IMG_W, IMG_H)
            seedMemoryResource(core, customBuilder, IMG_W, IMG_H, tracker)
            val customPainter =
                GlidePainter(
                    requestBuilder = customBuilder,
                    size = ImmediateGlideSize(GlideSize(IMG_W, IMG_H)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                    transitionFactory = customTransition,
                )
            customPainter.onRemembered()
            assertEquals(GlidePainterStatus.SUCCEEDED, customPainter.status)
            assertEquals(1, parentJob.children.toList().size)
            customPainter.onForgotten()
            advanceUntilIdle()
            assertTrue(customJobCancelled)
            assertTrue(parentJob.children.toList().isEmpty())

            val badBuilder =
                manager.load(FastPathModel("wrong-type", IMG_W, IMG_H)).override(IMG_W, IMG_H)
            seedWrongTypeMemoryResource(core, badBuilder, IMG_W, IMG_H)
            val badPainter =
                GlidePainter(
                    requestBuilder = badBuilder,
                    size = ImmediateGlideSize(GlideSize(IMG_W, IMG_H)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )
            badPainter.onRemembered()
            advanceUntilIdle()
            assertEquals(GlidePainterStatus.FAILED, badPainter.status)
            assertIs<CoreGlideException>(
                assertIs<RequestState.Failure>(badPainter.requestState).throwable
            )
            badPainter.onForgotten()
            advanceUntilIdle()
        } finally {
            parentJob.cancel()
            core.shutdown()
        }
    }

    private companion object {
        private const val IMG_W = 80
        private const val IMG_H = 40
        private const val HALF_W = 40
        private const val HALF_H = 20
        private const val HALF_MULTIPLIER = 0.5f
        private const val PLACEHOLDER_DIM = 16f
        private const val REPEAT_CYCLES = 4
        private const val CROSSFADE_MS = 250
    }
}

private const val CUSTOM_TRANSITION_DELAY_MS = 10_000L

private fun createDelayingTransition(onCancelled: () -> Unit): Transition.Factory =
    object : Transition.Factory {
        override fun build(): Transition =
            object : Transition {
                override fun createPainter(
                    placeholder: Painter?,
                    target: Painter,
                    dataSource: CoreDataSource,
                    scope: CoroutineScope,
                ): Painter {
                    val job = scope.launch { delay(CUSTOM_TRANSITION_DELAY_MS) }
                    job.invokeOnCompletion { if (it != null) onCancelled() }
                    return target
                }
            }
    }

private fun seedWrongTypeMemoryResource(
    core: GlideCore,
    builder: GlideRequestBuilder,
    keyWidth: Int,
    keyHeight: Int,
) {
    val model = checkNotNull(builder.model)
    val config = builder.config
    val key =
        CoreEngineKey(
            model = model,
            signature = config.signature,
            width = keyWidth,
            height = keyHeight,
            resourceClass = Any::class,
            transcodeClass = PlatformImage::class,
            transformations = config.transformations,
            options = config.options,
        )
    val wrongResource =
        CoreEngineResource(
            resource =
                object : CoreResource<String> {
                    override val resourceClass: KClass<String> = String::class
                    override val size: Int = 16

                    override fun get(): String = "not-a-platform-image"

                    override fun recycle() = Unit
                },
            isMemoryCacheable = true,
            isRecyclable = false,
            key = key,
            listener = core.engine,
        )
    core.memoryCache.put(key, wrongResource)
}

private fun seedMemoryResource(
    core: GlideCore,
    builder: GlideRequestBuilder,
    keyWidth: Int,
    keyHeight: Int,
    tracker: FastPathTracker,
): FastPathPlatformImage {
    val model = checkNotNull(builder.model)
    val config = builder.config
    val image = FastPathPlatformImage(keyWidth, keyHeight)
    val key =
        CoreEngineKey(
            model = model,
            signature = config.signature,
            width = keyWidth,
            height = keyHeight,
            resourceClass = Any::class,
            transcodeClass = PlatformImage::class,
            transformations = config.transformations,
            options = config.options,
        )
    val resource =
        CoreEngineResource(
            resource =
                object : CoreResource<PlatformImage> {
                    override val resourceClass: KClass<PlatformImage> = PlatformImage::class
                    override val size: Int = image.byteSize

                    override fun get(): PlatformImage = image

                    override fun recycle() {
                        tracker.recycledCount++
                    }
                },
            isMemoryCacheable = true,
            isRecyclable = true,
            key = key,
            listener = core.engine,
        )
    core.memoryCache.put(key, resource)
    return image
}

private data class FastPathModel(
    val id: String,
    val width: Int,
    val height: Int,
    val shouldFail: Boolean = false,
)

private data class FastPathPlatformImage(
    override val width: Int,
    override val height: Int,
    override val byteSize: Int = width * height * 4,
) : PlatformImage

private class FastPathTracker {
    var decodeCount: Int = 0
    var recycledCount: Int = 0
}

private class TrackingObserverPainter(override val intrinsicSize: Size) :
    Painter(), RememberObserver {
    var rememberedCount: Int = 0
    var forgottenCount: Int = 0

    override fun DrawScope.onDraw() = Unit

    override fun onRemembered() {
        rememberedCount++
    }

    override fun onForgotten() {
        forgottenCount++
    }

    override fun onAbandoned() {
        forgottenCount++
    }
}

private class TrackingAnimatablePainter(override val intrinsicSize: Size) :
    Painter(), RememberObserver, GlideAnimatablePainter {
    var forgottenCount: Int = 0
    override var isAnimationRunning: Boolean = false
        private set

    override fun DrawScope.onDraw() = Unit

    override fun onRemembered() {
        startAnimation()
    }

    override fun onForgotten() {
        forgottenCount++
        stopAnimation()
    }

    override fun onAbandoned() {
        forgottenCount++
        stopAnimation()
    }

    override fun startAnimation() {
        isAnimationRunning = true
    }

    override fun stopAnimation() {
        isAnimationRunning = false
    }
}

private fun createFastPathTestCore(
    dispatcher: TestDispatcher,
    tracker: FastPathTracker,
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
                FastPathPlatformImage::class,
                PlatformImage::class,
            )
            append(
                FastPathModel::class,
                FastPathModel::class,
                object : CoreModelLoaderFactory<FastPathModel, FastPathModel> {
                    override fun build(
                        multiFactory: CoreMultiModelLoaderFactory
                    ): CoreModelLoader<FastPathModel, FastPathModel> =
                        object : CoreModelLoader<FastPathModel, FastPathModel> {
                            override fun handles(model: FastPathModel): Boolean = true

                            override fun buildLoadData(
                                model: FastPathModel,
                                width: Int,
                                height: Int,
                                options: CoreOptions,
                            ): CoreModelLoader.LoadData<FastPathModel> =
                                CoreModelLoader.LoadData(
                                    sourceKey = CoreObjectKey(model.id),
                                    fetcher =
                                        object : CoreDataFetcher<FastPathModel> {
                                            override val dataClass: KClass<FastPathModel> =
                                                FastPathModel::class
                                            override val dataSource: CoreDataSource =
                                                CoreDataSource.LOCAL

                                            override fun loadData(
                                                priority: CorePriority,
                                                callback:
                                                    CoreDataFetcher.DataCallback<in FastPathModel>,
                                            ) {
                                                if (model.shouldFail) {
                                                    callback.onLoadFailed(
                                                        IllegalStateException("Failed ${model.id}")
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
                FastPathModel::class,
                FastPathPlatformImage::class,
                object : CoreResourceDecoder<FastPathModel, FastPathPlatformImage> {
                    override fun handles(source: FastPathModel, options: CoreOptions): Boolean =
                        true

                    override fun decode(
                        source: FastPathModel,
                        width: Int,
                        height: Int,
                        options: CoreOptions,
                    ): CoreResource<FastPathPlatformImage> {
                        tracker.decodeCount++
                        val image = FastPathPlatformImage(source.width, source.height)
                        return object : CoreResource<FastPathPlatformImage> {
                            override val resourceClass: KClass<FastPathPlatformImage> =
                                FastPathPlatformImage::class
                            override val size: Int = image.byteSize

                            override fun get(): FastPathPlatformImage = image

                            override fun recycle() {
                                tracker.recycledCount++
                            }
                        }
                    }
                },
            )
        }
        .build()
