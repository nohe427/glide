package com.bumptech.glide.compose.test

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import com.bumptech.glide.compose.CrossFade
import com.bumptech.glide.compose.CrossFadePainter
import com.bumptech.glide.compose.GlideLifecycleState
import com.bumptech.glide.compose.GlideLifecycleStatus
import com.bumptech.glide.compose.GlidePainter
import com.bumptech.glide.compose.GlidePainterStatus
import com.bumptech.glide.compose.GlideSize
import com.bumptech.glide.compose.ImmediateGlideSize
import com.bumptech.glide.compose.PreloadWindowTracker
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.LoadState
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import com.bumptech.glide.core.registry.MutableTypeHierarchy
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class FakeGlideRequestManagerTest {
    @Test
    fun memoryCacheHit_returnsSynchronouslyAndSnapsCrossFadeImmediately() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameClock = TestMonotonicFrameClock(testScheduler::currentTime)
        val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock)
        val fakeManager = FakeGlideRequestManager(dispatcher = dispatcher)
        try {
            val image = FakePlatformImage(width = 64, height = 48)
            val model = "https://example.com/cached.png"
            fakeManager.succeedFromMemory(model, image)

            assertTrue(fakeManager.isInMemoryCache(model, 64, 48))
            assertTrue(fakeManager.isInMemoryCache(model, GlideSize(64, 48)))

            val painter =
                GlidePainter(
                    requestBuilder = fakeManager.load(model),
                    size = ImmediateGlideSize(GlideSize(64, 48)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                    loadingPainter = ColorPainter(Color.Gray),
                    transitionFactory = CrossFade(durationMillis = 250),
                )

            painter.onRemembered()
            runCurrent()

            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertSame(image, painter.currentImage)
            val successState = assertIs<RequestState.Success>(painter.requestState)
            assertEquals(CoreDataSource.MEMORY_CACHE, successState.dataSource)

            val crossFade = assertIs<CrossFadePainter>(painter.activeDelegatePainter)
            assertEquals(CoreDataSource.MEMORY_CACHE, crossFade.dataSource)
            assertEquals(1f, crossFade.progress)
            assertFalse(crossFade.isRunning)

            painter.onForgotten()
            advanceUntilIdle()
        } finally {
            scope.cancel()
            fakeManager.tearDown()
        }
    }

    @Test
    fun seedMemoryCache_andPreloadWindowTracker_matchExactCoreEngineKeyAndEviction() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeManager = FakeGlideRequestManager(dispatcher = dispatcher)
        try {
            val seededImage = FakePlatformImage(width = 80, height = 60)
            val seededModel = "seeded-photo"
            val configBuilder =
                fakeManager.load(seededModel).centerCrop().signature(CoreObjectKey("v1"))
            fakeManager.seedMemoryCache(configBuilder, seededImage, GlideSize(80, 60))

            assertTrue(fakeManager.isInMemoryCache(seededModel, 80, 60))
            assertTrue(fakeManager.isInMemoryCache(seededModel, GlideSize(80, 60)))
            assertTrue(fakeManager.isInMemoryCache(configBuilder, GlideSize(80, 60)))
            assertFalse(fakeManager.isInMemoryCache(seededModel, 120, 120))
            assertFalse(
                fakeManager.isInMemoryCache(
                    fakeManager.load(seededModel).signature(CoreObjectKey("wrong")),
                    GlideSize(80, 60),
                )
            )

            fakeManager.glideCore.clearMemory()
            assertFalse(fakeManager.isInMemoryCache(seededModel, 80, 60))

            val items = listOf("item-0", "item-1", "item-2", "item-3")
            val preloadImage = FakePlatformImage(width = 48, height = 48)
            fakeManager.setDefaultBehavior(
                FakeRequestBehavior.ImmediateSuccess(preloadImage, CoreDataSource.REMOTE)
            )
            val tracker =
                PreloadWindowTracker(
                    requestManager = fakeManager.requestManager,
                    maxPreload = 2,
                    dataSize = items.size,
                    dataGetter = items::get,
                    preloadSizeProvider = { _, _ -> GlideSize(48, 48) },
                    requestBuilderTransform = { item, builder -> builder.load(item).centerCrop() },
                )

            tracker.onVisibleRangeChanged(0, 0)
            advanceUntilIdle()

            assertFalse(fakeManager.isInMemoryCache("item-0", 48, 48))
            assertTrue(fakeManager.isInMemoryCache("item-1", 48, 48))
            assertTrue(fakeManager.isInMemoryCache("item-2", 48, 48))
            assertFalse(fakeManager.isInMemoryCache("item-3", 48, 48))

            val result =
                fakeManager.glideCore.execute(
                    fakeManager
                        .load("item-1")
                        .centerCrop()
                        .onlyRetrieveFromCache(true)
                        .buildImageRequest(GlideSize(48, 48))
                )
            val success = assertIs<GlideResult.Success<PlatformImage>>(result)
            assertEquals(CoreDataSource.MEMORY_CACHE, success.dataSource)
            success.release()

            tracker.clear()
            advanceUntilIdle()
        } finally {
            fakeManager.tearDown()
        }
    }

    @Test
    fun controlledLoadGate_keepsRequestInLoadingUntilCompleted() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val fakeManager = FakeGlideRequestManager(dispatcher = dispatcher)
        try {
            val gate = fakeManager.gate("gated-success", CoreDataSource.REMOTE)
            val painter =
                GlidePainter(
                    requestBuilder = fakeManager.load("gated-success"),
                    size = ImmediateGlideSize(GlideSize(90, 45)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )

            assertFalse(gate.isStarted)
            assertFalse(gate.isCompleted)
            assertFalse(gate.isCancelled)

            painter.onRemembered()
            gate.awaitStarted()
            runCurrent()

            assertTrue(gate.isStarted)
            assertFalse(gate.isCompleted)
            assertEquals(GlidePainterStatus.RUNNING, painter.status)
            assertIs<RequestState.Loading>(painter.requestState)
            assertNull(painter.currentImage)

            val delivered = FakePlatformImage(width = 90, height = 45)
            gate.complete(delivered, CoreDataSource.REMOTE)
            advanceUntilIdle()

            assertTrue(gate.isCompleted)
            assertFalse(gate.isFailed)
            assertFalse(gate.isCancelled)
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertSame(delivered, painter.currentImage)
            val successState = assertIs<RequestState.Success>(painter.requestState)
            assertEquals(CoreDataSource.REMOTE, successState.dataSource)

            painter.onForgotten()
            advanceUntilIdle()
        } finally {
            scope.cancel()
            fakeManager.tearDown()
        }
    }

    @Test
    fun controlledLoadGate_transitionsToFailedWithRootCauseOnFail() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val fakeManager = FakeGlideRequestManager(dispatcher = dispatcher)
        try {
            val gate = fakeManager.gate("gated-fail", CoreDataSource.DATA_DISK_CACHE)
            val painter =
                GlidePainter(
                    requestBuilder = fakeManager.load("gated-fail"),
                    size = ImmediateGlideSize(GlideSize(50, 50)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )

            painter.onRemembered()
            gate.awaitStarted()
            assertIs<RequestState.Loading>(painter.requestState)

            val rootFailure = IllegalStateException("Disk read failed")
            gate.fail(rootFailure)
            advanceUntilIdle()

            assertTrue(gate.isCompleted)
            assertTrue(gate.isFailed)
            assertFalse(gate.isCancelled)
            assertEquals(GlidePainterStatus.FAILED, painter.status)
            val failureState = assertIs<RequestState.Failure>(painter.requestState)
            val glideException = assertIs<CoreGlideException>(failureState.throwable)
            assertTrue(glideException.getRootCauses().contains(rootFailure))

            painter.onForgotten()
            advanceUntilIdle()
        } finally {
            scope.cancel()
            fakeManager.tearDown()
        }
    }

    @Test
    fun controlledLoadGate_marksCancelledWhenScopeOrGateCancels() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val childScope = CoroutineScope(dispatcher + SupervisorJob())
        val fakeManager = FakeGlideRequestManager(dispatcher = dispatcher)
        try {
            val gate = fakeManager.gate("cancel-me")
            val painter =
                GlidePainter(
                    requestBuilder = fakeManager.load("cancel-me"),
                    size = ImmediateGlideSize(GlideSize(40, 40)),
                    scope = childScope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )

            painter.onRemembered()
            gate.awaitStarted()
            assertTrue(gate.isStarted)
            assertFalse(gate.isCancelled)

            childScope.cancel()
            advanceUntilIdle()

            assertTrue(gate.isCancelled)
            assertFalse(gate.isCompleted)
            val recorded = fakeManager.requestsFor("cancel-me").single()
            assertTrue(recorded.isCancelled)
            assertEquals(1, recorded.startCount)
            assertEquals(0, recorded.completionCount)
            assertEquals(0, recorded.failureCount)

            val manualGate = fakeManager.gate("manual-cancel")
            val manualScope = CoroutineScope(dispatcher + SupervisorJob())
            val manualPainter =
                GlidePainter(
                    requestBuilder = fakeManager.load("manual-cancel"),
                    size = ImmediateGlideSize(GlideSize(32, 32)),
                    scope = manualScope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )
            manualPainter.onRemembered()
            manualGate.awaitStarted()
            manualGate.cancel()
            advanceUntilIdle()

            assertTrue(manualGate.isCancelled)
            assertEquals(GlidePainterStatus.FAILED, manualPainter.status)
            assertTrue(fakeManager.requestsFor("manual-cancel").single().isCancelled)
            manualScope.cancel()
        } finally {
            childScope.cancel()
            fakeManager.tearDown()
        }
    }

    @Test
    fun controlledLoadGate_emitAndComplete_emitsProgressiveThumbnailThenFullsize() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val fakeManager = FakeGlideRequestManager(dispatcher = dispatcher)
        try {
            val thumb = FakePlatformImage(width = 16, height = 16)
            val full = FakePlatformImage(width = 128, height = 128)
            val gate = fakeManager.gate("progressive-gated")

            val collected = mutableListOf<LoadState<PlatformImage>>()
            val collectJob =
                scope.launch {
                    fakeManager.loadFlow("progressive-gated", GlideSize(128, 128)).collect {
                        collected.add(it)
                    }
                }
            gate.awaitStarted()
            runCurrent()

            assertEquals(1, collected.size)
            assertIs<LoadState.Loading>(collected[0])

            gate.emit(thumb, CoreDataSource.DATA_DISK_CACHE)
            runCurrent()
            val thumbState = assertIs<LoadState.Success<PlatformImage>>(collected[1])
            assertSame(thumb, thumbState.value)
            assertEquals(CoreDataSource.DATA_DISK_CACHE, thumbState.dataSource)

            gate.complete(full, CoreDataSource.REMOTE)
            runCurrent()
            val fullState = assertIs<LoadState.Success<PlatformImage>>(collected[2])
            assertSame(full, fullState.value)
            assertEquals(CoreDataSource.REMOTE, fullState.dataSource)
            assertEquals(
                listOf(thumb to CoreDataSource.DATA_DISK_CACHE, full to CoreDataSource.REMOTE),
                gate.emittedResults,
            )
            collectJob.cancel()
        } finally {
            scope.cancel()
            fakeManager.tearDown()
        }
    }

    @Test
    fun progressiveBehavior_emitsAllStepsInFlowAndFinalImageInPainter() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val fakeManager = FakeGlideRequestManager(dispatcher = dispatcher)
        try {
            val thumb = FakePlatformImage(width = 16, height = 16)
            val full = FakePlatformImage(width = 128, height = 128)
            fakeManager.setBehavior(
                "progressive-scripted",
                FakeRequestBehavior.Progressive(
                    FakeRequestBehavior.Progressive.Emission(thumb, CoreDataSource.LOCAL),
                    FakeRequestBehavior.Progressive.Emission(full, CoreDataSource.REMOTE),
                ),
            )
            val flowStates =
                fakeManager.loadFlow("progressive-scripted", GlideSize(128, 128)).take(3).toList()
            assertIs<LoadState.Loading>(flowStates[0])
            assertSame(thumb, assertIs<LoadState.Success<PlatformImage>>(flowStates[1]).value)
            assertSame(full, assertIs<LoadState.Success<PlatformImage>>(flowStates[2]).value)

            val painter =
                GlidePainter(
                    requestBuilder = fakeManager.load("progressive-scripted"),
                    size = ImmediateGlideSize(GlideSize(128, 128)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )
            painter.onRemembered()
            advanceUntilIdle()
            assertSame(full, painter.currentImage)
            painter.onForgotten()
            advanceUntilIdle()
        } finally {
            scope.cancel()
            fakeManager.tearDown()
        }
    }

    @Test
    fun scriptedBehaviors_supportPredicateQueuedAndImmediateFailure() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeManager = FakeGlideRequestManager(dispatcher = dispatcher)
        try {
            val predicateImage = FakePlatformImage(width = 30, height = 30)
            fakeManager.setBehavior(
                predicate = { it is String && it.startsWith("avatar:") },
                behavior =
                    FakeRequestBehavior.ImmediateSuccess(predicateImage, CoreDataSource.REMOTE),
            )

            val avatarResult =
                fakeManager.glideCore.execute(
                    fakeManager.load("avatar:42").buildImageRequest(GlideSize(30, 30))
                )
            val avatarSuccess = assertIs<GlideResult.Success<PlatformImage>>(avatarResult)
            assertSame(predicateImage, avatarSuccess.value)
            assertEquals(CoreDataSource.REMOTE, avatarSuccess.dataSource)
            avatarSuccess.release()

            val retryImage = FakePlatformImage(width = 64, height = 64)
            val transientError = IllegalStateException("Transient 503")
            fakeManager.enqueueBehavior(
                "flaky",
                FakeRequestBehavior.ImmediateFailure(transientError),
                FakeRequestBehavior.ImmediateSuccess(retryImage, CoreDataSource.LOCAL),
            )

            val firstFailure =
                assertIs<GlideResult.Failure>(
                    fakeManager.glideCore.execute(
                        fakeManager.load("flaky").buildImageRequest(GlideSize(64, 64))
                    )
                )
            assertTrue(firstFailure.exception.getRootCauses().contains(transientError))

            val secondSuccess =
                assertIs<GlideResult.Success<PlatformImage>>(
                    fakeManager.glideCore.execute(
                        fakeManager.load("flaky").buildImageRequest(GlideSize(64, 64))
                    )
                )
            assertSame(retryImage, secondSuccess.value)
            assertEquals(CoreDataSource.LOCAL, secondSuccess.dataSource)
            secondSuccess.release()

            val unconfigured =
                fakeManager.glideCore.execute(
                    fakeManager.load("unknown").buildImageRequest(GlideSize(20, 20))
                )
            assertIs<GlideResult.Failure>(unconfigured)
            assertEquals(1, fakeManager.requestsFor("unknown").single().failureCount)
        } finally {
            fakeManager.tearDown()
        }
    }

    @Test
    fun recordedRequests_capturesModelDimensionsConfigCountsAndClear() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val fakeManager = FakeGlideRequestManager(dispatcher = dispatcher)
        try {
            val image = FakePlatformImage(width = 120, height = 90)
            val signature = CoreObjectKey("cache-bust-v2")
            fakeManager.succeed("hero", image, CoreDataSource.LOCAL)

            val painter =
                GlidePainter(
                    requestBuilder =
                        fakeManager
                            .load("hero")
                            .centerCrop()
                            .priority(CorePriority.HIGH)
                            .signature(signature)
                            .skipMemoryCache(true),
                    size = ImmediateGlideSize(GlideSize(120, 90)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )
            painter.onRemembered()
            advanceUntilIdle()

            val recorded = fakeManager.requestsFor("hero").single()
            assertEquals("hero", recorded.model)
            assertEquals(120, recorded.width)
            assertEquals(90, recorded.height)
            assertEquals(GlideSize(120, 90), recorded.size)
            assertEquals(CorePriority.HIGH, recorded.config.priority)
            assertEquals(signature, recorded.config.signature)
            assertEquals(
                CoreDownsampleStrategy.CENTER_OUTSIDE,
                recorded.config.options.get(CoreDownsampleStrategy.OPTION),
            )
            assertFalse(recorded.config.isMemoryCacheable)
            assertEquals(1, recorded.startCount)
            assertEquals(1, recorded.completionCount)
            assertEquals(0, recorded.failureCount)
            assertFalse(recorded.isCancelled)
            assertEquals(CoreDataSource.LOCAL, recorded.dataSource)

            painter.onForgotten()
            advanceUntilIdle()
        } finally {
            scope.cancel()
            fakeManager.tearDown()
        }
    }

    @Test
    fun recordedRequests_tracksNullModelFailureAndClearRecordedRequests() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val fakeManager = FakeGlideRequestManager(dispatcher = dispatcher)
        try {
            val nullPainter =
                GlidePainter(
                    requestBuilder = fakeManager.load(null),
                    size = ImmediateGlideSize(GlideSize(24, 24)),
                    scope = scope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )
            nullPainter.onRemembered()
            advanceUntilIdle()

            val nullRequests = fakeManager.requestsFor(null)
            assertEquals(1, nullRequests.size)
            assertEquals(1, nullRequests.single().failureCount)
            assertEquals(1, fakeManager.recordedRequests.size)

            fakeManager.clearRecordedRequests()
            assertTrue(fakeManager.recordedRequests.isEmpty())

            nullPainter.onForgotten()
            advanceUntilIdle()
        } finally {
            scope.cancel()
            fakeManager.tearDown()
        }
    }

    @Test
    fun tearDown_cancelsPendingGatesAndUnblocksAwaitStartedWithoutLeakingCoroutines() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val fakeManager = FakeGlideRequestManager(dispatcher = dispatcher)

        val activeGate = fakeManager.gate("in-flight")
        val unstartedGate = fakeManager.gate("never-started")

        val painter =
            GlidePainter(
                requestBuilder = fakeManager.load("in-flight"),
                size = ImmediateGlideSize(GlideSize(64, 64)),
                scope = scope,
                lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
            )
        painter.onRemembered()
        activeGate.awaitStarted()

        var awaitStartedCancelled = false
        val waiterJob =
            scope.launch {
                try {
                    unstartedGate.awaitStarted()
                } catch (_: CancellationException) {
                    awaitStartedCancelled = true
                }
            }
        runCurrent()

        fakeManager.tearDown()
        fakeManager.tearDown()
        advanceUntilIdle()

        assertTrue(activeGate.isCancelled)
        assertTrue(unstartedGate.isCancelled)
        assertTrue(awaitStartedCancelled)
        assertTrue(waiterJob.isCompleted)
        scope.cancel()
    }

    @Test
    fun platformImageSubtypes_workAutomaticallyAndWithExplicitMutableTypeHierarchy() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeManager = FakeGlideRequestManager(dispatcher = dispatcher)
        try {
            val autoImage = AutoRegisteredTestImage(width = 72, height = 36)
            fakeManager.succeed("auto-subtype", autoImage, CoreDataSource.LOCAL)

            val autoResult =
                fakeManager.glideCore.execute(
                    fakeManager.load("auto-subtype").buildImageRequest(GlideSize(72, 36))
                )
            val autoSuccess = assertIs<GlideResult.Success<PlatformImage>>(autoResult)
            assertSame(autoImage, autoSuccess.value)
            autoSuccess.release()

            (fakeManager.glideCore.registry.typeHierarchy as? MutableTypeHierarchy)
                ?.registerSubtype(FakePlatformImage::class, PlatformImage::class)
            val explicitImage = FakePlatformImage(width = 40, height = 40)
            fakeManager.succeed("explicit-subtype", explicitImage, CoreDataSource.LOCAL)
            val noOpTransform =
                object : CoreTransformation<PlatformImage> {
                    override fun transform(
                        resource: CoreResource<PlatformImage>,
                        outWidth: Int,
                        outHeight: Int,
                    ): CoreResource<PlatformImage> = resource

                    override fun updateDiskCacheKey(digest: KeyDigest) {
                        digest.updateUtf8("noop-platform-transform")
                    }

                    override fun equals(other: Any?): Boolean = this === other

                    override fun hashCode(): Int = 42
                }
            val request =
                fakeManager
                    .load("explicit-subtype")
                    .requestConfig { transform(PlatformImage::class, noOpTransform) }
                    .buildImageRequest(GlideSize(40, 40))
            val explicitResult = fakeManager.glideCore.execute(request)
            val explicitSuccess = assertIs<GlideResult.Success<PlatformImage>>(explicitResult)
            assertSame(explicitImage, explicitSuccess.value)
            explicitSuccess.release()

            val emptyGate = ControlledLoadGate()
            assertFailsWith<IllegalStateException> { emptyGate.complete() }
            assertNotNull(emptyGate)
        } finally {
            fakeManager.tearDown()
        }
    }

    @Test
    fun defaultNoArgManager_worksWithoutExplicitTestDispatcher() = runTest {
        val fakeManager = FakeGlideRequestManager()
        try {
            val image = FakePlatformImage(width = 50, height = 50)
            fakeManager.succeed("default-dispatch", image, CoreDataSource.LOCAL)
            val result =
                fakeManager.glideCore.execute(
                    fakeManager.load("default-dispatch").buildImageRequest(GlideSize(50, 50))
                )
            val success = assertIs<GlideResult.Success<PlatformImage>>(result)
            assertSame(image, success.value)
            success.release()

            val gate = fakeManager.gate("default-gated")
            val stateDeferred = launch {
                val ready =
                    fakeManager.loadFlow("default-gated", GlideSize(50, 50)).first {
                        it is LoadState.Success
                    }
                val readySuccess = assertIs<LoadState.Success<PlatformImage>>(ready)
                assertSame(image, readySuccess.value)
            }
            gate.awaitStarted()
            gate.complete(image, CoreDataSource.REMOTE)
            stateDeferred.join()
        } finally {
            fakeManager.tearDown()
        }
    }

    private data class FakePlatformImage(
        override val width: Int,
        override val height: Int,
        override val byteSize: Int = width * height * 4,
    ) : PlatformImage

    private data class AutoRegisteredTestImage(
        override val width: Int,
        override val height: Int,
        override val byteSize: Int = width * height * 4,
    ) : PlatformImage

    private class TestMonotonicFrameClock(
        private val currentTimeMillis: () -> Long,
        private val frameDelayMillis: Long = 16L,
    ) : MonotonicFrameClock {
        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
            delay(frameDelayMillis)
            return onFrame(currentTimeMillis() * 1_000_000L)
        }
    }
}
