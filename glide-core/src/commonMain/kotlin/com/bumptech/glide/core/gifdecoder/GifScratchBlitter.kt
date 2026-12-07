package com.bumptech.glide.core.gifdecoder

/**
 * Internal bounds-checked canvas disposal and pixel-blitting helpers for [CoreGifDecoder].
 *
 * All frame rectangles and pixel coordinates are clamped to `[0, target.width) x [0,
 * target.height)` and `pixels.indices` using 64-bit arithmetic to prevent overflow or out-of-bounds
 * access on malformed GIF frames.
 */
internal object GifScratchBlitter {
    private const val MAX_GIF_MEMORY_BUDGET_BYTES = 128L * 1024L * 1024L
    private const val SCRATCH_MULTIPLIER_BASE = 2L
    private const val SCRATCH_MULTIPLIER_WITH_PREVIOUS = 3L
    private const val BYTES_PER_INTEGER = 4L
    private const val MASK_INT_LOWEST_BYTE = 0x000000FF
    private const val COLOR_TRANSPARENT_BLACK = 0x00000000
    private const val SHIFT_8 = 8
    private const val SHIFT_16 = 16
    private const val SHIFT_24 = 24
    private const val INTERLACE_PASS_1_INC = 8
    private const val INTERLACE_PASS_2 = 2
    private const val INTERLACE_PASS_2_START = 4
    private const val INTERLACE_PASS_3 = 3
    private const val INTERLACE_PASS_3_START = 2
    private const val INTERLACE_PASS_3_INC = 4
    private const val INTERLACE_PASS_4 = 4
    private const val INTERLACE_PASS_4_START = 1
    private const val INTERLACE_PASS_4_INC = 2

    class Target(
        val dest: IntArray,
        val pixels: ByteArray,
        val colorTable: IntArray,
        val width: Int,
        val height: Int,
        val sampleSize: Int,
    )

    fun isWithinDecoderBudget(
        width: Int,
        height: Int,
        sampleSize: Int,
        maxFramePixels: Long,
        savePrevious: Boolean,
    ): Boolean {
        val positiveInputs = width > 0 && height > 0 && sampleSize > 0
        val downsampledW = if (positiveInputs) width / sampleSize else 0
        val downsampledH = if (positiveInputs) height / sampleSize else 0
        val valid =
            if (downsampledW > 0 && downsampledH > 0) {
                val requiredMainPixels = maxOf(width.toLong() * height.toLong(), maxFramePixels)
                val downsampledPixels = downsampledW.toLong() * downsampledH.toLong()
                val scratchMultiplier =
                    if (savePrevious) SCRATCH_MULTIPLIER_WITH_PREVIOUS else SCRATCH_MULTIPLIER_BASE
                val estimatedBytes =
                    requiredMainPixels + downsampledPixels * BYTES_PER_INTEGER * scratchMultiplier
                requiredMainPixels <= CoreGifHeaderParser.MAX_GIF_PIXEL_COUNT &&
                    downsampledPixels <= CoreGifHeaderParser.MAX_GIF_PIXEL_COUNT &&
                    estimatedBytes <= MAX_GIF_MEMORY_BUDGET_BYTES
            } else {
                false
            }
        return valid
    }

    fun clearRectToBackground(
        dest: IntArray,
        downsampledWidth: Int,
        downsampledHeight: Int,
        sampleSize: Int,
        fillColor: Int,
        previousFrame: CoreGifFrame,
    ) {
        val downsampledIH = previousFrame.ih / sampleSize
        val downsampledIY = previousFrame.iy / sampleSize
        val downsampledIW = previousFrame.iw / sampleSize
        val downsampledIX = previousFrame.ix / sampleSize
        if (downsampledIW <= 0 || downsampledIH <= 0) {
            return
        }
        val startX = maxOf(0, downsampledIX)
        val startY = maxOf(0, downsampledIY)
        val endX = clampUpperBound(downsampledIX, downsampledIW, downsampledWidth)
        val endY = clampUpperBound(downsampledIY, downsampledIH, downsampledHeight)
        if (startX >= endX || startY >= endY) {
            return
        }
        for (y in startY until endY) {
            val rowOffset = y * downsampledWidth
            val fromIndex = rowOffset + startX
            val toIndex = minOf(rowOffset + endX, dest.size)
            if (fromIndex < toIndex) {
                dest.fill(fillColor, fromIndex, toIndex)
            }
        }
    }

    fun copyIntoScratchFast(
        target: Target,
        currentFrame: CoreGifFrame,
        isFirstFrame: Boolean,
        isFirstFrameTransparent: Boolean?,
    ): Boolean {
        val downsampledIH = currentFrame.ih
        val downsampledIY = currentFrame.iy
        val downsampledIW = currentFrame.iw
        val downsampledIX = currentFrame.ix
        val startX = maxOf(0, downsampledIX)
        val endX = clampUpperBound(downsampledIX, downsampledIW, target.width)
        var transparentColorIndex = -1

        if (isPositiveRect(downsampledIW, downsampledIH, target.height) && startX < endX) {
            val colsToCopy = endX - startX
            val skippedLeftCols = startX.toLong() - downsampledIX.toLong()
            for (i in 0 until downsampledIH) {
                transparentColorIndex =
                    copyFastRow(
                        target = target,
                        frameWidth = currentFrame.iw,
                        sourceRow = i,
                        destLine = i.toLong() + downsampledIY.toLong(),
                        startX = startX,
                        colsToCopy = colsToCopy,
                        skippedLeftCols = skippedLeftCols,
                        transparentColorIndex = transparentColorIndex,
                    )
            }
        }

        val detectedFirstFrame =
            isFirstFrameTransparent == null && isFirstFrame && transparentColorIndex != -1
        return isFirstFrameTransparent == true || detectedFirstFrame
    }

    private fun copyFastRow(
        target: Target,
        frameWidth: Int,
        sourceRow: Int,
        destLine: Long,
        startX: Int,
        colsToCopy: Int,
        skippedLeftCols: Long,
        transparentColorIndex: Int,
    ): Int {
        var currentTransparent = transparentColorIndex
        val sxStartLong = sourceRow.toLong() * frameWidth.toLong() + skippedLeftCols
        val validRow =
            destLine in 0L until target.height.toLong() &&
                sxStartLong in 0L until target.pixels.size.toLong()
        if (validRow) {
            var sx = sxStartLong.toInt()
            var dx = destLine.toInt() * target.width + startX
            val count = minOf(colsToCopy, target.pixels.size - sx, target.dest.size - dx)
            val dlim = if (count > 0) dx + count else dx
            while (dx < dlim) {
                val colorIndex = target.pixels[sx].toInt() and MASK_INT_LOWEST_BYTE
                if (colorIndex != currentTransparent) {
                    val color = target.colorTable[colorIndex]
                    if (color != COLOR_TRANSPARENT_BLACK) {
                        target.dest[dx] = color
                    } else {
                        currentTransparent = colorIndex
                    }
                }
                ++sx
                ++dx
            }
        }
        return currentTransparent
    }

    fun copyIntoScratchRobust(
        target: Target,
        currentFrame: CoreGifFrame,
        isFirstFrame: Boolean,
        isFirstFrameTransparent: Boolean?,
    ): Boolean {
        val downsampledIH = currentFrame.ih / target.sampleSize
        val downsampledIY = currentFrame.iy / target.sampleSize
        val downsampledIW = currentFrame.iw / target.sampleSize
        val downsampledIX = currentFrame.ix / target.sampleSize
        if (!isPositiveRect(downsampledIW, downsampledIH, target.height) || target.width <= 0) {
            return isFirstFrameTransparent ?: false
        }

        val interlace = InterlaceStepper(downsampledIH)
        var firstFrameTransparent = isFirstFrameTransparent
        val trackTransparency = isFirstFrame && firstFrameTransparent == null

        for (i in 0 until downsampledIH) {
            val line = if (currentFrame.interlace) interlace.nextLine() else i
            val destLineLong = line.toLong() + downsampledIY.toLong()
            if (destLineLong in 0L until target.height.toLong()) {
                val foundTransparent =
                    copyRobustLine(
                        target = target,
                        frameWidth = currentFrame.iw,
                        sourceRow = i,
                        destLine = destLineLong.toInt(),
                        downsampledIX = downsampledIX,
                        downsampledIW = downsampledIW,
                        trackTransparency = trackTransparency && firstFrameTransparent == null,
                    )
                if (foundTransparent) {
                    firstFrameTransparent = true
                }
            }
        }

        return isFirstFrameTransparent ?: (firstFrameTransparent ?: false)
    }

    private fun copyRobustLine(
        target: Target,
        frameWidth: Int,
        sourceRow: Int,
        destLine: Int,
        downsampledIX: Int,
        downsampledIW: Int,
        trackTransparency: Boolean,
    ): Boolean {
        val startX = maxOf(0, downsampledIX)
        val endX = clampUpperBound(downsampledIX, downsampledIW, target.width)
        val skippedCols = startX.toLong() - downsampledIX.toLong()
        val sxStartLong =
            sourceRow.toLong() * target.sampleSize.toLong() * frameWidth.toLong() +
                skippedCols * target.sampleSize.toLong()
        val canCopy =
            downsampledIW > 0 &&
                startX < endX &&
                sxStartLong in 0L until target.pixels.size.toLong()
        return if (!canCopy) {
            false
        } else if (target.sampleSize == 1) {
            copyRobustLineSample1(
                target = target,
                initialSx = sxStartLong.toInt(),
                initialDx = destLine * target.width + startX,
                cols = endX - startX,
                trackTransparency = trackTransparency,
            )
        } else {
            copyRobustLineDownsampled(
                target = target,
                frameWidth = frameWidth,
                initialSx = sxStartLong.toInt(),
                initialDx = destLine * target.width + startX,
                cols = endX - startX,
                trackTransparency = trackTransparency,
            )
        }
    }

    private fun copyRobustLineSample1(
        target: Target,
        initialSx: Int,
        initialDx: Int,
        cols: Int,
        trackTransparency: Boolean,
    ): Boolean {
        var sx = initialSx
        var dx = initialDx
        val count = minOf(cols, target.pixels.size - sx, target.dest.size - dx)
        val dlim = if (count > 0) dx + count else dx
        var sawTransparent = false

        while (dx < dlim) {
            val averageColor = target.colorTable[target.pixels[sx].toInt() and MASK_INT_LOWEST_BYTE]
            if (averageColor != COLOR_TRANSPARENT_BLACK) {
                target.dest[dx] = averageColor
            } else if (trackTransparency) {
                sawTransparent = true
            }
            sx++
            dx++
        }
        return sawTransparent
    }

    private fun copyRobustLineDownsampled(
        target: Target,
        frameWidth: Int,
        initialSx: Int,
        initialDx: Int,
        cols: Int,
        trackTransparency: Boolean,
    ): Boolean {
        var sx = initialSx
        var dx = initialDx
        val count = minOf(cols, target.dest.size - dx)
        val dlim = if (count > 0) dx + count else dx
        val maxPositionInSource =
            minOf(
                target.pixels.size.toLong(),
                sx.toLong() + count.toLong() * target.sampleSize.toLong(),
            )
        var sawTransparent = false

        while (dx < dlim) {
            val averageColor = averageColorsNear(target, sx, maxPositionInSource, frameWidth)
            if (averageColor != COLOR_TRANSPARENT_BLACK) {
                target.dest[dx] = averageColor
            } else if (trackTransparency) {
                sawTransparent = true
            }
            sx += target.sampleSize
            dx++
        }
        return sawTransparent
    }

    private fun averageColorsNear(
        target: Target,
        positionInMainPixels: Int,
        maxPositionInMainPixels: Long,
        currentFrameIw: Int,
    ): Int {
        val acc = ChannelAccumulator()
        val firstRow = positionInMainPixels.toLong()
        accumulateRow(target, firstRow, maxPositionInMainPixels, acc)
        accumulateRow(target, firstRow + currentFrameIw.toLong(), maxPositionInMainPixels, acc)
        return acc.toPackedArgb()
    }

    private fun accumulateRow(
        target: Target,
        start: Long,
        maxPositionInMainPixels: Long,
        acc: ChannelAccumulator,
    ) {
        val upperLimit = minOf(target.pixels.size.toLong(), maxPositionInMainPixels)
        if (start < 0L || start >= upperLimit) {
            return
        }
        var idx = start.toInt()
        val end = minOf(start + target.sampleSize.toLong(), upperLimit).toInt()
        while (idx < end) {
            val currentColor =
                target.colorTable[target.pixels[idx].toInt() and MASK_INT_LOWEST_BYTE]
            if (currentColor != 0) {
                acc.add(currentColor)
            }
            idx++
        }
    }

    private class InterlaceStepper(private val downsampledIH: Int) {
        private var pass = 1
        private var inc = INTERLACE_PASS_1_INC
        private var iline = 0

        fun nextLine(): Int {
            if (iline >= downsampledIH) {
                pass++
                when (pass) {
                    INTERLACE_PASS_2 -> iline = INTERLACE_PASS_2_START
                    INTERLACE_PASS_3 -> {
                        iline = INTERLACE_PASS_3_START
                        inc = INTERLACE_PASS_3_INC
                    }
                    INTERLACE_PASS_4 -> {
                        iline = INTERLACE_PASS_4_START
                        inc = INTERLACE_PASS_4_INC
                    }
                }
            }
            val line = iline
            iline += inc
            return line
        }
    }

    private class ChannelAccumulator {
        private var alphaSum = 0
        private var redSum = 0
        private var greenSum = 0
        private var blueSum = 0
        private var totalAdded = 0

        fun add(color: Int) {
            alphaSum += (color shr SHIFT_24) and MASK_INT_LOWEST_BYTE
            redSum += (color shr SHIFT_16) and MASK_INT_LOWEST_BYTE
            greenSum += (color shr SHIFT_8) and MASK_INT_LOWEST_BYTE
            blueSum += color and MASK_INT_LOWEST_BYTE
            totalAdded++
        }

        fun toPackedArgb(): Int =
            if (totalAdded == 0) {
                COLOR_TRANSPARENT_BLACK
            } else {
                ((alphaSum / totalAdded) shl SHIFT_24) or
                    ((redSum / totalAdded) shl SHIFT_16) or
                    ((greenSum / totalAdded) shl SHIFT_8) or
                    (blueSum / totalAdded)
            }
    }
}

private fun clampUpperBound(offset: Int, size: Int, limit: Int): Int =
    minOf(limit.toLong(), offset.toLong() + size.toLong()).toInt()

private fun isPositiveRect(width: Int, height: Int, targetHeight: Int): Boolean =
    width > 0 && height > 0 && targetHeight > 0
