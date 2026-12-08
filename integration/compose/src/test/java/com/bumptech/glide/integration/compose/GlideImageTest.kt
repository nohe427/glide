@file:OptIn(
    ExperimentalGlideComposeApi::class,
    ExperimentGlideFlows::class,
    InternalGlideApi::class,
    ExperimentalForInheritanceCoroutinesApi::class,
)

package com.bumptech.glide.integration.compose

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Looper
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.testing.TestLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bumptech.glide.Glide
import com.bumptech.glide.GlideBuilder
import com.bumptech.glide.integration.ktx.ExperimentGlideFlows
import com.bumptech.glide.integration.ktx.ImmediateGlideSize
import com.bumptech.glide.integration.ktx.InternalGlideApi
import com.bumptech.glide.integration.ktx.Size as GlideSize
import com.bumptech.glide.integration.ktx.Status
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class GlideImageTest {

    @Suppress("DEPRECATION") @get:Rule(order = 1) val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() {
        Glide.tearDown()
    }

    @Test
    fun glideImage_zeroWidthFillBounds_doesNotCrash() {
        composeRule.setContent {
            GlideImage(
                model = null,
                contentDescription = null,
                modifier = Modifier.width(0.dp).heightIn(0.dp, 100.dp),
                contentScale = ContentScale.FillBounds,
                loading = placeholder(android.R.drawable.star_on),
            )
        }
    }

    @Test
    fun glidePainter_init_clearOnStopDisabledByDefault_doesNotLaunchJobsBeforeRemembered() {
        Glide.tearDown()
        Glide.init(context, GlideBuilder())
        val parentJob = Job()
        val lifecycleOwner = TrackingLifecycleOwner(Lifecycle.State.STARTED)
        val requestBuilder = Glide.with(context).load(TestAnimatableDrawable())

        assertFalse(requestBuilder.isClearGlidePainterOnStopEnabled)

        val painter =
            GlidePainter(
                requestBuilder = requestBuilder,
                size = ImmediateGlideSize(GlideSize(20, 20)),
                scope = CoroutineScope(parentJob),
                lifecycleOwner = lifecycleOwner,
            )

        assertTrue(parentJob.children.toList().isEmpty())
        assertEquals(0, lifecycleOwner.activeStateCollectors.get())

        painter.onAbandoned()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(parentJob.children.toList().isEmpty())
        assertEquals(0, lifecycleOwner.activeStateCollectors.get())
        assertTrue(parentJob.isActive)
        parentJob.cancel()
    }

    @Test
    fun glidePainter_onForgotten_clearOnStopDisabled_cancelsCollectorWithoutCancellingScope() {
        initGlide(clearOnStop = false)
        val parentJob = Job()
        val sharedScope = CoroutineScope(parentJob)
        val lifecycleOwner = TrackingLifecycleOwner(Lifecycle.State.STARTED)
        val animatableDrawable = TestAnimatableDrawable()
        val painter =
            GlidePainter(
                requestBuilder = Glide.with(context).load(animatableDrawable),
                size = ImmediateGlideSize(GlideSize(20, 20)),
                scope = sharedScope,
                lifecycleOwner = lifecycleOwner,
            )

        try {
            painter.onRemembered()
            waitForDrawable(painter, animatableDrawable)

            val supervisorJob = parentJob.children.single()
            assertTrue(animatableDrawable.isRunning)
            assertEquals(1, animatableDrawable.startCount)
            assertEquals(1, lifecycleOwner.activeStateCollectors.get())
            assertTrue(supervisorJob.children.toList().isNotEmpty())

            painter.onForgotten()
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(0, lifecycleOwner.activeStateCollectors.get())
            assertTrue(supervisorJob.children.toList().isEmpty())
            assertTrue(supervisorJob.isCancelled)
            assertTrue(parentJob.children.toList().isEmpty())
            assertTrue(parentJob.isActive)
            assertFalse(animatableDrawable.isRunning)
            assertNull(painter.currentDrawable.value)
            assertEquals(Status.CLEARED, painter.status)

            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_START)
            shadowOf(Looper.getMainLooper()).idle()

            assertFalse(animatableDrawable.isRunning)
            assertEquals(1, animatableDrawable.startCount)

            val replacementDrawable = TestAnimatableDrawable()
            val replacementPainter =
                GlidePainter(
                    requestBuilder = Glide.with(context).load(replacementDrawable),
                    size = ImmediateGlideSize(GlideSize(20, 20)),
                    scope = sharedScope,
                    lifecycleOwner = lifecycleOwner,
                )
            replacementPainter.onRemembered()
            waitForDrawable(replacementPainter, replacementDrawable)
            assertTrue(replacementDrawable.isRunning)
            assertEquals(1, lifecycleOwner.activeStateCollectors.get())
            replacementPainter.onForgotten()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, lifecycleOwner.activeStateCollectors.get())
        } finally {
            parentJob.cancel()
        }
    }

    @Test
    fun glidePainter_onAbandoned_clearOnStopDisabled_beforeRemembered_doesNotLeak() {
        initGlide(clearOnStop = false)
        val parentJob = Job()
        val sharedScope = CoroutineScope(parentJob)
        val lifecycleOwner = TrackingLifecycleOwner(Lifecycle.State.STARTED)
        val animatableDrawable = TestAnimatableDrawable()
        val painter =
            GlidePainter(
                requestBuilder = Glide.with(context).load(animatableDrawable),
                size = ImmediateGlideSize(GlideSize(20, 20)),
                scope = sharedScope,
                lifecycleOwner = lifecycleOwner,
            )

        try {
            assertTrue(parentJob.children.toList().isEmpty())
            assertEquals(0, lifecycleOwner.activeStateCollectors.get())

            painter.onAbandoned()
            shadowOf(Looper.getMainLooper()).idle()

            assertTrue(parentJob.children.toList().isEmpty())
            assertEquals(0, lifecycleOwner.activeStateCollectors.get())
            assertTrue(parentJob.isActive)
            assertNull(painter.currentDrawable.value)
            assertEquals(Status.CLEARED, painter.status)
            assertEquals(0, animatableDrawable.startCount)

            val replacementDrawable = TestAnimatableDrawable()
            val replacementPainter =
                GlidePainter(
                    requestBuilder = Glide.with(context).load(replacementDrawable),
                    size = ImmediateGlideSize(GlideSize(20, 20)),
                    scope = sharedScope,
                    lifecycleOwner = lifecycleOwner,
                )
            replacementPainter.onRemembered()
            waitForDrawable(replacementPainter, replacementDrawable)
            assertTrue(replacementDrawable.isRunning)
            assertEquals(1, lifecycleOwner.activeStateCollectors.get())
            replacementPainter.onForgotten()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, lifecycleOwner.activeStateCollectors.get())
        } finally {
            parentJob.cancel()
        }
    }

    @Test
    fun glidePainter_onAbandoned_clearOnStopDisabled_afterRemembered_cancelsJobs() {
        initGlide(clearOnStop = false)
        val parentJob = Job()
        val sharedScope = CoroutineScope(parentJob)
        val lifecycleOwner = TrackingLifecycleOwner(Lifecycle.State.STARTED)
        val animatableDrawable = TestAnimatableDrawable()
        val painter =
            GlidePainter(
                requestBuilder = Glide.with(context).load(animatableDrawable),
                size = ImmediateGlideSize(GlideSize(20, 20)),
                scope = sharedScope,
                lifecycleOwner = lifecycleOwner,
            )

        try {
            painter.onRemembered()
            waitForDrawable(painter, animatableDrawable)

            val supervisorJob = parentJob.children.single()
            assertTrue(animatableDrawable.isRunning)
            assertEquals(1, animatableDrawable.startCount)
            assertEquals(1, lifecycleOwner.activeStateCollectors.get())
            assertTrue(supervisorJob.children.toList().isNotEmpty())

            painter.onAbandoned()
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(0, lifecycleOwner.activeStateCollectors.get())
            assertTrue(supervisorJob.children.toList().isEmpty())
            assertTrue(supervisorJob.isCancelled)
            assertTrue(parentJob.children.toList().isEmpty())
            assertTrue(parentJob.isActive)
            assertFalse(animatableDrawable.isRunning)
            assertNull(painter.currentDrawable.value)
            assertEquals(Status.CLEARED, painter.status)

            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_START)
            shadowOf(Looper.getMainLooper()).idle()

            assertFalse(animatableDrawable.isRunning)
            assertEquals(1, animatableDrawable.startCount)
        } finally {
            parentJob.cancel()
        }
    }

    @Test
    fun glidePainter_onRemembered_clearOnStopDisabled_afterOnForgotten_restarts() {
        initGlide(clearOnStop = false)
        val parentJob = Job()
        val lifecycleOwner = TrackingLifecycleOwner(Lifecycle.State.STARTED)
        val animatableDrawable = TestAnimatableDrawable()
        val painter =
            GlidePainter(
                requestBuilder = Glide.with(context).load(animatableDrawable),
                size = ImmediateGlideSize(GlideSize(20, 20)),
                scope = CoroutineScope(parentJob),
                lifecycleOwner = lifecycleOwner,
            )

        try {
            painter.onRemembered()
            waitForDrawable(painter, animatableDrawable)
            assertTrue(animatableDrawable.isRunning)
            assertEquals(1, lifecycleOwner.activeStateCollectors.get())

            painter.onForgotten()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(animatableDrawable.isRunning)
            assertEquals(0, lifecycleOwner.activeStateCollectors.get())

            painter.onRemembered()
            waitForDrawable(painter, animatableDrawable)
            assertTrue(animatableDrawable.isRunning)
            assertEquals(1, lifecycleOwner.activeStateCollectors.get())

            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(animatableDrawable.isRunning)

            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_START)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(animatableDrawable.isRunning)
        } finally {
            painter.onForgotten()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, lifecycleOwner.activeStateCollectors.get())
            parentJob.cancel()
        }
    }

    @Test
    fun glidePainter_onRemembered_clearOnStopEnabled_handlesLifecycleAndForgotten() {
        initGlide(clearOnStop = true)
        val parentJob = Job()
        val lifecycleOwner = TrackingLifecycleOwner(Lifecycle.State.CREATED)
        val animatableDrawable = TestAnimatableDrawable()
        val painter =
            GlidePainter(
                requestBuilder = Glide.with(context).load(animatableDrawable),
                size = ImmediateGlideSize(GlideSize(20, 20)),
                scope = CoroutineScope(parentJob),
                lifecycleOwner = lifecycleOwner,
            )

        try {
            painter.onRemembered()
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(painter.currentDrawable.value)
            assertEquals(Status.CLEARED, painter.status)
            assertFalse(animatableDrawable.isRunning)
            assertEquals(0, lifecycleOwner.activeStateCollectors.get())

            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_START)
            waitForDrawable(painter, animatableDrawable)
            assertTrue(animatableDrawable.isRunning)
            assertEquals(Status.SUCCEEDED, painter.status)

            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(painter.currentDrawable.value)
            assertEquals(Status.CLEARED, painter.status)
            assertFalse(animatableDrawable.isRunning)

            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_START)
            waitForDrawable(painter, animatableDrawable)
            assertTrue(animatableDrawable.isRunning)

            val supervisorJob = parentJob.children.single()
            painter.onForgotten()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(supervisorJob.children.toList().isEmpty())
            assertTrue(parentJob.isActive)
            assertFalse(animatableDrawable.isRunning)
        } finally {
            parentJob.cancel()
        }
    }

    @Test
    fun glidePainter_onAbandoned_clearOnStopEnabled_distinctLifecycles_cancelsJobs() {
        initGlide(clearOnStop = true)
        val parentJob = Job()
        val childLifecycleOwner = TrackingLifecycleOwner(Lifecycle.State.STARTED)
        val hostLifecycleOwner = TrackingLifecycleOwner(Lifecycle.State.STARTED)
        val drawable = TestAnimatableDrawable()
        val painter =
            GlidePainter(
                requestBuilder = Glide.with(context).load(drawable),
                size = ImmediateGlideSize(GlideSize(20, 20)),
                scope = CoroutineScope(parentJob),
                lifecycleOwner = childLifecycleOwner,
                clearOnStopLifecycleOwner = hostLifecycleOwner,
            )

        try {
            painter.onRemembered()
            waitForDrawable(painter, drawable)
            assertTrue(drawable.isRunning)
            assertEquals(1, childLifecycleOwner.activeStateCollectors.get())

            painter.onAbandoned()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(drawable.isRunning)
            assertEquals(0, childLifecycleOwner.activeStateCollectors.get())
            assertEquals(0, activeLeafJobs(parentJob))
            assertTrue(parentJob.isActive)
        } finally {
            parentJob.cancel()
        }
    }

    @Test
    fun glideImage_clearOnStopDisabled_modelSwapAndRemoval_doesNotLeakCollectors() {
        initGlide(clearOnStop = false)
        val lifecycleOwner = TrackingLifecycleOwner(Lifecycle.State.RESUMED)
        val firstAnimatable = TestAnimatableDrawable()
        val secondAnimatable = TestAnimatableDrawable()
        val thirdAnimatable = TestAnimatableDrawable()
        var currentModel: Drawable by mutableStateOf(firstAnimatable)
        var showImage by mutableStateOf(true)
        lateinit var capturedScope: CoroutineScope

        composeRule.setContent {
            capturedScope = rememberCoroutineScope()
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                if (showImage) {
                    GlideImage(
                        model = currentModel,
                        contentDescription = "animated",
                        modifier = Modifier.size(40.dp),
                    )
                }
            }
        }

        waitUntilIdle { firstAnimatable.isRunning }
        assertEquals(1, lifecycleOwner.activeStateCollectors.get())
        assertEquals(1, firstAnimatable.startCount)

        composeRule.runOnIdle { currentModel = secondAnimatable }
        waitUntilIdle { secondAnimatable.isRunning }
        assertTrue(capturedScope.isActive)
        assertFalse(firstAnimatable.isRunning)
        assertEquals(1, lifecycleOwner.activeStateCollectors.get())

        composeRule.runOnIdle { currentModel = thirdAnimatable }
        waitUntilIdle { thirdAnimatable.isRunning }
        assertTrue(capturedScope.isActive)
        assertFalse(secondAnimatable.isRunning)
        assertEquals(1, lifecycleOwner.activeStateCollectors.get())

        composeRule.runOnIdle { lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_STOP) }
        waitUntilIdle { !thirdAnimatable.isRunning }
        assertFalse(firstAnimatable.isRunning)
        assertFalse(secondAnimatable.isRunning)

        composeRule.runOnIdle { lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_START) }
        waitUntilIdle { thirdAnimatable.isRunning }
        assertFalse(firstAnimatable.isRunning)
        assertFalse(secondAnimatable.isRunning)
        assertEquals(1, firstAnimatable.startCount)
        assertEquals(1, secondAnimatable.startCount)
        assertEquals(2, thirdAnimatable.startCount)

        composeRule.runOnIdle { showImage = false }
        waitUntilIdle { lifecycleOwner.activeStateCollectors.get() == 0 }
        assertTrue(capturedScope.isActive)
        assertFalse(thirdAnimatable.isRunning)
    }

    private fun activeLeafJobs(parentJob: Job): Int =
        parentJob.children.sumOf { it.children.count() }

    private fun initGlide(clearOnStop: Boolean) {
        Glide.tearDown()
        Glide.init(context, GlideBuilder().experimentalSetClearGlidePainterOnStop(clearOnStop))
    }

    private fun waitForDrawable(painter: GlidePainter, expected: Drawable) {
        val deadlineNanos = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (painter.currentDrawable.value !== expected && System.nanoTime() < deadlineNanos) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(expected, painter.currentDrawable.value)
    }

    private fun waitUntilIdle(condition: () -> Boolean) {
        val deadlineNanos = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        composeRule.waitForIdle()
        while (!condition() && System.nanoTime() < deadlineNanos) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
            Thread.sleep(5)
        }
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.waitForIdle()
        assertTrue(condition())
    }

    private class TestAnimatableDrawable : Drawable(), Animatable {
        private var animating = false
        var startCount: Int = 0
            private set

        override fun getIntrinsicWidth(): Int = 20

        override fun getIntrinsicHeight(): Int = 20

        override fun draw(canvas: Canvas) = Unit

        override fun setAlpha(alpha: Int) = Unit

        override fun setColorFilter(colorFilter: ColorFilter?) = Unit

        @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        override fun start() {
            animating = true
            startCount++
        }

        override fun stop() {
            animating = false
        }

        override fun isRunning(): Boolean = animating
    }

    private class TrackingLifecycleOwner(initialState: Lifecycle.State) : LifecycleOwner {
        private val delegate = TestLifecycleOwner(initialState)
        val activeStateCollectors = AtomicInteger(0)

        private val trackedFlow: StateFlow<Lifecycle.State> =
            object : StateFlow<Lifecycle.State> by delegate.lifecycle.currentStateFlow {
                override suspend fun collect(collector: FlowCollector<Lifecycle.State>): Nothing {
                    activeStateCollectors.incrementAndGet()
                    try {
                        delegate.lifecycle.currentStateFlow.collect(collector)
                    } finally {
                        activeStateCollectors.decrementAndGet()
                    }
                }
            }

        override val lifecycle: Lifecycle =
            object : Lifecycle() {
                override val currentState: State
                    get() = delegate.lifecycle.currentState

                override val currentStateFlow: StateFlow<State>
                    get() = trackedFlow

                override fun addObserver(observer: LifecycleObserver) {
                    delegate.lifecycle.addObserver(observer)
                }

                override fun removeObserver(observer: LifecycleObserver) {
                    delegate.lifecycle.removeObserver(observer)
                }
            }

        fun handleLifecycleEvent(event: Lifecycle.Event) {
            delegate.handleLifecycleEvent(event)
        }
    }

    @Test
    fun glideImage_intrinsicMeasurementPass_doesNotLockSizeOriginalAndUsesRealLayoutSize() =
        GlideImageRegressionHelpers.testIntrinsicMeasurementPass(composeRule, context)

    @Test
    fun glideImage_sizeObservingModifier_delegatesIntrinsicsWithoutCompletingObserver() =
        GlideImageRegressionHelpers.testSizeObservingModifierIntrinsics()

    @Test
    fun glideImage_sizeObservingModifierElement_equalityAndUpdateBehavior() =
        GlideImageRegressionHelpers.testSizeObservingModifierElementEqualityAndUpdate()

    @Test
    fun glideImage_modifierChangesWithoutOverrideSize_doesNotRestartGlidePainter() =
        GlideImageRegressionHelpers.testModifierChangesDoNotRestartPainter(composeRule, context)

    @Test
    fun glideImage_overrideSizeTransitions_createsFreshSizeObserverWhenCleared() =
        GlideImageRegressionHelpers.testOverrideSizeTransitions(composeRule, context)

    @Test
    fun glideImage_loadingPlaceholderTransitions_updatesAndPreservesTransform() =
        GlideImageRegressionHelpers.testLoadingPlaceholderTransitions(composeRule, context)

    @Test
    fun glideImage_failurePlaceholderTransitions_updatesAndPreservesTransform() =
        GlideImageRegressionHelpers.testFailurePlaceholderTransitions(composeRule, context)

    @Test
    fun glideImage_placeholderEqualityAndComposableUpdates_doNotRestartLoad() =
        GlideImageRegressionHelpers.testPlaceholderEqualityAndComposableUpdates(
            composeRule,
            context,
        )

    @Test
    fun glideImage_lockedRequestBuilderInTransform_withLoadingAndFailure_doesNotThrow() =
        GlideImageRegressionHelpers.testLockedRequestBuilderWithPlaceholders(composeRule, context)

    @Test
    fun glideImage_previewMode_resourceIdZeroAndNegative_rendersEmptyWithoutCrashing() =
        GlideImageRegressionHelpers.testPreviewResourceIdZeroAndNegative(composeRule)

    @Test
    fun glideImage_previewMode_forwardsAlignmentContentScaleAlphaAndColorFilter() =
        GlideImageRegressionHelpers.testPreviewForwardsAllParameters(composeRule)
}

@Suppress("TooManyFunctions")
private object GlideImageRegressionHelpers {
    fun testIntrinsicMeasurementPass(
        composeRule: androidx.compose.ui.test.junit4.ComposeContentTestRule,
        context: Context,
    ) {
        Glide.tearDown()
        Glide.init(context, GlideBuilder())
        val requestedWidth = AtomicInteger(0)
        val requestedHeight = AtomicInteger(0)
        val readyCount = AtomicInteger(0)
        val drawable = SimpleAnimatableDrawable()
        val listener = sizeRecordingListener(requestedWidth, requestedHeight, readyCount)

        composeRule.setContent {
            androidx.compose.foundation.layout.Column(
                modifier = Modifier.width(androidx.compose.foundation.layout.IntrinsicSize.Max)
            ) {
                androidx.compose.foundation.layout.Box(modifier = Modifier.width(80.dp))
                GlideImage(
                    model = drawable,
                    contentDescription = "intrinsic",
                    modifier = Modifier.heightIn(40.dp, 40.dp),
                ) {
                    it.listener(listener)
                }
            }
        }

        waitUntil(composeRule) { readyCount.get() == 1 }
        assertEquals(80, requestedWidth.get())
        assertEquals(40, requestedHeight.get())
        assertSame(drawable, displayedDrawable(composeRule, "intrinsic"))
    }

    fun testSizeObservingModifierIntrinsics() {
        val observer = SizeObserver()
        val node = SizeObservingModifierElement(observer).create()
        val scope = FakeMeasureScope()
        val measurable = FakeMeasurable(width = 120, height = 90)

        with(node) {
            assertEquals(41, scope.minIntrinsicWidth(measurable, 100))
            assertEquals(82, scope.maxIntrinsicWidth(measurable, 100))
            assertEquals(23, scope.minIntrinsicHeight(measurable, 100))
            assertEquals(64, scope.maxIntrinsicHeight(measurable, 100))
        }
        assertEquals(0, measurable.measureCalls)
        assertFalse(observer.isResolved)

        with(node) {
            scope.measure(
                measurable,
                androidx.compose.ui.unit.Constraints(maxWidth = 0, maxHeight = 100),
            )
        }
        assertFalse(observer.isResolved)

        with(node) {
            scope.measure(
                measurable,
                androidx.compose.ui.unit.Constraints(maxWidth = 120, maxHeight = 90),
            )
        }
        assertTrue(observer.isResolved)
        assertEquals(GlideSize(120, 90), kotlinx.coroutines.runBlocking { observer.getSize() })

        with(node) {
            scope.measure(
                measurable,
                androidx.compose.ui.unit.Constraints(maxWidth = 240, maxHeight = 180),
            )
        }
        assertEquals(GlideSize(120, 90), kotlinx.coroutines.runBlocking { observer.getSize() })
    }

    fun testSizeObservingModifierElementEqualityAndUpdate() {
        val observerA = SizeObserver()
        val observerB = SizeObserver()
        val elementA1 = SizeObservingModifierElement(observerA)
        val elementA2 = SizeObservingModifierElement(observerA)
        val elementB = SizeObservingModifierElement(observerB)

        assertEquals(elementA1, elementA2)
        assertEquals(elementA1.hashCode(), elementA2.hashCode())
        assertFalse(elementA1 == elementB)
        assertEquals(
            Modifier.sizeObservingModifier(observerA),
            Modifier.sizeObservingModifier(observerA),
        )

        val node = elementA1.create()
        elementB.update(node)
        assertSame(observerB, node.sizeObserver)

        val scope = FakeMeasureScope()
        val measurable = FakeMeasurable(width = 50, height = 30)
        with(node) {
            scope.measure(
                measurable,
                androidx.compose.ui.unit.Constraints(maxWidth = 50, maxHeight = 30),
            )
        }
        assertFalse(observerA.isResolved)
        assertTrue(observerB.isResolved)
        assertEquals(GlideSize(50, 30), kotlinx.coroutines.runBlocking { observerB.getSize() })
    }

    fun testModifierChangesDoNotRestartPainter(
        composeRule: androidx.compose.ui.test.junit4.ComposeContentTestRule,
        context: Context,
    ) {
        Glide.tearDown()
        Glide.init(context, GlideBuilder())
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
        val animatable = SimpleAnimatableDrawable()
        val readyCount = AtomicInteger(0)
        val listener = sizeRecordingListener(AtomicInteger(0), AtomicInteger(0), readyCount)
        var sizeDp by mutableStateOf(40)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                GlideImage(
                    model = animatable,
                    contentDescription = "modifier_test",
                    modifier = Modifier.size(sizeDp.dp),
                ) {
                    it.listener(listener)
                }
            }
        }

        waitUntil(composeRule) { readyCount.get() == 1 && animatable.isRunning }
        assertEquals(1, animatable.startCount)

        for (nextSize in listOf(52, 64, 76, 88)) {
            composeRule.runOnIdle { sizeDp = nextSize }
            composeRule.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
        }

        assertEquals(1, readyCount.get())
        assertEquals(1, animatable.startCount)
        assertTrue(animatable.isRunning)
        assertSame(animatable, displayedDrawable(composeRule, "modifier_test"))
    }

    fun testOverrideSizeTransitions(
        composeRule: androidx.compose.ui.test.junit4.ComposeContentTestRule,
        context: Context,
    ) {
        Glide.tearDown()
        Glide.init(context, GlideBuilder())
        val requestedWidth = AtomicInteger(0)
        val requestedHeight = AtomicInteger(0)
        val readyCount = AtomicInteger(0)
        val listener = sizeRecordingListener(requestedWidth, requestedHeight, readyCount)
        var currentModel by mutableStateOf(SimpleAnimatableDrawable())
        var overridePx by mutableStateOf<Int?>(null)
        var sizeDp by mutableStateOf(40)

        composeRule.setContent {
            GlideImage(
                model = currentModel,
                contentDescription = "override_transition",
                modifier = Modifier.size(sizeDp.dp),
            ) {
                val applied = overridePx?.let { px -> it.override(px) } ?: it
                applied.listener(listener)
            }
        }

        waitUntil(composeRule) { readyCount.get() == 1 }
        assertEquals(40, requestedWidth.get())
        assertEquals(40, requestedHeight.get())

        composeRule.runOnIdle {
            overridePx = 24
            sizeDp = 64
            currentModel = SimpleAnimatableDrawable()
        }
        waitUntil(composeRule) { readyCount.get() == 2 }
        assertEquals(24, requestedWidth.get())
        assertEquals(24, requestedHeight.get())

        composeRule.runOnIdle {
            overridePx = null
            currentModel = SimpleAnimatableDrawable()
        }
        waitUntil(composeRule) { readyCount.get() == 3 }
        assertEquals(64, requestedWidth.get())
        assertEquals(64, requestedHeight.get())
    }

    fun testLoadingPlaceholderTransitions(
        composeRule: androidx.compose.ui.test.junit4.ComposeContentTestRule,
        context: Context,
    ) {
        Glide.tearDown()
        Glide.init(context, GlideBuilder())
        val hangingModel = Any()
        registerHangingModelLoader(context, hangingModel, AtomicInteger(0))

        val d1 = SimpleAnimatableDrawable()
        val d2 = SimpleAnimatableDrawable()
        val dTransform = SimpleAnimatableDrawable()
        var loading by mutableStateOf<Placeholder?>(placeholder(d1))

        composeRule.setContent {
            GlideImage(
                model = hangingModel,
                contentDescription = "loading_updates",
                modifier = Modifier.size(40.dp),
                loading = loading,
            ) {
                it.placeholder(dTransform)
            }
        }

        waitUntil(composeRule) { displayedDrawable(composeRule, "loading_updates") === d1 }

        composeRule.runOnIdle { loading = placeholder(d2) }
        waitUntil(composeRule) { displayedDrawable(composeRule, "loading_updates") === d2 }

        composeRule.runOnIdle { loading = null }
        waitUntil(composeRule) { displayedDrawable(composeRule, "loading_updates") === dTransform }

        composeRule.runOnIdle { loading = placeholder(null as Drawable?) }
        waitUntil(composeRule) { displayedDrawable(composeRule, "loading_updates") == null }

        composeRule.runOnIdle {
            loading = placeholder {
                androidx.compose.foundation.text.BasicText("composable-loading")
            }
        }
        composeRule.waitForIdle()
        composeRule.onNode(androidx.compose.ui.test.hasText("composable-loading")).assertExists()

        composeRule.runOnIdle { loading = null }
        waitUntil(composeRule) { displayedDrawable(composeRule, "loading_updates") === dTransform }
    }

    fun testFailurePlaceholderTransitions(
        composeRule: androidx.compose.ui.test.junit4.ComposeContentTestRule,
        context: Context,
    ) {
        Glide.tearDown()
        Glide.init(context, GlideBuilder())
        val d1 = SimpleAnimatableDrawable()
        val d2 = SimpleAnimatableDrawable()
        val dTransform = SimpleAnimatableDrawable()
        var failure by mutableStateOf<Placeholder?>(placeholder(d1))

        composeRule.setContent {
            GlideImage(
                model = null,
                contentDescription = "failure_updates",
                modifier = Modifier.size(40.dp),
                failure = failure,
            ) {
                it.error(dTransform)
            }
        }

        waitUntil(composeRule) { displayedDrawable(composeRule, "failure_updates") === d1 }

        composeRule.runOnIdle { failure = placeholder(d2) }
        waitUntil(composeRule) { displayedDrawable(composeRule, "failure_updates") === d2 }

        composeRule.runOnIdle { failure = null }
        waitUntil(composeRule) { displayedDrawable(composeRule, "failure_updates") === dTransform }

        composeRule.runOnIdle { failure = placeholder(null as Drawable?) }
        waitUntil(composeRule) { displayedDrawable(composeRule, "failure_updates") == null }

        composeRule.runOnIdle {
            failure = placeholder {
                androidx.compose.foundation.text.BasicText("composable-failure")
            }
        }
        composeRule.waitForIdle()
        composeRule.onNode(androidx.compose.ui.test.hasText("composable-failure")).assertExists()

        composeRule.runOnIdle { failure = null }
        waitUntil(composeRule) { displayedDrawable(composeRule, "failure_updates") === dTransform }
    }

    fun testPlaceholderEqualityAndComposableUpdates(
        composeRule: androidx.compose.ui.test.junit4.ComposeContentTestRule,
        context: Context,
    ) {
        assertPlaceholderEquality()
        Glide.tearDown()
        Glide.init(context, GlideBuilder())
        val hangingModel = Any()
        val buildCount = AtomicInteger(0)
        registerHangingModelLoader(context, hangingModel, buildCount)

        var useComposable by mutableStateOf(false)
        var label by mutableStateOf("first")
        var alpha by mutableStateOf(1f)
        val resId = android.R.drawable.star_big_off

        composeRule.setContent {
            GlideImage(
                model = hangingModel,
                contentDescription = "recreated_placeholders",
                modifier = Modifier.size(40.dp),
                alpha = alpha,
                loading =
                    if (useComposable) {
                        val currentLabel = label
                        placeholder { androidx.compose.foundation.text.BasicText(currentLabel) }
                    } else {
                        placeholder(resId)
                    },
            )
        }

        waitUntil(composeRule) { buildCount.get() == 1 }
        repeat(4) { i ->
            composeRule.runOnIdle { alpha = if (i % 2 == 0) 0.5f else 0.9f }
            composeRule.waitForIdle()
        }
        assertEquals(1, buildCount.get())

        composeRule.runOnIdle { useComposable = true }
        composeRule.waitForIdle()
        composeRule.onNode(androidx.compose.ui.test.hasText("first")).assertExists()
        val buildsBeforeLabelChange = buildCount.get()

        composeRule.runOnIdle { label = "second" }
        composeRule.waitForIdle()
        composeRule.onNode(androidx.compose.ui.test.hasText("second")).assertExists()
        assertEquals(buildsBeforeLabelChange, buildCount.get())
    }

    private fun assertPlaceholderEquality() {
        val resId = android.R.drawable.star_big_off
        val drawable = SimpleAnimatableDrawable()
        val composableA: @androidx.compose.runtime.Composable () -> Unit = {}
        assertEquals(placeholder(resId), placeholder(resId))
        assertEquals(placeholder(resId).hashCode(), placeholder(resId).hashCode())
        assertFalse(placeholder(resId) == placeholder(android.R.drawable.star_big_on))
        assertEquals(placeholder(drawable), placeholder(drawable))
        assertEquals(placeholder(null as Drawable?), placeholder(null as Drawable?))
        assertEquals(placeholder(composableA), placeholder(composableA))
    }

    fun testLockedRequestBuilderWithPlaceholders(
        composeRule: androidx.compose.ui.test.junit4.ComposeContentTestRule,
        context: Context,
    ) {
        Glide.tearDown()
        Glide.init(context, GlideBuilder())
        val dLoading = SimpleAnimatableDrawable()
        val dFailure = SimpleAnimatableDrawable()
        val dTransformError = SimpleAnimatableDrawable()

        composeRule.setContent {
            GlideImage(
                model = null,
                contentDescription = "locked_builder",
                modifier = Modifier.size(40.dp),
                loading = placeholder(dLoading),
                failure = placeholder(dFailure),
            ) {
                it.error(dTransformError).lock()
            }
        }

        waitUntil(composeRule) { displayedDrawable(composeRule, "locked_builder") === dFailure }
    }

    fun testPreviewResourceIdZeroAndNegative(
        composeRule: androidx.compose.ui.test.junit4.ComposeContentTestRule
    ) {
        var resId by mutableStateOf(0)
        composeRule.setContent {
            CompositionLocalProvider(
                androidx.compose.ui.platform.LocalInspectionMode provides true
            ) {
                GlideImage(
                    model = null,
                    contentDescription = "preview_zero",
                    modifier = Modifier.size(40.dp),
                    loading = placeholder(resId),
                )
            }
        }

        composeRule.waitForIdle()
        composeRule
            .onNode(androidx.compose.ui.test.hasContentDescription("preview_zero"))
            .assertExists()

        composeRule.runOnIdle { resId = -1 }
        composeRule.waitForIdle()
        composeRule
            .onNode(androidx.compose.ui.test.hasContentDescription("preview_zero"))
            .assertExists()
    }

    fun testPreviewForwardsAllParameters(
        composeRule: androidx.compose.ui.test.junit4.ComposeContentTestRule
    ) {
        val drawable = RecordingPreviewDrawable(width = 10, height = 10)
        val alignments = mutableListOf<Pair<Int, Int>>()
        val scales = mutableListOf<Pair<Float, Float>>()
        val alignment = createRecordingAlignment(alignments)
        val contentScale = createRecordingContentScale(scales)
        lateinit var hostView: android.view.View

        composeRule.setContent {
            hostView = androidx.compose.ui.platform.LocalView.current
            CompositionLocalProvider(
                androidx.compose.ui.platform.LocalInspectionMode provides true
            ) {
                GlideImage(
                    model = null,
                    contentDescription = "preview_attrs",
                    modifier = Modifier.size(100.dp),
                    alignment = alignment,
                    contentScale = contentScale,
                    alpha = 0.5f,
                    colorFilter =
                        androidx.compose.ui.graphics.ColorFilter.tint(
                            androidx.compose.ui.graphics.Color.Red
                        ),
                    loading = placeholder(drawable),
                )
            }
        }

        drawHostViewToBitmap(composeRule, hostView)
        assertTrue(drawable.drawCount > 0)
        assertEquals(128, drawable.lastAlpha)
        assertTrue(drawable.lastColorFilter != null)
        assertEquals(android.graphics.Rect(0, 0, 10, 10), drawable.lastBounds)
        assertEquals(10f to 100f, scales.last())
        assertEquals(10 to 100, alignments.last())
    }

    private fun createRecordingAlignment(
        recorded: MutableList<Pair<Int, Int>>
    ): androidx.compose.ui.Alignment =
        androidx.compose.ui.Alignment { size, space, layoutDirection ->
            recorded.add(size.width to space.width)
            androidx.compose.ui.Alignment.BottomEnd.align(size, space, layoutDirection)
        }

    private fun createRecordingContentScale(
        recorded: MutableList<Pair<Float, Float>>
    ): ContentScale =
        object : ContentScale {
            override fun computeScaleFactor(
                srcSize: androidx.compose.ui.geometry.Size,
                dstSize: androidx.compose.ui.geometry.Size,
            ): androidx.compose.ui.layout.ScaleFactor {
                recorded.add(srcSize.width to dstSize.width)
                return ContentScale.None.computeScaleFactor(srcSize, dstSize)
            }
        }

    private fun drawHostViewToBitmap(
        composeRule: androidx.compose.ui.test.junit4.ComposeContentTestRule,
        hostView: android.view.View,
    ) {
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            val bitmap =
                android.graphics.Bitmap.createBitmap(
                    100,
                    100,
                    android.graphics.Bitmap.Config.ARGB_8888,
                )
            try {
                hostView.draw(Canvas(bitmap))
            } finally {
                bitmap.recycle()
            }
        }
    }

    private fun displayedDrawable(
        composeRule: androidx.compose.ui.test.junit4.ComposeContentTestRule,
        description: String,
    ): Drawable? =
        composeRule
            .onNode(androidx.compose.ui.test.hasContentDescription(description))
            .fetchSemanticsNode()
            .config[DisplayedDrawableKey]
            .value

    private fun waitUntil(
        composeRule: androidx.compose.ui.test.junit4.ComposeContentTestRule,
        condition: () -> Boolean,
    ) {
        val deadlineNanos = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        composeRule.waitForIdle()
        while (!condition() && System.nanoTime() < deadlineNanos) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
            Thread.sleep(5)
        }
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.waitForIdle()
        assertTrue(condition())
    }

    private fun sizeRecordingListener(
        requestedWidth: AtomicInteger,
        requestedHeight: AtomicInteger,
        readyCount: AtomicInteger,
    ): com.bumptech.glide.request.RequestListener<Drawable> =
        object : com.bumptech.glide.request.RequestListener<Drawable> {
            override fun onLoadFailed(
                e: com.bumptech.glide.load.engine.GlideException?,
                model: Any?,
                target: com.bumptech.glide.request.target.Target<Drawable>,
                isFirstResource: Boolean,
            ) = false

            override fun onResourceReady(
                resource: Drawable,
                model: Any,
                target: com.bumptech.glide.request.target.Target<Drawable>,
                dataSource: com.bumptech.glide.load.DataSource,
                isFirstResource: Boolean,
            ): Boolean {
                target.getSize { w, h ->
                    requestedWidth.set(w)
                    requestedHeight.set(h)
                }
                readyCount.incrementAndGet()
                return false
            }
        }

    private fun registerHangingModelLoader(
        context: Context,
        modelKey: Any,
        buildCount: AtomicInteger,
    ) {
        Glide.get(context)
            .registry
            .prepend(
                Any::class.java,
                Drawable::class.java,
                HangingModelLoaderFactory(modelKey, buildCount),
            )
    }
}

private class HangingModelLoaderFactory(
    private val modelKey: Any,
    private val buildCount: AtomicInteger,
) : com.bumptech.glide.load.model.ModelLoaderFactory<Any, Drawable> {
    override fun build(
        multiFactory: com.bumptech.glide.load.model.MultiModelLoaderFactory
    ): com.bumptech.glide.load.model.ModelLoader<Any, Drawable> =
        HangingModelLoader(modelKey, buildCount)

    override fun teardown() = Unit
}

private class HangingModelLoader(private val modelKey: Any, private val buildCount: AtomicInteger) :
    com.bumptech.glide.load.model.ModelLoader<Any, Drawable> {
    override fun handles(model: Any) = model === modelKey

    override fun buildLoadData(
        model: Any,
        width: Int,
        height: Int,
        options: com.bumptech.glide.load.Options,
    ): com.bumptech.glide.load.model.ModelLoader.LoadData<Drawable> {
        buildCount.incrementAndGet()
        return com.bumptech.glide.load.model.ModelLoader.LoadData(
            com.bumptech.glide.signature.ObjectKey(model),
            HangingDrawableFetcher(),
        )
    }
}

private class HangingDrawableFetcher : com.bumptech.glide.load.data.DataFetcher<Drawable> {
    override fun loadData(
        priority: com.bumptech.glide.Priority,
        callback: com.bumptech.glide.load.data.DataFetcher.DataCallback<in Drawable>,
    ) = Unit

    override fun cleanup() = Unit

    override fun cancel() = Unit

    override fun getDataClass() = Drawable::class.java

    override fun getDataSource() = com.bumptech.glide.load.DataSource.LOCAL
}

private class FakeMeasureScope : androidx.compose.ui.layout.MeasureScope {
    override val density = 1f
    override val fontScale = 1f
    override val layoutDirection = androidx.compose.ui.unit.LayoutDirection.Ltr
}

private class FakeMeasurable(private val width: Int, private val height: Int) :
    androidx.compose.ui.layout.Measurable {
    override val parentData: Any? = null
    var measureCalls = 0

    override fun minIntrinsicWidth(height: Int) = 41

    override fun maxIntrinsicWidth(height: Int) = 82

    override fun minIntrinsicHeight(width: Int) = 23

    override fun maxIntrinsicHeight(width: Int) = 64

    override fun measure(
        constraints: androidx.compose.ui.unit.Constraints
    ): androidx.compose.ui.layout.Placeable {
        measureCalls++
        val measuredW = width.coerceIn(constraints.minWidth, constraints.maxWidth)
        val measuredH = height.coerceIn(constraints.minHeight, constraints.maxHeight)
        return FakePlaceable(measuredW, measuredH)
    }
}

private class FakePlaceable(width: Int, height: Int) : androidx.compose.ui.layout.Placeable() {
    init {
        measuredSize = androidx.compose.ui.unit.IntSize(width, height)
    }

    override fun get(alignmentLine: androidx.compose.ui.layout.AlignmentLine) =
        androidx.compose.ui.layout.AlignmentLine.Unspecified

    override fun placeAt(
        position: androidx.compose.ui.unit.IntOffset,
        zIndex: Float,
        layerBlock: (androidx.compose.ui.graphics.GraphicsLayerScope.() -> Unit)?,
    ) = Unit
}

private class SimpleAnimatableDrawable : Drawable(), Animatable {
    private var animating = false
    var startCount = 0
        private set

    override fun getIntrinsicWidth() = 20

    override fun getIntrinsicHeight() = 20

    override fun draw(canvas: Canvas) = Unit

    override fun setAlpha(alpha: Int) = Unit

    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT

    override fun start() {
        animating = true
        startCount++
    }

    override fun stop() {
        animating = false
    }

    override fun isRunning() = animating
}

private class RecordingPreviewDrawable(private val width: Int, private val height: Int) :
    Drawable() {
    var drawCount = 0
    var lastAlpha = -1
    var lastColorFilter: ColorFilter? = null
    var lastBounds = android.graphics.Rect()

    override fun getIntrinsicWidth() = width

    override fun getIntrinsicHeight() = height

    override fun draw(canvas: Canvas) {
        drawCount++
        lastBounds = android.graphics.Rect(bounds)
    }

    override fun setAlpha(alpha: Int) {
        lastAlpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        lastColorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
