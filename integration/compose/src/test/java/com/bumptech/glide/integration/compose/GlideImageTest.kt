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
}
