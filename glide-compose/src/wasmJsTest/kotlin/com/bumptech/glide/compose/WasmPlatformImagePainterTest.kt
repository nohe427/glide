@file:OptIn(ExperimentalWasmJsInterop::class, ExperimentalCoroutinesApi::class)
@file:Suppress("MagicNumber", "TooManyFunctions")

package com.bumptech.glide.compose

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.Vertices
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.bumptech.glide.core.WasmPlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifFrame
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.ByteString.Companion.decodeBase64
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.Surface

class WasmPlatformImagePainterTest {
    @Test
    fun argbPixelsToRgbaBytesUnpacksChannelsAccuratelyAndRejectsInvalidInputs() {
        val pixels = intArrayOf(0x80112233.toInt(), 0xFFAABBCC.toInt())
        val rgba = assertNotNull(argbPixelsToRgbaBytes(pixels, width = 2, height = 1))
        assertContentEquals(
            byteArrayOf(
                0x11.toByte(),
                0x22.toByte(),
                0x33.toByte(),
                0x80.toByte(),
                0xAA.toByte(),
                0xBB.toByte(),
                0xCC.toByte(),
                0xFF.toByte(),
            ),
            rgba,
        )
        assertNull(argbPixelsToRgbaBytes(pixels, width = 0, height = 1))
        assertNull(argbPixelsToRgbaBytes(pixels, width = 2, height = 0))
        assertNull(argbPixelsToRgbaBytes(pixels, width = -1, height = 1))
        assertNull(argbPixelsToRgbaBytes(IntArray(1), width = 2, height = 1))
        assertNull(argbPixelsToRgbaBytes(pixels, width = 32768, height = 32768))
    }

    @Test
    fun wasmPlatformImageConvertsPixelsWithChannelParityAndHandlesRecycledSafely() {
        val pixels =
            intArrayOf(
                0xFFFF0000.toInt(),
                0xFF00FF00.toInt(),
                0xFF0000FF.toInt(),
                0x80336699.toInt(),
                0xFF112233.toInt(),
                0xCC445566.toInt(),
            )
        val image =
            WasmPlatformImage.fromPixels(width = 3, height = 2, pixels = pixels, hasAlpha = true)

        val painter = assertIs<WasmSkiaBitmapPainter>(image.toPainter())
        assertEquals(Size(3f, 2f), painter.intrinsicSize)
        assertEquals(FilterQuality.Low, painter.filterQuality)
        assertFalse(painter.isDisposed)
        assertFalse(isComposeImageBitmapClosed(painter.imageBitmap))

        val readBack = IntArray(6)
        painter.imageBitmap.readPixels(readBack)
        assertEquals(0xFFFF0000.toInt(), readBack[0])
        assertEquals(0xFF00FF00.toInt(), readBack[1])
        assertEquals(0xFF0000FF.toInt(), readBack[2])
        assertEquals(0x80336699.toInt(), readBack[3])
        assertEquals(0xFF112233.toInt(), readBack[4])
        assertEquals(0xCC445566.toInt(), readBack[5])

        painter.onForgotten()
        assertTrue(painter.isDisposed)
        assertTrue(isComposeImageBitmapClosed(painter.imageBitmap))
        assertFalse(image.isRecycled)

        image.recycle()
        val recycledPainter = image.toPainter()
        assertFalse(recycledPainter is WasmSkiaBitmapPainter)
        assertIs<EmptyPlatformImagePainter>(recycledPainter)
        assertEquals(Size(3f, 2f), recycledPainter.intrinsicSize)
    }

    @Test
    fun wasmPlatformImagePropagatesFilterQualityToRecordingAndSkiaCanvases() {
        val color = 0xFF115599.toInt()
        val pixels = IntArray(TEST_WIDTH * TEST_HEIGHT) { color }
        val image =
            WasmPlatformImage.fromPixels(
                width = TEST_WIDTH,
                height = TEST_HEIGHT,
                pixels = pixels,
                hasAlpha = false,
            )
        val qualities =
            listOf(FilterQuality.None, FilterQuality.Low, FilterQuality.Medium, FilterQuality.High)
        for (quality in qualities) {
            verifyFilterQualityAndDisposal(image, quality, color)
        }
    }

    @Test
    fun wasmSkiaBitmapPainterGuardsZeroBoundsAndDisposesIdempotentlyOnAbandoned() {
        val pixels = IntArray(TEST_WIDTH * TEST_HEIGHT) { 0xFF224466.toInt() }
        val image =
            WasmPlatformImage.fromPixels(
                width = TEST_WIDTH,
                height = TEST_HEIGHT,
                pixels = pixels,
                hasAlpha = false,
            )
        val painter = assertIs<WasmSkiaBitmapPainter>(image.toPainter())
        val zeroCanvas = WasmRecordingCanvas()
        drawWithCanvas(painter, zeroCanvas, Size.Zero)
        drawWithCanvas(painter, zeroCanvas, Size(0f, 4f))
        drawWithCanvas(painter, zeroCanvas, Size(4f, 0f))
        drawWithCanvas(painter, zeroCanvas, Size(0.4f, 0.4f))
        assertEquals(0, zeroCanvas.drawImageRectCount)

        painter.onAbandoned()
        painter.onAbandoned()
        painter.onForgotten()
        assertTrue(painter.isDisposed)
        assertTrue(isComposeImageBitmapClosed(painter.imageBitmap))
        assertFalse(image.isRecycled)

        drawWithCanvas(painter, zeroCanvas, Size(TEST_WIDTH.toFloat(), TEST_HEIGHT.toFloat()))
        assertEquals(0, zeroCanvas.drawImageRectCount)
    }

    @Test
    fun gifFrameBufferToImageBitmapConvertsOpaqueAndTranslucentPixelsAndRejectsInvalidFrames() {
        val opaquePixels = intArrayOf(0x00112233, 0x80445566.toInt())
        val opaqueBitmap =
            assertNotNull(
                gifFrameBufferToImageBitmap(
                    GifFrameBuffer(width = 2, height = 1, pixels = opaquePixels, hasAlpha = false)
                )
            )
        try {
            val readOpaque = IntArray(2)
            opaqueBitmap.readPixels(readOpaque)
            assertEquals(0xFF112233.toInt(), readOpaque[0])
            assertEquals(0xFF445566.toInt(), readOpaque[1])
        } finally {
            closeComposeImageBitmapSafely(opaqueBitmap)
        }

        val alphaPixels = intArrayOf(0xFFFF0000.toInt(), 0x8000FF00.toInt())
        val alphaBitmap =
            assertNotNull(
                gifFrameBufferToImageBitmap(
                    GifFrameBuffer(width = 2, height = 1, pixels = alphaPixels, hasAlpha = true)
                )
            )
        try {
            val readAlpha = IntArray(2)
            alphaBitmap.readPixels(readAlpha)
            assertEquals(0xFFFF0000.toInt(), readAlpha[0])
            assertEquals(0x8000FF00.toInt(), readAlpha[1])
        } finally {
            closeComposeImageBitmapSafely(alphaBitmap)
        }

        assertNull(
            gifFrameBufferToImageBitmap(
                GifFrameBuffer(width = 0, height = 2, pixels = opaquePixels, hasAlpha = false)
            )
        )
        assertNull(
            gifFrameBufferToImageBitmap(
                GifFrameBuffer(width = 2, height = 2, pixels = IntArray(2), hasAlpha = false)
            )
        )
    }

    @Test
    fun encodedBytesBridgeDecodesPngAndWebpWithChannelParity() {
        val pngBytes = STATIC_PNG_2X2_BASE64.decodeBase64()!!.toByteArray()
        val pngPainter =
            assertIs<WasmSkiaBitmapPainter>(
                encodedBytesToPainter(pngBytes, filterQuality = FilterQuality.Medium)
            )
        assertEquals(Size(2f, 2f), pngPainter.intrinsicSize)
        assertEquals(FilterQuality.Medium, pngPainter.filterQuality)
        val pngPixels = IntArray(4)
        pngPainter.imageBitmap.readPixels(pngPixels)
        assertEquals(0xFF112233.toInt(), pngPixels[0])
        assertEquals(0xFFFF0000.toInt(), pngPixels[2])
        assertEquals(0xFF0000FF.toInt(), pngPixels[3])
        pngPainter.onForgotten()
        assertTrue(pngPainter.isDisposed)
        assertTrue(isComposeImageBitmapClosed(pngPainter.imageBitmap))

        val webpBytes = STATIC_WEBP_2X2_BASE64.decodeBase64()!!.toByteArray()
        val webpPainter =
            assertIs<WasmSkiaBitmapPainter>(
                encodedBytesToPainter(webpBytes, filterQuality = FilterQuality.High)
            )
        assertEquals(Size(2f, 2f), webpPainter.intrinsicSize)
        assertEquals(FilterQuality.High, webpPainter.filterQuality)
        val webpPixels = IntArray(4)
        webpPainter.imageBitmap.readPixels(webpPixels)
        assertEquals(0xFF112233.toInt(), webpPixels[0])
        assertEquals(0xFFFF0000.toInt(), webpPixels[2])
        assertEquals(0xFF0000FF.toInt(), webpPixels[3])
        webpPainter.onAbandoned()
        assertTrue(webpPainter.isDisposed)
        assertTrue(isComposeImageBitmapClosed(webpPainter.imageBitmap))

        assertIs<EmptyPlatformImagePainter>(encodedBytesToPainter(ByteArray(0)))
        assertIs<EmptyPlatformImagePainter>(
            encodedBytesToPainter(byteArrayOf(0x01, 0x02, 0x03, 0x04))
        )
    }

    @Test
    fun skiaImageToWasmPainterRespectsOwnedAndBorrowedDisposal() {
        val pngBytes = STATIC_PNG_2X2_BASE64.decodeBase64()!!.toByteArray()
        val ownedSkiaImage = SkiaImage.makeFromEncoded(pngBytes)
        var disposeCount = 0
        val ownedWrapper =
            assertIs<WasmSkiaBitmapPainter>(
                ownedSkiaImage.toWasmPainter(
                    filterQuality = FilterQuality.None,
                    ownsSkiaImage = true,
                    onDispose = { disposeCount++ },
                )
            )
        assertFalse(ownedSkiaImage.isClosed)
        assertFalse(ownedWrapper.isDisposed)
        ownedWrapper.onForgotten()
        ownedWrapper.onAbandoned()
        assertTrue(ownedWrapper.isDisposed)
        assertTrue(ownedSkiaImage.isClosed)
        assertTrue(isComposeImageBitmapClosed(ownedWrapper.imageBitmap))
        assertEquals(1, disposeCount)

        val webpBytes = STATIC_WEBP_2X2_BASE64.decodeBase64()!!.toByteArray()
        val borrowedSkiaImage = SkiaImage.makeFromEncoded(webpBytes)
        try {
            val borrowedWrapper =
                assertIs<WasmSkiaBitmapPainter>(
                    borrowedSkiaImage.toWasmPainter(
                        filterQuality = FilterQuality.Low,
                        ownsSkiaImage = false,
                    )
                )
            borrowedWrapper.onForgotten()
            assertTrue(borrowedWrapper.isDisposed)
            assertTrue(isComposeImageBitmapClosed(borrowedWrapper.imageBitmap))
            assertFalse(borrowedSkiaImage.isClosed)
        } finally {
            closeSkiaImageSafely(borrowedSkiaImage)
        }
    }

    @Test
    fun skiaImageToWasmPainterHandlesAlreadyClosedImageWithoutReadingDimensions() {
        val pngBytes = STATIC_PNG_2X2_BASE64.decodeBase64()!!.toByteArray()
        val defaultClosedPainter =
            SkiaImage.makeFromEncoded(pngBytes).run {
                close()
                assertTrue(isClosed)
                toWasmPainter()
            }
        assertEquals(
            Size.Unspecified,
            assertIs<EmptyPlatformImagePainter>(defaultClosedPainter).intrinsicSize,
        )

        var ownedDisposeCount = 0
        val closedOwnedPainter =
            SkiaImage.makeFromEncoded(pngBytes).run {
                close()
                assertTrue(isClosed)
                toWasmPainter(
                    filterQuality = FilterQuality.High,
                    ownsSkiaImage = true,
                    onDispose = { ownedDisposeCount++ },
                )
            }
        val ownedEmpty = assertIs<EmptyPlatformImagePainter>(closedOwnedPainter)
        assertEquals(Size.Unspecified, ownedEmpty.intrinsicSize)
        assertEquals(0, ownedDisposeCount)

        val webpBytes = STATIC_WEBP_2X2_BASE64.decodeBase64()!!.toByteArray()
        var borrowedDisposeCount = 0
        val closedBorrowedPainter =
            SkiaImage.makeFromEncoded(webpBytes).run {
                close()
                assertTrue(isClosed)
                toWasmPainter(
                    filterQuality = FilterQuality.Medium,
                    ownsSkiaImage = false,
                    onDispose = { borrowedDisposeCount++ },
                )
            }
        val borrowedEmpty = assertIs<EmptyPlatformImagePainter>(closedBorrowedPainter)
        assertEquals(Size.Unspecified, borrowedEmpty.intrinsicSize)
        assertEquals(0, borrowedDisposeCount)

        val closedAfterReadPainter =
            SkiaImage.makeFromEncoded(pngBytes).run {
                assertEquals(2, width)
                assertEquals(2, height)
                close()
                toWasmPainter(ownsSkiaImage = false)
            }
        assertEquals(
            Size.Unspecified,
            assertIs<EmptyPlatformImagePainter>(closedAfterReadPainter).intrinsicSize,
        )

        val recordingCanvas = WasmRecordingCanvas()
        drawWithCanvas(ownedEmpty, recordingCanvas, Size(4f, 4f))
        drawWithCanvas(borrowedEmpty, recordingCanvas, Size(4f, 4f))
        assertEquals(0, recordingCanvas.drawImageRectCount)
    }

    @Test
    fun wasmSkiaBitmapPainterHandlesExternallyClosedImageBitmapSafely() {
        val pixels = IntArray(4) { 0xFF336699.toInt() }
        val closedAtCreation =
            assertNotNull(
                gifFrameBufferToImageBitmap(
                    GifFrameBuffer(width = 2, height = 2, pixels = pixels, hasAlpha = false)
                )
            )
        closeComposeImageBitmapSafely(closedAtCreation)
        assertTrue(isComposeImageBitmapClosed(closedAtCreation))

        val preClosedPainter = WasmSkiaBitmapPainter(closedAtCreation)
        assertEquals(Size.Unspecified, preClosedPainter.intrinsicSize)
        val recordingCanvas = WasmRecordingCanvas()
        drawWithCanvas(preClosedPainter, recordingCanvas, Size(2f, 2f))
        assertEquals(0, recordingCanvas.drawImageRectCount)
        preClosedPainter.onForgotten()
        assertTrue(preClosedPainter.isDisposed)

        val openBitmap =
            assertNotNull(
                gifFrameBufferToImageBitmap(
                    GifFrameBuffer(width = 2, height = 2, pixels = pixels, hasAlpha = false)
                )
            )
        val painter = WasmSkiaBitmapPainter(openBitmap)
        assertEquals(Size(2f, 2f), painter.intrinsicSize)
        closeComposeImageBitmapSafely(openBitmap)
        assertTrue(isComposeImageBitmapClosed(openBitmap))
        drawWithCanvas(painter, recordingCanvas, Size(2f, 2f))
        assertEquals(0, recordingCanvas.drawImageRectCount)
        painter.onForgotten()
        assertTrue(painter.isDisposed)
    }

    @Test
    fun browserImageBitmapBridgeReusesScratchOffscreenCanvasShrinksAndSupportsTeardown() {
        releaseWasmScratchCanvas()
        val saved = jsSaveCanvasGlobals()
        try {
            val mockState = jsInstallMockOffscreenCanvas()

            val firstBitmap =
                jsCreateMockImageBitmap(
                    width = 2,
                    height = 2,
                    r = 0xAA,
                    g = 0x22,
                    b = 0x44,
                    a = 0xFF,
                )
            val firstImage = WasmPlatformImage.fromImageBitmap(firstBitmap, hasAlpha = true)
            val firstPainter =
                assertIs<WasmSkiaBitmapPainter>(firstImage.toPainter(FilterQuality.High))
            assertEquals("offscreen", activeWasmScratchCanvasKind())
            assertTrue(hasActiveWasmScratchCanvas())
            assertEquals(1, jsMockCreatedCount(mockState))
            assertEquals(0, jsMockLastCanvasWidth(mockState))
            assertEquals(0, jsMockLastCanvasHeight(mockState))
            val firstPixels = IntArray(4)
            firstPainter.imageBitmap.readPixels(firstPixels)
            assertEquals(0xFFAA2244.toInt(), firstPixels[0])
            firstPainter.onForgotten()
            assertFalse(firstImage.isRecycled)

            val secondBitmap =
                jsCreateMockImageBitmap(
                    width = 4,
                    height = 3,
                    r = 0x10,
                    g = 0x80,
                    b = 0xE0,
                    a = 0xFF,
                )
            val secondImage = WasmPlatformImage.fromImageBitmap(secondBitmap, hasAlpha = false)
            val secondPainter = assertIs<WasmSkiaBitmapPainter>(secondImage.toPainter())
            assertEquals(1, jsMockCreatedCount(mockState))
            assertEquals(2, jsMockDrawCount(mockState))
            assertEquals(0, jsMockLastCanvasWidth(mockState))
            assertEquals(0, jsMockLastCanvasHeight(mockState))
            val secondPixels = IntArray(12)
            secondPainter.imageBitmap.readPixels(secondPixels)
            assertEquals(0xFF1080E0.toInt(), secondPixels[0])
            secondPainter.onAbandoned()
            assertFalse(secondImage.isRecycled)

            verifyScratchTeardownAndFailureShrink(mockState, firstImage)
            firstImage.recycle()
            secondImage.recycle()
        } finally {
            releaseWasmScratchCanvas()
            jsRestoreCanvasGlobals(saved)
        }
    }

    @Test
    fun browserImageBitmapBridgeFallsBackToHiddenDomCanvasAndWorksInRealBrowser() {
        releaseWasmScratchCanvas()
        val saved = jsSaveCanvasGlobals()
        try {
            val domState = jsInstallMockDomCanvasOnly()
            val mockBitmap =
                jsCreateMockImageBitmap(
                    width = 3,
                    height = 2,
                    r = 0x33,
                    g = 0x99,
                    b = 0xCC,
                    a = 0xFF,
                )
            val image = WasmPlatformImage.fromImageBitmap(mockBitmap, hasAlpha = true)
            val painter = assertIs<WasmSkiaBitmapPainter>(image.toPainter(FilterQuality.Medium))
            assertEquals("dom", activeWasmScratchCanvasKind())
            assertEquals(1, jsMockCreatedCount(domState))
            assertEquals("none", jsMockLastCanvasDisplayStyle(domState))
            assertEquals(0, jsMockLastCanvasWidth(domState))
            assertEquals(0, jsMockLastCanvasHeight(domState))
            val readBack = IntArray(6)
            painter.imageBitmap.readPixels(readBack)
            assertEquals(0xFF3399CC.toInt(), readBack[0])
            painter.onForgotten()

            val painter2 = assertIs<WasmSkiaBitmapPainter>(image.toPainter())
            assertEquals(1, jsMockCreatedCount(domState))
            assertEquals(0, jsMockLastCanvasWidth(domState))
            assertEquals(0, jsMockLastCanvasHeight(domState))
            painter2.onAbandoned()
            assertFalse(image.isRecycled)
            image.recycle()
        } finally {
            releaseWasmScratchCanvas()
            jsRestoreCanvasGlobals(saved)
        }

        verifyRealBrowserOffscreenExtractionIfAvailable()
    }

    private fun verifyFilterQualityAndDisposal(
        image: WasmPlatformImage,
        quality: FilterQuality,
        expectedColor: Int,
    ) {
        val painter = assertIs<WasmSkiaBitmapPainter>(image.toPainter(quality))
        assertEquals(quality, painter.filterQuality)
        assertFalse(painter.isDisposed)
        assertFalse(isComposeImageBitmapClosed(painter.imageBitmap))

        val recordingCanvas = WasmRecordingCanvas()
        val drawSize = Size(TEST_WIDTH.toFloat(), TEST_HEIGHT.toFloat())
        drawWithCanvas(painter, recordingCanvas, drawSize)
        assertEquals(1, recordingCanvas.drawImageRectCount)
        assertEquals(quality, recordingCanvas.lastFilterQuality)

        val rendered = drawPainterToSkiaSurface(painter, TEST_WIDTH, TEST_HEIGHT)
        assertEquals(expectedColor, rendered[0])

        painter.onForgotten()
        painter.onForgotten()
        painter.onAbandoned()
        assertTrue(painter.isDisposed)
        assertTrue(isComposeImageBitmapClosed(painter.imageBitmap))
        assertFalse(image.isRecycled)

        drawWithCanvas(painter, recordingCanvas, drawSize)
        assertEquals(1, recordingCanvas.drawImageRectCount)
    }

    private fun verifyScratchTeardownAndFailureShrink(
        mockState: JsAny,
        reusableImage: WasmPlatformImage,
    ) {
        jsSetMockThrowOnDraw(mockState, true)
        val failingBitmap =
            jsCreateMockImageBitmap(width = 8, height = 8, r = 0x00, g = 0x00, b = 0x00, a = 0xFF)
        val failingImage = WasmPlatformImage.fromImageBitmap(failingBitmap, hasAlpha = true)
        assertIs<EmptyPlatformImagePainter>(failingImage.toPainter())
        assertEquals(0, jsMockLastCanvasWidth(mockState))
        assertEquals(0, jsMockLastCanvasHeight(mockState))
        jsSetMockThrowOnDraw(mockState, false)
        failingImage.recycle()

        releaseWasmScratchCanvas()
        assertFalse(hasActiveWasmScratchCanvas())
        assertNull(activeWasmScratchCanvasKind())

        val thirdPainter = assertIs<WasmSkiaBitmapPainter>(reusableImage.toPainter())
        assertEquals(2, jsMockCreatedCount(mockState))
        assertEquals(0, jsMockLastCanvasWidth(mockState))
        assertEquals(0, jsMockLastCanvasHeight(mockState))
        thirdPainter.onForgotten()
    }

    private fun verifyRealBrowserOffscreenExtractionIfAvailable() {
        if (!jsHasRealBrowserOffscreenAndCreateImageBitmap()) {
            return
        }
        val realBitmap =
            jsCreateRealImageBitmapFromRgba(
                width = 2,
                height = 2,
                r = 0xFE,
                g = 0x42,
                b = 0x19,
                a = 0xFF,
            ) ?: return
        val realPlatformImage = WasmPlatformImage.fromImageBitmap(realBitmap, hasAlpha = false)
        try {
            val realPainter =
                assertIs<WasmSkiaBitmapPainter>(realPlatformImage.toPainter(FilterQuality.High))
            assertTrue(hasActiveWasmScratchCanvas())
            val outPixels = IntArray(4)
            realPainter.imageBitmap.readPixels(outPixels)
            assertEquals(0xFFFE4219.toInt(), outPixels[0])
            realPainter.onForgotten()
            assertTrue(realPainter.isDisposed)
            assertFalse(realPlatformImage.isRecycled)
        } finally {
            realPlatformImage.recycle()
            releaseWasmScratchCanvas()
        }
    }

    private companion object {
        private const val TEST_WIDTH = 4
        private const val TEST_HEIGHT = 3
    }
}

class WasmAnimatedImagePainterTest {
    @Test
    fun animatedGifBridgeHonorsVisibilityLifecycleAndClosesReplacedAndDisposedFrames() = runTest {
        val red = 0xFFFF0000.toInt()
        val green = 0xFF00FF00.toInt()
        val blue = 0xFF0000FF.toInt()
        val gifBytes =
            buildThreeFrameGif(red, green, blue, 0xFF000000.toInt(), netscapeLoopCount = 1)
        val fakeDoc = jsCreateFakeDocument("visible")
        val lifecycleObserver = WasmVisibilityLifecycleObserver(document = fakeDoc)
        val disposedFrames = ArrayList<ImageBitmap>()
        val clock = WasmManualFrameClock()
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob() + clock)
        try {
            var animationEnds = 0
            val painter =
                assertIs<AnimatedImagePainter>(
                    createWasmAnimatedImagePainter(
                        bytes = gifBytes,
                        scope = scope,
                        lifecycleState = lifecycleObserver.state,
                        filterQuality = FilterQuality.Medium,
                        onAnimationEnd = { animationEnds++ },
                        onFrameDisposed = { disposedFrames.add(it) },
                    )
                )
            lifecycleObserver.onRemembered()
            painter.onRemembered()
            testScheduler.runCurrent()
            assertEquals(red, drawPainterToSkiaSurface(painter, 4, 4)[0])
            assertTrue(disposedFrames.isEmpty())

            clock.sendFrame()
            testScheduler.runCurrent()
            advanceAndRun(clock, 100L)
            assertEquals(1, painter.currentFrameIndex)
            assertTrue(isComposeImageBitmapClosed(disposedFrames.single()))
            assertEquals(green, drawPainterToSkiaSurface(painter, 4, 4)[0])

            verifyVisibilityPauseAndResume(fakeDoc, painter, clock, expectedPausedFrame = 1)
            advanceAndRun(clock, 100L)
            assertEquals(blue, drawPainterToSkiaSurface(painter, 4, 4)[0])

            repeat(4) { advanceAndRun(clock, 100L) }
            assertFalse(painter.isAnimationRunning)
            assertEquals(2, painter.completedLoops)
            assertEquals(1, animationEnds)
            assertEquals(5, disposedFrames.size)
            assertEquals(blue, drawPainterToSkiaSurface(painter, 4, 4)[0])

            painter.onForgotten()
            testScheduler.runCurrent()
            assertTrue(painter.isDisposed)
            assertEquals(6, disposedFrames.size)
            assertTrue(disposedFrames.all(::isComposeImageBitmapClosed))
        } finally {
            lifecycleObserver.onForgotten()
            scope.coroutineContext[Job]?.cancel()
        }
    }

    @Test
    fun trackedFrameSourcePreservesActiveFrameOnDecodeFailureAndDisposesOnClear() {
        val red = 0xFFFF0000.toInt()
        var failSecondFrame = false
        val innerSource =
            object : AnimatedImageFrameSource {
                private var idx = -1
                private val bitmap =
                    assertNotNull(
                        gifFrameBufferToImageBitmap(
                            GifFrameBuffer(2, 2, IntArray(4) { red }, hasAlpha = false)
                        )
                    )

                override val intrinsicWidth: Int = 2
                override val intrinsicHeight: Int = 2
                override val frameCount: Int = 2
                override val totalIterationCount: Int = 0
                override val currentFrameIndex: Int
                    get() = idx

                override fun advance() {
                    idx = (idx + 1) % 2
                }

                override fun nextDelayMillis(): Long = 50L

                override fun decodeCurrentFrameBitmap(): ImageBitmap? =
                    if (failSecondFrame) null else bitmap

                override fun reset() {
                    idx = -1
                }

                override fun dispose() = Unit
            }
        val disposed = ArrayList<ImageBitmap>()
        val tracked = WasmTrackedFrameSource(innerSource) { disposed.add(it) }
        tracked.advance()
        val active = assertNotNull(tracked.decodeCurrentFrameBitmap())
        assertFalse(isComposeImageBitmapClosed(active))
        failSecondFrame = true
        tracked.advance()
        assertNull(tracked.decodeCurrentFrameBitmap())
        assertFalse(isComposeImageBitmapClosed(active))
        assertTrue(disposed.isEmpty())
        tracked.dispose()
        assertTrue(isComposeImageBitmapClosed(active))
        assertEquals(1, disposed.size)
    }

    @Test
    fun animatedWebpCodecBridgeHonorsVisibilityLifecycleAndClosesReplacedFrames() = runTest {
        val infWebpBytes = ANIMATED_WEBP_INF_BASE64.decodeBase64()!!.toByteArray()
        val disposedInfFrames = ArrayList<ImageBitmap>()
        val infSource =
            assertNotNull(
                WasmAnimatedCodecFrameSource.fromBytes(infWebpBytes) { disposedInfFrames.add(it) }
            )
        assertEquals(4, infSource.intrinsicWidth)
        assertEquals(3, infSource.frameCount)
        assertEquals(
            AnimatedImagePainter.TOTAL_ITERATION_COUNT_FOREVER,
            infSource.totalIterationCount,
        )
        val fakeDoc = jsCreateFakeDocument("visible")
        val lifecycleObserver = WasmVisibilityLifecycleObserver(document = fakeDoc)
        val clock = WasmManualFrameClock()
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob() + clock)
        try {
            val infPainter =
                AnimatedImagePainter(
                    frameSource = infSource,
                    scope = scope,
                    lifecycleState = lifecycleObserver.state,
                    filterQuality = FilterQuality.High,
                )
            lifecycleObserver.onRemembered()
            infPainter.onRemembered()
            testScheduler.runCurrent()

            val frame0 = assertNotNull(infSource.currentActiveFrameBitmap)
            assertEquals(0xFFFF0000.toInt(), drawPainterToSkiaSurface(infPainter, 4, 4)[0])

            clock.sendFrame()
            testScheduler.runCurrent()
            advanceAndRun(clock, 50L)
            val frame1 = assertNotNull(infSource.currentActiveFrameBitmap)
            assertNotEquals(frame0, frame1)
            assertTrue(isComposeImageBitmapClosed(frame0))
            assertFalse(isComposeImageBitmapClosed(frame1))
            assertEquals(0xFF00FF00.toInt(), drawPainterToSkiaSurface(infPainter, 4, 4)[0])

            verifyVisibilityPauseAndResume(fakeDoc, infPainter, clock, expectedPausedFrame = 1)
            assertFalse(isComposeImageBitmapClosed(frame1))
            advanceAndRun(clock, 75L)
            val frame2 = assertNotNull(infSource.currentActiveFrameBitmap)
            assertTrue(isComposeImageBitmapClosed(frame1))
            assertFalse(isComposeImageBitmapClosed(frame2))
            assertEquals(0xFF0000FF.toInt(), drawPainterToSkiaSurface(infPainter, 4, 4)[0])

            infPainter.onAbandoned()
            infPainter.onAbandoned()
            testScheduler.runCurrent()
            assertTrue(infPainter.isDisposed && infSource.isDisposed && infSource.isCodecClosed)
            assertTrue(isComposeImageBitmapClosed(frame2))
            assertEquals(3, disposedInfFrames.size)
        } finally {
            lifecycleObserver.onForgotten()
            scope.coroutineContext[Job]?.cancel()
        }
    }

    private fun TestScope.verifyVisibilityPauseAndResume(
        fakeDoc: JsAny,
        painter: AnimatedImagePainter,
        clock: WasmManualFrameClock,
        expectedPausedFrame: Int,
    ) {
        jsSetVisibilityAndDispatch(fakeDoc, "hidden")
        testScheduler.runCurrent()
        assertFalse(painter.isAnimationRunning)
        clock.advanceTimeOnly(5_000L * 1_000_000L)
        testScheduler.runCurrent()
        assertEquals(expectedPausedFrame, painter.currentFrameIndex)

        jsSetVisibilityAndDispatch(fakeDoc, "visible")
        testScheduler.runCurrent()
        assertTrue(painter.isAnimationRunning)
        clock.sendFrame()
        testScheduler.runCurrent()
    }

    @Test
    fun animatedWebpCodecHandlesOverlayBlendingAndFiniteLoops() = runTest {
        val overlayBytes = ANIMATED_WEBP_OVERLAY_BASE64.decodeBase64()!!.toByteArray()
        val overlaySource = assertNotNull(WasmAnimatedCodecFrameSource.fromBytes(overlayBytes))
        try {
            overlaySource.advance()
            val f0 = assertNotNull(overlaySource.decodeCurrentFrameBitmap())
            val p0 = IntArray(16)
            f0.readPixels(p0)
            assertEquals(0xFFFF0000.toInt(), p0[0])
            assertEquals(0xFFFF0000.toInt(), p0[2 * 4 + 2])

            overlaySource.advance()
            val f1 = assertNotNull(overlaySource.decodeCurrentFrameBitmap())
            assertTrue(isComposeImageBitmapClosed(f0))
            assertFalse(isComposeImageBitmapClosed(f1))
            val p1 = IntArray(16)
            f1.readPixels(p1)
            assertEquals(0xFFFF0000.toInt(), p1[0])
            assertEquals(0xFF00FF00.toInt(), p1[2 * 4 + 2])
        } finally {
            overlaySource.dispose()
            assertTrue(overlaySource.isCodecClosed)
        }

        val finiteWebpBytes = ANIMATED_WEBP_FIN2_BASE64.decodeBase64()!!.toByteArray()
        val finiteClock = WasmManualFrameClock()
        val finiteScope =
            CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob() + finiteClock)
        try {
            var ends = 0
            val finitePainter =
                assertIs<AnimatedImagePainter>(
                    createWasmAnimatedImagePainter(
                        bytes = finiteWebpBytes,
                        scope = finiteScope,
                        onAnimationEnd = { ends++ },
                    )
                )
            finitePainter.onRemembered()
            testScheduler.runCurrent()
            finiteClock.sendFrame()
            testScheduler.runCurrent()
            repeat(4) { advanceAndRun(finiteClock, 40L) }
            assertFalse(finitePainter.isAnimationRunning)
            assertEquals(2, finitePainter.completedLoops)
            assertEquals(1, ends)
            finitePainter.onForgotten()
        } finally {
            finiteScope.coroutineContext[Job]?.cancel()
        }
    }

    @Test
    fun singleThreadEventLoopWithBroadcastFrameClockAdvancesAnimationWithoutBlocking() = runTest {
        val webpBytes = ANIMATED_WEBP_INF_BASE64.decodeBase64()!!.toByteArray()
        val frameClock = BroadcastFrameClock()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob() + frameClock)
        val disposed = ArrayList<ImageBitmap>()
        try {
            val painter =
                assertIs<AnimatedImagePainter>(
                    createWasmAnimatedImagePainter(
                        bytes = webpBytes,
                        scope = scope,
                        filterQuality = FilterQuality.Low,
                        onFrameDisposed = { disposed.add(it) },
                    )
                )
            painter.onRemembered()
            testScheduler.runCurrent()
            assertEquals(0, painter.currentFrameIndex)

            frameClock.sendFrame(0L)
            testScheduler.runCurrent()
            frameClock.sendFrame(50L * 1_000_000L)
            testScheduler.runCurrent()
            assertEquals(1, painter.currentFrameIndex)
            assertEquals(1, disposed.size)
            assertTrue(isComposeImageBitmapClosed(disposed[0]))

            painter.onForgotten()
            testScheduler.runCurrent()
            assertTrue(painter.isDisposed)
            assertEquals(2, disposed.size)
            assertTrue(disposed.all(::isComposeImageBitmapClosed))
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }

    @Test
    fun animatedCodecFrameSourceHandlesClosedCodecSafely() {
        val webpBytes = ANIMATED_WEBP_INF_BASE64.decodeBase64()!!.toByteArray()
        val dataOwned = Data.makeFromBytes(webpBytes)
        val closedOwnedCodec =
            try {
                Codec.makeFromData(dataOwned)
            } finally {
                closeSkiaDataSafely(dataOwned)
            }
        closedOwnedCodec.close()
        assertNull(WasmAnimatedCodecFrameSource.fromCodec(closedOwnedCodec, ownsCodec = true))
        assertNull(WasmAnimatedCodecFrameSource.fromCodec(closedOwnedCodec, ownsCodec = false))

        val dataBorrowed = Data.makeFromBytes(webpBytes)
        val borrowedCodec =
            try {
                Codec.makeFromData(dataBorrowed)
            } finally {
                closeSkiaDataSafely(dataBorrowed)
            }
        val source =
            assertNotNull(WasmAnimatedCodecFrameSource.fromCodec(borrowedCodec, ownsCodec = false))
        try {
            source.advance()
            borrowedCodec.close()
            assertTrue(source.isCodecClosed)
            assertNull(source.decodeCurrentFrameBitmap())
        } finally {
            source.dispose()
            closeSkiaCodecSafely(borrowedCodec)
        }
    }

    private fun TestScope.advanceAndRun(clock: WasmManualFrameClock, millis: Long) {
        clock.advanceByMillis(millis)
        testScheduler.runCurrent()
    }
}

private const val STATIC_PNG_2X2_BASE64 =
    "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAAF0lEQVR4nGMQVDL+7xKa1sDwnwGM/gMANQQG" +
        "4Ud7sY8AAAAASUVORK5CYII="
private const val STATIC_WEBP_2X2_BASE64 =
    "UklGRjYAAABXRUJQVlA4TCkAAAAvAUAAEB8gEEhxLCssECA0WPHfRiCbLKb7syUgKLpuucA7yQnrENH/CAA="
private const val ANIMATED_WEBP_INF_BASE64 =
    "UklGRrQAAABXRUJQVlA4WAoAAAACAAAAAwAAAwAAQU5JTQYAAAD/////AABBTk1GKAAAAAAAAAAAAAMAAAMAAD" +
        "IAAAJWUDhMDwAAAC8DwAAABxD9j/4HIqL/AQBBTk1GKAAAAAAAAAAAAAMAAAMAAEsAAAJWUDhMDwAAAC8D" +
        "wAAAB9D/iP4HIqL/AQBBTk1GKAAAAAAAAAAAAAMAAAMAAGQAAAJWUDhMDwAAAC8DwAAABxDR//4HIqL/AQA="
private const val ANIMATED_WEBP_OVERLAY_BASE64 =
    "UklGRoQAAABXRUJQVlA4WAoAAAACAAAAAwAAAwAAQU5JTQYAAAD/////AABBTk1GKAAAAAAAAAAAAAMAAAMAAD" +
        "IAAAJWUDhMDwAAAC8DwAAABxD9j/4HIqL/AQBBTk1GKAAAAAEAAAEAAAEAAAEAADIAAABWUDhMDwAAAC8B" +
        "QAAAB9D/iP4HIqL/AQA="
private const val ANIMATED_WEBP_FIN2_BASE64 =
    "UklGRoQAAABXRUJQVlA4WAoAAAACAAAAAwAAAwAAQU5JTQYAAAD/////AgBBTk1GKAAAAAAAAAAAAAMAAAMAAC" +
        "gAAAJWUDhMEAAAAC8DwAAAB9D//kf/AxHR/wBBTk1GKAAAAAAAAAAAAAMAAAMAACgAAAJWUDhMEAAAAC8D" +
        "wAAAB9D/6H//AxHR/wA="

private fun drawWithCanvas(painter: Painter, canvas: Canvas, size: Size) {
    CanvasDrawScope().draw(
        density = Density(1f),
        layoutDirection = LayoutDirection.Ltr,
        canvas = canvas,
        size = size,
    ) {
        with(painter) { draw(size = size) }
    }
}

private fun drawPainterToSkiaSurface(painter: Painter, width: Int, height: Int): IntArray {
    val surface = Surface.makeRasterN32Premul(width, height)
    return try {
        drawWithCanvas(
            painter,
            surface.canvas.asComposeCanvas(),
            Size(width.toFloat(), height.toFloat()),
        )
        val snapshot = surface.makeImageSnapshot()
        val composeBmp =
            assertNotNull(skiaImageToComposeImageBitmap(snapshot, closeSourceImage = true))
        try {
            IntArray(width * height).also { composeBmp.readPixels(it) }
        } finally {
            closeComposeImageBitmapSafely(composeBmp)
        }
    } finally {
        surface.close()
    }
}

private class WasmManualFrameClock(initialTimeNanos: Long = 0L) : MonotonicFrameClock {
    private var currentTimeNanos: Long = initialTimeNanos
    private val waiters = mutableListOf<Pair<CancellableContinuation<Any?>, (Long) -> Any?>>()

    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R =
        suspendCancellableCoroutine { cont ->
            val entry = (cont as CancellableContinuation<Any?>) to (onFrame as (Long) -> Any?)
            waiters.add(entry)
            cont.invokeOnCancellation { waiters.remove(entry) }
        }

    fun sendFrame(frameTimeNanos: Long = currentTimeNanos) {
        currentTimeNanos = frameTimeNanos
        val snapshot = waiters.toList()
        waiters.clear()
        for ((cont, onFrame) in snapshot) {
            if (cont.isActive) {
                cont.resumeWith(runCatching { onFrame(frameTimeNanos) })
            }
        }
    }

    fun advanceByMillis(millis: Long) {
        sendFrame(currentTimeNanos + millis * 1_000_000L)
    }

    fun advanceTimeOnly(deltaNanos: Long) {
        currentTimeNanos += deltaNanos
    }
}

@Suppress("TooManyFunctions")
private class WasmRecordingCanvas : Canvas {
    var drawImageRectCount: Int = 0
    var lastFilterQuality: FilterQuality? = null

    override fun save() = Unit

    override fun restore() = Unit

    override fun saveLayer(bounds: Rect, paint: Paint) = Unit

    override fun translate(dx: Float, dy: Float) = Unit

    override fun scale(sx: Float, sy: Float) = Unit

    override fun rotate(degrees: Float) = Unit

    override fun skew(sx: Float, sy: Float) = Unit

    override fun concat(matrix: androidx.compose.ui.graphics.Matrix) = Unit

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
        drawImageRectCount++
        lastFilterQuality = paint.filterQuality
    }

    override fun drawPoints(pointMode: PointMode, points: List<Offset>, paint: Paint) = Unit

    override fun drawRawPoints(pointMode: PointMode, points: FloatArray, paint: Paint) = Unit

    override fun drawVertices(
        vertices: Vertices,
        blendMode: androidx.compose.ui.graphics.BlendMode,
        paint: Paint,
    ) = Unit

    override fun enableZ() = Unit

    override fun disableZ() = Unit
}

private fun buildThreeFrameGif(
    red: Int,
    green: Int,
    blue: Int,
    black: Int,
    netscapeLoopCount: Int,
): ByteArray {
    val buf = Buffer()
    buf.writeUtf8("GIF89a")
    buf.writeShortLe(4)
    buf.writeShortLe(4)
    buf.writeByte(0x80 or (1 shl 5) or 1)
    buf.writeByte(0)
    buf.writeByte(0)
    for (color in intArrayOf(red, green, blue, black)) {
        buf.writeByte((color shr 16) and 0xFF)
        buf.writeByte((color shr 8) and 0xFF)
        buf.writeByte(color and 0xFF)
    }
    buf.writeByte(0x21)
    buf.writeByte(0xFF)
    buf.writeByte(11)
    buf.writeUtf8("NETSCAPE2.0")
    buf.writeByte(3)
    buf.writeByte(1)
    buf.writeShortLe(netscapeLoopCount)
    buf.writeByte(0)

    writeSimpleGifFrame(buf, delayCentiseconds = 10, colorIndex = 0)
    writeSimpleGifFrame(buf, delayCentiseconds = 10, colorIndex = 1)
    writeSimpleGifFrame(buf, delayCentiseconds = 10, colorIndex = 2)
    buf.writeByte(0x3B)
    return buf.readByteArray()
}

private fun writeSimpleGifFrame(buf: Buffer, delayCentiseconds: Int, colorIndex: Byte) {
    buf.writeByte(0x21)
    buf.writeByte(0xF9)
    buf.writeByte(0x04)
    buf.writeByte((CoreGifFrame.DISPOSAL_NONE and 0x07) shl 2)
    buf.writeShortLe(delayCentiseconds)
    buf.writeByte(0)
    buf.writeByte(0x00)

    buf.writeByte(0x2C)
    buf.writeShortLe(0)
    buf.writeShortLe(0)
    buf.writeShortLe(4)
    buf.writeShortLe(4)
    buf.writeByte(0)

    buf.writeByte(2)
    val clearCode = 4
    val eoiCode = 5
    val codeSize = 3
    val bitStream = ArrayList<Byte>()
    var bitBuffer = 0
    var bitCount = 0

    fun emit(code: Int) {
        bitBuffer = bitBuffer or (code shl bitCount)
        bitCount += codeSize
        while (bitCount >= 8) {
            bitStream.add((bitBuffer and 0xFF).toByte())
            bitBuffer = bitBuffer ushr 8
            bitCount -= 8
        }
    }

    emit(clearCode)
    repeat(16) { emit(colorIndex.toInt() and 0xFF) }
    emit(eoiCode)
    if (bitCount > 0) {
        bitStream.add((bitBuffer and 0xFF).toByte())
    }
    buf.writeByte(bitStream.size)
    for (b in bitStream) {
        buf.writeByte(b.toInt() and 0xFF)
    }
    buf.writeByte(0x00)
}

private fun jsSaveCanvasGlobals(): JsAny =
    js(
        """{
            const desc = Object.getOwnPropertyDescriptor(globalThis, 'document');
            const docWritable = !desc || (desc.writable === true || typeof desc.set === 'function');
            const doc = globalThis.document;
            return {
                OffscreenCanvas: globalThis.OffscreenCanvas,
                document: doc,
                documentWritable: docWritable,
                createElement: doc != null ? doc.createElement : undefined,
            };
        }"""
    )

private fun jsRestoreCanvasGlobals(saved: JsAny): Unit =
    js(
        """{
            globalThis.OffscreenCanvas = saved.OffscreenCanvas;
            if (saved.documentWritable) {
                globalThis.document = saved.document;
            } else if (globalThis.document != null && saved.createElement !== undefined) {
                globalThis.document.createElement = saved.createElement;
            }
        }"""
    )

private fun jsInstallMockOffscreenCanvas(): JsAny =
    js(
        """{
            const state = { created: 0, draws: 0, lastWidth: -1, lastHeight: -1, throwOnDraw: false };
            globalThis.OffscreenCanvas = class MockOffscreenCanvas {
                constructor(width, height) {
                    state.created += 1;
                    this._width = width;
                    this._height = height;
                    state.lastWidth = width;
                    state.lastHeight = height;
                }
                get width() { return this._width; }
                set width(v) { this._width = v; state.lastWidth = v; }
                get height() { return this._height; }
                set height(v) { this._height = v; state.lastHeight = v; }
                getContext(type) {
                    if (type !== '2d') return null;
                    const self = this;
                    return {
                        _bitmap: null,
                        clearRect() {},
                        drawImage(bmp) {
                            state.draws += 1;
                            if (state.throwOnDraw) {
                                throw new Error('Simulated drawImage failure');
                            }
                            this._bitmap = bmp;
                        },
                        getImageData(x, y, w, h) {
                            const data = new Uint8ClampedArray(w * h * 4);
                            const bmp = this._bitmap;
                            for (let i = 0; i < w * h; i++) {
                                const o = i * 4;
                                data[o] = bmp._r;
                                data[o + 1] = bmp._g;
                                data[o + 2] = bmp._b;
                                data[o + 3] = bmp._a;
                            }
                            return { data };
                        },
                    };
                }
            };
            return state;
        }"""
    )

private fun jsInstallMockDomCanvasOnly(): JsAny =
    js(
        """{
            globalThis.OffscreenCanvas = undefined;
            const state = { created: 0, draws: 0, lastWidth: -1, lastHeight: -1, lastDisplay: '' };
            const createMockCanvas = (tag) => {
                if (tag !== 'canvas') return null;
                state.created += 1;
                return {
                    _width: 0,
                    _height: 0,
                    style: {
                        set display(v) { state.lastDisplay = String(v); },
                        get display() { return state.lastDisplay; },
                    },
                    get width() { return this._width; },
                    set width(v) { this._width = v; state.lastWidth = v; },
                    get height() { return this._height; },
                    set height(v) { this._height = v; state.lastHeight = v; },
                    getContext(type) {
                        if (type !== '2d') return null;
                        return {
                            _bitmap: null,
                            clearRect() {},
                            drawImage(bmp) {
                                state.draws += 1;
                                this._bitmap = bmp;
                            },
                            getImageData(x, y, w, h) {
                                const data = new Uint8ClampedArray(w * h * 4);
                                const bmp = this._bitmap;
                                for (let i = 0; i < w * h; i++) {
                                    const o = i * 4;
                                    data[o] = bmp._r;
                                    data[o + 1] = bmp._g;
                                    data[o + 2] = bmp._b;
                                    data[o + 3] = bmp._a;
                                }
                                return { data };
                            },
                        };
                    },
                };
            };
            const desc = Object.getOwnPropertyDescriptor(globalThis, 'document');
            const docWritable = !desc || (desc.writable === true || typeof desc.set === 'function');
            if (docWritable) {
                globalThis.document = { createElement: createMockCanvas };
            } else {
                globalThis.document.createElement = createMockCanvas;
            }
            return state;
        }"""
    )

private fun jsCreateMockImageBitmap(
    width: Int,
    height: Int,
    r: Int,
    g: Int,
    b: Int,
    a: Int,
): JsAny = js("({ width: width, height: height, _r: r, _g: g, _b: b, _a: a, close() {} })")

private fun jsMockCreatedCount(state: JsAny): Int = js("state.created | 0")

private fun jsMockDrawCount(state: JsAny): Int = js("state.draws | 0")

private fun jsMockLastCanvasWidth(state: JsAny): Int = js("state.lastWidth | 0")

private fun jsMockLastCanvasHeight(state: JsAny): Int = js("state.lastHeight | 0")

private fun jsMockLastCanvasDisplayStyle(state: JsAny): String = js("String(state.lastDisplay)")

private fun jsSetMockThrowOnDraw(state: JsAny, shouldThrow: Boolean): Unit =
    js("{ state.throwOnDraw = shouldThrow; }")

private fun jsHasRealBrowserOffscreenAndCreateImageBitmap(): Boolean =
    js(
        "typeof globalThis.OffscreenCanvas === 'function' && " +
            "typeof globalThis.ImageData === 'function' && " +
            "typeof globalThis.document !== 'undefined'"
    )

private fun jsCreateRealImageBitmapFromRgba(
    width: Int,
    height: Int,
    r: Int,
    g: Int,
    b: Int,
    a: Int,
): JsAny? =
    js(
        """{
            try {
                const c = new globalThis.OffscreenCanvas(width, height);
                const ctx = c.getContext('2d');
                if (!ctx) return null;
                ctx.fillStyle = 'rgba(' + r + ',' + g + ',' + b + ',' + (a / 255) + ')';
                ctx.fillRect(0, 0, width, height);
                return typeof c.transferToImageBitmap === 'function' ? c.transferToImageBitmap() : null;
            } catch (_e) {
                return null;
            }
        }"""
    )

private fun jsCreateFakeDocument(initialVisibility: String): JsAny =
    js(
        """({
            visibilityState: initialVisibility,
            _listeners: [],
            addEventListener(type, listener) {
                if (type === 'visibilitychange' && !this._listeners.includes(listener)) {
                    this._listeners.push(listener);
                }
            },
            removeEventListener(type, listener) {
                if (type === 'visibilitychange') {
                    const idx = this._listeners.indexOf(listener);
                    if (idx >= 0) this._listeners.splice(idx, 1);
                }
            },
            dispatchVisibilityChange() {
                for (const fn of [...this._listeners]) {
                    fn({ type: 'visibilitychange' });
                }
            }
        })"""
    )

private fun jsSetVisibilityAndDispatch(doc: JsAny, newState: String): Unit =
    js("{ doc.visibilityState = newState; doc.dispatchVisibilityChange(); }")
