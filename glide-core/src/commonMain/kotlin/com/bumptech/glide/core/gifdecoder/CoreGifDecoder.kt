package com.bumptech.glide.core.gifdecoder

import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.gifdecoder.CoreGifFrame.Companion.DISPOSAL_BACKGROUND
import com.bumptech.glide.core.gifdecoder.CoreGifFrame.Companion.DISPOSAL_NONE
import com.bumptech.glide.core.gifdecoder.CoreGifFrame.Companion.DISPOSAL_PREVIOUS
import com.bumptech.glide.core.gifdecoder.CoreGifFrame.Companion.DISPOSAL_UNSPECIFIED
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.platformAnimatedGifDecoder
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
        return if (n in 0 until h.frameCount && n in h.frames.indices) h.frames[n].delay else -1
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
        return when {
            statusValue == STATUS_FORMAT_ERROR || statusValue == STATUS_OPEN_ERROR -> {
                if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                    CoreLogger.d(TAG, "Unable to decode frame, status=$statusValue")
                }
                null
            }
            !hasValidFrameState(h) -> {
                if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                    CoreLogger.d(
                        TAG,
                        "Unable to decode frame, frameCount=${h?.frameCount}," +
                            " framePointer=$framePointer",
                    )
                }
                statusValue = STATUS_FORMAT_ERROR
                null
            }
            else -> h
        }
    }

    private fun hasValidFrameState(h: CoreGifHeader?): Boolean =
        h != null &&
            h.frameCount > 0 &&
            framePointer in h.frames.indices &&
            downsampledWidth > 0 &&
            downsampledHeight > 0 &&
            mainScratch != null &&
            mainPixels != null

    private fun prepareActiveColorTable(h: CoreGifHeader, currentFrame: CoreGifFrame): Boolean {
        val colorTable = currentFrame.lct ?: h.gct
        if (colorTable == null) {
            if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                CoreLogger.d(TAG, "No valid color table found for frame #$framePointer")
            }
            statusValue = STATUS_FORMAT_ERROR
            return false
        }
        if (currentFrame.transparency || colorTable.size < COLOR_TABLE_SIZE) {
            val copyCount = minOf(colorTable.size, pct.size)
            colorTable.copyInto(pct, destinationOffset = 0, startIndex = 0, endIndex = copyCount)
            if (copyCount < pct.size) {
                pct.fill(0, copyCount, pct.size)
            }
            act = pct
            if (currentFrame.transparency && currentFrame.transIndex in pct.indices) {
                pct[currentFrame.transIndex] = COLOR_TRANSPARENT_BLACK
            }
            if (
                currentFrame.transparency &&
                    currentFrame.dispose == DISPOSAL_BACKGROUND &&
                    framePointer == 0
            ) {
                isFirstFrameTransparent = true
            }
        } else {
            act = colorTable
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
            var bytes: ByteArray? = null
            if (source != null) {
                try {
                    bytes = source.readByteArray()
                } catch (e: IOException) {
                    CoreLogger.w(TAG, "Error reading data from source", e)
                } finally {
                    try {
                        source.close()
                    } catch (e: IOException) {
                        CoreLogger.w(TAG, "Error closing source", e)
                    }
                }
            }
            readLocked(bytes)
        }

    /**
     * Reads a GIF image from [data].
     *
     * @param data Byte array containing a GIF file, or `null`.
     * @return Read status code (`0` = [STATUS_OK]).
     */
    public fun read(data: ByteArray?): Int = lock.withLock { readLocked(data) }

    private fun readLocked(data: ByteArray?): Int {
        val parsedHeader = if (data != null) getHeaderParser().setData(data).parseHeader() else null
        header = parsedHeader
        if (data != null && parsedHeader != null && parsedHeader.status == STATUS_OK) {
            setDataLocked(
                parsedHeader,
                data,
                offset = 0,
                length = data.size,
                requestedSampleSize = 1,
            )
        } else {
            resetDecodedState()
            statusValue = parsedHeader?.status ?: STATUS_OPEN_ERROR
        }
        return statusValue
    }

    /** Releases all pooled scratch buffers and clears references held by this decoder. */
    public fun clear() {
        lock.withLock {
            header = null
            resetDecodedState()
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
        require(offset >= 0 && length >= 0 && length <= data.size - offset) {
            "Invalid slice: offset=$offset, length=$length, size=${data.size}"
        }
        releaseScratchArrays()

        // Ensure sample size is a power of 2.
        val normalizedSampleSize = requestedSampleSize.takeHighestOneBit()
        this.header = header
        framePointer = INITIAL_FRAME_POINTER
        isFirstFrameTransparent = null

        rawData = data
        rawDataOffset = offset
        rawDataLimit = offset + length

        savePrevious = false
        var maxFramePixels = 0L
        var hasInvalidFrameDimensions = false
        for (i in header.frames.indices) {
            val frame = header.frames[i]
            if (frame.dispose == DISPOSAL_PREVIOUS) {
                savePrevious = true
            }
            if (frame.iw <= 0 || frame.ih <= 0) {
                hasInvalidFrameDimensions = true
            } else {
                val framePixels = frame.iw.toLong() * frame.ih.toLong()
                if (framePixels > maxFramePixels) {
                    maxFramePixels = framePixels
                }
            }
        }

        sampleSize = normalizedSampleSize
        if (
            header.status != STATUS_OK ||
                hasInvalidFrameDimensions ||
                !GifScratchBlitter.isWithinDecoderBudget(
                    width = header.width,
                    height = header.height,
                    sampleSize = normalizedSampleSize,
                    maxFramePixels = maxFramePixels,
                    savePrevious = savePrevious,
                )
        ) {
            statusValue =
                if (header.status == STATUS_OPEN_ERROR) STATUS_OPEN_ERROR else STATUS_FORMAT_ERROR
            downsampledWidth = 0
            downsampledHeight = 0
            return
        }

        statusValue = STATUS_OK
        downsampledWidth = header.width / normalizedSampleSize
        downsampledHeight = header.height / normalizedSampleSize
        val pixelCount = (header.width.toLong() * header.height.toLong()).toInt()
        val downsampledPixels = (downsampledWidth.toLong() * downsampledHeight.toLong()).toInt()
        mainPixels = arrayPool.getByteArray(pixelCount)
        mainScratch = arrayPool.getIntArray(downsampledPixels)
    }

    private fun resetDecodedState() {
        releaseScratchArrays()
        rawData = ByteArray(0)
        rawDataOffset = 0
        rawDataLimit = 0
        isFirstFrameTransparent = null
        savePrevious = false
        framePointer = INITIAL_FRAME_POINTER
        downsampledWidth = 0
        downsampledHeight = 0
    }

    private fun releaseScratchArrays() {
        mainPixels?.let(arrayPool::put)
        mainPixels = null
        mainScratch?.let(arrayPool::put)
        mainScratch = null
        previousScratch?.let(arrayPool::put)
        previousScratch = null
        act = null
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
    ): GifFrameBuffer? {
        val dest = mainScratch
        val pixelCount = downsampledWidth * downsampledHeight
        if (dest == null || dest.size < pixelCount || !decodeBitmapData(h, currentFrame)) {
            statusValue = STATUS_FORMAT_ERROR
            return null
        }

        prepareCanvasForFrame(h, dest, pixelCount, currentFrame, previousFrame)
        val target =
            GifScratchBlitter.Target(
                dest = dest,
                pixels = mainPixels!!,
                colorTable = act!!,
                width = downsampledWidth,
                height = downsampledHeight,
                sampleSize = sampleSize,
            )
        isFirstFrameTransparent =
            if (currentFrame.interlace || sampleSize != 1) {
                GifScratchBlitter.copyIntoScratchRobust(
                    target = target,
                    currentFrame = currentFrame,
                    isFirstFrame = framePointer == 0,
                    isFirstFrameTransparent = isFirstFrameTransparent,
                )
            } else {
                GifScratchBlitter.copyIntoScratchFast(
                    target = target,
                    currentFrame = currentFrame,
                    isFirstFrame = framePointer == 0,
                    isFirstFrameTransparent = isFirstFrameTransparent,
                )
            }

        snapshotPreviousIfNeeded(dest, pixelCount, currentFrame)

        val outputPixels = IntArray(pixelCount)
        dest.copyInto(
            destination = outputPixels,
            destinationOffset = 0,
            startIndex = 0,
            endIndex = pixelCount,
        )
        return GifFrameBuffer(
            width = downsampledWidth,
            height = downsampledHeight,
            pixels = outputPixels,
            hasAlpha = computeFrameHasAlpha(h, currentFrame),
        )
    }

    private fun snapshotPreviousIfNeeded(
        dest: IntArray,
        pixelCount: Int,
        currentFrame: CoreGifFrame,
    ) {
        val shouldSnapshot =
            savePrevious &&
                (currentFrame.dispose == DISPOSAL_UNSPECIFIED ||
                    currentFrame.dispose == DISPOSAL_NONE)
        if (!shouldSnapshot) {
            return
        }
        val existingPrev = previousScratch
        val prev =
            if (existingPrev == null || existingPrev.size < pixelCount) {
                existingPrev?.let(arrayPool::put)
                arrayPool.getIntArray(pixelCount).also { previousScratch = it }
            } else {
                existingPrev
            }
        dest.copyInto(
            destination = prev,
            destinationOffset = 0,
            startIndex = 0,
            endIndex = pixelCount,
        )
    }

    private fun computeFrameHasAlpha(h: CoreGifHeader, currentFrame: CoreGifFrame): Boolean =
        isFirstFrameTransparent != false ||
            currentFrame.transparency ||
            currentFrame.iw < h.width ||
            currentFrame.ih < h.height ||
            currentFrame.ix != 0 ||
            currentFrame.iy != 0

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
                var fillColor = COLOR_TRANSPARENT_BLACK
                if (!currentFrame.transparency) {
                    fillColor = h.bgColor
                    if (currentFrame.lct != null && h.bgIndex == currentFrame.transIndex) {
                        fillColor = COLOR_TRANSPARENT_BLACK
                    }
                }
                GifScratchBlitter.clearRectToBackground(
                    dest = dest,
                    downsampledWidth = downsampledWidth,
                    downsampledHeight = downsampledHeight,
                    sampleSize = sampleSize,
                    fillColor = fillColor,
                    previousFrame = previousFrame,
                )
            }
            previousFrame.dispose == DISPOSAL_PREVIOUS -> {
                val prev = previousScratch
                if (prev != null && prev.size >= pixelCount) {
                    prev.copyInto(
                        destination = dest,
                        destinationOffset = 0,
                        startIndex = 0,
                        endIndex = pixelCount,
                    )
                } else {
                    dest.fill(COLOR_TRANSPARENT_BLACK, 0, pixelCount)
                }
            }
        }
    }

    private fun decodeBitmapData(h: CoreGifHeader, frame: CoreGifFrame?): Boolean {
        val frameStart = frame?.bufferFrameStart ?: 0
        val npix = validateFrameAndGetPixelCount(h, frame, frameStart)
        if (npix <= 0) {
            return false
        }
        val existingMainPixels = mainPixels
        val pixels =
            if (existingMainPixels == null || existingMainPixels.size < npix) {
                existingMainPixels?.let(arrayPool::put)
                arrayPool.getByteArray(npix).also { mainPixels = it }
            } else {
                existingMainPixels
            }
        val workingBlock = block ?: arrayPool.getByteArray(MAX_SUB_BLOCK_SIZE).also { block = it }
        val partialDecode =
            lzwDecoder.decode(
                rawData = rawData,
                startPos = rawDataOffset + frameStart,
                limit = rawDataLimit,
                npix = npix,
                pixels = pixels,
                subBlock = workingBlock,
            )
        if (partialDecode) {
            statusValue = STATUS_PARTIAL_DECODE
        }
        return true
    }

    private fun validateFrameAndGetPixelCount(
        h: CoreGifHeader,
        frame: CoreGifFrame?,
        frameStart: Int,
    ): Int {
        val frameWidth = frame?.iw ?: h.width
        val frameHeight = frame?.ih ?: h.height
        val validArgs =
            frameStart in 0..(rawDataLimit - rawDataOffset) && frameWidth > 0 && frameHeight > 0
        val npixLong = if (validArgs) frameWidth.toLong() * frameHeight.toLong() else 0L
        val withinBudget =
            validArgs &&
                GifScratchBlitter.isWithinDecoderBudget(
                    width = h.width,
                    height = h.height,
                    sampleSize = sampleSize,
                    maxFramePixels = npixLong,
                    savePrevious = savePrevious,
                )
        return if (withinBudget) npixLong.toInt() else -1
    }

    public companion object {
        private const val TAG = "CoreGifDecoder"

        /**
         * Memory-only [CoreOption] matching legacy `GifOptions.DISABLE_ANIMATION`. When `true`,
         * default `BUCKET_ANIMATION` GIF decoders decline to handle the input so bitmap decoders
         * decode frame 0 as a static [PlatformImage].
         */
        public val DISABLE_ANIMATION_OPTION: CoreOption<Boolean> =
            CoreOption.memory(
                "com.bumptech.glide.load.resource.gif.GifOptions.DisableAnimation",
                false,
            )

        /**
         * Creates a fresh [CoreGifDecoder] positioned before frame 0 for an animated [image]
         * produced by default `BUCKET_ANIMATION` GIF decoders, or returns `null` if [image] does
         * not carry animated GIF data.
         */
        public fun fromPlatformImage(image: PlatformImage): CoreGifDecoder? =
            platformAnimatedGifDecoder(image)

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
        private const val COLOR_TRANSPARENT_BLACK = 0x00000000
        private const val COLOR_TABLE_SIZE = 256
        private const val MAX_SUB_BLOCK_SIZE = 255
    }
}
