package com.bumptech.glide.compose

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.ColorFilter as AndroidColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.view.View
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.testing.TestLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.gifdecoder.CoreGifFrame
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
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
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okio.Buffer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidPlatformImagePainterAndLifecycleTest {
    @Test
    fun bitmapImageConvertsToBitmapPainterAndHandlesRecycledSafely() {
        val bitmap = Bitmap.createBitmap(BITMAP_WIDTH, BITMAP_HEIGHT, Bitmap.Config.ARGB_8888)
        val painter = AndroidPlatformImage.BitmapImage(bitmap).toPainter()
        assertIs<BitmapPainter>(painter)
        assertEquals(Size(BITMAP_WIDTH.toFloat(), BITMAP_HEIGHT.toFloat()), painter.intrinsicSize)

        bitmap.recycle()
        val recycledPainter = AndroidPlatformImage.BitmapImage(bitmap).toPainter()
        assertFalse(recycledPainter is BitmapPainter)
    }

    @Test
    fun drawableImageConvertsColorBitmapAndAnimatableDrawables() {
        val colorPainter =
            AndroidPlatformImage.DrawableImage(ColorDrawable(AndroidColor.GREEN)).toPainter()
        assertIs<ColorPainter>(colorPainter)

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val bmp = Bitmap.createBitmap(DRAWABLE_BMP_W, DRAWABLE_BMP_H, Bitmap.Config.ARGB_8888)
        val bitmapDrawable = BitmapDrawable(context.resources, bmp)
        val bitmapPainter = AndroidPlatformImage.DrawableImage(bitmapDrawable).toPainter()
        assertIs<BitmapPainter>(bitmapPainter)
        assertEquals(
            Size(DRAWABLE_BMP_W.toFloat(), DRAWABLE_BMP_H.toFloat()),
            bitmapPainter.intrinsicSize,
        )

        val animDrawable = FakeAnimatableDrawable(width = ANIM_WIDTH, height = ANIM_HEIGHT)
        val animatedPainter = AndroidPlatformImage.DrawableImage(animDrawable).toPainter()
        val drawablePainter = assertIs<AndroidDrawablePainter>(animatedPainter)
        assertEquals(
            Size(ANIM_WIDTH.toFloat(), ANIM_HEIGHT.toFloat()),
            drawablePainter.intrinsicSize,
        )
        assertFalse(drawablePainter.isAnimationRunning)

        drawablePainter.onRemembered()
        assertTrue(drawablePainter.isAnimationRunning)
        assertNotNull(drawablePainter.drawable.callback)

        drawablePainter.stopAnimation()
        assertFalse(drawablePainter.isAnimationRunning)

        drawablePainter.startAnimation()
        assertTrue(drawablePainter.isAnimationRunning)

        val targetBitmap = Bitmap.createBitmap(ANIM_WIDTH, ANIM_HEIGHT, Bitmap.Config.ARGB_8888)
        val drawScope = CanvasDrawScope()
        drawScope.draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Rtl,
            canvas = ComposeCanvas(Canvas(targetBitmap)),
            size = Size(ANIM_WIDTH.toFloat(), ANIM_HEIGHT.toFloat()),
        ) {
            with(drawablePainter) {
                draw(size = size, alpha = HALF_ALPHA, colorFilter = ColorFilter.tint(Color.Blue))
            }
        }
        val fakeDrawable = drawablePainter.drawable as FakeAnimatableDrawable
        assertEquals(EXPECTED_HALF_ALPHA_INT, fakeDrawable.lastAlpha)
        assertNotNull(fakeDrawable.lastColorFilter)
        assertEquals(View.LAYOUT_DIRECTION_RTL, fakeDrawable.layoutDirection)
        assertTrue(fakeDrawable.drawCount > 0)

        drawablePainter.onForgotten()
        assertFalse(drawablePainter.isAnimationRunning)
        assertFalse(fakeDrawable.isVisible)
        assertNull(drawablePainter.drawable.callback)
    }

    @Test
    fun androidLifecycleObserverMapsLifecycleTransitionsAccurately() {
        val owner =
            TestLifecycleOwner(
                initialState = Lifecycle.State.CREATED,
                coroutineDispatcher = Dispatchers.Unconfined,
            )
        val state = GlideLifecycleState(GlideLifecycleStatus.STARTED)
        val observer = attachAndroidLifecycleObserver(owner.lifecycle, state)
        try {
            assertEquals(GlideLifecycleStatus.STOPPED, state.status)
            assertFalse(state.isStarted)
            assertFalse(state.isStartedFlow.value)

            owner.handleLifecycleEvent(Lifecycle.Event.ON_START)
            assertEquals(GlideLifecycleStatus.STARTED, state.status)
            assertTrue(state.isStarted)
            assertTrue(state.isStartedFlow.value)

            owner.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            assertTrue(state.isStarted)

            owner.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            assertTrue(state.isStarted)

            owner.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            assertEquals(GlideLifecycleStatus.STOPPED, state.status)
            assertFalse(state.isStarted)
            assertFalse(state.isStartedFlow.value)
        } finally {
            owner.lifecycle.removeObserver(observer)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun glidePainterWithAndroidAnimatableDrawablePausesAndResumesOnLifecycleEvents() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val animDrawable = FakeAnimatableDrawable(width = ANIM_WIDTH, height = ANIM_HEIGHT)
        val core = LifecycleTestSupport.createAnimatableCore(dispatcher, animDrawable)
        val owner =
            TestLifecycleOwner(
                initialState = Lifecycle.State.CREATED,
                coroutineDispatcher = Dispatchers.Unconfined,
            )
        val lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STOPPED)
        val observer = attachAndroidLifecycleObserver(owner.lifecycle, lifecycleState)
        try {
            val painter =
                GlidePainter(
                    requestBuilder =
                        GlideRequestManager(core).load("anim-drawable").skipMemoryCache(true),
                    size = ImmediateGlideSize(GlideSize(ANIM_WIDTH, ANIM_HEIGHT)),
                    scope = scope,
                    lifecycleState = lifecycleState,
                )

            // Remembered while lifecycle is STOPPED -> loads drawable without starting animation.
            painter.onRemembered()
            advanceUntilIdle()
            val delegate = assertIs<AndroidDrawablePainter>(painter.activeDelegatePainter)
            assertFalse(delegate.isAnimationRunning)

            // ON_START starts animation.
            owner.handleLifecycleEvent(Lifecycle.Event.ON_START)
            advanceUntilIdle()
            assertTrue(delegate.isAnimationRunning)

            // ON_STOP pauses animation without clearing the loaded drawable.
            owner.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            advanceUntilIdle()
            assertFalse(delegate.isAnimationRunning)
            assertNotNull(painter.currentImage)

            // ON_START resumes animation.
            owner.handleLifecycleEvent(Lifecycle.Event.ON_START)
            advanceUntilIdle()
            assertTrue(delegate.isAnimationRunning)

            painter.onForgotten()
            advanceUntilIdle()
            assertFalse(animDrawable.isRunning)
            assertNull(animDrawable.callback)
        } finally {
            owner.lifecycle.removeObserver(observer)
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    @Test
    fun preRememberCloneableAnimatableDrawableIsolatesCallbacksAndState() {
        val cloneableAnim = FakeCloneableAnimatableDrawable(ANIM_WIDTH, ANIM_HEIGHT)
        val cloneableImage = AndroidPlatformImage.DrawableImage(cloneableAnim)
        val clonePainterOne = assertIs<AndroidDrawablePainter>(cloneableImage.toPainter())
        val clonePainterTwo = assertIs<AndroidDrawablePainter>(cloneableImage.toPainter())
        assertSame(cloneableAnim, clonePainterOne.drawable)
        assertNotSame(clonePainterOne.drawable, clonePainterTwo.drawable)

        clonePainterOne.onRemembered()
        clonePainterTwo.onRemembered()
        assertTrue(clonePainterOne.isAnimationRunning)
        assertTrue(clonePainterTwo.isAnimationRunning)

        clonePainterOne.stopAnimation()
        assertFalse(clonePainterOne.isAnimationRunning)
        assertTrue(clonePainterTwo.isAnimationRunning)

        clonePainterOne.onForgotten()
        assertNull(clonePainterOne.drawable.callback)
        assertTrue(clonePainterTwo.isAnimationRunning)
        assertNotNull(clonePainterTwo.drawable.callback)
        clonePainterTwo.onForgotten()
        assertFalse(clonePainterTwo.isAnimationRunning)
        assertNull(clonePainterTwo.drawable.callback)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun preRememberUncloneableAnimatableSharedAcrossGlidePaintersIsolatesLifecycle() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val sharedAnim = FakeAnimatableDrawable(width = ANIM_WIDTH, height = ANIM_HEIGHT)
        val core = LifecycleTestSupport.createAnimatableCore(dispatcher, sharedAnim)
        val ownerOne = TestLifecycleOwner(Lifecycle.State.STARTED, Dispatchers.Unconfined)
        val ownerTwo = TestLifecycleOwner(Lifecycle.State.STARTED, Dispatchers.Unconfined)
        val lifecycleOne = GlideLifecycleState(GlideLifecycleStatus.STARTED)
        val lifecycleTwo = GlideLifecycleState(GlideLifecycleStatus.STARTED)
        val observerOne = attachAndroidLifecycleObserver(ownerOne.lifecycle, lifecycleOne)
        val observerTwo = attachAndroidLifecycleObserver(ownerTwo.lifecycle, lifecycleTwo)
        try {
            val manager = GlideRequestManager(core)
            val glidePainterOne =
                GlidePainter(
                    requestBuilder = manager.load("shared-anim-1").skipMemoryCache(true),
                    size = ImmediateGlideSize(GlideSize(ANIM_WIDTH, ANIM_HEIGHT)),
                    scope = scope,
                    lifecycleState = lifecycleOne,
                )
            val glidePainterTwo =
                GlidePainter(
                    requestBuilder = manager.load("shared-anim-2").skipMemoryCache(true),
                    size = ImmediateGlideSize(GlideSize(ANIM_WIDTH, ANIM_HEIGHT)),
                    scope = scope,
                    lifecycleState = lifecycleTwo,
                )

            glidePainterOne.onRemembered()
            glidePainterTwo.onRemembered()
            advanceUntilIdle()
            verifySharedAnimatableLifecycleTransitions(
                sharedAnim = sharedAnim,
                glidePainterOne = glidePainterOne,
                glidePainterTwo = glidePainterTwo,
                ownerOne = ownerOne,
                ownerTwo = ownerTwo,
                advance = { advanceUntilIdle() },
            )
        } finally {
            ownerOne.lifecycle.removeObserver(observerOne)
            ownerTwo.lifecycle.removeObserver(observerTwo)
            scope.coroutineContext[Job]?.cancel()
            core.shutdown()
        }
    }

    private fun verifySharedAnimatableLifecycleTransitions(
        sharedAnim: FakeAnimatableDrawable,
        glidePainterOne: GlidePainter,
        glidePainterTwo: GlidePainter,
        ownerOne: TestLifecycleOwner,
        ownerTwo: TestLifecycleOwner,
        advance: () -> Unit,
    ) {
        val delegateOne = assertIs<AndroidDrawablePainter>(glidePainterOne.activeDelegatePainter)
        val delegateTwo = assertIs<AndroidDrawablePainter>(glidePainterTwo.activeDelegatePainter)
        assertTrue(delegateOne.isAnimationRunning)
        assertTrue(delegateTwo.isAnimationRunning)
        assertTrue(sharedAnim.isRunning)

        ownerOne.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        advance()
        assertFalse(delegateOne.isAnimationRunning)
        assertTrue(delegateTwo.isAnimationRunning)
        assertTrue(sharedAnim.isRunning)

        glidePainterOne.onForgotten()
        advance()
        assertTrue(delegateTwo.isAnimationRunning)
        assertTrue(sharedAnim.isRunning)
        assertTrue(sharedAnim.isVisible)
        assertNotNull(sharedAnim.callback)

        ownerTwo.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        advance()
        assertFalse(delegateTwo.isAnimationRunning)
        assertFalse(sharedAnim.isRunning)

        ownerTwo.handleLifecycleEvent(Lifecycle.Event.ON_START)
        advance()
        assertTrue(delegateTwo.isAnimationRunning)
        assertTrue(sharedAnim.isRunning)

        glidePainterTwo.onForgotten()
        advance()
        assertFalse(sharedAnim.isRunning)
        assertFalse(sharedAnim.isVisible)
        assertNull(sharedAnim.callback)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun coreGifAnimatedImagePainterPausesAndResumesWithAndroidLifecycle() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val frameClock = LifecycleTestFrameClock()
        val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock)
        val owner =
            TestLifecycleOwner(
                initialState = Lifecycle.State.STARTED,
                coroutineDispatcher = Dispatchers.Unconfined,
            )
        val lifecycleState = GlideLifecycleState(GlideLifecycleStatus.STARTED)
        val observer = attachAndroidLifecycleObserver(owner.lifecycle, lifecycleState)
        try {
            val gifBytes =
                LifecycleTestSupport.buildTwoFrameGif(AndroidColor.RED, AndroidColor.BLUE)
            val painter =
                assertNotNull(
                    gifBytes.toGifAnimatedImagePainter(
                        scope = scope,
                        lifecycleState = lifecycleState,
                        filterQuality = FilterQuality.Low,
                    )
                )

            painter.onRemembered()
            testScheduler.runCurrent()
            assertTrue(painter.isAnimationRunning)
            frameClock.sendFrame()
            testScheduler.runCurrent()

            frameClock.advanceByMillis(GIF_FRAME_DELAY_MS)
            testScheduler.runCurrent()
            assertEquals(1, painter.currentFrameIndex)

            // ON_STOP pauses GIF playback cleanly.
            owner.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            testScheduler.runCurrent()
            assertFalse(painter.isAnimationRunning)
            frameClock.advanceTimeOnly(GIF_PAUSE_MS * NANOS_PER_MS)
            testScheduler.runCurrent()
            assertEquals(1, painter.currentFrameIndex)

            // ON_START resumes GIF playback from paused frame.
            owner.handleLifecycleEvent(Lifecycle.Event.ON_START)
            testScheduler.runCurrent()
            assertTrue(painter.isAnimationRunning)
            frameClock.sendFrame()
            testScheduler.runCurrent()
            frameClock.advanceByMillis(GIF_FRAME_DELAY_MS)
            testScheduler.runCurrent()
            assertEquals(0, painter.currentFrameIndex)

            painter.onForgotten()
            assertTrue(painter.isDisposed)
        } finally {
            owner.lifecycle.removeObserver(observer)
            scope.coroutineContext[Job]?.cancel()
        }
    }

    private class FakeAnimatableDrawable(private val width: Int, private val height: Int) :
        Drawable(), Animatable {
        private var running: Boolean = false
        var lastAlpha: Int = 255
        var lastColorFilter: AndroidColorFilter? = null
        var drawCount: Int = 0

        override fun getIntrinsicWidth(): Int = width

        override fun getIntrinsicHeight(): Int = height

        override fun draw(canvas: Canvas) {
            drawCount++
        }

        override fun setAlpha(alpha: Int) {
            lastAlpha = alpha
        }

        override fun setColorFilter(colorFilter: AndroidColorFilter?) {
            lastColorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        override fun start() {
            running = true
        }

        override fun stop() {
            running = false
        }

        override fun isRunning(): Boolean = running

        override fun mutate(): Drawable = this
    }

    private class FakeCloneableAnimatableDrawable(private val width: Int, private val height: Int) :
        Drawable(), Animatable {
        private var running: Boolean = false
        private val state = FakeAnimatableConstantState(width, height)

        override fun getIntrinsicWidth(): Int = width

        override fun getIntrinsicHeight(): Int = height

        override fun draw(canvas: Canvas) = Unit

        override fun setAlpha(alpha: Int) = Unit

        override fun setColorFilter(colorFilter: AndroidColorFilter?) = Unit

        @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        override fun start() {
            running = true
        }

        override fun stop() {
            running = false
        }

        override fun isRunning(): Boolean = running

        override fun getConstantState(): ConstantState = state

        override fun mutate(): Drawable = this

        private class FakeAnimatableConstantState(private val width: Int, private val height: Int) :
            ConstantState() {
            override fun newDrawable(): Drawable = FakeCloneableAnimatableDrawable(width, height)

            override fun getChangingConfigurations(): Int = 0
        }
    }

    private class LifecycleTestFrameClock : MonotonicFrameClock {
        private var timeNanos: Long = 0L
        private val waiters = mutableListOf<Pair<CancellableContinuation<Any?>, (Long) -> Any?>>()

        @Suppress("UNCHECKED_CAST")
        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R =
            suspendCancellableCoroutine { cont ->
                val entry = (cont as CancellableContinuation<Any?>) to (onFrame as (Long) -> Any?)
                waiters.add(entry)
                cont.invokeOnCancellation { waiters.remove(entry) }
            }

        fun sendFrame(nanos: Long = timeNanos) {
            timeNanos = nanos
            val current = waiters.toList()
            waiters.clear()
            for ((cont, cb) in current) {
                if (cont.isActive) {
                    cont.resumeWith(runCatching { cb(nanos) })
                }
            }
        }

        fun advanceByMillis(millis: Long) {
            sendFrame(timeNanos + millis * NANOS_PER_MS)
        }

        fun advanceTimeOnly(deltaNanos: Long) {
            timeNanos += deltaNanos
        }
    }

    private object LifecycleTestSupport {
        fun createAnimatableCore(dispatcher: TestDispatcher, drawable: Drawable): GlideCore =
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
                        AndroidPlatformImage.DrawableImage::class,
                        com.bumptech.glide.core.PlatformImage::class,
                    )
                    append(
                        String::class,
                        String::class,
                        object : CoreModelLoaderFactory<String, String> {
                            override fun build(
                                multiFactory: CoreMultiModelLoaderFactory
                            ): CoreModelLoader<String, String> =
                                object : CoreModelLoader<String, String> {
                                    override fun handles(model: String): Boolean = true

                                    override fun buildLoadData(
                                        model: String,
                                        width: Int,
                                        height: Int,
                                        options: CoreOptions,
                                    ): CoreModelLoader.LoadData<String> =
                                        CoreModelLoader.LoadData(
                                            sourceKey = CoreObjectKey(model),
                                            fetcher =
                                                object : CoreDataFetcher<String> {
                                                    override val dataClass: KClass<String> =
                                                        String::class
                                                    override val dataSource: CoreDataSource =
                                                        CoreDataSource.LOCAL

                                                    override fun loadData(
                                                        priority:
                                                            com.bumptech.glide.core.CorePriority,
                                                        callback:
                                                            CoreDataFetcher.DataCallback<in String>,
                                                    ) {
                                                        callback.onDataReady(model)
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
                        String::class,
                        AndroidPlatformImage.DrawableImage::class,
                        object : CoreResourceDecoder<String, AndroidPlatformImage.DrawableImage> {
                            override fun handles(source: String, options: CoreOptions): Boolean =
                                true

                            override fun decode(
                                source: String,
                                width: Int,
                                height: Int,
                                options: CoreOptions,
                            ): CoreResource<AndroidPlatformImage.DrawableImage> {
                                val image = AndroidPlatformImage.DrawableImage(drawable)
                                return object : CoreResource<AndroidPlatformImage.DrawableImage> {
                                    override val resourceClass:
                                        KClass<AndroidPlatformImage.DrawableImage> =
                                        AndroidPlatformImage.DrawableImage::class
                                    override val size: Int = image.byteSize

                                    override fun get(): AndroidPlatformImage.DrawableImage = image

                                    override fun recycle() = Unit
                                }
                            }
                        },
                    )
                }
                .build()

        fun buildTwoFrameGif(firstColor: Int, secondColor: Int): ByteArray {
            val buf = Buffer()
            buf.writeUtf8("GIF89a")
            buf.writeShortLe(GIF_DIM)
            buf.writeShortLe(GIF_DIM)
            buf.writeByte(GIF_LSD_PACKED)
            buf.writeByte(0)
            buf.writeByte(0)

            val colorTable =
                intArrayOf(firstColor, secondColor, AndroidColor.BLACK, AndroidColor.WHITE)
            for (color in colorTable) {
                buf.writeByte((color shr RED_SHIFT) and BYTE_MASK)
                buf.writeByte((color shr GREEN_SHIFT) and BYTE_MASK)
                buf.writeByte(color and BYTE_MASK)
            }

            // Netscape loop forever extension.
            buf.writeByte(EXT_INTRODUCER)
            buf.writeByte(APP_EXT_LABEL)
            buf.writeByte(NETSCAPE_BLOCK_SIZE)
            buf.writeUtf8("NETSCAPE2.0")
            buf.writeByte(THREE_BYTES)
            buf.writeByte(1)
            buf.writeShortLe(0)
            buf.writeByte(0)

            writeSolidFrame(buf, colorIndex = 0)
            writeSolidFrame(buf, colorIndex = 1)
            buf.writeByte(GIF_TRAILER)
            return buf.readByteArray()
        }

        private fun writeSolidFrame(out: Buffer, colorIndex: Int) {
            out.writeByte(EXT_INTRODUCER)
            out.writeByte(GCE_LABEL)
            out.writeByte(FOUR_BYTES)
            out.writeByte(CoreGifFrame.DISPOSAL_NONE shl 2)
            out.writeShortLe(GIF_DELAY_CS)
            out.writeByte(0)
            out.writeByte(0)

            out.writeByte(IMAGE_SEPARATOR)
            out.writeShortLe(0)
            out.writeShortLe(0)
            out.writeShortLe(GIF_DIM)
            out.writeShortLe(GIF_DIM)
            out.writeByte(0)

            // minCodeSize = 2: clear=4, eoi=5, reset before code width widens past 3 bits.
            out.writeByte(2)
            val clear = FOUR_BYTES
            val eoi = FIVE_CODE
            var bitBuf = 0
            var bitCount = 0
            val outBytes = mutableListOf<Byte>()
            fun emit(code: Int) {
                bitBuf = bitBuf or (code shl bitCount)
                bitCount += THREE_BYTES
                while (bitCount >= BYTE_BITS) {
                    outBytes.add((bitBuf and BYTE_MASK).toByte())
                    bitBuf = bitBuf ushr BYTE_BITS
                    bitCount -= BYTE_BITS
                }
            }
            emit(clear)
            repeat(2) { emit(colorIndex) }
            emit(clear)
            repeat(2) { emit(colorIndex) }
            emit(eoi)
            if (bitCount > 0) {
                outBytes.add((bitBuf and BYTE_MASK).toByte())
            }
            out.writeByte(outBytes.size)
            for (b in outBytes) {
                out.writeByte(b.toInt() and BYTE_MASK)
            }
            out.writeByte(0)
        }
    }

    private companion object {
        private const val BITMAP_WIDTH = 32
        private const val BITMAP_HEIGHT = 18
        private const val DRAWABLE_BMP_W = 16
        private const val DRAWABLE_BMP_H = 12
        private const val ANIM_WIDTH = 48
        private const val ANIM_HEIGHT = 24
        private const val HALF_ALPHA = 0.5f
        private const val EXPECTED_HALF_ALPHA_INT = 128
        private const val GIF_DIM = 2
        private const val GIF_DELAY_CS = 10
        private const val GIF_FRAME_DELAY_MS = 100L
        private const val GIF_PAUSE_MS = 2_000L
        private const val NANOS_PER_MS = 1_000_000L
        private const val GIF_LSD_PACKED = 0xA1
        private const val GIF_TRAILER = 0x3B
        private const val RED_SHIFT = 16
        private const val GREEN_SHIFT = 8
        private const val BYTE_MASK = 0xFF
        private const val BYTE_BITS = 8
        private const val EXT_INTRODUCER = 0x21
        private const val APP_EXT_LABEL = 0xFF
        private const val GCE_LABEL = 0xF9
        private const val NETSCAPE_BLOCK_SIZE = 11
        private const val IMAGE_SEPARATOR = 0x2C
        private const val THREE_BYTES = 3
        private const val FOUR_BYTES = 4
        private const val FIVE_CODE = 5
    }
}
