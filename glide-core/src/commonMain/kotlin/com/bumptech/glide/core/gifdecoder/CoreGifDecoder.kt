package com.bumptech.glide.core.gifdecoder

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.gifdecoder.CoreGifFrame.Companion.DISPOSAL_BACKGROUND
import com.bumptech.glide.core.gifdecoder.CoreGifFrame.Companion.DISPOSAL_NONE
import com.bumptech.glide.core.gifdecoder.CoreGifFrame.Companion.DISPOSAL_PREVIOUS
import com.bumptech.glide.core.gifdecoder.CoreGifFrame.Companion.DISPOSAL_UNSPECIFIED
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.util.CoreLogger
import okio.BufferedSource
import okio.IOException

/**
 * Pure multiplatform animated GIF decoder returning platform-neutral [GifFrameBuffer] snapshots.
 *
 * Preserves exact LZW decoding, interlacing, downsampling, transparency, and frame disposal
 * semantics of `com.bumptech.glide.gifdecoder.StandardGifDecoder` while replacing `Bitmap`
 * snapshots for [DISPOSAL_PREVIOUS] with pooled [IntArray] buffers via [CoreLruArrayPool] and
 * replacing `synchronized` monitors with [ReentrantLock].
 *
 * The animation must be manually moved forward using [advance] before calling [getNextFrame] for
 * the first frame.
 *
 * @param arrayPool Pool used to recycle temporary byte and int scratch arrays.
 */
@Suppress("TooManyFunctions")
public class CoreGifDecoder(private val arrayPool: CoreLruArrayPool = CoreLruArrayPool()) {
    private val lock = ReentrantLock()
    private val lzwDecoder = GifLzwDecoder()

    /** Active color table (max 256 entries). */
    private var act: IntArray? = null

    /** Private color table copy modified when applying per-frame transparency. */
    private val pct = IntArray(COLOR_TABLE_SIZE)

    /** Raw GIF data bytes. */
    private var rawData: ByteArray = ByteArray(0)
    private var rawDataOffset: Int = 0
    private var rawDataLimit: Int = 0

    /** Working sub-block buffer. */
    private var block: ByteArray? = null
    private var parser: CoreGifHeaderParser? = null

    private var mainPixels: ByteArray? = null
    private var mainScratch: IntArray? = null
    private var previousScratch: IntArray? = null

    private var framePointer: Int = INITIAL_FRAME_POINTER
    private var header: CoreGifHeader? = CoreGifHeader()
    private var savePrevious: Boolean = false
    private var statusValue: Int = STATUS_OK
    private var sampleSize: Int = 1
    private var downsampledHeight: Int = 0
    private var downsampledWidth: Int = 0
    private var isFirstFrameTransparent: Boolean? = null

    /**
     * Creates a [CoreGifDecoder] initialized with [header], [rawData], and optional [sampleSize].
     */
    public constructor(
        header: CoreGifHeader,
        rawData: ByteArray,
        sampleSize: Int = 1,
        arrayPool: CoreLruArrayPool = CoreLruArrayPool(),
    ) : this(arrayPool) {
        setData(header, rawData, sampleSize)
    }

    /** Logical screen width of the GIF in pixels. */
    public val width: Int
        get() = header?.width ?: 0

    /** Logical screen height of the GIF in pixels. */
    public val height: Int
        get() = header?.height ?: 0

    /**
     * Current status code ([STATUS_OK], [STATUS_FORMAT_ERROR], [STATUS_OPEN_ERROR], or
     * [STATUS_PARTIAL_DECODE]).
     */
    public val status: Int
        get() = statusValue

    /** Number of frames in the GIF. */
    public val frameCount: Int
        get() = header?.frameCount ?: 0

    /** Current frame index, or `-1` if [advance] has not been called yet. */
    public val currentFrameIndex: Int
        get() = framePointer

    /** Returns the raw GIF data array configured via [setData] or [read]. */
    public fun getData(): ByteArray = rawData

    /** Advances the animation frame pointer forward, wrapping back to frame `0`. */
    public fun advance() {
        val count = header?.frameCount ?: 0
        if (count > 0) {
            framePointer = (framePointer + 1) % count
        }
    }

    /**
     * Returns the display duration in milliseconds for frame [n], or `-1` if [n] is out of bounds.
     */
    public fun getDelay(n: Int): Int {
        val h = header ?: return -1
        return if (n in 0 until h.frameCount) h.frames[n].delay else -1
    }

    /**
     * Returns the display duration in milliseconds for the current frame, or `0` if unavailable.
     */
    public fun getNextDelay(): Int {
        val h = header
        return if (h == null || h.frameCount <= 0 || framePointer < 0) {
            0
        } else {
            getDelay(framePointer)
        }
    }

    /** Resets the frame pointer to `-1` (before frame `0`). */
    public fun resetFrameIndex() {
        framePointer = INITIAL_FRAME_POINTER
    }

    /**
     * Returns the legacy Netscape loop count (`1` when absent). Prefer [getNetscapeLoopCount] or
     * [getTotalIterationCount].
     */
    @Deprecated("Use getNetscapeLoopCount() or getTotalIterationCount() instead.")
    public fun getLoopCount(): Int {
        val lc = header?.loopCount ?: CoreGifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST
        return if (lc == CoreGifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST) 1 else lc
    }

    /**
     * Returns the Netscape loop count (`0` for forever, `-1` if absent, or a positive loop count).
     */
    public fun getNetscapeLoopCount(): Int =
        header?.loopCount ?: CoreGifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST

    /**
     * Returns the total number of times the animation sequence should play (`0` for forever, `1`
     * when no Netscape extension is present, or `netscapeLoopCount + 1`).
     */
    public fun getTotalIterationCount(): Int {
        val lc = header?.loopCount ?: CoreGifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST
        return when (lc) {
            CoreGifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST -> 1
            CoreGifHeader.NETSCAPE_LOOP_COUNT_FOREVER -> TOTAL_ITERATION_COUNT_FOREVER
            else -> lc + 1
        }
    }

    /** Returns an estimated byte size for this decoder including raw data and scratch buffers. */
    public fun getByteSize(): Int =
        (rawDataLimit - rawDataOffset) +
            (mainPixels?.size ?: 0) +
            ((mainScratch?.size ?: 0) * BYTES_PER_INTEGER)

    /**
     * Decodes and returns the current frame as a [GifFrameBuffer], or `null` if decoding failed or
     * [advance] has not been called.
     */
    @Suppress("ReturnCount")
    public fun getNextFrame(): GifFrameBuffer? =
        lock.withLock {
            val h = validateFrameState() ?: return null
            statusValue = STATUS_OK

            if (block == null) {
                block = arrayPool.getByteArray(MAX_SUB_BLOCK_SIZE)
            }

            val currentFrame = h.frames[framePointer]
            val previousIndex = framePointer - 1
            val previousFrame = if (previousIndex >= 0) h.frames[previousIndex] else null

            if (!prepareActiveColorTable(h, currentFrame)) {
                return null
            }

            setPixels(h, currentFrame, previousFrame)
        }

    private fun validateFrameState(): CoreGifHeader? {
        val h = header
        if (h == null || h.frameCount <= 0 || framePointer < 0) {
            if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                CoreLogger.d(
                    TAG,
                    "Unable to decode frame, frameCount=${h?.frameCount}," +
                        " framePointer=$framePointer",
                )
            }
            statusValue = STATUS_FORMAT_ERROR
        }
        return if (statusValue == STATUS_FORMAT_ERROR || statusValue == STATUS_OPEN_ERROR) {
            if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                CoreLogger.d(TAG, "Unable to decode frame, status=$statusValue")
            }
            null
        } else {
            h
        }
    }

    private fun prepareActiveColorTable(h: CoreGifHeader, currentFrame: CoreGifFrame): Boolean {
        val colorTable = currentFrame.lct ?: h.gct
        if (colorTable == null) {
            if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                CoreLogger.d(TAG, "No valid color table found for frame #$framePointer")
            }
            statusValue = STATUS_FORMAT_ERROR
            return false
        }
        act = colorTable
        if (currentFrame.transparency) {
            colorTable.copyInto(
                pct,
                destinationOffset = 0,
                startIndex = 0,
                endIndex = colorTable.size,
            )
            act = pct
            pct[currentFrame.transIndex] = COLOR_TRANSPARENT_BLACK

            if (currentFrame.dispose == DISPOSAL_BACKGROUND && framePointer == 0) {
                isFirstFrameTransparent = true
            }
        }
        return true
    }

    /**
     * Reads a complete GIF image from [source], closing [source] when done.
     *
     * @param source Source containing GIF bytes, or `null`.
     * @param contentLength Optional content length hint in bytes.
     * @return Read status code (`0` = [STATUS_OK]).
     */
    @Suppress("UNUSED_PARAMETER")
    public fun read(source: BufferedSource?, contentLength: Int = 0): Int =
        lock.withLock {
            if (source != null) {
                try {
                    val bytes = source.readByteArray()
                    readLocked(bytes)
                } catch (e: IOException) {
                    CoreLogger.w(TAG, "Error reading data from source", e)
                    statusValue = STATUS_OPEN_ERROR
                } finally {
                    try {
                        source.close()
                    } catch (e: IOException) {
                        CoreLogger.w(TAG, "Error closing source", e)
                    }
                }
            } else {
                statusValue = STATUS_OPEN_ERROR
            }
            statusValue
        }

    /**
     * Reads a GIF image from [data].
     *
     * @param data Byte array containing a GIF file, or `null`.
     * @return Read status code (`0` = [STATUS_OK]).
     */
    public fun read(data: ByteArray?): Int = lock.withLock { readLocked(data) }

    private fun readLocked(data: ByteArray?): Int {
        if (data == null) {
            statusValue = STATUS_OPEN_ERROR
            return statusValue
        }
        val parsedHeader = getHeaderParser().setData(data).parseHeader()
        header = parsedHeader
        if (parsedHeader.status == STATUS_OK) {
            setDataLocked(
                parsedHeader,
                data,
                offset = 0,
                length = data.size,
                requestedSampleSize = 1,
            )
        }
        statusValue = parsedHeader.status
        return statusValue
    }

    /** Releases all pooled scratch buffers and clears references held by this decoder. */
    public fun clear() {
        lock.withLock {
            header = null
            releaseScratchArrays()
            rawData = ByteArray(0)
            rawDataOffset = 0
            rawDataLimit = 0
            isFirstFrameTransparent = null
            block?.let(arrayPool::put)
            block = null
        }
    }

    /**
     * Configures this decoder with pre-parsed [header], raw GIF [data] slice, and power-of-two
     * [sampleSize].
     */
    public fun setData(
        header: CoreGifHeader,
        data: ByteArray,
        sampleSize: Int = 1,
        offset: Int = 0,
        length: Int = data.size - offset,
    ) {
        lock.withLock { setDataLocked(header, data, offset, length, sampleSize) }
    }

    private fun setDataLocked(
        header: CoreGifHeader,
        data: ByteArray,
        offset: Int,
        length: Int,
        requestedSampleSize: Int,
    ) {
        require(requestedSampleSize > 0) { "Sample size must be > 0, not: $requestedSampleSize" }
        require(offset >= 0 && length >= 0 && offset + length <= data.size) {
            "Invalid slice: offset=$offset, length=$length, size=${data.size}"
        }
        releaseScratchArrays()

        // Ensure sample size is a power of 2.
        val normalizedSampleSize = requestedSampleSize.takeHighestOneBit()
        statusValue = STATUS_OK
        this.header = header
        framePointer = INITIAL_FRAME_POINTER
        isFirstFrameTransparent = null

        rawData = data
        rawDataOffset = offset
        rawDataLimit = offset + length

        savePrevious = false
        for (i in header.frames.indices) {
            if (header.frames[i].dispose == DISPOSAL_PREVIOUS) {
                savePrevious = true
                break
            }
        }

        sampleSize = normalizedSampleSize
        downsampledWidth = maxOf(0, header.width) / normalizedSampleSize
        downsampledHeight = maxOf(0, header.height) / normalizedSampleSize
        val pixelCount = maxOf(0, header.width) * maxOf(0, header.height)
        mainPixels = arrayPool.getByteArray(pixelCount)
        mainScratch = arrayPool.getIntArray(downsampledWidth * downsampledHeight)
    }

    private fun releaseScratchArrays() {
        mainPixels?.let(arrayPool::put)
        mainPixels = null
        mainScratch?.let(arrayPool::put)
        mainScratch = null
        previousScratch?.let(arrayPool::put)
        previousScratch = null
    }

    private fun getHeaderParser(): CoreGifHeaderParser {
        var existing = parser
        if (existing == null) {
            existing = CoreGifHeaderParser()
            parser = existing
        }
        return existing
    }

    private fun setPixels(
        h: CoreGifHeader,
        currentFrame: CoreGifFrame,
        previousFrame: CoreGifFrame?,
    ): GifFrameBuffer {
        val dest = mainScratch!!
        val pixelCount = downsampledWidth * downsampledHeight

        prepareCanvasForFrame(h, dest, pixelCount, currentFrame, previousFrame)

        // Decode LZW indices for this frame into mainPixels.
        decodeBitmapData(h, currentFrame)

        if (currentFrame.interlace || sampleSize != 1) {
            copyIntoScratchRobust(currentFrame)
        } else {
            copyIntoScratchFast(currentFrame)
        }

        // Snapshot current canvas for future DISPOSAL_PREVIOUS frames.
        if (
            savePrevious &&
                (currentFrame.dispose == DISPOSAL_UNSPECIFIED ||
                    currentFrame.dispose == DISPOSAL_NONE)
        ) {
            val prev =
                previousScratch ?: arrayPool.getIntArray(pixelCount).also { previousScratch = it }
            dest.copyInto(
                destination = prev,
                destinationOffset = 0,
                startIndex = 0,
                endIndex = pixelCount,
            )
        }

        val outputPixels = IntArray(pixelCount)
        dest.copyInto(
            destination = outputPixels,
            destinationOffset = 0,
            startIndex = 0,
            endIndex = pixelCount,
        )
        val hasAlpha =
            isFirstFrameTransparent != false ||
                currentFrame.transparency ||
                currentFrame.iw < h.width ||
                currentFrame.ih < h.height ||
                currentFrame.ix > 0 ||
                currentFrame.iy > 0
        return GifFrameBuffer(
            width = downsampledWidth,
            height = downsampledHeight,
            pixels = outputPixels,
            hasAlpha = hasAlpha,
        )
    }

    private fun prepareCanvasForFrame(
        h: CoreGifHeader,
        dest: IntArray,
        pixelCount: Int,
        currentFrame: CoreGifFrame,
        previousFrame: CoreGifFrame?,
    ) {
        when {
            previousFrame == null -> {
                previousScratch?.let(arrayPool::put)
                previousScratch = null
                dest.fill(COLOR_TRANSPARENT_BLACK, 0, pixelCount)
            }
            previousFrame.dispose == DISPOSAL_PREVIOUS && previousScratch == null -> {
                dest.fill(COLOR_TRANSPARENT_BLACK, 0, pixelCount)
            }
            previousFrame.dispose == DISPOSAL_BACKGROUND -> {
                clearPreviousFrameToBackground(h, dest, currentFrame, previousFrame)
            }
            previousFrame.dispose == DISPOSAL_PREVIOUS -> {
                previousScratch?.copyInto(
                    destination = dest,
                    destinationOffset = 0,
                    startIndex = 0,
                    endIndex = pixelCount,
                )
            }
        }
    }

    private fun clearPreviousFrameToBackground(
        h: CoreGifHeader,
        dest: IntArray,
        currentFrame: CoreGifFrame,
        previousFrame: CoreGifFrame,
    ) {
        var fillColor = COLOR_TRANSPARENT_BLACK
        if (!currentFrame.transparency) {
            fillColor = h.bgColor
            if (currentFrame.lct != null && h.bgIndex == currentFrame.transIndex) {
                fillColor = COLOR_TRANSPARENT_BLACK
            }
        }
        val downsampledIH = previousFrame.ih / sampleSize
        val downsampledIY = previousFrame.iy / sampleSize
        val downsampledIW = previousFrame.iw / sampleSize
        val downsampledIX = previousFrame.ix / sampleSize
        val topLeft = downsampledIY * downsampledWidth + downsampledIX
        val bottomLeft = topLeft + downsampledIH * downsampledWidth
        var left = topLeft
        while (left < bottomLeft) {
            val right = left + downsampledIW
            for (pointer in left until right) {
                dest[pointer] = fillColor
            }
            left += downsampledWidth
        }
    }

    private fun copyIntoScratchFast(currentFrame: CoreGifFrame) {
        val dest = mainScratch!!
        val downsampledIH = currentFrame.ih
        val downsampledIY = currentFrame.iy
        val downsampledIW = currentFrame.iw
        val downsampledIX = currentFrame.ix
        val isFirstFrame = framePointer == 0
        val width = downsampledWidth
        val pixels = mainPixels!!
        val colorTable = act!!
        var transparentColorIndex = -1
        for (i in 0 until downsampledIH) {
            val line = i + downsampledIY
            val k = line * width
            var dx = k + downsampledIX
            var dlim = dx + downsampledIW
            if (k + width < dlim) {
                dlim = k + width
            }
            var sx = i * currentFrame.iw

            while (dx < dlim) {
                val currentColorIndex = pixels[sx].toInt() and MASK_INT_LOWEST_BYTE
                if (currentColorIndex != transparentColorIndex) {
                    val color = colorTable[currentColorIndex]
                    if (color != COLOR_TRANSPARENT_BLACK) {
                        dest[dx] = color
                    } else {
                        transparentColorIndex = currentColorIndex
                    }
                }
                ++sx
                ++dx
            }
        }

        isFirstFrameTransparent =
            (isFirstFrameTransparent == true) ||
                (isFirstFrameTransparent == null && isFirstFrame && transparentColorIndex != -1)
    }

    private fun copyIntoScratchRobust(currentFrame: CoreGifFrame) {
        val downsampledIH = currentFrame.ih / sampleSize
        val downsampledIY = currentFrame.iy / sampleSize
        val downsampledIW = currentFrame.iw / sampleSize
        val downsampledIX = currentFrame.ix / sampleSize
        var pass = 1
        var inc = INTERLACE_PASS_1_INC
        var iline = 0
        val isFirstFrame = framePointer == 0
        var firstFrameTransparent = isFirstFrameTransparent

        for (i in 0 until downsampledIH) {
            var line = i
            if (currentFrame.interlace) {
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
                line = iline
                iline += inc
            }
            line += downsampledIY
            if (line < downsampledHeight) {
                val foundTransparent =
                    copyRobustLine(
                        currentFrame = currentFrame,
                        sourceRow = i,
                        destLine = line,
                        downsampledIX = downsampledIX,
                        downsampledIW = downsampledIW,
                        trackTransparency = isFirstFrame && firstFrameTransparent == null,
                    )
                if (foundTransparent) {
                    firstFrameTransparent = true
                }
            }
        }

        if (isFirstFrameTransparent == null) {
            isFirstFrameTransparent = firstFrameTransparent ?: false
        }
    }

    @Suppress("LongParameterList")
    private fun copyRobustLine(
        currentFrame: CoreGifFrame,
        sourceRow: Int,
        destLine: Int,
        downsampledIX: Int,
        downsampledIW: Int,
        trackTransparency: Boolean,
    ): Boolean {
        val dest = mainScratch!!
        val pixels = mainPixels!!
        val colorTable = act!!
        val currentSampleSize = sampleSize
        val targetWidth = downsampledWidth
        val k = destLine * targetWidth
        var dx = k + downsampledIX
        val dlim = minOf(dx + downsampledIW, k + targetWidth)
        var sx = sourceRow * currentSampleSize * currentFrame.iw
        var sawTransparent = false

        if (currentSampleSize == 1) {
            while (dx < dlim) {
                val averageColor = colorTable[pixels[sx].toInt() and MASK_INT_LOWEST_BYTE]
                if (averageColor != COLOR_TRANSPARENT_BLACK) {
                    dest[dx] = averageColor
                } else if (trackTransparency) {
                    sawTransparent = true
                }
                sx += currentSampleSize
                dx++
            }
        } else {
            val maxPositionInSource = sx + ((dlim - dx) * currentSampleSize)
            while (dx < dlim) {
                val averageColor = averageColorsNear(sx, maxPositionInSource, currentFrame.iw)
                if (averageColor != COLOR_TRANSPARENT_BLACK) {
                    dest[dx] = averageColor
                } else if (trackTransparency) {
                    sawTransparent = true
                }
                sx += currentSampleSize
                dx++
            }
        }
        return sawTransparent
    }

    private fun averageColorsNear(
        positionInMainPixels: Int,
        maxPositionInMainPixels: Int,
        currentFrameIw: Int,
    ): Int {
        val pixels = mainPixels!!
        val colorTable = act!!
        var alphaSum = 0
        var redSum = 0
        var greenSum = 0
        var blueSum = 0
        var totalAdded = 0

        fun accumulateRow(start: Int) {
            var idx = start
            val end = minOf(start + sampleSize, pixels.size, maxPositionInMainPixels)
            while (idx < end) {
                val currentColor = colorTable[pixels[idx].toInt() and MASK_INT_LOWEST_BYTE]
                if (currentColor != 0) {
                    alphaSum += (currentColor shr SHIFT_24) and MASK_INT_LOWEST_BYTE
                    redSum += (currentColor shr SHIFT_16) and MASK_INT_LOWEST_BYTE
                    greenSum += (currentColor shr SHIFT_8) and MASK_INT_LOWEST_BYTE
                    blueSum += currentColor and MASK_INT_LOWEST_BYTE
                    totalAdded++
                }
                idx++
            }
        }

        accumulateRow(positionInMainPixels)
        accumulateRow(positionInMainPixels + currentFrameIw)

        return if (totalAdded == 0) {
            COLOR_TRANSPARENT_BLACK
        } else {
            ((alphaSum / totalAdded) shl SHIFT_24) or
                ((redSum / totalAdded) shl SHIFT_16) or
                ((greenSum / totalAdded) shl SHIFT_8) or
                (blueSum / totalAdded)
        }
    }

    private fun decodeBitmapData(h: CoreGifHeader, frame: CoreGifFrame?) {
        val startPos = if (frame != null) rawDataOffset + frame.bufferFrameStart else rawDataOffset
        val npix = if (frame == null) h.width * h.height else frame.iw * frame.ih
        val existingMainPixels = mainPixels
        val pixels =
            if (existingMainPixels == null || existingMainPixels.size < npix) {
                existingMainPixels?.let(arrayPool::put)
                arrayPool.getByteArray(npix).also { mainPixels = it }
            } else {
                existingMainPixels
            }
        val partialDecode =
            lzwDecoder.decode(
                rawData = rawData,
                startPos = startPos,
                limit = rawDataLimit,
                npix = npix,
                pixels = pixels,
                subBlock = block!!,
            )
        if (partialDecode) {
            statusValue = STATUS_PARTIAL_DECODE
        }
    }

    public companion object {
        private const val TAG = "CoreGifDecoder"

        /** File read status: No errors. */
        public const val STATUS_OK: Int = 0

        /** File read status: Error decoding file (may be partially decoded). */
        public const val STATUS_FORMAT_ERROR: Int = 1

        /** File read status: Unable to open source. */
        public const val STATUS_OPEN_ERROR: Int = 2

        /** Unable to fully decode the current frame. */
        public const val STATUS_PARTIAL_DECODE: Int = 3

        /** The total iteration count which means repeat forever. */
        public const val TOTAL_ITERATION_COUNT_FOREVER: Int = 0

        private const val INITIAL_FRAME_POINTER = -1
        private const val BYTES_PER_INTEGER = Int.SIZE_BYTES
        private const val MASK_INT_LOWEST_BYTE = 0x000000FF
        private const val COLOR_TRANSPARENT_BLACK = 0x00000000
        private const val COLOR_TABLE_SIZE = 256
        private const val MAX_SUB_BLOCK_SIZE = 255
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
    }
}
