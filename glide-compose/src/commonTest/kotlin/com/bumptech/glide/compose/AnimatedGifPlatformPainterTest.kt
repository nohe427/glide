@file:OptIn(ExperimentalCoroutinesApi::class)
@file:Suppress("MagicNumber", "TooManyFunctions")

package com.bumptech.glide.compose

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.Vertices
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okio.Buffer

class AnimatedGifPlatformPainterTest {
    @Test
    fun staticOrNonAnimatedPlatformImageReturnsNullFromToAnimatedGifPainterOrNull() {
        val staticImage =
            object : PlatformImage {
                override val width: Int = 10
                override val height: Int = 12
                override val byteSize: Int = 480
                override val isAnimated: Boolean = false
            }
        assertNull(staticImage.toAnimatedGifPainterOrNull(FilterQuality.Low))

        val animatedWithoutPayload =
            object : PlatformImage {
                override val width: Int = 10
                override val height: Int = 12
                override val byteSize: Int = 480
                override val isAnimated: Boolean = true
            }
        assertNull(animatedWithoutPayload.toAnimatedGifPainterOrNull(FilterQuality.Low))
    }

    @Test
    fun managedAnimatedImagePainterDrawsPreviewBeforeRememberThenAnimatesStopsAndDisposes() =
        runTest {
            val frame0 = PainterTestBitmap(width = 2, height = 2, tag = 0)
            val frame1 = PainterTestBitmap(width = 2, height = 2, tag = 1)
            val frameClock = BroadcastFrameClock()
            val childJob = Job()
            val painterScope =
                TestScope(StandardTestDispatcher(testScheduler) + childJob) + frameClock
            val sources = mutableListOf<PainterTestFrameSource>()
            val drawer = CapturingTestFrameDrawer()
            val painter =
                ManagedAnimatedImagePainter(
                    intrinsicWidth = 2,
                    intrinsicHeight = 2,
                    filterQuality = FilterQuality.Medium,
                    scope = painterScope,
                    frameDrawer = drawer,
                    frameSourceFactory = {
                        PainterTestFrameSource(frames = listOf(frame0 to 50L, frame1 to 50L))
                            .also(sources::add)
                    },
                )

            assertEquals(Size(2f, 2f), painter.intrinsicSize)
            assertFalse(painter.isAnimationRunning)

            val canvas = RecordingPainterCanvas()
            val drawScope = CanvasDrawScope()
            val filter = ColorFilter.tint(Color.Green)

            fun drawFrame(alpha: Float = 1f, colorFilter: ColorFilter? = null) {
                drawScope.draw(
                    density = Density(1f),
                    layoutDirection = LayoutDirection.Ltr,
                    canvas = canvas,
                    size = Size(2f, 2f),
                ) {
                    with(painter) { draw(size = size, alpha = alpha, colorFilter = colorFilter) }
                }
            }

            // Preview frame draws synchronously before onRemembered() and disposes cleanly.
            drawFrame(alpha = 0.5f, colorFilter = filter)
            assertSame(frame0, drawer.lastImage)
            assertEquals(FilterQuality.Medium, drawer.lastFilterQuality)
            assertEquals(filter, drawer.lastColorFilter)
            assertEquals(0.5f, drawer.lastAlpha)
            assertEquals(1, sources.size)

            painter.onRemembered()
            assertEquals(1, sources[0].disposeCount)
            assertEquals(2, sources.size)
            assertTrue(painter.isAnimationRunning)
            testScheduler.runCurrent()

            frameClock.sendFrame(0L)
            testScheduler.runCurrent()
            frameClock.sendFrame(60_000_000L)
            testScheduler.runCurrent()

            drawFrame()
            assertSame(frame1, drawer.lastImage)

            painter.stopAnimation()
            assertFalse(painter.isAnimationRunning)
            painter.startAnimation()
            assertTrue(painter.isAnimationRunning)

            painter.onForgotten()
            assertTrue(painter.isDisposed)
            assertFalse(painter.isAnimationRunning)
            assertEquals(1, sources[1].disposeCount)
            childJob.cancel()
        }

    @Test
    fun managedAnimatedImagePainterRespectsStopBeforeRememberAndDisposesOnAbandon() = runTest {
        val frame0 = PainterTestBitmap(width = 2, height = 2, tag = 0)
        val frame1 = PainterTestBitmap(width = 2, height = 2, tag = 1)
        val frameClock = BroadcastFrameClock()
        val childJob = Job()
        val painterScope = TestScope(StandardTestDispatcher(testScheduler) + childJob) + frameClock
        val sources = mutableListOf<PainterTestFrameSource>()
        val painter =
            ManagedAnimatedImagePainter(
                intrinsicWidth = 0,
                intrinsicHeight = 0,
                scope = painterScope,
                frameSourceFactory = {
                    PainterTestFrameSource(frames = listOf(frame0 to 50L, frame1 to 50L))
                        .also(sources::add)
                },
            )

        assertEquals(Size.Unspecified, painter.intrinsicSize)
        painter.stopAnimation()
        painter.onRemembered()
        testScheduler.runCurrent()
        assertEquals(1, sources.size)
        assertFalse(painter.isAnimationRunning)

        painter.onAbandoned()
        assertTrue(painter.isDisposed)
        assertEquals(1, sources[0].disposeCount)
        childJob.cancel()
    }

    @Test
    fun managedAnimatedImagePainterShortCircuitsPostDisposalAndGuardsNonFiniteSizes() = runTest {
        val frame0 = PainterTestBitmap(width = 2, height = 2, tag = 0)
        val frame1 = PainterTestBitmap(width = 2, height = 2, tag = 1)
        val frameClock = BroadcastFrameClock()
        val childJob = Job()
        val painterScope =
            CoroutineScope(StandardTestDispatcher(testScheduler) + childJob + frameClock)
        val sources = mutableListOf<PainterTestFrameSource>()
        val drawer = CapturingTestFrameDrawer()
        val painter =
            ManagedAnimatedImagePainter(
                intrinsicWidth = 2,
                intrinsicHeight = 2,
                filterQuality = FilterQuality.Medium,
                scope = painterScope,
                frameDrawer = drawer,
                frameSourceFactory = {
                    PainterTestFrameSource(frames = listOf(frame0 to 50L, frame1 to 50L))
                        .also(sources::add)
                },
            )
        assertFalse(painter.isDisposed)

        val canvas = RecordingPainterCanvas()
        drawManagedPainterAt(painter, canvas, Size.Unspecified)
        drawManagedPainterAt(painter, canvas, Size(Float.NaN, 10f))
        drawManagedPainterAt(painter, canvas, Size(Float.POSITIVE_INFINITY, 10f))
        drawManagedPainterAt(painter, canvas, Size(10f, Float.NEGATIVE_INFINITY))
        assertEquals(0, sources.size)

        painter.onRemembered()
        testScheduler.runCurrent()
        assertEquals(1, sources.size)
        drawManagedPainterAt(painter, canvas, Size.Unspecified)
        drawManagedPainterAt(
            painter,
            canvas,
            Size(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
        )
        assertNull(drawer.lastImage)

        painter.onForgotten()
        assertTrue(painter.isDisposed)
        assertEquals(1, sources[0].disposeCount)

        drawManagedPainterAt(painter, canvas, Size(2f, 2f))
        drawManagedPainterAt(painter, canvas, Size.Unspecified)
        painter.onRemembered()
        painter.startAnimation()
        testScheduler.runCurrent()
        assertEquals(1, sources.size)
        assertNull(drawer.lastImage)
        assertFalse(painter.isAnimationRunning)
        childJob.cancel()
    }

    @Test
    fun managedAnimatedImagePainterUsesExternalScopeClockAndStoppedLifecycleWithoutDefaultLoop() =
        runTest {
            val frame0 = PainterTestBitmap(width = 2, height = 2, tag = 0)
            val frame1 = PainterTestBitmap(width = 2, height = 2, tag = 1)
            val frameClock = BroadcastFrameClock()
            val childJob = Job()
            val externalScope =
                CoroutineScope(StandardTestDispatcher(testScheduler) + childJob + frameClock)
            val stoppedLifecycle = GlideLifecycleState(GlideLifecycleStatus.STOPPED)
            val sources = mutableListOf<PainterTestFrameSource>()
            val drawer = CapturingTestFrameDrawer()
            val painter =
                ManagedAnimatedImagePainter(
                    intrinsicWidth = 2,
                    intrinsicHeight = 2,
                    scope = externalScope,
                    lifecycleState = stoppedLifecycle,
                    frameDrawer = drawer,
                    frameSourceFactory = {
                        PainterTestFrameSource(frames = listOf(frame0 to 50L, frame1 to 50L))
                            .also(sources::add)
                    },
                )

            painter.onRemembered()
            testScheduler.runCurrent()
            assertEquals(1, sources.size)
            assertFalse(painter.isAnimationRunning)
            // Only the lifecycle observer job should exist; no frame-clock animation job yet.
            assertEquals(1, childJob.children.toList().size)

            stoppedLifecycle.start()
            testScheduler.runCurrent()
            assertTrue(painter.isAnimationRunning)
            assertEquals(2, childJob.children.toList().size)

            frameClock.sendFrame(0L)
            testScheduler.runCurrent()
            frameClock.sendFrame(60_000_000L)
            testScheduler.runCurrent()

            CanvasDrawScope().draw(
                density = Density(1f),
                layoutDirection = LayoutDirection.Ltr,
                canvas = RecordingPainterCanvas(),
                size = Size(2f, 2f),
            ) {
                with(painter) { draw(size = size) }
            }
            assertSame(frame1, drawer.lastImage)

            painter.onForgotten()
            testScheduler.runCurrent()
            assertTrue(painter.isDisposed)
            assertTrue(childJob.isActive)
            assertTrue(childJob.children.toList().isEmpty())
            childJob.cancel()
        }

    @Test
    fun managedAnimatedImagePainterStopBeforeRememberStaysStoppedWithStartedLifecycle() = runTest {
        val frame0 = PainterTestBitmap(width = 2, height = 2, tag = 0)
        val frame1 = PainterTestBitmap(width = 2, height = 2, tag = 1)
        val frameClock = BroadcastFrameClock()
        val childJob = Job()
        val painterScope =
            CoroutineScope(StandardTestDispatcher(testScheduler) + childJob + frameClock)
        val startedLifecycle = GlideLifecycleState(GlideLifecycleStatus.STARTED)
        val painter =
            ManagedAnimatedImagePainter(
                intrinsicWidth = 2,
                intrinsicHeight = 2,
                scope = painterScope,
                lifecycleState = startedLifecycle,
                frameSourceFactory = {
                    PainterTestFrameSource(frames = listOf(frame0 to 50L, frame1 to 50L))
                },
            )

        painter.stopAnimation()
        painter.onRemembered()
        testScheduler.runCurrent()
        assertFalse(painter.isAnimationRunning)
        assertEquals(1, childJob.children.toList().size)

        painter.startAnimation()
        testScheduler.runCurrent()
        assertTrue(painter.isAnimationRunning)

        painter.onForgotten()
        testScheduler.runCurrent()
        assertTrue(childJob.children.toList().isEmpty())
        childJob.cancel()
    }
}

private fun drawManagedPainterAt(
    painter: ManagedAnimatedImagePainter,
    canvas: Canvas,
    targetSize: Size,
) {
    CanvasDrawScope().draw(
        density = Density(1f),
        layoutDirection = LayoutDirection.Ltr,
        canvas = canvas,
        size = Size(2f, 2f),
    ) {
        val overrideScope =
            object : DrawScope by this {
                override val size: Size = targetSize
            }
        painter.drawForTest(overrideScope)
    }
}

private class PainterTestFrameSource(
    private val frames: List<Pair<ImageBitmap, Long>>,
    override val totalIterationCount: Int = 0,
) : AnimatedImageFrameSource {
    private var pointer: Int = -1
    var disposeCount: Int = 0
        private set

    override val intrinsicWidth: Int
        get() = frames.firstOrNull()?.first?.width ?: 0

    override val intrinsicHeight: Int
        get() = frames.firstOrNull()?.first?.height ?: 0

    override val frameCount: Int
        get() = frames.size

    override val currentFrameIndex: Int
        get() = pointer

    override fun advance() {
        if (frames.isNotEmpty()) {
            pointer = (pointer + 1) % frames.size
        }
    }

    override fun nextDelayMillis(): Long = frames.getOrNull(pointer)?.second ?: 0L

    override fun decodeCurrentFrameBitmap(): ImageBitmap? = frames.getOrNull(pointer)?.first

    override fun reset() {
        pointer = -1
    }

    override fun dispose() {
        disposeCount++
    }
}

private class PainterTestBitmap(override val width: Int, override val height: Int, val tag: Int) :
    ImageBitmap {
    override val colorSpace: ColorSpace = ColorSpaces.Srgb
    override val hasAlpha: Boolean = true
    override val config: ImageBitmapConfig = ImageBitmapConfig.Argb8888

    override fun readPixels(
        buffer: IntArray,
        startX: Int,
        startY: Int,
        width: Int,
        height: Int,
        bufferOffset: Int,
        stride: Int,
    ) = Unit

    override fun prepareToDraw() = Unit
}

private class CapturingTestFrameDrawer : AnimatedFrameDrawer {
    var lastImage: ImageBitmap? = null
    var lastAlpha: Float = 1f
    var lastColorFilter: ColorFilter? = null
    var lastFilterQuality: FilterQuality = FilterQuality.Low

    override fun androidx.compose.ui.graphics.drawscope.DrawScope.drawFrame(
        image: ImageBitmap,
        dstSize: IntSize,
        alpha: Float,
        colorFilter: ColorFilter?,
        filterQuality: FilterQuality,
    ) {
        lastImage = image
        lastAlpha = alpha
        lastColorFilter = colorFilter
        lastFilterQuality = filterQuality
    }
}

private class RecordingPainterCanvas : Canvas {
    var lastImage: ImageBitmap? = null
    var lastFilterQuality: FilterQuality? = null
    var lastColorFilter: ColorFilter? = null

    override fun save() = Unit

    override fun restore() = Unit

    override fun saveLayer(bounds: Rect, paint: Paint) = Unit

    override fun translate(dx: Float, dy: Float) = Unit

    override fun scale(sx: Float, sy: Float) = Unit

    override fun rotate(degrees: Float) = Unit

    override fun skew(sx: Float, sy: Float) = Unit

    override fun concat(matrix: Matrix) = Unit

    override fun clipRect(left: Float, top: Float, right: Float, bottom: Float, clipOp: ClipOp) =
        Unit

    override fun clipPath(path: Path, clipOp: ClipOp) = Unit

    override fun drawLine(p1: Offset, p2: Offset, paint: Paint) = Unit

    override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) = Unit

    override fun drawRoundRect(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radiusX: Float,
        radiusY: Float,
        paint: Paint,
    ) = Unit

    override fun drawOval(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) = Unit

    override fun drawCircle(center: Offset, radius: Float, paint: Paint) = Unit

    override fun drawArc(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        startAngle: Float,
        sweepAngle: Float,
        useCenter: Boolean,
        paint: Paint,
    ) = Unit

    override fun drawPath(path: Path, paint: Paint) = Unit

    override fun drawImage(image: ImageBitmap, topLeftOffset: Offset, paint: Paint) = Unit

    override fun drawImageRect(
        image: ImageBitmap,
        srcOffset: IntOffset,
        srcSize: IntSize,
        dstOffset: IntOffset,
        dstSize: IntSize,
        paint: Paint,
    ) {
        lastImage = image
        lastFilterQuality = paint.filterQuality
        lastColorFilter = paint.colorFilter
    }

    override fun drawPoints(pointMode: PointMode, points: List<Offset>, paint: Paint) = Unit

    override fun drawRawPoints(pointMode: PointMode, points: FloatArray, paint: Paint) = Unit

    override fun drawVertices(vertices: Vertices, blendMode: BlendMode, paint: Paint) = Unit

    override fun enableZ() = Unit

    override fun disableZ() = Unit
}

internal fun createRedBlueTwoFrameGifBytes(
    frame0Rgb: Int = 0xFF0000,
    frame1Rgb: Int = 0x0000FF,
    delayCentiseconds: Int = 5,
): ByteArray =
    createSolidMultiFrameGifBytes(
        frameRgbs = intArrayOf(frame0Rgb, frame1Rgb),
        delayCentiseconds = delayCentiseconds,
    )

internal fun createSolidMultiFrameGifBytes(
    frameRgbs: IntArray,
    delayCentiseconds: Int = 5,
): ByteArray {
    require(frameRgbs.isNotEmpty()) { "frameRgbs must not be empty" }
    val colorCount = frameRgbs.size + 1
    var sizeExp = 0
    while ((2 shl sizeExp) < colorCount) {
        sizeExp++
    }
    val tableEntries = 2 shl sizeExp
    val minCodeSize = (sizeExp + 1).coerceAtLeast(2)

    val out = Buffer()
    out.writeUtf8("GIF89a")
    out.writeShortLe(2)
    out.writeShortLe(2)
    out.writeByte(0x80 or (1 shl 5) or (sizeExp and 0x07))
    out.writeByte(0)
    out.writeByte(0)

    out.writeByte(0)
    out.writeByte(0)
    out.writeByte(0)
    for (i in 0 until tableEntries - 1) {
        val rgb = if (i < frameRgbs.size) frameRgbs[i] else 0x000000
        out.writeByte((rgb shr 16) and 0xFF)
        out.writeByte((rgb shr 8) and 0xFF)
        out.writeByte(rgb and 0xFF)
    }

    out.writeByte(0x21)
    out.writeByte(0xFF)
    out.writeByte(11)
    out.writeUtf8("NETSCAPE2.0")
    out.writeByte(3)
    out.writeByte(1)
    out.writeShortLe(0)
    out.writeByte(0)

    for (idx in frameRgbs.indices) {
        writeSolidFrame(
            out = out,
            colorIndex = idx + 1,
            delayCentiseconds = delayCentiseconds,
            minCodeSize = minCodeSize,
        )
    }

    out.writeByte(0x3B)
    return out.readByteArray()
}

private fun writeSolidFrame(
    out: Buffer,
    colorIndex: Int,
    delayCentiseconds: Int,
    minCodeSize: Int,
) {
    out.writeByte(0x21)
    out.writeByte(0xF9)
    out.writeByte(0x04)
    out.writeByte((CoreGifFrame.DISPOSAL_NONE and 0x07) shl 2)
    out.writeShortLe(delayCentiseconds)
    out.writeByte(0)
    out.writeByte(0)

    out.writeByte(0x2C)
    out.writeShortLe(0)
    out.writeShortLe(0)
    out.writeShortLe(2)
    out.writeShortLe(2)
    out.writeByte(0)

    val clearCode = 1 shl minCodeSize
    val eoiCode = clearCode + 1
    val codeBits = minCodeSize + 1
    out.writeByte(minCodeSize)
    // Reset dictionary after two pixels so code bit width never grows before EOI.
    val codes =
        intArrayOf(clearCode, colorIndex, colorIndex, clearCode, colorIndex, colorIndex, eoiCode)
    var bitAcc = 0
    var bitCount = 0
    val encoded = Buffer()
    for (code in codes) {
        bitAcc = bitAcc or (code shl bitCount)
        bitCount += codeBits
        while (bitCount >= 8) {
            encoded.writeByte(bitAcc and 0xFF)
            bitAcc = bitAcc ushr 8
            bitCount -= 8
        }
    }
    if (bitCount > 0) {
        encoded.writeByte(bitAcc and 0xFF)
    }
    val bytes = encoded.readByteArray()
    out.writeByte(bytes.size)
    out.write(bytes)
    out.writeByte(0)
}
