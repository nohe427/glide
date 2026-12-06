@file:OptIn(ExperimentalGlideComposeApi::class, InternalGlideApi::class)

package com.bumptech.glide.integration.compose

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.ColorFilter as AndroidColorFilter
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Looper
import android.os.SystemClock
import android.view.View
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.testing.TestLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bumptech.glide.Glide
import com.bumptech.glide.GlideBuilder
import com.bumptech.glide.integration.ktx.ImmediateGlideSize
import com.bumptech.glide.integration.ktx.InternalGlideApi
import com.bumptech.glide.integration.ktx.Size as GlideSize
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class GlideDrawablePainterTest {

    @Suppress("DEPRECATION") @get:Rule val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() {
        Glide.tearDown()
    }

    @Test
    fun intrinsicSize_positiveDimensions_returnsSizeAndSetsInitialBounds() {
        val drawable = RecordingDrawable(width = 48, height = 32)
        val painter = GlideDrawablePainter(drawable)

        assertEquals(Size(48f, 32f), painter.intrinsicSize)
        assertEquals(Rect(0, 0, 48, 32), drawable.bounds)
    }

    @Test
    fun intrinsicSize_negativeDimensions_returnsUnspecified() {
        val drawable = RecordingDrawable(width = -1, height = -1)
        val painter = GlideDrawablePainter(drawable)

        assertEquals(Size.Unspecified, painter.intrinsicSize)
        assertEquals(Rect(0, 0, 0, 0), drawable.bounds)
    }

    @Test
    fun intrinsicSize_zeroDimensions_returnsUnspecified() {
        val drawable = RecordingDrawable(width = 0, height = 0)
        val painter = GlideDrawablePainter(drawable)

        assertEquals(Size.Unspecified, painter.intrinsicSize)
    }

    @Test
    fun intrinsicSize_oneDimensionNonPositive_returnsUnspecified() {
        assertEquals(
            Size.Unspecified,
            GlideDrawablePainter(RecordingDrawable(width = 48, height = -1)).intrinsicSize,
        )
        assertEquals(
            Size.Unspecified,
            GlideDrawablePainter(RecordingDrawable(width = -1, height = 32)).intrinsicSize,
        )
        assertEquals(
            Size.Unspecified,
            GlideDrawablePainter(RecordingDrawable(width = 48, height = 0)).intrinsicSize,
        )
        assertEquals(
            Size.Unspecified,
            GlideDrawablePainter(RecordingDrawable(width = 0, height = 32)).intrinsicSize,
        )
    }

    @Test
    fun intrinsicSize_updatesWhenInvalidateDrawableFires() {
        val drawable = RecordingDrawable(width = 20, height = 10)
        val painter = GlideDrawablePainter(drawable)
        painter.onRemembered()

        assertEquals(Size(20f, 10f), painter.intrinsicSize)

        drawable.intrinsicW = 64
        drawable.intrinsicH = 40
        drawable.invalidateSelf()

        assertEquals(Size(64f, 40f), painter.intrinsicSize)
        painter.onForgotten()
    }

    @Test
    fun onDraw_finiteSize_setsRoundedBoundsAndDraws() {
        val drawable = RecordingDrawable(width = 10, height = 10)
        val painter = GlideDrawablePainter(drawable)

        drawPainter(painter, size = Size(20.4f, 30.6f))

        assertEquals(1, drawable.drawCount)
        assertEquals(Rect(0, 0, 20, 31), drawable.lastDrawnBounds)
    }

    @Test
    fun onDraw_zeroSize_setsZeroBoundsAndDraws() {
        val drawable = RecordingDrawable(width = 10, height = 10)
        val painter = GlideDrawablePainter(drawable)

        // Painter.draw safely skips zero-size without throwing
        drawPainter(painter, size = Size.Zero)
        assertEquals(0, drawable.drawCount)

        // Direct onDraw with zero size clamps bounds cleanly to (0, 0, 0, 0)
        invokeDrawDrawable(painter, drawScopeSize = Size.Zero)
        assertEquals(1, drawable.drawCount)
        assertEquals(Rect(0, 0, 0, 0), drawable.lastDrawnBounds)
    }

    @Test
    fun onDraw_unspecifiedAndNonFiniteSizes_clampsToZeroWithoutThrowing() {
        val drawable = RecordingDrawable(width = 10, height = 10)
        val painter = GlideDrawablePainter(drawable)

        invokeDrawDrawable(painter, drawScopeSize = Size.Unspecified)
        assertEquals(Rect(0, 0, 0, 0), drawable.lastDrawnBounds)

        invokeDrawDrawable(
            painter,
            drawScopeSize = Size(Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY),
        )
        assertEquals(Rect(0, 0, 0, 0), drawable.lastDrawnBounds)

        invokeDrawDrawable(painter, drawScopeSize = Size(-12f, -24f))
        assertEquals(Rect(0, 0, 0, 0), drawable.lastDrawnBounds)

        assertEquals(3, drawable.drawCount)
    }

    @Test
    fun onDraw_invalidateDrawable_notifiesObservedDrawInvalidateTick() {
        val drawable = RecordingDrawable(width = 24, height = 24)
        val painter = GlideDrawablePainter(drawable)
        painter.onRemembered()

        val observedReads = mutableSetOf<Any>()
        val readSnapshot = Snapshot.takeSnapshot(readObserver = { observedReads.add(it) })
        try {
            readSnapshot.enter { drawPainter(painter, size = Size(24f, 24f)) }
        } finally {
            readSnapshot.dispose()
        }
        assertEquals(1, drawable.drawCount)
        assertTrue(observedReads.isNotEmpty())

        val observedWrites = mutableSetOf<Any>()
        val writeObserverHandle =
            Snapshot.registerGlobalWriteObserver { observedWrites.add(it) }
        try {
            drawable.invalidateSelf()
            Snapshot.sendApplyNotifications()
        } finally {
            writeObserverHandle.dispose()
            painter.onForgotten()
        }

        assertTrue(
            "Expected invalidateDrawable() to write a state object observed during onDraw()",
            observedReads.any { it in observedWrites },
        )
    }

    @Test
    fun applyAlpha_mapsAndClampsValues() {
        val drawable = RecordingDrawable(width = 10, height = 10)
        val painter = GlideDrawablePainter(drawable)

        drawPainter(painter, alpha = 0f)
        assertEquals(0, drawable.lastAlpha)

        drawPainter(painter, alpha = 0.5f)
        assertEquals(128, drawable.lastAlpha)

        drawPainter(painter, alpha = 1f)
        assertEquals(255, drawable.lastAlpha)

        drawPainter(painter, alpha = -0.5f)
        assertEquals(0, drawable.lastAlpha)

        drawPainter(painter, alpha = 1.5f)
        assertEquals(255, drawable.lastAlpha)

        drawPainter(painter, alpha = Float.NaN)
        assertEquals(255, drawable.lastAlpha)
    }

    @Test
    fun applyColorFilter_setsAndClearsAndroidColorFilter() {
        val drawable = RecordingDrawable(width = 10, height = 10)
        val painter = GlideDrawablePainter(drawable)

        drawPainter(painter, colorFilter = ColorFilter.tint(Color.Red))
        assertNotNull(drawable.lastColorFilter)

        drawPainter(painter, colorFilter = null)
        assertNull(drawable.lastColorFilter)
    }

    @Test
    fun applyLayoutDirection_mapsLtrAndRtl() {
        val drawable = RecordingDrawable(width = 10, height = 10)
        val painter = GlideDrawablePainter(drawable)

        drawPainter(painter, layoutDirection = LayoutDirection.Rtl)
        assertEquals(View.LAYOUT_DIRECTION_RTL, drawable.layoutDirection)

        drawPainter(painter, layoutDirection = LayoutDirection.Ltr)
        assertEquals(View.LAYOUT_DIRECTION_LTR, drawable.layoutDirection)
    }

    @Test
    fun scheduleDrawable_postsToMainLooperAndRunsAtScheduledTime() {
        val drawable = RecordingDrawable(width = 10, height = 10)
        val painter = GlideDrawablePainter(drawable)
        painter.onRemembered()

        val ran = AtomicBoolean(false)
        val scheduledAt = SystemClock.uptimeMillis() + 50L
        drawable.scheduleSelf({ ran.set(true) }, scheduledAt)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
        assertFalse(ran.get())

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25))
        assertTrue(ran.get())

        painter.onForgotten()
    }

    @Test
    fun unscheduleDrawable_cancelsScheduledRunnableBeforeExecution() {
        val drawable = RecordingDrawable(width = 10, height = 10)
        val painter = GlideDrawablePainter(drawable)
        painter.onRemembered()

        val ran = AtomicBoolean(false)
        val runnable = Runnable { ran.set(true) }
        drawable.scheduleSelf(runnable, SystemClock.uptimeMillis() + 50L)
        drawable.unscheduleSelf(runnable)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        assertFalse(ran.get())

        painter.onForgotten()
    }

    @Test
    fun onForgotten_removesPendingScheduledCallbacks() {
        val drawable = RecordingDrawable(width = 10, height = 10)
        val painter = GlideDrawablePainter(drawable)
        painter.onRemembered()

        val ran = AtomicBoolean(false)
        drawable.scheduleSelf({ ran.set(true) }, SystemClock.uptimeMillis() + 50L)
        painter.onForgotten()

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        assertFalse(ran.get())
    }

    @Test
    fun onAbandoned_removesPendingScheduledCallbacks() {
        val drawable = RecordingDrawable(width = 10, height = 10)
        val painter = GlideDrawablePainter(drawable)
        painter.onRemembered()

        val ran = AtomicBoolean(false)
        drawable.scheduleSelf({ ran.set(true) }, SystemClock.uptimeMillis() + 50L)
        painter.onAbandoned()

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        assertFalse(ran.get())
    }

    @Test
    fun animatableLifecycle_onRememberedAndOnForgotten() {
        val drawable = TestAnimatableDrawable()
        val painter = GlideDrawablePainter(drawable)

        assertNull(drawable.callback)
        assertFalse(drawable.isRunning)

        painter.onRemembered()
        assertNotNull(drawable.callback)
        assertEquals(true to true, drawable.lastVisibleCall)
        assertTrue(drawable.isRunning)

        painter.onForgotten()
        assertFalse(drawable.isRunning)
        assertEquals(false to false, drawable.lastVisibleCall)
        assertNull(drawable.callback)
    }

    @Test
    fun animatableLifecycle_onAbandoned_stopsAndDetaches() {
        val drawable = TestAnimatableDrawable()
        val painter = GlideDrawablePainter(drawable)

        painter.onRemembered()
        assertTrue(drawable.isRunning)

        painter.onAbandoned()
        assertFalse(drawable.isRunning)
        assertEquals(false to false, drawable.lastVisibleCall)
        assertNull(drawable.callback)
    }

    @Test
    fun rememberGlideDrawablePainter_mapsDrawableTypes() {
        val colorDrawable = ColorDrawable(AndroidColor.BLUE)
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val bitmapDrawable = BitmapDrawable(context.resources, bitmap)
        val customDrawable = RecordingDrawable(width = 12, height = 12)

        lateinit var nullPainter: Painter
        lateinit var colorPainter: Painter
        lateinit var bitmapPainter: Painter
        lateinit var customPainter: Painter

        composeRule.setContent {
            nullPainter = rememberGlideDrawablePainter(null)
            colorPainter = rememberGlideDrawablePainter(colorDrawable)
            bitmapPainter = rememberGlideDrawablePainter(bitmapDrawable)
            customPainter = rememberGlideDrawablePainter(customDrawable)
        }
        composeRule.waitForIdle()

        assertEquals(Size.Unspecified, nullPainter.intrinsicSize)
        drawPainter(nullPainter, size = Size(10f, 10f))

        assertTrue(colorPainter is ColorPainter)
        assertTrue(bitmapPainter is BitmapPainter)
        assertTrue(customPainter is GlideDrawablePainter)
        assertTrue(customDrawable.mutated)
    }

    @Test
    fun glidePainter_clearOnStopDisabled_lifecycleCreated_keepsAnimatablePausedUntilStart() {
        initGlide(clearOnStop = false)
        val animatableDrawable = TestAnimatableDrawable()
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.CREATED)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        val painter =
            GlidePainter(
                requestBuilder = Glide.with(context).load(animatableDrawable),
                size = ImmediateGlideSize(GlideSize(20, 20)),
                scope = scope,
                lifecycleOwner = lifecycleOwner,
            )

        try {
            painter.onRemembered()
            waitForDrawable(painter, animatableDrawable)

            assertSame(animatableDrawable, painter.currentDrawable.value)
            assertFalse(animatableDrawable.isRunning)

            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_START)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(animatableDrawable.isRunning)

            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(animatableDrawable.isRunning)
            assertSame(animatableDrawable, painter.currentDrawable.value)
        } finally {
            painter.onForgotten()
            scope.cancel()
        }
    }

    @Test
    fun glidePainter_clearOnStopEnabled_childLifecycleCreated_pausesResumesAndClearsOnHostStop() {
        initGlide(clearOnStop = true)
        val animatableDrawable = TestAnimatableDrawable()
        val childLifecycleOwner = TestLifecycleOwner(Lifecycle.State.CREATED)
        val hostLifecycleOwner = TestLifecycleOwner(Lifecycle.State.RESUMED)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        val painter =
            GlidePainter(
                requestBuilder = Glide.with(context).load(animatableDrawable),
                size = ImmediateGlideSize(GlideSize(20, 20)),
                scope = scope,
                lifecycleOwner = childLifecycleOwner,
                clearOnStopLifecycleOwner = hostLifecycleOwner,
            )

        try {
            painter.onRemembered()
            waitForDrawable(painter, animatableDrawable)

            assertSame(animatableDrawable, painter.currentDrawable.value)
            assertFalse(animatableDrawable.isRunning)

            childLifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_START)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(animatableDrawable.isRunning)

            childLifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(animatableDrawable.isRunning)
            assertSame(animatableDrawable, painter.currentDrawable.value)

            childLifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_START)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(animatableDrawable.isRunning)

            hostLifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(animatableDrawable.isRunning)
            assertNull(painter.currentDrawable.value)
        } finally {
            painter.onForgotten()
            scope.cancel()
        }
    }

    @Test
    fun glidePainter_mutatingAnimatable_pausesAndResumesMutatedCopy() {
        initGlide(clearOnStop = true)
        val mutatedCopy = TestAnimatableDrawable()
        val originalDrawable = TestAnimatableDrawable(mutatedInstance = mutatedCopy)
        val childLifecycleOwner = TestLifecycleOwner(Lifecycle.State.CREATED)
        val hostLifecycleOwner = TestLifecycleOwner(Lifecycle.State.RESUMED)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        val painter =
            GlidePainter(
                requestBuilder = Glide.with(context).load(originalDrawable),
                size = ImmediateGlideSize(GlideSize(20, 20)),
                scope = scope,
                lifecycleOwner = childLifecycleOwner,
                clearOnStopLifecycleOwner = hostLifecycleOwner,
            )

        try {
            painter.onRemembered()
            waitForDrawable(painter, originalDrawable)

            assertSame(originalDrawable, painter.currentDrawable.value)
            assertFalse(originalDrawable.isRunning)
            assertFalse(mutatedCopy.isRunning)

            childLifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_START)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(originalDrawable.isRunning)
            assertTrue(mutatedCopy.isRunning)

            childLifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(originalDrawable.isRunning)
            assertFalse(mutatedCopy.isRunning)
        } finally {
            painter.onForgotten()
            scope.cancel()
        }
    }

    private fun initGlide(clearOnStop: Boolean) {
        Glide.tearDown()
        Glide.init(
            context,
            GlideBuilder().experimentalSetClearGlidePainterOnStop(clearOnStop),
        )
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

    private fun drawPainter(
        painter: Painter,
        size: Size = Size(20f, 20f),
        alpha: Float = 1f,
        colorFilter: ColorFilter? = null,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    ) {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val androidCanvas = Canvas(bitmap)
        val composeCanvas = ComposeCanvas(androidCanvas)
        val drawScope = CanvasDrawScope()
        drawScope.draw(
            density = Density(1f),
            layoutDirection = layoutDirection,
            canvas = composeCanvas,
            size = Size(64f, 64f),
        ) {
            with(painter) { draw(size = size, alpha = alpha, colorFilter = colorFilter) }
        }
    }

    private fun invokeDrawDrawable(painter: GlideDrawablePainter, drawScopeSize: Size) {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val androidCanvas = Canvas(bitmap)
        val composeCanvas = ComposeCanvas(androidCanvas)
        val drawScope = CanvasDrawScope()
        drawScope.draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Ltr,
            canvas = composeCanvas,
            size = Size(64f, 64f),
        ) {
            val overriddenScope =
                object : DrawScope by this {
                    override val size: Size
                        get() = drawScopeSize
                }
            with(painter) { overriddenScope.drawDrawable() }
        }
    }

    private open class RecordingDrawable(
        width: Int = 10,
        height: Int = 10,
    ) : Drawable() {
        var intrinsicW: Int = width
        var intrinsicH: Int = height
        var drawCount: Int = 0
        var lastDrawnBounds: Rect = Rect()
        var lastAlpha: Int = 255
        var lastColorFilter: AndroidColorFilter? = null
        var lastVisibleCall: Pair<Boolean, Boolean>? = null
        var mutated: Boolean = false

        override fun getIntrinsicWidth(): Int = intrinsicW

        override fun getIntrinsicHeight(): Int = intrinsicH

        override fun draw(canvas: Canvas) {
            drawCount++
            lastDrawnBounds = Rect(bounds)
        }

        override fun setAlpha(alpha: Int) {
            lastAlpha = alpha
        }

        override fun setColorFilter(colorFilter: AndroidColorFilter?) {
            lastColorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
            lastVisibleCall = visible to restart
            return super.setVisible(visible, restart)
        }

        override fun mutate(): Drawable {
            mutated = true
            return this
        }
    }

    private class TestAnimatableDrawable(
        private val mutatedInstance: TestAnimatableDrawable? = null,
    ) : RecordingDrawable(width = 20, height = 20), Animatable {
        private var animating = false

        override fun start() {
            animating = true
        }

        override fun stop() {
            animating = false
        }

        override fun isRunning(): Boolean = animating

        override fun mutate(): Drawable {
            mutated = true
            return mutatedInstance ?: this
        }
    }
}
