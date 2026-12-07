package com.bumptech.glide.compose.test

import androidx.compose.ui.graphics.ImageBitmap
import com.bumptech.glide.compose.AnimatedImageFrame
import com.bumptech.glide.compose.AnimatedImageFrameSource
import com.bumptech.glide.compose.gifFrameBufferToImageBitmap
import com.bumptech.glide.compose.toPainter
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer

internal expect fun createPlatformImageFromArgbPixels(
    width: Int,
    height: Int,
    argbPixels: IntArray,
): PlatformImage

/**
 * Deterministic cross-platform factory for real [PlatformImage] instances, [AnimatedImageFrame]s,
 * and [AnimatedImageFrameSource]s across Android, JVM, Apple, and WasmJs tests without touching the
 * filesystem or Android context singletons.
 */
object TestPlatformImageFactory {
    const val DEFAULT_WIDTH: Int = 32
    const val DEFAULT_HEIGHT: Int = 32
    const val DEFAULT_ARGB: Int = 0xFF336699.toInt()
    const val DEFAULT_EVEN_ARGB: Int = 0xFFFFFFFF.toInt()
    const val DEFAULT_ODD_ARGB: Int = 0xFF000000.toInt()
    const val DEFAULT_CELL_SIZE_PX: Int = 4
    const val DEFAULT_FRAME_DURATION_MS: Long = 100L
    val DEFAULT_FRAME_COLORS: List<Int> =
        listOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt())

    fun createFromArgbPixels(width: Int, height: Int, argbPixels: IntArray): PlatformImage {
        val expectedPixels = validateDimensions(width, height)
        require(argbPixels.size.toLong() >= expectedPixels.toLong()) {
            "Pixel buffer too small for ${width}x$height: ${argbPixels.size} < $expectedPixels"
        }
        return createPlatformImageFromArgbPixels(width, height, argbPixels)
    }

    fun createSolid(
        width: Int = DEFAULT_WIDTH,
        height: Int = DEFAULT_HEIGHT,
        argb: Int = DEFAULT_ARGB,
    ): PlatformImage {
        val pixelCount = validateDimensions(width, height)
        val pixels = IntArray(pixelCount) { argb }
        return createPlatformImageFromArgbPixels(width, height, pixels)
    }

    fun createCheckerboard(
        width: Int = DEFAULT_WIDTH,
        height: Int = DEFAULT_HEIGHT,
        evenArgb: Int = DEFAULT_EVEN_ARGB,
        oddArgb: Int = DEFAULT_ODD_ARGB,
        cellSizePx: Int = DEFAULT_CELL_SIZE_PX,
    ): PlatformImage {
        val pixelCount = validateDimensions(width, height)
        require(cellSizePx > 0) { "cellSizePx must be positive, got $cellSizePx" }
        val pixels = IntArray(pixelCount)
        for (y in 0 until height) {
            val rowOffset = y * width
            val cellY = y / cellSizePx
            for (x in 0 until width) {
                val isEven = ((x / cellSizePx) + cellY) % 2 == 0
                pixels[rowOffset + x] = if (isEven) evenArgb else oddArgb
            }
        }
        return createPlatformImageFromArgbPixels(width, height, pixels)
    }

    fun createAnimatedFrames(
        width: Int = DEFAULT_WIDTH,
        height: Int = DEFAULT_HEIGHT,
        frameColorsArgb: List<Int> = DEFAULT_FRAME_COLORS,
        frameDurationMillis: Long = DEFAULT_FRAME_DURATION_MS,
    ): List<AnimatedImageFrame> {
        validateDimensions(width, height)
        require(frameColorsArgb.isNotEmpty()) { "frameColorsArgb must not be empty" }
        require(frameDurationMillis >= 0L) {
            "frameDurationMillis must be non-negative, got $frameDurationMillis"
        }
        return frameColorsArgb.map { argb ->
            AnimatedImageFrame(
                painter = createSolid(width = width, height = height, argb = argb).toPainter(),
                durationMillis = frameDurationMillis,
            )
        }
    }

    fun createAnimatedFrameSource(
        width: Int = DEFAULT_WIDTH,
        height: Int = DEFAULT_HEIGHT,
        frameColorsArgb: List<Int> = DEFAULT_FRAME_COLORS,
        frameDurationMillis: Long = DEFAULT_FRAME_DURATION_MS,
        totalIterationCount: Int = 0,
    ): AnimatedImageFrameSource {
        val pixelCount = validateDimensions(width, height)
        require(frameColorsArgb.isNotEmpty()) { "frameColorsArgb must not be empty" }
        require(frameDurationMillis >= 0L) {
            "frameDurationMillis must be non-negative, got $frameDurationMillis"
        }
        require(totalIterationCount >= 0) {
            "totalIterationCount must be non-negative, got $totalIterationCount"
        }
        val frameBitmaps =
            frameColorsArgb.mapTo(ArrayList(frameColorsArgb.size)) { argb ->
                val frame =
                    GifFrameBuffer(
                        width = width,
                        height = height,
                        pixels = IntArray(pixelCount) { argb },
                        hasAlpha = true,
                    )
                checkNotNull(gifFrameBufferToImageBitmap(frame)) {
                    "Failed to create test ImageBitmap for ${width}x$height frame"
                }
            }
        return SolidColorAnimatedImageFrameSource(
            intrinsicWidth = width,
            intrinsicHeight = height,
            frameBitmaps = frameBitmaps,
            frameDurationMillis = frameDurationMillis,
            totalIterationCount = totalIterationCount,
        )
    }

    private fun validateDimensions(width: Int, height: Int): Int {
        require(width > 0 && height > 0) { "Image dimensions must be positive: ${width}x$height" }
        val pixelCount = width.toLong() * height.toLong()
        require(pixelCount <= Int.MAX_VALUE.toLong()) {
            "Image dimensions overflow Int pixel buffer: ${width}x$height"
        }
        return pixelCount.toInt()
    }

    private class SolidColorAnimatedImageFrameSource(
        override val intrinsicWidth: Int,
        override val intrinsicHeight: Int,
        private val frameBitmaps: MutableList<ImageBitmap>,
        private val frameDurationMillis: Long,
        override val totalIterationCount: Int,
    ) : AnimatedImageFrameSource {
        private val cachedFrameCount: Int = frameBitmaps.size
        private var pointer: Int = -1
        private var disposed: Boolean = false

        override val frameCount: Int
            get() = cachedFrameCount

        override val currentFrameIndex: Int
            get() = if (disposed) -1 else pointer

        override fun advance() {
            if (!disposed && cachedFrameCount > 0) {
                pointer = (pointer + 1) % cachedFrameCount
            }
        }

        override fun nextDelayMillis(): Long =
            if (disposed || pointer !in frameBitmaps.indices) 0L else frameDurationMillis

        override fun decodeCurrentFrameBitmap(): ImageBitmap? =
            if (disposed) null else frameBitmaps.getOrNull(pointer)

        override fun reset() {
            if (!disposed) {
                pointer = -1
            }
        }

        override fun dispose() {
            if (disposed) {
                return
            }
            disposed = true
            pointer = -1
            frameBitmaps.clear()
        }
    }
}
