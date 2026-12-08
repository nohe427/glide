@file:OptIn(ExperimentalCoroutinesApi::class)

package com.bumptech.glide.compose

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModel
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import com.bumptech.glide.core.registry.MutableTypeHierarchy
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.signature.CoreEmptySignature
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

private const val THUMB_MULTIPLIER = 0.25f
private const val SIZE_MULTIPLIER = 0.75f
private const val OVERRIDE_W = 160
private const val OVERRIDE_H = 120
private const val LARGE_DIM = 200
private const val MEDIUM_DIM = 80
private const val SMALL_DIM = 64
private const val THUMB_DIM = 30
private const val TIMEOUT_MS = 4500
private const val TIMEOUT_OTHER_MS = 3200
private const val TIMEOUT_SHORT_MS = 1500

class GlideRequestOptionsTest {
    @Test
    fun glideRequestOptions_defaultsValidationImmutabilityAndToRequestConfig() {
        assertEquals(RequestConfig.DEFAULT, GlideRequestOptions.DEFAULT.toRequestConfig())

        val transform = TestTransformation("blur")
        val customOpt = CoreOption.memory("custom.flag", false)
        val mutableTransforms =
            linkedMapOf<KClass<*>, CoreTransformation<*>>(String::class to transform)
        val mutableExtra = linkedMapOf<CoreOption<*>, Any>(customOpt to true)
        val immutableTransforms = GlideTransformations.of(mutableTransforms)
        val immutableExtra = GlideExtraOptions.of(mutableExtra)
        val thumbList =
            mutableListOf<GlideThumbnail>(
                GlideThumbnail.request("thumb-high"),
                GlideThumbnail.sizeMultiplier(THUMB_MULTIPLIER),
            )
        val thumbChain = GlideThumbnail.chain(thumbList)

        mutableTransforms.clear()
        mutableExtra.clear()
        thumbList.clear()

        assertEquals(1, immutableTransforms.size)
        assertNull(immutableTransforms.asMap() as? MutableMap<*, *>)
        assertEquals(1, immutableExtra.size)
        assertNull(immutableExtra.asMap() as? MutableMap<*, *>)
        assertEquals(2, (thumbChain as GlideThumbnail.Chain).thumbnails.size)

        val built = glideRequestOptions {
            override(OVERRIDE_W, OVERRIDE_H)
            diskCacheStrategy(CoreDiskCacheStrategy.ALL)
            priority(CorePriority.HIGH)
            signature(CoreObjectKey("sig-1"))
            transform(String::class, transform, isScaleOnly = false)
            onlyRetrieveFromCache(true)
            skipMemoryCache(true)
            sizeMultiplier(SIZE_MULTIPLIER)
            timeout(TIMEOUT_MS)
            thumbnail(thumbChain)
            error("err-model") { override(SMALL_DIM, SMALL_DIM) }
            fallback("fallback-model")
            centerCrop()
            clearOnStop(true)
            option(customOpt, true)
        }
        assertBuiltRequestConfig(built.toRequestConfig(), transform, customOpt)
        assertCopyAndValidation(built)
    }

    private fun assertBuiltRequestConfig(
        config: RequestConfig,
        transform: TestTransformation,
        customOpt: CoreOption<Boolean>,
    ) {
        assertEquals(OVERRIDE_W, config.overrideWidth)
        assertEquals(OVERRIDE_H, config.overrideHeight)
        assertEquals(CoreDiskCacheStrategy.ALL, config.diskCacheStrategy)
        assertEquals(CorePriority.HIGH, config.priority)
        assertEquals(CoreObjectKey("sig-1"), config.signature)
        assertEquals(transform, config.transformations[String::class])
        assertTrue(config.isTransformationRequired)
        assertTrue(config.isTransformationAllowed)
        assertFalse(config.isScaleOnlyOrNoTransform)
        assertTrue(config.onlyRetrieveFromCache)
        assertFalse(config.isMemoryCacheable)
        assertEquals(SIZE_MULTIPLIER, config.sizeMultiplier)
        assertEquals(TIMEOUT_MS, config.options.get(GLIDE_TIMEOUT_OPTION))
        assertEquals(
            CoreDownsampleStrategy.CENTER_OUTSIDE,
            config.options.get(CoreDownsampleStrategy.OPTION),
        )
        assertEquals(true, config.options.get(customOpt))
    }

    private fun assertCopyAndValidation(built: GlideRequestOptions) {
        val derived =
            built.copy {
                override(MEDIUM_DIM)
                dontTransform()
                memoryCacheable(true)
            }
        assertEquals(GlideSize(OVERRIDE_W, OVERRIDE_H), built.overrideSize)
        assertEquals(GlideSize(MEDIUM_DIM, MEDIUM_DIM), derived.overrideSize)
        assertFalse(derived.transformations.isAllowed)
        assertTrue(derived.transformations.isEmpty)
        assertFalse(derived.skipMemoryCache)
        assertEquals(
            CoreDownsampleStrategy.NONE,
            derived.toRequestConfig().options.get(CoreDownsampleStrategy.OPTION),
        )

        assertFailsWith<IllegalArgumentException> { glideRequestOptions { sizeMultiplier(-0.1f) } }
        assertFailsWith<IllegalArgumentException> { glideRequestOptions { sizeMultiplier(1.1f) } }
        assertFailsWith<IllegalArgumentException> {
            glideRequestOptions { sizeMultiplier(Float.NaN) }
        }
        assertFailsWith<IllegalArgumentException> { glideRequestOptions { timeout(-1) } }
        assertFailsWith<IllegalArgumentException> { glideRequestOptions { override(0, 10) } }
        assertFailsWith<IllegalArgumentException> { GlideThumbnail.sizeMultiplier(1.5f) }
    }

    @Test
    fun glideRequestOptions_equivalenceAndCompositionPrecedencePreserveDefaults() {
        val core = GlideCore.builder().build()
        try {
            val customOpt = CoreOption.memory("compose.resources.env", "light")
            val managerConfig =
                glideRequestOptions {
                        diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                        option(customOpt, "dark")
                    }
                    .toRequestConfig()
            val manager = GlideRequestManager(core, defaultConfig = managerConfig)

            val optionsA = buildSampleOptions()
            val optionsB = buildSampleOptions()
            assertEquals(optionsA, optionsB)
            assertEquals(optionsA.hashCode(), optionsB.hashCode())
            assertTrue(optionsA.isEquivalentTo(optionsB))

            val appliedA =
                manager.load("main.png").applyContentScale(ContentScale.Crop).apply(optionsA)
            val appliedB =
                manager.load("main.png").applyContentScale(ContentScale.Crop).apply(optionsB)
            assertEquals(appliedA, appliedB)
            assertEquals(appliedA.hashCode(), appliedB.hashCode())
            assertTrue(appliedA.isEquivalentTo(appliedB))

            assertEquals("dark", appliedA.config.options.get(customOpt))
            assertEquals(CoreDiskCacheStrategy.DATA, appliedA.config.diskCacheStrategy)
            assertEquals(
                CoreDownsampleStrategy.CENTER_OUTSIDE,
                appliedA.config.options.get(CoreDownsampleStrategy.OPTION),
            )
            assertEquals(TIMEOUT_OTHER_MS, appliedA.config.options.get(GLIDE_TIMEOUT_OPTION))

            val transformed =
                appliedA
                    .priority(CorePriority.LOW)
                    .override(LARGE_DIM, OVERRIDE_H)
                    .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
            assertEquals(CorePriority.LOW, transformed.config.priority)
            assertEquals(GlideSize(LARGE_DIM, OVERRIDE_H), transformed.overrideSize())
            assertEquals(CoreDiskCacheStrategy.NONE, transformed.config.diskCacheStrategy)

            val modelA = EquivalentTestModel("id", "source-a")
            val modelB = EquivalentTestModel("id", "source-b")
            assertEquals(modelA, modelB)
            assertFalse(
                glideRequestOptions { fallback(modelA) }
                    .isEquivalentTo(glideRequestOptions { fallback(modelB) })
            )
        } finally {
            core.shutdown()
        }
    }

    private fun buildSampleOptions(): GlideRequestOptions = glideRequestOptions {
        override(OVERRIDE_H, SMALL_DIM)
        priority(CorePriority.HIGH)
        thumbnail("thumb.png") { override(THUMB_DIM, THUMB_DIM) }
        error("error.png")
        fallback("fallback.png")
        timeout(TIMEOUT_OTHER_MS)
    }

    @Test
    fun composeRecomposition_equivalentOptionsAndChangingCallbacksTriggerZeroRestarts() = runTest {
        val fixture = OptionsTestFixture(testScheduler)
        val gate = CompletableDeferred<Unit>()
        try {
            val state = CallbackStabilityState()
            val model = TestImageModel(id = "recompose", width = 100, height = 100, gate = gate)
            val optionsA = buildRecomposeOptions()
            val builderA = fixture.manager.load(model).apply(optionsA)
            val painter =
                GlidePainter(
                    requestBuilder = builderA,
                    size = ImmediateGlideSize(GlideSize(100, 100)),
                    scope = fixture.scope,
                    lifecycleState = fixture.lifecycleState,
                    onStateProvider = state.onStateProvider,
                    onSuccessProvider = state.onSuccessProvider,
                )
            painter.onRemembered()
            testScheduler.runCurrent()
            assertEquals(listOf<Pair<Int, RequestState>>(0 to RequestState.Loading), state.states)
            assertEquals(1, fixture.tracker.fetchCount)

            // Simulate recomposition mid-load with equal GlideRequestOptions and fresh lambdas.
            val optionsB = buildRecomposeOptions()
            val builderB = fixture.manager.load(model).apply(optionsB)
            assertEquals(optionsA, optionsB)
            assertEquals(builderA, builderB)
            assertTrue(builderA.isEquivalentTo(builderB))
            state.rotateCallbacks(nextTick = 1)
            testScheduler.runCurrent()
            assertEquals(1, fixture.tracker.fetchCount)
            assertEquals(0, fixture.tracker.cancelCount)
            assertEquals(listOf<Pair<Int, RequestState>>(0 to RequestState.Loading), state.states)

            verifyCompletionAndOptionChangeReload(fixture, model, builderA, painter, gate, state)
        } finally {
            gate.complete(Unit)
            fixture.close()
        }
    }

    @Suppress("LongParameterList")
    private fun verifyCompletionAndOptionChangeReload(
        fixture: OptionsTestFixture,
        model: TestImageModel,
        builderA: GlideRequestBuilder,
        painter: GlidePainter,
        gate: CompletableDeferred<Unit>,
        state: CallbackStabilityState,
    ) {
        gate.complete(Unit)
        fixture.scheduler.advanceUntilIdle()
        val success = assertIs<RequestState.Success>(painter.requestState)
        assertEquals(CoreDataSource.LOCAL, success.dataSource)
        assertEquals(listOf(0 to RequestState.Loading, 1 to success), state.states)
        assertEquals(listOf(1 to success), state.successes)

        // Swapping lambdas after completion must trigger zero reloads or duplicate emissions.
        state.rotateCallbacks(nextTick = 2)
        fixture.scheduler.runCurrent()
        assertEquals(1, fixture.tracker.fetchCount)
        assertEquals(listOf(0 to RequestState.Loading, 1 to success), state.states)
        assertEquals(listOf(1 to success), state.successes)

        // Changing an option produces a non-equivalent builder and reloads cleanly.
        val updatedBuilder =
            fixture.manager
                .load(model)
                .apply(buildRecomposeOptions().copy { priority(CorePriority.LOW) })
        assertFalse(builderA.isEquivalentTo(updatedBuilder))
        painter.onForgotten()
        val reloaded = fixture.createPainter(builder = updatedBuilder, width = 100, height = 100)
        reloaded.onRemembered()
        fixture.scheduler.advanceUntilIdle()
        assertEquals(2, fixture.tracker.fetchCount)
        assertEquals(GlidePainterStatus.SUCCEEDED, reloaded.status)
        reloaded.onForgotten()
        fixture.scheduler.advanceUntilIdle()
        assertEquals(fixture.tracker.decodeCount, fixture.tracker.recycledCount)
    }

    private class CallbackStabilityState {
        val states = mutableListOf<Pair<Int, RequestState>>()
        val successes = mutableListOf<Pair<Int, RequestState.Success>>()
        private var currentStateCb: (RequestState) -> Unit = { states.add(0 to it) }
        private var currentSuccessCb: (RequestState.Success) -> Unit = { successes.add(0 to it) }
        val onStateProvider: MutableState<((RequestState) -> Unit)?> =
            mutableStateOf(currentStateCb)
        val onSuccessProvider: MutableState<((RequestState.Success) -> Unit)?> =
            mutableStateOf(currentSuccessCb)

        fun rotateCallbacks(nextTick: Int) {
            val nextStateCb: (RequestState) -> Unit = { states.add(nextTick to it) }
            val nextSuccessCb: (RequestState.Success) -> Unit = { successes.add(nextTick to it) }
            assertTrue(currentStateCb !== nextStateCb)
            assertTrue(currentSuccessCb !== nextSuccessCb)
            currentStateCb = nextStateCb
            currentSuccessCb = nextSuccessCb
            onStateProvider.value = nextStateCb
            onSuccessProvider.value = nextSuccessCb
        }
    }

    private fun buildRecomposeOptions(): GlideRequestOptions = glideRequestOptions {
        override(100, 100)
        diskCacheStrategy(CoreDiskCacheStrategy.NONE)
        skipMemoryCache(true)
        priority(CorePriority.HIGH)
        timeout(TIMEOUT_SHORT_MS)
    }

    @Test
    fun errorRequest_runsOnPrimaryFailureAndRecoversWhenValid() = runTest {
        val fixture = OptionsTestFixture(testScheduler)
        try {
            val failingPrimary = TestImageModel(id = "bad-primary", shouldFail = true)
            val goodError =
                TestImageModel(
                    id = "good-error",
                    width = SMALL_DIM,
                    height = 48,
                    dataSource = CoreDataSource.LOCAL,
                )
            val options = glideRequestOptions {
                override(SMALL_DIM, 48)
                diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                skipMemoryCache(true)
                error(goodError) { override(SMALL_DIM, 48) }
            }
            val callbacks = mutableListOf<RequestState>()
            val successes = mutableListOf<RequestState.Success>()
            val errors = mutableListOf<RequestState.Failure>()
            val painter =
                fixture.createPainter(
                    builder = fixture.manager.load(failingPrimary).apply(options),
                    width = SMALL_DIM,
                    height = 48,
                    failurePainter = ColorPainter(Color.Red),
                    hasExplicitFailurePlaceholder = true,
                    callbacks = PainterCallbacks(callbacks, successes, errors),
                )
            painter.onRemembered()
            advanceUntilIdle()

            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            val success = assertIs<RequestState.Success>(painter.requestState)
            assertEquals(CoreDataSource.LOCAL, success.dataSource)
            assertEquals(listOf(RequestState.Loading, success), callbacks)
            assertEquals(listOf(success), successes)
            assertTrue(errors.isEmpty())
            painter.onForgotten()
            advanceUntilIdle()
        } finally {
            fixture.close()
        }
    }

    @Test
    fun errorRequest_explicitFailureOverridesOnDoubleFailureAndTokenPrecedenceHolds() = runTest {
        val fixture = OptionsTestFixture(testScheduler)
        try {
            val failingPrimary = TestImageModel(id = "bad-primary-2", shouldFail = true)
            val failingError = TestImageModel(id = "bad-error", shouldFail = true)
            val failurePlaceholder = ColorPainter(Color.Red)
            val errors = mutableListOf<RequestState.Failure>()
            val painter =
                fixture.createPainter(
                    builder =
                        fixture.manager
                            .load(failingPrimary)
                            .override(SMALL_DIM, 48)
                            .error(failingError),
                    width = SMALL_DIM,
                    height = 48,
                    failurePainter = failurePlaceholder,
                    hasExplicitFailurePlaceholder = true,
                    callbacks = PainterCallbacks(errors = errors),
                )
            painter.onRemembered()
            advanceUntilIdle()

            assertEquals(GlidePainterStatus.FAILED, painter.status)
            assertSame(failurePlaceholder, painter.activeDelegatePainter)
            assertNull(painter.currentImage)
            assertEquals(1, errors.size)
            painter.onForgotten()
            advanceUntilIdle()

            verifyErrorTokenPrecedence(fixture.manager, failingPrimary, failurePlaceholder)
        } finally {
            fixture.close()
        }
    }

    private fun verifyErrorTokenPrecedence(
        manager: GlideRequestManager,
        failingPrimary: TestImageModel,
        failurePlaceholder: ColorPainter,
    ) {
        val tokenPainter = ColorPainter(Color.Yellow)
        val builderWithToken = manager.load(failingPrimary).requestConfig { error(tokenPainter) }
        val (resolvedExplicit, hasExplicit) =
            resolveBuilderFailurePainter(true, failurePlaceholder, builderWithToken, null)
        assertSame(failurePlaceholder, resolvedExplicit)
        assertTrue(hasExplicit)

        val (resolvedNullOverride, hasNullOverride) =
            resolveBuilderFailurePainter(true, null, builderWithToken, null)
        assertNull(resolvedNullOverride)
        assertTrue(hasNullOverride)

        val (resolvedToken, hasToken) =
            resolveBuilderFailurePainter(false, null, builderWithToken, null)
        assertSame(tokenPainter, resolvedToken)
        assertTrue(hasToken)
    }

    @Test
    fun nullModelAndFallbackModel_invokeFallbackWhenNullAndHandleAbsenceOrFailureSafely() =
        runTest {
            val fixture = OptionsTestFixture(testScheduler)
            try {
                val goodFallback =
                    TestImageModel(
                        id = "null-fallback-ok",
                        width = 48,
                        height = 48,
                        dataSource = CoreDataSource.DATA_DISK_CACHE,
                    )
                val badFallback = TestImageModel(id = "null-fallback-fail", shouldFail = true)

                val okState = runNullFallbackLoad(fixture, null, goodFallback)
                assertEquals(GlidePainterStatus.SUCCEEDED, okState.first)
                val success = assertIs<RequestState.Success>(okState.second)
                assertEquals(CoreDataSource.DATA_DISK_CACHE, success.dataSource)

                val failFallback = runNullFallbackLoad(fixture, null, badFallback)
                assertEquals(GlidePainterStatus.FAILED, failFallback.first)
                assertIs<RequestState.Failure>(failFallback.second)

                val bareNull = runNullFallbackLoad(fixture, null, null)
                assertEquals(GlidePainterStatus.FAILED, bareNull.first)
                assertIs<CoreGlideException>(
                    assertIs<RequestState.Failure>(bareNull.second).throwable
                )

                // Non-null model failing must NOT invoke fallbackModel.
                val nonNullFail =
                    runNullFallbackLoad(
                        fixture,
                        TestImageModel(id = "non-null-bad", shouldFail = true),
                        goodFallback,
                    )
                assertEquals(GlidePainterStatus.FAILED, nonNullFail.first)
                assertIs<RequestState.Failure>(nonNullFail.second)
            } finally {
                fixture.close()
            }
        }

    private fun runNullFallbackLoad(
        fixture: OptionsTestFixture,
        model: Any?,
        fallbackModel: Any?,
    ): Pair<GlidePainterStatus, RequestState> {
        val options = glideRequestOptions {
            override(48, 48)
            fallback(fallbackModel)
        }
        val painter =
            fixture.createPainter(
                builder = fixture.manager.load(model).apply(options),
                width = 48,
                height = 48,
                failurePainter = ColorPainter(Color.Red),
                hasExplicitFailurePlaceholder = true,
            )
        painter.onRemembered()
        fixture.scheduler.advanceUntilIdle()
        val result = painter.status to painter.requestState
        painter.onForgotten()
        fixture.scheduler.advanceUntilIdle()
        return result
    }

    @Test
    fun nullModel_callbacksFireLoadingThenSingleFailureAndZeroFetchRestarts() = runTest {
        val fixture = OptionsTestFixture(testScheduler)
        try {
            val states = mutableListOf<RequestState>()
            val successes = mutableListOf<RequestState.Success>()
            val failures = mutableListOf<RequestState.Failure>()
            val callbacks = PainterCallbacks(states, successes, failures)
            val painter =
                fixture.createPainter(
                    builder =
                        fixture.manager
                            .load(null)
                            .apply(glideRequestOptions { override(32, 32) })
                            .diskCacheStrategy(CoreDiskCacheStrategy.NONE),
                    width = 32,
                    height = 32,
                    callbacks = callbacks,
                )

            painter.onRemembered()
            advanceUntilIdle()

            assertEquals(GlidePainterStatus.FAILED, painter.status)
            assertEquals(0, fixture.tracker.fetchCount)
            assertEquals(2, states.size)
            assertIs<RequestState.Loading>(states[0])
            val failure = assertIs<RequestState.Failure>(states[1])
            assertIs<CoreGlideException>(failure.throwable)
            assertTrue(successes.isEmpty())
            assertEquals(listOf(failure), failures)

            // Swapping callback lambdas after failure triggers no extra emissions or fetches.
            val replacementStateCb: (RequestState) -> Unit = { states.add(it) }
            val replacementErrorCb: (RequestState.Failure) -> Unit = { failures.add(it) }
            callbacks.onStateProvider.value = replacementStateCb
            callbacks.onErrorProvider.value = replacementErrorCb
            testScheduler.runCurrent()
            assertEquals(2, states.size)
            assertEquals(1, failures.size)
            assertEquals(0, fixture.tracker.fetchCount)

            painter.onForgotten()
            advanceUntilIdle()
        } finally {
            fixture.close()
        }
    }

    @Test
    fun inspectionMode_previewPlaceholderPrecedenceAndClearOnStopLifecycle() = runTest {
        val loadingPlaceholder = placeholder(Color.Blue)
        val failurePlaceholder = placeholder(Color.Red)
        assertSame(
            loadingPlaceholder,
            resolvePreviewPlaceholder(loadingPlaceholder, failurePlaceholder),
        )
        assertSame(failurePlaceholder, resolvePreviewPlaceholder(null, failurePlaceholder))
        assertNull(resolvePreviewPlaceholder(null, null))

        val fixture = OptionsTestFixture(testScheduler)
        try {
            val model = TestImageModel(id = "clear-on-stop", width = 40, height = 40)
            val painter =
                fixture.createPainter(
                    builder =
                        fixture.manager
                            .load(model)
                            .apply(
                                glideRequestOptions {
                                    override(40, 40)
                                    skipMemoryCache(true)
                                    clearOnStop(true)
                                }
                            ),
                    width = 40,
                    height = 40,
                )
            painter.onRemembered()
            advanceUntilIdle()
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertEquals(1, fixture.tracker.fetchCount)

            fixture.lifecycleState.setClearScopeStatus(GlideLifecycleStatus.STOPPED)
            advanceUntilIdle()
            assertEquals(GlidePainterStatus.CLEARED, painter.status)
            assertEquals(1, fixture.tracker.recycledCount)

            painter.onForgotten()
            advanceUntilIdle()
        } finally {
            fixture.close()
        }
    }

    @Test
    fun builderThumbnailErrorFallback_nonBuilderModelsCloneParentOptionsWithoutChains() {
        val core = GlideCore.builder().build()
        try {
            val manager = GlideRequestManager(core)
            val sig = CoreObjectKey("sig-parent")
            val parent = createConfiguredParentBuilder(manager, sig)

            verifyDirectChildModelCloning(parent, manager)
            verifySpecChildOptionInheritance(parent, sig)
        } finally {
            core.shutdown()
        }
    }

    private fun createConfiguredParentBuilder(
        manager: GlideRequestManager,
        sig: CoreObjectKey,
    ): GlideRequestBuilder =
        manager
            .load("full.png")
            .override(OVERRIDE_W, OVERRIDE_H)
            .centerCrop()
            .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
            .priority(CorePriority.LOW)
            .signature(sig)
            .skipMemoryCache(true)
            .onlyRetrieveFromCache(true)
            .sizeMultiplier(SIZE_MULTIPLIER)
            .timeout(TIMEOUT_MS)
            .transform(String::class, TestTransformation("parent-tx"), isScaleOnly = false)
            .option(CoreOption.memory("parent.opt", "unset"), "custom-value")
            .clearOnStop(true)

    private fun verifyDirectChildModelCloning(
        parent: GlideRequestBuilder,
        manager: GlideRequestManager,
    ) {
        val combined = parent.thumbnail("thumb.png").error("err.png").fallback("fallback.png")
        val thumbBuilder = assertNotNull(combined.thumbnailBuilder)
        val errorBuilder = assertNotNull(combined.errorBuilder)
        val fallbackBuilder = assertNotNull(combined.fallbackBuilder)

        assertEquals("thumb.png", thumbBuilder.model)
        assertEquals("err.png", errorBuilder.model)
        assertEquals("fallback.png", fallbackBuilder.model)
        assertEquals(parent.config, thumbBuilder.config)
        assertEquals(parent.config, errorBuilder.config)
        assertEquals(parent.config, fallbackBuilder.config)
        assertEquals(parent.hasExplicitOverride, thumbBuilder.hasExplicitOverride)
        assertEquals(parent.hasExplicitPriority, thumbBuilder.hasExplicitPriority)
        for (child in listOf(thumbBuilder, errorBuilder, fallbackBuilder)) {
            assertNull(child.thumbnailBuilder)
            assertNull(child.errorBuilder)
            assertNull(child.fallbackBuilder)
        }

        val fitParent = manager.load("full.png").fitCenter()
        assertNotEquals(parent.thumbnail("thumb.png"), fitParent.thumbnail("thumb.png"))
        assertFalse(parent.thumbnail("thumb.png").isEquivalentTo(fitParent.thumbnail("thumb.png")))
        assertNotEquals(
            manager.load(null).centerCrop().fallback("fb.png"),
            manager.load(null).fitCenter().fallback("fb.png"),
        )
    }

    private fun verifySpecChildOptionInheritance(parent: GlideRequestBuilder, sig: CoreObjectKey) {
        val fromSpec =
            parent.apply(
                glideRequestOptions {
                    thumbnail("spec-thumb.png") { override(THUMB_DIM, THUMB_DIM) }
                    error("spec-err.png")
                    fallback("spec-fb.png")
                }
            )
        val specThumb = assertNotNull(fromSpec.thumbnailBuilder)
        assertEquals("spec-thumb.png", specThumb.model)
        assertEquals(GlideSize(THUMB_DIM, THUMB_DIM), specThumb.overrideSize())
        assertEquals(CoreDiskCacheStrategy.DATA, specThumb.config.diskCacheStrategy)
        assertEquals(
            CoreDownsampleStrategy.CENTER_OUTSIDE,
            specThumb.config.options.get(CoreDownsampleStrategy.OPTION),
        )
        assertEquals(sig, specThumb.config.signature)
        assertEquals(CorePriority.LOW, specThumb.config.priority)
        assertEquals(parent.config, assertNotNull(fromSpec.errorBuilder).config)
        assertEquals(parent.config, assertNotNull(fromSpec.fallbackBuilder).config)
    }
}

@Suppress("MagicNumber")
class GlideRequestOptionsDefaultsOverrideTest {
    @Test
    fun explicitDefaults_resetCustomManagerDefaultConfigWhileUnsetFieldsStayUntouched() {
        val core = GlideCore.builder().build()
        try {
            val defaultSig = CoreObjectKey("custom-default-sig")
            val defaultTransform = TestTransformation("default-tx")
            val customDefaults =
                RequestConfig.builder()
                    .override(120, 90)
                    .diskCacheStrategy(CoreDiskCacheStrategy.ALL)
                    .priority(CorePriority.HIGH)
                    .signature(defaultSig)
                    .transform(String::class, defaultTransform)
                    .onlyRetrieveFromCache(true)
                    .skipMemoryCache(true)
                    .sizeMultiplier(0.5f)
                    .option(GLIDE_TIMEOUT_OPTION, 5000)
                    .option(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.CENTER_OUTSIDE)
                    .build()
            val manager = GlideRequestManager(core, customDefaults)

            val unsetBuilder =
                manager.load("https://example.com/item.png").apply(glideRequestOptions {})
            assertEquals(customDefaults, unsetBuilder.config)
            assertEquals(GlideSize(120, 90), unsetBuilder.overrideSize())

            val partialOptions = glideRequestOptions {
                priority(CorePriority.NORMAL)
                onlyRetrieveFromCache(false)
            }
            val partialApplied = manager.load("https://example.com/item.png").apply(partialOptions)
            assertEquals(CorePriority.NORMAL, partialApplied.config.priority)
            assertFalse(partialApplied.config.onlyRetrieveFromCache)
            assertEquals(CoreDiskCacheStrategy.ALL, partialApplied.config.diskCacheStrategy)
            assertFalse(partialApplied.config.isMemoryCacheable)
            assertEquals(0.5f, partialApplied.config.sizeMultiplier)
            assertEquals(defaultSig, partialApplied.config.signature)
            assertEquals(defaultTransform, partialApplied.config.transformations[String::class])
            assertEquals(GlideSize(120, 90), partialApplied.overrideSize())

            val resetAll = glideRequestOptions {
                override(null)
                diskCacheStrategy(CoreDiskCacheStrategy.AUTOMATIC)
                memoryCacheable(true)
                priority(CorePriority.NORMAL)
                onlyRetrieveFromCache(false)
                sizeMultiplier(1f)
                signature(CoreEmptySignature)
                transformations(GlideTransformations.EMPTY)
                timeout(2500)
                downsample(CoreDownsampleStrategy.DEFAULT)
            }
            assertResetToStandardDefaults(
                manager.load("https://example.com/item.png").apply(resetAll)
            )
            assertResetToStandardDefaults(
                resetAll.applyTo(manager.load("https://example.com/item.png"))
            )
        } finally {
            core.shutdown()
        }
    }

    private fun assertResetToStandardDefaults(result: GlideRequestBuilder) {
        assertNull(result.overrideSize())
        assertEquals(CoreTarget.SIZE_ORIGINAL, result.config.overrideWidth)
        assertEquals(CoreTarget.SIZE_ORIGINAL, result.config.overrideHeight)
        assertEquals(CoreDiskCacheStrategy.AUTOMATIC, result.config.diskCacheStrategy)
        assertTrue(result.config.isMemoryCacheable)
        assertEquals(CorePriority.NORMAL, result.config.priority)
        assertFalse(result.config.onlyRetrieveFromCache)
        assertEquals(1f, result.config.sizeMultiplier)
        assertEquals(CoreEmptySignature, result.config.signature)
        assertTrue(result.config.transformations.isEmpty())
        assertTrue(result.config.isTransformationAllowed)
        assertFalse(result.config.isTransformationRequired)
        assertTrue(result.config.isScaleOnlyOrNoTransform)
        assertEquals(2500, result.config.options.get(GLIDE_TIMEOUT_OPTION))
        assertEquals(
            CoreDownsampleStrategy.DEFAULT,
            result.config.options.get(CoreDownsampleStrategy.OPTION),
        )
    }

    @Test
    fun customDefaultDontTransform_reenabledByExplicitEmptyTransformationsOnly() {
        val core = GlideCore.builder().build()
        try {
            val customDefaults = RequestConfig.builder().dontTransform().build()
            val manager = GlideRequestManager(core, customDefaults)

            val preserved =
                manager
                    .load("https://example.com/a.png")
                    .apply(glideRequestOptions { priority(CorePriority.LOW) })
            assertFalse(preserved.config.isTransformationAllowed)

            val reenabled =
                manager
                    .load("https://example.com/a.png")
                    .apply(glideRequestOptions { transformations(GlideTransformations.EMPTY) })
            assertTrue(reenabled.config.isTransformationAllowed)
            assertTrue(reenabled.config.transformations.isEmpty())
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun builderLevelFields_explicitClearResetsAndUnsetPreserves() {
        val core = GlideCore.builder().build()
        try {
            val manager = GlideRequestManager(core)
            val base =
                manager
                    .load("https://example.com/main.png")
                    .clearOnStop(true)
                    .thumbnail("https://example.com/thumb.png")
                    .error("https://example.com/err.png")
                    .fallback("https://example.com/fb.png")

            val kept = base.apply(glideRequestOptions { priority(CorePriority.HIGH) })
            assertTrue(kept.clearOnStop)
            assertNotNull(kept.thumbnailBuilder)
            assertNotNull(kept.errorBuilder)
            assertNotNull(kept.fallbackBuilder)

            val cleared =
                base.apply(
                    glideRequestOptions {
                        clearOnStop(false)
                        thumbnail(null)
                        error(null)
                        fallback(null)
                    }
                )
            assertFalse(cleared.clearOnStop)
            assertNull(cleared.thumbnailBuilder)
            assertNull(cleared.errorBuilder)
            assertNull(cleared.fallbackBuilder)
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun equalityHashCodeAndEquivalence_distinguishUnsetDefaultFromExplicitDefaultAssignment() {
        val emptyBuilt = glideRequestOptions {}
        assertEquals(GlideRequestOptions.DEFAULT, emptyBuilt)
        assertEquals(GlideRequestOptions.DEFAULT.hashCode(), emptyBuilt.hashCode())
        assertTrue(GlideRequestOptions.DEFAULT.isEquivalentTo(emptyBuilt))

        val explicitAutoA = glideRequestOptions {
            diskCacheStrategy(CoreDiskCacheStrategy.AUTOMATIC)
            memoryCacheable(true)
        }
        val explicitAutoB = glideRequestOptions {
            memoryCacheable(true)
            diskCacheStrategy(CoreDiskCacheStrategy.AUTOMATIC)
        }
        assertEquals(explicitAutoA, explicitAutoB)
        assertEquals(explicitAutoA.hashCode(), explicitAutoB.hashCode())
        assertTrue(explicitAutoA.isEquivalentTo(explicitAutoB))
        assertNotEquals(GlideRequestOptions.DEFAULT, explicitAutoA)
        assertFalse(GlideRequestOptions.DEFAULT.isEquivalentTo(explicitAutoA))
        assertFalse(explicitAutoA.isEquivalentTo(GlideRequestOptions.DEFAULT))

        val directConstructed = GlideRequestOptions(priority = CorePriority.HIGH)
        val builderConstructed = glideRequestOptions { priority(CorePriority.HIGH) }
        assertEquals(builderConstructed, directConstructed)
        assertEquals(builderConstructed.hashCode(), directConstructed.hashCode())

        val copyDerived = explicitAutoA.copy { priority(CorePriority.LOW) }
        val explicitCombined = glideRequestOptions {
            diskCacheStrategy(CoreDiskCacheStrategy.AUTOMATIC)
            memoryCacheable(true)
            priority(CorePriority.LOW)
        }
        assertEquals(explicitCombined, copyDerived)
        assertEquals(explicitCombined.hashCode(), copyDerived.hashCode())
        assertEquals(RequestConfig.DEFAULT, GlideRequestOptions.DEFAULT.toRequestConfig())
    }
}

class GlideThumbnailChainingTest {
    @Test
    fun thumbnailChaining_thumbCompletesBeforePrimaryRendersImmediatelyWhileKeepingLoading() =
        runTest {
            val fixture = OptionsTestFixture(testScheduler)
            val thumbGate = CompletableDeferred<Unit>()
            val primaryGate = CompletableDeferred<Unit>()
            try {
                val stateEvents = mutableListOf<RequestState>()
                val successEvents = mutableListOf<RequestState.Success>()
                val errorEvents = mutableListOf<RequestState.Failure>()
                val loadingPainter = ColorPainter(Color.Gray)
                val painter =
                    createThumbThenPrimaryPainter(
                        fixture,
                        thumbGate,
                        primaryGate,
                        loadingPainter,
                        PainterCallbacks(stateEvents, successEvents, errorEvents),
                    )
                painter.onRemembered()
                testScheduler.runCurrent()
                assertSame(loadingPainter, painter.activeDelegatePainter)

                thumbGate.complete(Unit)
                advanceUntilIdle()
                assertEquals(GlidePainterStatus.RUNNING, painter.status)
                assertIs<RequestState.Loading>(painter.requestState)
                assertEquals(THUMB_DIM, assertNotNull(painter.currentImage).width)
                assertEquals(listOf<RequestState>(RequestState.Loading), stateEvents)
                assertTrue(successEvents.isEmpty())

                primaryGate.complete(Unit)
                advanceUntilIdle()
                assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
                val success = assertIs<RequestState.Success>(painter.requestState)
                assertEquals(CoreDataSource.REMOTE, success.dataSource)
                assertEquals(OVERRIDE_W, assertNotNull(painter.currentImage).width)
                assertEquals(listOf(RequestState.Loading, success), stateEvents)
                assertEquals(listOf(success), successEvents)
                assertTrue(errorEvents.isEmpty())

                painter.onForgotten()
                advanceUntilIdle()
                assertEquals(2, fixture.tracker.recycledCount)
            } finally {
                thumbGate.complete(Unit)
                primaryGate.complete(Unit)
                fixture.close()
            }
        }

    private fun createThumbThenPrimaryPainter(
        fixture: OptionsTestFixture,
        thumbGate: CompletableDeferred<Unit>,
        primaryGate: CompletableDeferred<Unit>,
        loadingPainter: Painter,
        callbacks: PainterCallbacks,
    ): GlidePainter {
        val thumbModel =
            TestImageModel(
                "thumb",
                THUMB_DIM,
                THUMB_DIM,
                CoreDataSource.DATA_DISK_CACHE,
                false,
                thumbGate,
            )
        val primaryModel =
            TestImageModel(
                "full",
                OVERRIDE_W,
                OVERRIDE_H,
                CoreDataSource.REMOTE,
                false,
                primaryGate,
            )
        val options = glideRequestOptions {
            override(OVERRIDE_W, OVERRIDE_H)
            diskCacheStrategy(CoreDiskCacheStrategy.NONE)
            skipMemoryCache(true)
            thumbnail(thumbModel) {
                override(THUMB_DIM, THUMB_DIM)
                diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                skipMemoryCache(true)
            }
        }
        return fixture.createPainter(
            builder = fixture.manager.load(primaryModel).apply(options),
            width = OVERRIDE_W,
            height = OVERRIDE_H,
            loadingPainter = loadingPainter,
            callbacks = callbacks,
        )
    }

    @Test
    fun thumbnailChaining_primaryCompletesFirstDiscardsLateThumbnailWithoutRegression() = runTest {
        val fixture = OptionsTestFixture(testScheduler)
        val thumbGate = CompletableDeferred<Unit>()
        val primaryGate = CompletableDeferred<Unit>()
        try {
            val thumbModel =
                TestImageModel(id = "late-thumb", width = 16, height = 16, gate = thumbGate)
            val primaryModel =
                TestImageModel(
                    id = "fast-full",
                    width = LARGE_DIM,
                    height = 100,
                    dataSource = CoreDataSource.LOCAL,
                    gate = primaryGate,
                )
            val painter =
                fixture.createPainter(
                    builder =
                        fixture.manager
                            .load(primaryModel)
                            .override(LARGE_DIM, 100)
                            .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                            .skipMemoryCache(true)
                            .thumbnail(
                                fixture.manager
                                    .load(thumbModel)
                                    .override(16, 16)
                                    .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                                    .skipMemoryCache(true)
                            ),
                    width = LARGE_DIM,
                    height = 100,
                )

            painter.onRemembered()
            testScheduler.runCurrent()

            primaryGate.complete(Unit)
            advanceUntilIdle()
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertEquals(LARGE_DIM, assertNotNull(painter.currentImage).width)
            val fullDelegate = assertNotNull(painter.activeDelegatePainter)

            thumbGate.complete(Unit)
            advanceUntilIdle()
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertEquals(LARGE_DIM, assertNotNull(painter.currentImage).width)
            assertSame(fullDelegate, painter.activeDelegatePainter)

            painter.onForgotten()
            advanceUntilIdle()
            assertEquals(fixture.tracker.decodeCount, fixture.tracker.recycledCount)
        } finally {
            thumbGate.complete(Unit)
            primaryGate.complete(Unit)
            fixture.close()
        }
    }

    @Test
    fun thumbnailChaining_thumbSucceedsThenPrimaryFailsPreservesThumbUnlessFailureOverrides() =
        runTest {
            val fixture = OptionsTestFixture(testScheduler)
            try {
                val loadingPainter = ColorPainter(Color.Gray)
                val failurePainter = ColorPainter(Color.Red)

                verifyThumbThenPrimaryFailure(
                    fixture = fixture,
                    loadingPainter = loadingPainter,
                    failurePainter = loadingPainter,
                    hasExplicitFailurePlaceholder = false,
                    expectPreservedThumb = true,
                )
                verifyThumbThenPrimaryFailure(
                    fixture = fixture,
                    loadingPainter = loadingPainter,
                    failurePainter = failurePainter,
                    hasExplicitFailurePlaceholder = true,
                    expectPreservedThumb = false,
                )
                assertEquals(fixture.tracker.decodeCount, fixture.tracker.recycledCount)
            } finally {
                fixture.close()
            }
        }

    private fun verifyThumbThenPrimaryFailure(
        fixture: OptionsTestFixture,
        loadingPainter: ColorPainter,
        failurePainter: ColorPainter,
        hasExplicitFailurePlaceholder: Boolean,
        expectPreservedThumb: Boolean,
    ) {
        val thumbGate = CompletableDeferred<Unit>()
        val primaryGate = CompletableDeferred<Unit>()
        val thumb = TestImageModel("t-$expectPreservedThumb", 32, 32, gate = thumbGate)
        val primary =
            TestImageModel(
                "p-$expectPreservedThumb",
                100,
                100,
                shouldFail = true,
                gate = primaryGate,
            )
        val errors = mutableListOf<RequestState.Failure>()
        val builder =
            fixture.manager
                .load(primary)
                .override(100, 100)
                .skipMemoryCache(true)
                .thumbnail(fixture.manager.load(thumb).override(32, 32).skipMemoryCache(true))
        val painter =
            fixture.createPainter(
                builder = builder,
                width = 100,
                height = 100,
                loadingPainter = loadingPainter,
                failurePainter = failurePainter,
                hasExplicitFailurePlaceholder = hasExplicitFailurePlaceholder,
                callbacks = PainterCallbacks(errors = errors),
            )
        try {
            painter.onRemembered()
            fixture.scheduler.runCurrent()

            thumbGate.complete(Unit)
            fixture.scheduler.advanceUntilIdle()
            val thumbDelegate = assertNotNull(painter.activeDelegatePainter)
            assertEquals(32, assertNotNull(painter.currentImage).width)

            primaryGate.complete(Unit)
            fixture.scheduler.advanceUntilIdle()
            assertEquals(GlidePainterStatus.FAILED, painter.status)
            val failure = assertIs<RequestState.Failure>(painter.requestState)
            assertIs<CoreGlideException>(failure.throwable)
            assertEquals(listOf(failure), errors)
            assertSame(
                if (expectPreservedThumb) thumbDelegate else failurePainter,
                painter.activeDelegatePainter,
            )
            assertEquals(if (expectPreservedThumb) 32 else null, painter.currentImage?.width)

            painter.onForgotten()
            fixture.scheduler.advanceUntilIdle()
        } finally {
            thumbGate.complete(Unit)
            primaryGate.complete(Unit)
        }
    }

    @Test
    fun thumbnailChaining_failingThumbnailDoesNotFailRunningPrimary() = runTest {
        val fixture = OptionsTestFixture(testScheduler)
        try {
            val failingThumb = TestImageModel(id = "bad-thumb", shouldFail = true)
            val goodFull = TestImageModel(id = "ok-full", width = 90, height = 90)
            val errors = mutableListOf<RequestState.Failure>()
            val painter =
                fixture.createPainter(
                    builder =
                        fixture.manager
                            .load(goodFull)
                            .override(90, 90)
                            .skipMemoryCache(true)
                            .thumbnail(fixture.manager.load(failingThumb).override(20, 20)),
                    width = 90,
                    height = 90,
                    callbacks = PainterCallbacks(errors = errors),
                )
            painter.onRemembered()
            advanceUntilIdle()
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertTrue(errors.isEmpty())
            painter.onForgotten()
            advanceUntilIdle()
        } finally {
            fixture.close()
        }
    }

    @Test
    fun thumbnailChaining_sizeMultiplierComputesScaledDimensionsAndHigherPriority() = runTest {
        val fixture = OptionsTestFixture(testScheduler)
        try {
            val multModel = TestImageModel(id = "multi", width = 100, height = 80)
            val painter =
                fixture.createPainter(
                    builder =
                        fixture.manager
                            .load(multModel)
                            .override(100, 80)
                            .skipMemoryCache(true)
                            .thumbnail(THUMB_MULTIPLIER),
                    width = 100,
                    height = 80,
                )
            painter.onRemembered()
            advanceUntilIdle()
            assertTrue(fixture.tracker.requestedSizes.contains(25 to 20))
            assertTrue(fixture.tracker.requestedPriorities.contains(CorePriority.HIGH))
            painter.onForgotten()
            advanceUntilIdle()
        } finally {
            fixture.close()
        }
    }

    @Test
    fun thumbnailModelAndFallbackModel_propagateParentOptionsDuringExecution() = runTest {
        val fixture = OptionsTestFixture(testScheduler)
        try {
            verifyThumbModelInheritsOptionsWithPromotedPriority(fixture)
            verifyThumbModelInheritsExplicitLowPriority(fixture)
            verifyFallbackModelInheritsOptions(fixture)
        } finally {
            fixture.close()
        }
    }

    private fun verifyThumbModelInheritsOptionsWithPromotedPriority(fixture: OptionsTestFixture) {
        val thumbModel = TestImageModel(id = "child-thumb", width = THUMB_DIM, height = THUMB_DIM)
        val fullModel = TestImageModel(id = "parent-full", width = OVERRIDE_W, height = OVERRIDE_H)
        val painter =
            fixture.createPainter(
                builder =
                    fixture.manager
                        .load(fullModel)
                        .override(OVERRIDE_W, OVERRIDE_H)
                        .centerCrop()
                        .diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                        .signature(CoreObjectKey("exec-sig"))
                        .skipMemoryCache(true)
                        .thumbnail(thumbModel),
                width = OVERRIDE_W,
                height = OVERRIDE_H,
            )
        painter.onRemembered()
        fixture.scheduler.advanceUntilIdle()
        val thumbFetch = fixture.tracker.fetchesFor("child-thumb").single()
        assertEquals(OVERRIDE_W to OVERRIDE_H, thumbFetch.width to thumbFetch.height)
        assertEquals(CorePriority.HIGH, thumbFetch.priority)
        assertEquals(
            CoreDownsampleStrategy.CENTER_OUTSIDE,
            thumbFetch.options.get(CoreDownsampleStrategy.OPTION),
        )
        painter.onForgotten()
        fixture.scheduler.advanceUntilIdle()
    }

    private fun verifyThumbModelInheritsExplicitLowPriority(fixture: OptionsTestFixture) {
        val lowThumb = TestImageModel(id = "low-thumb", width = THUMB_DIM, height = THUMB_DIM)
        val lowFull = TestImageModel(id = "low-full", width = OVERRIDE_W, height = OVERRIDE_H)
        val painter =
            fixture.createPainter(
                builder =
                    fixture.manager
                        .load(lowFull)
                        .override(OVERRIDE_W, OVERRIDE_H)
                        .centerCrop()
                        .priority(CorePriority.LOW)
                        .skipMemoryCache(true)
                        .thumbnail(lowThumb),
                width = OVERRIDE_W,
                height = OVERRIDE_H,
            )
        painter.onRemembered()
        fixture.scheduler.advanceUntilIdle()
        val thumbFetch = fixture.tracker.fetchesFor("low-thumb").single()
        assertEquals(CorePriority.LOW, thumbFetch.priority)
        assertEquals(
            CoreDownsampleStrategy.CENTER_OUTSIDE,
            thumbFetch.options.get(CoreDownsampleStrategy.OPTION),
        )
        painter.onForgotten()
        fixture.scheduler.advanceUntilIdle()
    }

    private fun verifyFallbackModelInheritsOptions(fixture: OptionsTestFixture) {
        val fallbackModel = TestImageModel(id = "fb-model", width = SMALL_DIM, height = SMALL_DIM)
        val painter =
            fixture.createPainter(
                builder =
                    fixture.manager
                        .load(null)
                        .override(SMALL_DIM, SMALL_DIM)
                        .fitCenter()
                        .priority(CorePriority.HIGH)
                        .skipMemoryCache(true)
                        .fallback(fallbackModel),
                width = SMALL_DIM,
                height = SMALL_DIM,
            )
        painter.onRemembered()
        fixture.scheduler.advanceUntilIdle()
        val fallbackFetch = fixture.tracker.fetchesFor("fb-model").single()
        assertEquals(SMALL_DIM to SMALL_DIM, fallbackFetch.width to fallbackFetch.height)
        assertEquals(CorePriority.HIGH, fallbackFetch.priority)
        assertEquals(
            CoreDownsampleStrategy.FIT_CENTER,
            fallbackFetch.options.get(CoreDownsampleStrategy.OPTION),
        )
        painter.onForgotten()
        fixture.scheduler.advanceUntilIdle()
    }

    @Test
    fun thumbnailChaining_orderedChainRendersMonotonically() = runTest {
        val fixture = OptionsTestFixture(testScheduler)
        val gateLow = CompletableDeferred<Unit>()
        val gateHigh = CompletableDeferred<Unit>()
        val gateFull = CompletableDeferred<Unit>()
        try {
            val lowThumb = TestImageModel(id = "low", width = 10, height = 10, gate = gateLow)
            val highThumb = TestImageModel(id = "high", width = 50, height = 50, gate = gateHigh)
            val full =
                TestImageModel(id = "chain", width = LARGE_DIM, height = LARGE_DIM, gate = gateFull)
            val chainOptions = glideRequestOptions {
                override(LARGE_DIM, LARGE_DIM)
                skipMemoryCache(true)
                thumbnail(
                    GlideThumbnail.request(highThumb) {
                        override(50, 50)
                        skipMemoryCache(true)
                    },
                    GlideThumbnail.request(lowThumb) {
                        override(10, 10)
                        skipMemoryCache(true)
                    },
                )
            }
            val painter =
                fixture.createPainter(
                    builder = fixture.manager.load(full).apply(chainOptions),
                    width = LARGE_DIM,
                    height = LARGE_DIM,
                )
            painter.onRemembered()
            testScheduler.runCurrent()

            gateLow.complete(Unit)
            advanceUntilIdle()
            assertEquals(10, assertNotNull(painter.currentImage).width)
            assertIs<RequestState.Loading>(painter.requestState)

            gateHigh.complete(Unit)
            advanceUntilIdle()
            assertEquals(50, assertNotNull(painter.currentImage).width)
            assertIs<RequestState.Loading>(painter.requestState)

            gateFull.complete(Unit)
            advanceUntilIdle()
            assertEquals(LARGE_DIM, assertNotNull(painter.currentImage).width)
            assertIs<RequestState.Success>(painter.requestState)

            painter.onForgotten()
            advanceUntilIdle()
            assertEquals(fixture.tracker.decodeCount, fixture.tracker.recycledCount)
        } finally {
            gateLow.complete(Unit)
            gateHigh.complete(Unit)
            gateFull.complete(Unit)
            fixture.close()
        }
    }

    @Test
    fun loadScope_usesGlideCoreSourceDispatcherAndCancelsWithoutLeaking() = runTest {
        val uiDispatcher = RecordingDispatcher(StandardTestDispatcher(testScheduler))
        val sourceScheduler = TestCoroutineScheduler()
        val sourceDispatcher = RecordingDispatcher(StandardTestDispatcher(sourceScheduler))
        val uiScope = CoroutineScope(uiDispatcher + SupervisorJob())
        val tracker = RequestTracker()
        val core = createControllableGlideCore(sourceDispatcher, tracker)
        val gate = CompletableDeferred<Unit>()
        try {
            val manager = GlideRequestManager(core)
            val model = TestImageModel("src-disp", 48, 48, CoreDataSource.REMOTE, gate = gate)
            val painter =
                GlidePainter(
                    requestBuilder =
                        manager
                            .load(model)
                            .override(48, 48)
                            .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                            .skipMemoryCache(true),
                    size = ImmediateGlideSize(GlideSize(48, 48)),
                    scope = uiScope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )
            painter.onRemembered()
            testScheduler.runCurrent()
            assertEquals(0, tracker.fetchCount)
            assertEquals(0, sourceDispatcher.executedCount)
            val uiExecAfterStart = uiDispatcher.executedCount

            sourceScheduler.runCurrent()
            assertTrue(sourceDispatcher.executedCount > 0)
            assertEquals(1, tracker.fetchCount)
            assertEquals(0, tracker.decodeCount)
            assertEquals(uiExecAfterStart, uiDispatcher.executedCount)

            gate.complete(Unit)
            sourceScheduler.advanceUntilIdle()
            assertEquals(1, tracker.decodeCount)
            assertEquals(uiExecAfterStart, uiDispatcher.executedCount)

            testScheduler.runCurrent()
            assertEquals(GlidePainterStatus.SUCCEEDED, painter.status)
            assertEquals(48, assertNotNull(painter.currentImage).width)

            painter.onForgotten()
            advanceUntilIdle()
            sourceScheduler.advanceUntilIdle()
            assertEquals(1, tracker.recycledCount)

            verifySourceDispatcherCancellation(
                manager = manager,
                uiScope = uiScope,
                uiScheduler = testScheduler,
                sourceScheduler = sourceScheduler,
                tracker = tracker,
            )
        } finally {
            gate.complete(Unit)
            uiScope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    private fun verifySourceDispatcherCancellation(
        manager: GlideRequestManager,
        uiScope: CoroutineScope,
        uiScheduler: TestCoroutineScheduler,
        sourceScheduler: TestCoroutineScheduler,
        tracker: RequestTracker,
    ) {
        val cancelGate = CompletableDeferred<Unit>()
        val decodesBefore = tracker.decodeCount
        val cancelsBefore = tracker.cancelCount
        try {
            val model =
                TestImageModel("src-cancel", 48, 48, CoreDataSource.REMOTE, gate = cancelGate)
            val painter =
                GlidePainter(
                    requestBuilder =
                        manager
                            .load(model)
                            .override(48, 48)
                            .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                            .skipMemoryCache(true),
                    size = ImmediateGlideSize(GlideSize(48, 48)),
                    scope = uiScope,
                    lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED),
                )
            painter.onRemembered()
            uiScheduler.runCurrent()
            sourceScheduler.runCurrent()
            assertEquals(2, tracker.fetchCount)

            painter.onForgotten()
            assertTrue(tracker.cancelCount > cancelsBefore)
            cancelGate.complete(Unit)
            sourceScheduler.advanceUntilIdle()
            uiScheduler.advanceUntilIdle()
            assertEquals(decodesBefore, tracker.decodeCount)
            assertEquals(GlidePainterStatus.CLEARED, painter.status)
            assertEquals(0, uiScope.coroutineContext[Job]?.children?.count() ?: 0)
        } finally {
            cancelGate.complete(Unit)
        }
    }

    private class RecordingDispatcher(private val delegate: CoroutineDispatcher) :
        CoroutineDispatcher() {
        var executedCount: Int = 0

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            delegate.dispatch(
                context,
                object : Runnable {
                    override fun run() {
                        executedCount++
                        block.run()
                    }
                },
            )
        }
    }
}

class GlideCrossFadeThumbnailLifecycleTest {
    @Test
    fun crossFade_remotePrimaryKeepsThumbnailAliveThroughFadeThenDisposes() = runTest {
        val fixture = OptionsTestFixture(testScheduler, extraContext = SteppingFrameClock())
        val thumbGate = CompletableDeferred<Unit>()
        val primaryGate = CompletableDeferred<Unit>()
        try {
            val observers = linkedMapOf<Int, DisposableObserverPainter>()
            val builder =
                singleThumbCrossFadeBuilder(
                    fixture = fixture,
                    thumb = TestImageModel("cf-t", THUMB_DIM, THUMB_DIM, gate = thumbGate),
                    primary =
                        TestImageModel(
                            "cf-f",
                            OVERRIDE_W,
                            OVERRIDE_H,
                            CoreDataSource.REMOTE,
                            gate = primaryGate,
                        ),
                )
            val painter = createCrossFadePainter(fixture, builder, observers)
            painter.onRemembered()
            testScheduler.runCurrent()

            thumbGate.complete(Unit)
            advanceTimeBy(CROSSFADE_SETTLE_MS)
            testScheduler.runCurrent()
            val thumbObserver = assertNotNull(observers[THUMB_DIM])
            assertFalse(thumbObserver.isDisposed)
            assertTrue(thumbObserver.isAnimationRunning)

            primaryGate.complete(Unit)
            testScheduler.runCurrent()
            val midFade = assertIs<CrossFadePainter>(painter.activeDelegatePainter)
            assertTrue(
                midFade.isRunning && !thumbObserver.isDisposed && thumbObserver.isAnimationRunning
            )

            advanceTimeBy(CROSSFADE_MID_MS)
            testScheduler.runCurrent()
            assertTrue(midFade.progress > 0f && midFade.progress < 1f)
            assertFalse(thumbObserver.isDisposed)

            advanceTimeBy(CROSSFADE_SETTLE_MS)
            advanceUntilIdle()
            assertEquals(1f, midFade.progress)
            assertTrue(thumbObserver.isDisposed && thumbObserver.forgottenCount == 1)

            val fullObserver = assertNotNull(observers[OVERRIDE_W])
            assertFalse(fullObserver.isDisposed)
            painter.onForgotten()
            advanceUntilIdle()
            assertTrue(fullObserver.isDisposed && fullObserver.forgottenCount == 1)
            assertEquals(1, thumbObserver.forgottenCount)
        } finally {
            thumbGate.complete(Unit)
            primaryGate.complete(Unit)
            fixture.close()
        }
    }

    @Test
    fun crossFade_chainedThumbnailsKeepActivePlaceholderAliveThroughTransitions() = runTest {
        val fixture = OptionsTestFixture(testScheduler, extraContext = SteppingFrameClock())
        val gateLow = CompletableDeferred<Unit>()
        val gateHigh = CompletableDeferred<Unit>()
        val gateFull = CompletableDeferred<Unit>()
        try {
            val observers = linkedMapOf<Int, DisposableObserverPainter>()
            val painter =
                createChainedCrossFadePainter(fixture, observers, gateLow, gateHigh, gateFull)
            painter.onRemembered()
            testScheduler.runCurrent()

            gateLow.complete(Unit)
            testScheduler.runCurrent()
            val lowObserver = assertNotNull(observers[10])
            assertFalse(lowObserver.isDisposed)

            gateHigh.complete(Unit)
            testScheduler.runCurrent()
            val highObserver = assertNotNull(observers[50])
            assertFalse(lowObserver.isDisposed)
            assertFalse(highObserver.isDisposed)

            // Primary completes while low -> high is still crossfading.
            gateFull.complete(Unit)
            testScheduler.runCurrent()
            assertTrue(lowObserver.isDisposed && lowObserver.forgottenCount == 1)
            assertFalse(highObserver.isDisposed)

            advanceTimeBy(CROSSFADE_SETTLE_MS)
            advanceUntilIdle()
            assertTrue(highObserver.isDisposed && highObserver.forgottenCount == 1)

            painter.onForgotten()
            advanceUntilIdle()
            assertTrue(assertNotNull(observers[LARGE_DIM]).isDisposed)
        } finally {
            gateLow.complete(Unit)
            gateHigh.complete(Unit)
            gateFull.complete(Unit)
            fixture.close()
        }
    }

    private fun createChainedCrossFadePainter(
        fixture: OptionsTestFixture,
        observers: MutableMap<Int, DisposableObserverPainter>,
        gateLow: CompletableDeferred<Unit>,
        gateHigh: CompletableDeferred<Unit>,
        gateFull: CompletableDeferred<Unit>,
    ): GlidePainter {
        val low = TestImageModel("cf-low", 10, 10, CoreDataSource.LOCAL, false, gateLow)
        val high = TestImageModel("cf-high", 50, 50, CoreDataSource.LOCAL, false, gateHigh)
        val full =
            TestImageModel("cf-full", LARGE_DIM, LARGE_DIM, CoreDataSource.REMOTE, false, gateFull)
        val options = glideRequestOptions {
            override(LARGE_DIM, LARGE_DIM)
            diskCacheStrategy(CoreDiskCacheStrategy.NONE)
            skipMemoryCache(true)
            thumbnail(
                GlideThumbnail.request(high) {
                    override(50, 50)
                    diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                    skipMemoryCache(true)
                },
                GlideThumbnail.request(low) {
                    override(10, 10)
                    diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                    skipMemoryCache(true)
                },
            )
        }
        return createCrossFadePainter(fixture, fixture.manager.load(full).apply(options), observers)
    }

    @Test
    fun crossFadeMemoryCache_and_doNotTransitionDisposeThumbnailImmediately() = runTest {
        verifyImmediateDisposal(CoreDataSource.MEMORY_CACHE, CrossFade())
        verifyImmediateDisposal(CoreDataSource.REMOTE, DoNotTransition)
    }

    private fun verifyImmediateDisposal(
        primarySource: CoreDataSource,
        transitionFactory: Transition.Factory,
    ) {
        val scheduler = TestCoroutineScheduler()
        val fixture = OptionsTestFixture(scheduler, extraContext = SteppingFrameClock())
        val thumbGate = CompletableDeferred<Unit>()
        val primaryGate = CompletableDeferred<Unit>()
        try {
            val observers = linkedMapOf<Int, DisposableObserverPainter>()
            val builder =
                singleThumbCrossFadeBuilder(
                    fixture = fixture,
                    thumb = TestImageModel("imm-t", THUMB_DIM, THUMB_DIM, gate = thumbGate),
                    primary =
                        TestImageModel(
                            "imm-p",
                            LARGE_DIM,
                            LARGE_DIM,
                            primarySource,
                            gate = primaryGate,
                        ),
                )
            val painter = createCrossFadePainter(fixture, builder, observers, transitionFactory)
            painter.onRemembered()
            scheduler.runCurrent()

            thumbGate.complete(Unit)
            scheduler.advanceTimeBy(CROSSFADE_SETTLE_MS)
            scheduler.runCurrent()
            val thumbObserver = assertNotNull(observers[THUMB_DIM])
            assertFalse(thumbObserver.isDisposed)

            primaryGate.complete(Unit)
            scheduler.runCurrent()
            assertTrue(thumbObserver.isDisposed)
            assertEquals(1, thumbObserver.forgottenCount)

            painter.onForgotten()
            scheduler.advanceUntilIdle()
            assertTrue(assertNotNull(observers[LARGE_DIM]).isDisposed)
        } finally {
            thumbGate.complete(Unit)
            primaryGate.complete(Unit)
            fixture.close()
        }
    }

    @Test
    fun crossFade_explicitFailureOverridesAndDisposesThumbnailImmediately() = runTest {
        val fixture = OptionsTestFixture(testScheduler, extraContext = SteppingFrameClock())
        val thumbGate = CompletableDeferred<Unit>()
        val failGate = CompletableDeferred<Unit>()
        try {
            val observers = linkedMapOf<Int, DisposableObserverPainter>()
            val builder =
                singleThumbCrossFadeBuilder(
                    fixture = fixture,
                    thumb = TestImageModel("fail-t", THUMB_DIM, THUMB_DIM, gate = thumbGate),
                    primary =
                        TestImageModel(
                            "fail-p",
                            LARGE_DIM,
                            LARGE_DIM,
                            CoreDataSource.REMOTE,
                            true,
                            failGate,
                        ),
                )
            val painter =
                createCrossFadePainter(
                    fixture = fixture,
                    builder = builder,
                    observers = observers,
                    failurePainter = ColorPainter(Color.Red),
                    hasExplicitFailurePlaceholder = true,
                )
            painter.onRemembered()
            testScheduler.runCurrent()
            thumbGate.complete(Unit)
            advanceTimeBy(CROSSFADE_SETTLE_MS)
            testScheduler.runCurrent()
            val thumbObserver = assertNotNull(observers[THUMB_DIM])
            assertFalse(thumbObserver.isDisposed)

            failGate.complete(Unit)
            advanceUntilIdle()
            assertTrue(thumbObserver.isDisposed)
            assertEquals(1, thumbObserver.forgottenCount)
            painter.onForgotten()
            advanceUntilIdle()
        } finally {
            thumbGate.complete(Unit)
            failGate.complete(Unit)
            fixture.close()
        }
    }

    @Test
    fun crossFade_onAbandonedMidCrossFadeDisposesPlaceholderAndTargetCleanly() = runTest {
        val fixture = OptionsTestFixture(testScheduler, extraContext = SteppingFrameClock())
        val thumbGate = CompletableDeferred<Unit>()
        val primaryGate = CompletableDeferred<Unit>()
        try {
            val observers = linkedMapOf<Int, DisposableObserverPainter>()
            val builder =
                singleThumbCrossFadeBuilder(
                    fixture = fixture,
                    thumb = TestImageModel("abd-t", THUMB_DIM, THUMB_DIM, gate = thumbGate),
                    primary =
                        TestImageModel(
                            "abd-f",
                            LARGE_DIM,
                            LARGE_DIM,
                            CoreDataSource.REMOTE,
                            gate = primaryGate,
                        ),
                )
            val painter = createCrossFadePainter(fixture, builder, observers)
            painter.onRemembered()
            testScheduler.runCurrent()
            thumbGate.complete(Unit)
            advanceTimeBy(CROSSFADE_SETTLE_MS)
            testScheduler.runCurrent()
            primaryGate.complete(Unit)
            testScheduler.runCurrent()

            val thumbObserver = assertNotNull(observers[THUMB_DIM])
            val fullObserver = assertNotNull(observers[LARGE_DIM])
            assertFalse(thumbObserver.isDisposed)

            painter.onAbandoned()
            advanceUntilIdle()
            assertTrue(thumbObserver.isDisposed && thumbObserver.abandonedCount == 1)
            assertTrue(fullObserver.isDisposed && fullObserver.abandonedCount == 1)
        } finally {
            thumbGate.complete(Unit)
            primaryGate.complete(Unit)
            fixture.close()
        }
    }

    private fun singleThumbCrossFadeBuilder(
        fixture: OptionsTestFixture,
        thumb: TestImageModel,
        primary: TestImageModel,
    ): GlideRequestBuilder =
        fixture.manager
            .load(primary)
            .override(primary.width, primary.height)
            .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
            .skipMemoryCache(true)
            .thumbnail(
                fixture.manager
                    .load(thumb)
                    .override(thumb.width, thumb.height)
                    .diskCacheStrategy(CoreDiskCacheStrategy.NONE)
                    .skipMemoryCache(true)
            )

    @Suppress("LongParameterList")
    private fun createCrossFadePainter(
        fixture: OptionsTestFixture,
        builder: GlideRequestBuilder,
        observers: MutableMap<Int, DisposableObserverPainter>,
        transitionFactory: Transition.Factory = CrossFade(),
        failurePainter: Painter? = null,
        hasExplicitFailurePlaceholder: Boolean = false,
    ): GlidePainter =
        GlidePainter(
            requestBuilder = builder,
            size = ImmediateGlideSize(builder.overrideSize() ?: GlideSize(LARGE_DIM, LARGE_DIM)),
            scope = fixture.scope,
            lifecycleState = fixture.lifecycleState,
            failurePainter = failurePainter,
            transitionFactory = transitionFactory,
            hasExplicitFailurePlaceholder = hasExplicitFailurePlaceholder,
            imageToPainter = { img ->
                DisposableObserverPainter(img.width, img.height).also { observers[img.width] = it }
            },
        )

    private class DisposableObserverPainter(width: Int, height: Int) :
        Painter(), RememberObserver, GlideAnimatablePainter {
        override val intrinsicSize: Size = Size(width.toFloat(), height.toFloat())
        var rememberedCount: Int = 0
        var forgottenCount: Int = 0
        var abandonedCount: Int = 0
        var isDisposed: Boolean = false
        override var isAnimationRunning: Boolean = false
            private set

        override fun DrawScope.onDraw() = Unit

        override fun onRemembered() {
            rememberedCount++
        }

        override fun onForgotten() {
            isDisposed = true
            forgottenCount++
        }

        override fun onAbandoned() {
            isDisposed = true
            abandonedCount++
        }

        override fun startAnimation() {
            assertFalse(isDisposed)
            isAnimationRunning = true
        }

        override fun stopAnimation() {
            isAnimationRunning = false
        }
    }

    private class SteppingFrameClock : MonotonicFrameClock {
        private var nowNanos: Long = 0L

        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
            delay(FRAME_STEP_MS)
            nowNanos += FRAME_STEP_MS * NANOS_PER_MILLI
            return onFrame(nowNanos)
        }
    }

    private companion object {
        private const val FRAME_STEP_MS = 16L
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val CROSSFADE_MID_MS = 120L
        private const val CROSSFADE_SETTLE_MS = 350L
    }
}

private class PainterCallbacks(
    states: MutableList<RequestState>? = null,
    successes: MutableList<RequestState.Success>? = null,
    errors: MutableList<RequestState.Failure>? = null,
) {
    val onStateProvider: MutableState<((RequestState) -> Unit)?> =
        mutableStateOf(states?.let { list -> { state -> list.add(state) } })
    val onSuccessProvider: MutableState<((RequestState.Success) -> Unit)?> =
        mutableStateOf(successes?.let { list -> { state -> list.add(state) } })
    val onErrorProvider: MutableState<((RequestState.Failure) -> Unit)?> =
        mutableStateOf(errors?.let { list -> { state -> list.add(state) } })
}

@OptIn(ExperimentalCoroutinesApi::class)
private class OptionsTestFixture(
    val scheduler: TestCoroutineScheduler,
    extraContext: CoroutineContext = EmptyCoroutineContext,
) {
    val dispatcher: TestDispatcher = StandardTestDispatcher(scheduler)
    val scope: CoroutineScope = CoroutineScope(dispatcher + SupervisorJob() + extraContext)
    val tracker: RequestTracker = RequestTracker()
    val core: GlideCore = createControllableGlideCore(dispatcher, tracker)
    val manager: GlideRequestManager = GlideRequestManager(core)
    val lifecycleState: GlideLifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED)

    @Suppress("LongParameterList")
    fun createPainter(
        builder: GlideRequestBuilder,
        width: Int,
        height: Int,
        loadingPainter: Painter? = null,
        failurePainter: Painter? = null,
        hasExplicitFailurePlaceholder: Boolean = false,
        callbacks: PainterCallbacks = PainterCallbacks(),
    ): GlidePainter =
        GlidePainter(
            requestBuilder = builder,
            size = ImmediateGlideSize(GlideSize(width, height)),
            scope = scope,
            lifecycleState = lifecycleState,
            loadingPainter = loadingPainter,
            failurePainter = failurePainter,
            hasExplicitFailurePlaceholder = hasExplicitFailurePlaceholder,
            onStateProvider = callbacks.onStateProvider,
            onSuccessProvider = callbacks.onSuccessProvider,
            onErrorProvider = callbacks.onErrorProvider,
        )

    fun close() {
        scope.coroutineContext[Job]?.cancel()
        core.shutdown()
    }
}

private class TestTransformation(private val id: String) : CoreTransformation<String> {
    override fun transform(
        resource: CoreResource<String>,
        outWidth: Int,
        outHeight: Int,
    ): CoreResource<String> = resource

    override fun updateDiskCacheKey(digest: KeyDigest) {
        digest.update(id.encodeToByteArray())
    }

    override fun equals(other: Any?): Boolean = other is TestTransformation && id == other.id

    override fun hashCode(): Int = id.hashCode()
}

private class EquivalentTestModel(private val id: String, private val channel: String) : CoreModel {
    override fun isEquivalentTo(other: Any?): Boolean =
        other is EquivalentTestModel && id == other.id && channel == other.channel

    override fun equals(other: Any?): Boolean = other is EquivalentTestModel && id == other.id

    override fun hashCode(): Int = id.hashCode()
}

private data class TestImageModel(
    val id: String,
    val width: Int = 32,
    val height: Int = 32,
    val dataSource: CoreDataSource = CoreDataSource.LOCAL,
    val shouldFail: Boolean = false,
    val gate: CompletableDeferred<Unit>? = null,
)

private data class FakePlatformImage(
    override val width: Int,
    override val height: Int,
    override val byteSize: Int = width * height * 4,
) : PlatformImage

private data class RecordedFetch(
    val modelId: String,
    val width: Int,
    val height: Int,
    val priority: CorePriority,
    val options: CoreOptions,
)

private class RequestTracker {
    var fetchCount: Int = 0
    var cancelCount: Int = 0
    var decodeCount: Int = 0
    var recycledCount: Int = 0
    val requestedSizes: MutableList<Pair<Int, Int>> = mutableListOf()
    val requestedPriorities: MutableList<CorePriority> = mutableListOf()
    val recordedFetches: MutableList<RecordedFetch> = mutableListOf()

    fun fetchesFor(modelId: String): List<RecordedFetch> =
        recordedFetches.filter { it.modelId == modelId }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun createControllableGlideCore(
    dispatcher: CoroutineDispatcher,
    tracker: RequestTracker,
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
            append(TestImageModel::class, TestImageModel::class, TestModelLoaderFactory(tracker))
            append(TestImageModel::class, FakePlatformImage::class, TestImageDecoder(tracker))
        }
        .build()

private class TestModelLoaderFactory(private val tracker: RequestTracker) :
    CoreModelLoaderFactory<TestImageModel, TestImageModel> {
    override fun build(
        multiFactory: CoreMultiModelLoaderFactory
    ): CoreModelLoader<TestImageModel, TestImageModel> =
        object : CoreModelLoader<TestImageModel, TestImageModel> {
            override fun handles(model: TestImageModel): Boolean = true

            override fun buildLoadData(
                model: TestImageModel,
                width: Int,
                height: Int,
                options: CoreOptions,
            ): CoreModelLoader.LoadData<TestImageModel> =
                CoreModelLoader.LoadData(
                    sourceKey = CoreObjectKey(model.id),
                    fetcher = TestModelFetcher(model, width, height, options, tracker),
                )
        }

    override fun teardown() = Unit
}

private class TestModelFetcher(
    private val model: TestImageModel,
    private val width: Int,
    private val height: Int,
    private val options: CoreOptions,
    private val tracker: RequestTracker,
) : CoreDataFetcher<TestImageModel> {
    override val dataClass: KClass<TestImageModel> = TestImageModel::class
    override val dataSource: CoreDataSource = model.dataSource
    private var isCancelled: Boolean = false

    override fun loadData(
        priority: CorePriority,
        callback: CoreDataFetcher.DataCallback<in TestImageModel>,
    ) {
        tracker.fetchCount++
        tracker.requestedSizes.add(width to height)
        tracker.requestedPriorities.add(priority)
        tracker.recordedFetches.add(RecordedFetch(model.id, width, height, priority, options))
        val deliver: () -> Unit = {
            if (!isCancelled) {
                if (model.shouldFail) {
                    callback.onLoadFailed(IllegalStateException("Failed: ${model.id}"))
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
        tracker.cancelCount++
    }
}

private class TestImageDecoder(private val tracker: RequestTracker) :
    CoreResourceDecoder<TestImageModel, FakePlatformImage> {
    override fun handles(source: TestImageModel, options: CoreOptions): Boolean = true

    override fun decode(
        source: TestImageModel,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<FakePlatformImage> {
        tracker.decodeCount++
        val image = FakePlatformImage(source.width, source.height)
        return object : CoreResource<FakePlatformImage> {
            override val resourceClass: KClass<FakePlatformImage> = FakePlatformImage::class
            override val size: Int = image.byteSize

            override fun get(): FakePlatformImage = image

            override fun recycle() {
                tracker.recycledCount++
            }
        }
    }
}
