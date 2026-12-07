@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.compose.test

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.RememberObserver
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.EmptyPlatformImagePainter
import com.bumptech.glide.compose.toPainter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

abstract class TestPlatformImageFactoryTest {
    @Test
    fun createFromArgbPixels_createsRealPlatformImageAndBitmapPainter() {
        val pixels =
            intArrayOf(COLOR_RED, COLOR_GREEN, COLOR_BLUE, COLOR_WHITE, COLOR_BLACK, COLOR_CYAN)
        val image =
            TestPlatformImageFactory.createFromArgbPixels(
                width = RECT_WIDTH,
                height = RECT_HEIGHT,
                argbPixels = pixels,
            )

        assertEquals(RECT_WIDTH, image.width)
        assertEquals(RECT_HEIGHT, image.height)
        assertTrue(image.byteSize >= RECT_WIDTH * RECT_HEIGHT * BYTES_PER_PIXEL)

        assertBitmapBackedPainter(image.toPainter(), RECT_WIDTH, RECT_HEIGHT)
    }

    @Test
    fun createSolidAndCheckerboard_produceExpectedDimensionsAndBitmapPainters() {
        val defaultSolid = TestPlatformImageFactory.createSolid()
        assertEquals(TestPlatformImageFactory.DEFAULT_WIDTH, defaultSolid.width)
        assertEquals(TestPlatformImageFactory.DEFAULT_HEIGHT, defaultSolid.height)
        assertBitmapBackedPainter(
            defaultSolid.toPainter(),
            TestPlatformImageFactory.DEFAULT_WIDTH,
            TestPlatformImageFactory.DEFAULT_HEIGHT,
        )

        val customSolid =
            TestPlatformImageFactory.createSolid(
                width = CUSTOM_WIDTH,
                height = CUSTOM_HEIGHT,
                argb = COLOR_CYAN,
            )
        assertEquals(CUSTOM_WIDTH, customSolid.width)
        assertEquals(CUSTOM_HEIGHT, customSolid.height)
        assertBitmapBackedPainter(customSolid.toPainter(), CUSTOM_WIDTH, CUSTOM_HEIGHT)

        val checkerboard =
            TestPlatformImageFactory.createCheckerboard(
                width = CHECKER_WIDTH,
                height = CHECKER_HEIGHT,
                evenArgb = COLOR_WHITE,
                oddArgb = COLOR_BLACK,
                cellSizePx = CHECKER_CELL_PX,
            )
        assertEquals(CHECKER_WIDTH, checkerboard.width)
        assertEquals(CHECKER_HEIGHT, checkerboard.height)
        assertBitmapBackedPainter(checkerboard.toPainter(), CHECKER_WIDTH, CHECKER_HEIGHT)
    }

    @Test
    fun createAnimatedFrames_returnsBitmapPainterFramesWithConfiguredDuration() {
        val colors = listOf(COLOR_RED, COLOR_GREEN, COLOR_BLUE)
        val frames =
            TestPlatformImageFactory.createAnimatedFrames(
                width = FRAME_WIDTH,
                height = FRAME_HEIGHT,
                frameColorsArgb = colors,
                frameDurationMillis = CUSTOM_DURATION_MS,
            )

        assertEquals(colors.size, frames.size)
        for (frame in frames) {
            assertEquals(CUSTOM_DURATION_MS, frame.durationMillis)
            assertBitmapBackedPainter(frame.painter, FRAME_WIDTH, FRAME_HEIGHT)
        }
    }

    private fun assertBitmapBackedPainter(
        painter: Painter,
        expectedWidth: Int,
        expectedHeight: Int,
    ) {
        assertFalse(painter is EmptyPlatformImagePainter)
        assertTrue(
            painter is BitmapPainter || painter is RememberObserver,
            "Expected BitmapPainter or RememberObserver painter wrapper, got ${painter::class}",
        )
        assertEquals(Size(expectedWidth.toFloat(), expectedHeight.toFloat()), painter.intrinsicSize)
        (painter as? RememberObserver)?.onForgotten()
    }

    @Test
    fun createAnimatedFrameSource_cyclesFramesResetsAndDisposesIdempotently() {
        val colors = listOf(COLOR_RED, COLOR_GREEN, COLOR_BLUE)
        val source =
            TestPlatformImageFactory.createAnimatedFrameSource(
                width = FRAME_WIDTH,
                height = FRAME_HEIGHT,
                frameColorsArgb = colors,
                frameDurationMillis = CUSTOM_DURATION_MS,
                totalIterationCount = FINITE_LOOP_COUNT,
            )

        assertEquals(FRAME_WIDTH, source.intrinsicWidth)
        assertEquals(FRAME_HEIGHT, source.intrinsicHeight)
        assertEquals(colors.size, source.frameCount)
        assertEquals(FINITE_LOOP_COUNT, source.totalIterationCount)
        assertEquals(-1, source.currentFrameIndex)
        assertEquals(0L, source.nextDelayMillis())
        assertNull(source.decodeCurrentFrameBitmap())

        val readBuffer = IntArray(FRAME_WIDTH * FRAME_HEIGHT)
        for ((expectedIndex, expectedColor) in colors.withIndex()) {
            source.advance()
            assertEquals(expectedIndex, source.currentFrameIndex)
            assertEquals(CUSTOM_DURATION_MS, source.nextDelayMillis())
            val bitmap = assertNotNull(source.decodeCurrentFrameBitmap())
            assertEquals(FRAME_WIDTH, bitmap.width)
            assertEquals(FRAME_HEIGHT, bitmap.height)
            bitmap.readPixels(readBuffer)
            assertEquals(expectedColor, readBuffer[0])
        }

        // Advancing past the last frame wraps back to index 0.
        source.advance()
        assertEquals(0, source.currentFrameIndex)

        source.reset()
        assertEquals(-1, source.currentFrameIndex)
        assertNull(source.decodeCurrentFrameBitmap())

        source.advance()
        assertEquals(0, source.currentFrameIndex)

        source.dispose()
        source.dispose()
        assertEquals(-1, source.currentFrameIndex)
        assertEquals(0L, source.nextDelayMillis())
        assertNull(source.decodeCurrentFrameBitmap())
    }

    @Test
    fun factoryMethods_validateInvalidArguments() {
        assertFailsWith<IllegalArgumentException> {
            TestPlatformImageFactory.createFromArgbPixels(0, RECT_HEIGHT, intArrayOf(COLOR_RED))
        }
        assertFailsWith<IllegalArgumentException> {
            TestPlatformImageFactory.createFromArgbPixels(RECT_WIDTH, 0, intArrayOf(COLOR_RED))
        }
        assertFailsWith<IllegalArgumentException> {
            TestPlatformImageFactory.createFromArgbPixels(
                RECT_WIDTH,
                RECT_HEIGHT,
                IntArray(RECT_WIDTH * RECT_HEIGHT - 1),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            TestPlatformImageFactory.createSolid(width = -1, height = RECT_HEIGHT)
        }
        assertFailsWith<IllegalArgumentException> {
            TestPlatformImageFactory.createCheckerboard(cellSizePx = 0)
        }
        assertFailsWith<IllegalArgumentException> {
            TestPlatformImageFactory.createAnimatedFrames(frameColorsArgb = emptyList())
        }
        assertFailsWith<IllegalArgumentException> {
            TestPlatformImageFactory.createAnimatedFrames(frameDurationMillis = -1L)
        }
        assertFailsWith<IllegalArgumentException> {
            TestPlatformImageFactory.createAnimatedFrameSource(frameColorsArgb = emptyList())
        }
        assertFailsWith<IllegalArgumentException> {
            TestPlatformImageFactory.createAnimatedFrameSource(totalIterationCount = -1)
        }
    }

    @Test
    fun generatedPlatformImagePainter_rendersInComposeUiTest() = runComposeUiTest {
        val painter =
            TestPlatformImageFactory.createCheckerboard(
                    width = CHECKER_WIDTH,
                    height = CHECKER_HEIGHT,
                )
                .toPainter()
        setContent {
            Image(
                painter = painter,
                contentDescription = "checkerboard",
                modifier = Modifier.size(UI_BOX_DP.dp).testTag(UI_IMAGE_TAG),
            )
        }
        onNodeWithTag(UI_IMAGE_TAG).assertIsDisplayed()
    }

    private companion object {
        private const val BYTES_PER_PIXEL = 4
        private const val RECT_WIDTH = 3
        private const val RECT_HEIGHT = 2
        private const val CUSTOM_WIDTH = 24
        private const val CUSTOM_HEIGHT = 12
        private const val CHECKER_WIDTH = 16
        private const val CHECKER_HEIGHT = 16
        private const val CHECKER_CELL_PX = 4
        private const val FRAME_WIDTH = 8
        private const val FRAME_HEIGHT = 6
        private const val CUSTOM_DURATION_MS = 75L
        private const val FINITE_LOOP_COUNT = 2
        private const val UI_BOX_DP = 24
        private const val UI_IMAGE_TAG = "factory_checker_image"
        private const val COLOR_RED = 0xFFFF0000.toInt()
        private const val COLOR_GREEN = 0xFF00FF00.toInt()
        private const val COLOR_BLUE = 0xFF0000FF.toInt()
        private const val COLOR_CYAN = 0xFF00FFFF.toInt()
        private const val COLOR_WHITE = 0xFFFFFFFF.toInt()
        private const val COLOR_BLACK = 0xFF000000.toInt()
    }
}
