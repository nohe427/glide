package com.bumptech.glide.core.gifdecoder

/**
 * Internal bounds-checked canvas disposal and pixel-blitting helpers for [CoreGifDecoder].
 *
 * All frame rectangles and pixel coordinates are clamped to `[0, target.width) x [0,
 * target.height)` and `pixels.indices` using overflow-safe arithmetic to prevent out-of-bounds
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
    private const val INTERLACE_PASS_1_ROUND = 7
    private const val INTERLACE_PASS_2_START = 4
    private const val INTERLACE_PASS_2_ROUND = 3
    private const val INTERLACE_PASS_3_START = 2
    private const val INTERLACE_PASS_3_MASK = 3
    private const val INTERLACE_PASS_4 = 4
    private const val INTERLACE_GROUP_MASK = 7
    private const val INTERLACE_SHIFT_8 = 3
    private const val INTERLACE_SHIFT_4 = 2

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
        return if (downsampledW > 0 && downsampledH > 0) {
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
    }

    fun clearRectToBackground(
        dest: IntArray,
        downsampledWidth: Int,
        downsampledHeight: Int,
        sampleSize: Int,
        fillColor: Int,
        previousFrame: CoreGifFrame,
    ) {
        if (sampleSize <= 0) {
            return
        }
        val downsampledIH = previousFrame.ih / sampleSize
        val downsampledIY = previousFrame.iy / sampleSize
        val downsampledIW = previousFrame.iw / sampleSize
        val downsampledIX = previousFrame.ix / sampleSize
        val startX = maxOf(0, downsampledIX)
        val startY = maxOf(0, downsampledIY)
        val endX = clampUpperBound(downsampledIX, downsampledIW, downsampledWidth)
        val endY = clampUpperBound(downsampledIY, downsampledIH, downsampledHeight)
        if (startX < endX && startY < endY) {
            var y = startY
            var rowOffset = startY.toLong() * downsampledWidth.toLong()
            val destLimit = dest.size.toLong()
            while (y < endY && rowOffset < destLimit) {
                val fromIndex = rowOffset + startX.toLong()
                val toIndex = minOf(rowOffset + endX.toLong(), destLimit)
                if (fromIndex < toIndex) {
                    dest.fill(fillColor, fromIndex.toInt(), toIndex.toInt())
                }
                rowOffset += downsampledWidth.toLong()
                y++
            }
        }
    }

    fun copyIntoScratchFast(
        target: Target,
        currentFrame: CoreGifFrame,
        isFirstFrame: Boolean,
        isFirstFrameTransparent: Boolean?,
    ): Boolean {
        val frameWidth = currentFrame.iw
        val frameHeight = currentFrame.ih
        val ix = currentFrame.ix
        val iy = currentFrame.iy
        val pixels = target.pixels
        val dest = target.dest
        val width = target.width
        val startX = maxOf(0, ix)
        val endX = clampUpperBound(ix, frameWidth, width)
        val startY = maxOf(0, iy)
        val endY = clampUpperBound(iy, frameHeight, target.height)
        val colsToCopy = endX - startX
        var transparentColorIndex = -1

        if (startX < endX && startY < endY) {
            var sx = (startY - iy).toLong() * frameWidth.toLong() + (startX - ix).toLong()
            var dx = startY.toLong() * width.toLong() + startX.toLong()
            var y = startY
            while (y < endY && sx < pixels.size.toLong() && dx < dest.size.toLong()) {
                transparentColorIndex =
                    copyFastRow(
                        pixels = pixels,
                        colorTable = target.colorTable,
                        dest = dest,
                        sxInit = sx.toInt(),
                        dxInit = dx.toInt(),
                        colsToCopy = colsToCopy,
                        transparentColorIndex = transparentColorIndex,
                    )
                sx += frameWidth.toLong()
                dx += width.toLong()
                y++
            }
        }

        return isFirstFrameTransparent ?: (isFirstFrame && transparentColorIndex != -1)
    }

    fun copyIntoScratchRobust(
        target: Target,
        currentFrame: CoreGifFrame,
        isFirstFrame: Boolean,
        isFirstFrameTransparent: Boolean?,
    ): Boolean =
        when {
            target.sampleSize <= 0 -> isFirstFrameTransparent ?: false
            target.sampleSize == 1 ->
                copySample1Robust(
                    pixels = target.pixels,
                    colorTable = target.colorTable,
                    dest = target.dest,
                    width = target.width,
                    height = target.height,
                    currentFrame = currentFrame,
                    isFirstFrame = isFirstFrame,
                    isFirstFrameTransparent = isFirstFrameTransparent,
                )
            else -> copyDownsampled(target, currentFrame, isFirstFrame, isFirstFrameTransparent)
        }

    private fun copySample1Robust(
        pixels: ByteArray,
        colorTable: IntArray,
        dest: IntArray,
        width: Int,
        height: Int,
        currentFrame: CoreGifFrame,
        isFirstFrame: Boolean,
        isFirstFrameTransparent: Boolean?,
    ): Boolean {
        val frameWidth = currentFrame.iw
        val frameHeight = currentFrame.ih
        val ix = currentFrame.ix
        val iy = currentFrame.iy
        val startX = maxOf(0, ix)
        val endX = clampUpperBound(ix, frameWidth, width)
        val startY = maxOf(0, iy)
        val endY = clampUpperBound(iy, frameHeight, height)
        val colsToCopy = endX - startX
        val skippedLeftCols = startX - ix
        val hasRect = startX < endX && startY < endY && dest.isNotEmpty()
        val minLine = startY - iy
        val maxLine = if (hasRect) minOf(endY, (dest.size - 1) / width + 1) - iy else minLine
        var transparentColorIndex = -1

        if (minLine < maxLine && pixels.size > skippedLeftCols) {
            val maxRow = minOf(frameHeight, (pixels.size - 1 - skippedLeftCols) / frameWidth + 1)
            val interlaced = currentFrame.interlace
            var pass = 1
            var inc = INTERLACE_PASS_1_INC
            var iline = 0
            var sx = skippedLeftCols
            for (i in 0 until maxRow) {
                var line = i
                if (interlaced) {
                    while (iline >= frameHeight && pass < INTERLACE_PASS_4) {
                        iline = INTERLACE_PASS_1_INC ushr pass
                        inc = INTERLACE_PASS_1_INC ushr (pass - 1)
                        pass++
                    }
                    line = iline
                    iline += inc
                }
                if (line in minLine until maxLine) {
                    val dx = (line + iy) * width + startX
                    transparentColorIndex =
                        copyFastRow(
                            pixels,
                            colorTable,
                            dest,
                            sx,
                            dx,
                            colsToCopy,
                            transparentColorIndex,
                        )
                }
                sx += frameWidth
            }
        }

        return isFirstFrameTransparent ?: (isFirstFrame && transparentColorIndex != -1)
    }

    private fun copyFastRow(
        pixels: ByteArray,
        colorTable: IntArray,
        dest: IntArray,
        sxInit: Int,
        dxInit: Int,
        colsToCopy: Int,
        transparentColorIndex: Int,
    ): Int {
        var currentTransparent = transparentColorIndex
        val count = minOf(colsToCopy, pixels.size - sxInit, dest.size - dxInit)
        if (count > 0) {
            var sx = sxInit
            var dx = dxInit
            val dlim = dx + count
            while (dx < dlim) {
                val colorIndex = pixels[sx].toInt() and MASK_INT_LOWEST_BYTE
                if (colorIndex != currentTransparent) {
                    val color = colorTable[colorIndex]
                    if (color != COLOR_TRANSPARENT_BLACK) {
                        dest[dx] = color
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

    private fun copyDownsampled(
        target: Target,
        currentFrame: CoreGifFrame,
        isFirstFrame: Boolean,
        isFirstFrameTransparent: Boolean?,
    ): Boolean {
        val sampleSize = target.sampleSize
        val frameWidth = currentFrame.iw
        val frameHeight = currentFrame.ih
        val downsampledIY = currentFrame.iy / sampleSize
        val downsampledIX = currentFrame.ix / sampleSize
        val startX = maxOf(0, downsampledIX)
        val endX = clampUpperBound(downsampledIX, frameWidth / sampleSize, target.width)
        val startY = maxOf(0, downsampledIY)
        val endY = clampUpperBound(downsampledIY, frameHeight / sampleSize, target.height)
        val colsToCopy = endX - startX
        if (startX >= endX || startY >= endY || target.dest.isEmpty()) {
            return isFirstFrameTransparent ?: false
        }

        val skippedSourceCols = (startX - downsampledIX) * sampleSize
        val framePixelCount =
            minOf(target.pixels.size.toLong(), frameWidth.toLong() * frameHeight.toLong()).toInt()
        val maxValidRow =
            if (framePixelCount > skippedSourceCols) {
                (framePixelCount - 1 - skippedSourceCols) / frameWidth
            } else {
                -1
            }
        val maxSpan = colsToCopy * sampleSize
        val startRow = startY - downsampledIY
        val endRow = minOf(endY, (target.dest.size - 1) / target.width + 1) - downsampledIY
        var trackTransparency = isFirstFrame && isFirstFrameTransparent == null
        var sawTransparent = false

        for (dy in startRow until endRow) {
            val sy0 = dy * sampleSize
            val r1 = sourceBufferRow(sy0, currentFrame.interlace, frameHeight)
            val r2 = sourceBufferRow(sy0 + 1, currentFrame.interlace, frameHeight)
            var row1Start =
                if (r1 <= maxValidRow) r1 * frameWidth + skippedSourceCols else framePixelCount
            var row2Start =
                if (r2 <= maxValidRow) r2 * frameWidth + skippedSourceCols else framePixelCount
            val row1Limit = row1Start + minOf(framePixelCount - row1Start, maxSpan)
            val row2Limit = row2Start + minOf(framePixelCount - row2Start, maxSpan)

            var dx = (dy + downsampledIY) * target.width + startX
            val dlim = dx + minOf(colsToCopy, target.dest.size - dx)
            while (dx < dlim) {
                val avg = averageColorsNear(target, row1Start, row2Start, row1Limit, row2Limit)
                if (avg != COLOR_TRANSPARENT_BLACK) {
                    target.dest[dx] = avg
                } else if (trackTransparency) {
                    sawTransparent = true
                    trackTransparency = false
                }
                row1Start += minOf(sampleSize, row1Limit - row1Start)
                row2Start += minOf(sampleSize, row2Limit - row2Start)
                dx++
            }
        }

        return isFirstFrameTransparent ?: sawTransparent
    }

    private fun sourceBufferRow(y: Int, interlaced: Boolean, frameHeight: Int): Int {
        if (!interlaced) {
            return y
        }
        val pass1Rows = (frameHeight + INTERLACE_PASS_1_ROUND) ushr INTERLACE_SHIFT_8
        val pass2Rows = (frameHeight + INTERLACE_PASS_2_ROUND) ushr INTERLACE_SHIFT_8
        val pass3Rows = (frameHeight + 1) ushr INTERLACE_SHIFT_4
        return when {
            (y and INTERLACE_GROUP_MASK) == 0 -> y ushr INTERLACE_SHIFT_8
            (y and INTERLACE_GROUP_MASK) == INTERLACE_PASS_2_START ->
                pass1Rows + (y ushr INTERLACE_SHIFT_8)
            (y and INTERLACE_PASS_3_MASK) == INTERLACE_PASS_3_START ->
                pass1Rows + pass2Rows + (y ushr INTERLACE_SHIFT_4)
            else -> pass1Rows + pass2Rows + pass3Rows + (y ushr 1)
        }
    }

    private fun averageColorsNear(
        target: Target,
        row1Start: Int,
        row2Start: Int,
        row1Limit: Int,
        row2Limit: Int,
    ): Int {
        var alphaSum = 0
        var redSum = 0
        var greenSum = 0
        var blueSum = 0
        var totalAdded = 0
        val sampleSize = target.sampleSize
        val pixels = target.pixels
        val colorTable = target.colorTable

        var start = row1Start
        var limit = row1Limit
        for (r in 0..1) {
            if (start < limit) {
                val end = start + minOf(sampleSize, limit - start)
                var idx = start
                while (idx < end) {
                    val currentColor = colorTable[pixels[idx].toInt() and MASK_INT_LOWEST_BYTE]
                    if (currentColor != 0) {
                        alphaSum += currentColor ushr SHIFT_24
                        redSum += (currentColor shr SHIFT_16) and MASK_INT_LOWEST_BYTE
                        greenSum += (currentColor shr SHIFT_8) and MASK_INT_LOWEST_BYTE
                        blueSum += currentColor and MASK_INT_LOWEST_BYTE
                        totalAdded++
                    }
                    idx++
                }
            }
            start = row2Start
            limit = row2Limit
        }

        return if (totalAdded == 0) {
            COLOR_TRANSPARENT_BLACK
        } else {
            ((alphaSum / totalAdded) shl SHIFT_24) or
                ((redSum / totalAdded) shl SHIFT_16) or
                ((greenSum / totalAdded) shl SHIFT_8) or
                (blueSum / totalAdded)
        }
    }

    private fun clampUpperBound(offset: Int, size: Int, limit: Int): Int =
        if (size <= 0) 0 else minOf(limit.toLong(), offset.toLong() + size.toLong()).toInt()
}
