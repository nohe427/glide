package com.bumptech.glide.core.gifdecoder

import com.bumptech.glide.core.gifdecoder.CoreGifDecoder.Companion.STATUS_FORMAT_ERROR
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder.Companion.STATUS_OK
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder.Companion.STATUS_OPEN_ERROR
import com.bumptech.glide.core.gifdecoder.CoreGifFrame.Companion.DISPOSAL_NONE
import com.bumptech.glide.core.gifdecoder.CoreGifFrame.Companion.DISPOSAL_UNSPECIFIED
import com.bumptech.glide.core.util.CoreLogger

/**
 * Pure multiplatform parser that creates [CoreGifHeader] metadata from raw GIF byte data.
 *
 * Parses 16-bit little-endian GIF89a dimensions, offsets, and delays as unsigned integers and
 * rejects non-positive or oversized dimensions exceeding [MAX_GIF_PIXEL_COUNT] with zero
 * `java.nio.ByteBuffer` or `android.util.Log` dependencies.
 */
@Suppress("TooManyFunctions")
public class CoreGifHeaderParser {
    private val block = ByteArray(MAX_BLOCK_SIZE)
    private var rawData: ByteArray? = null
    private var startOffset: Int = 0
    private var pos: Int = 0
    private var limit: Int = 0
    private var header: CoreGifHeader? = null
    private var blockSize: Int = 0

    /**
     * Configures this parser to read from [data] starting at [offset] for [length] bytes.
     *
     * Passing `null` sets the header status to [STATUS_OPEN_ERROR].
     */
    public fun setData(
        data: ByteArray?,
        offset: Int = 0,
        length: Int = (data?.size ?: 0) - offset,
    ): CoreGifHeaderParser {
        reset()
        if (data != null) {
            require(offset >= 0 && length >= 0 && length <= data.size - offset) {
                "Invalid slice: offset=$offset, length=$length, size=${data.size}"
            }
            rawData = data
            startOffset = offset
            pos = offset
            limit = offset + length
        } else {
            rawData = null
            header?.status = STATUS_OPEN_ERROR
        }
        return this
    }

    /** Clears all references held by this parser. */
    public fun clear() {
        rawData = null
        startOffset = 0
        pos = 0
        limit = 0
        header = null
    }

    private fun reset() {
        rawData = null
        startOffset = 0
        pos = 0
        limit = 0
        block.fill(0)
        header = CoreGifHeader()
        blockSize = 0
    }

    /**
     * Parses and returns the [CoreGifHeader] for the configured GIF data.
     *
     * @throws IllegalStateException if [setData] was not called with non-null data.
     */
    public fun parseHeader(): CoreGifHeader {
        if (rawData == null) {
            throw IllegalStateException("You must call setData() before parseHeader()")
        }
        val h = header ?: CoreGifHeader().also { header = it }
        if (err()) {
            return h
        }

        readHeader()
        if (!err()) {
            readContents()
            if (h.frameCount < 0) {
                h.status = STATUS_FORMAT_ERROR
            }
        }

        return h
    }

    /**
     * Determines whether the GIF is animated by attempting to parse up to the first 2 frames.
     *
     * Re-parses from the beginning of the configured slice even if [parseHeader] was already
     * called.
     */
    public fun isAnimated(): Boolean {
        if (rawData == null) {
            throw IllegalStateException("You must call setData() before isAnimated()")
        }
        pos = startOffset
        block.fill(0)
        blockSize = 0
        val h = CoreGifHeader()
        header = h
        readHeader()
        if (!err()) {
            readContents(ANIMATED_CHECK_MAX_FRAMES)
        }
        return h.frameCount > 1
    }

    private fun readContents(maxFrames: Int = Int.MAX_VALUE) {
        val h = header!!
        var done = false
        while (!(done || err() || h.frameCount > maxFrames)) {
            when (read()) {
                IMAGE_SEPARATOR -> {
                    // Graphic Control Extension is optional; allocate a frame if none was started.
                    if (h.currentFrame == null) {
                        h.currentFrame = CoreGifFrame()
                    }
                    readBitmap()
                }
                EXTENSION_INTRODUCER -> readExtensionBlock(h)
                TRAILER -> done = true
                0x00 -> h.status = STATUS_FORMAT_ERROR
                else -> h.status = STATUS_FORMAT_ERROR
            }
        }
    }

    private fun readExtensionBlock(h: CoreGifHeader) {
        when (read()) {
            LABEL_GRAPHIC_CONTROL_EXTENSION -> {
                h.currentFrame = CoreGifFrame()
                readGraphicControlExt()
            }
            LABEL_APPLICATION_EXTENSION -> {
                readBlock()
                val app =
                    if (blockSize >= NETSCAPE_APP_ID_LENGTH) {
                        buildString(NETSCAPE_APP_ID_LENGTH) {
                            for (i in 0 until NETSCAPE_APP_ID_LENGTH) {
                                append((block[i].toInt() and MASK_INT_LOWEST_BYTE).toChar())
                            }
                        }
                    } else {
                        ""
                    }
                if (app == NETSCAPE_APP_ID) {
                    readNetscapeExt()
                } else {
                    skip()
                }
            }
            LABEL_COMMENT_EXTENSION,
            LABEL_PLAIN_TEXT_EXTENSION -> skip()
            else -> skip()
        }
    }

    private fun readGraphicControlExt() {
        val frame = header!!.currentFrame!!
        // Block size.
        read()
        val packed = read()
        frame.dispose = (packed and GCE_MASK_DISPOSAL_METHOD) shr GCE_DISPOSAL_METHOD_SHIFT
        if (frame.dispose == DISPOSAL_UNSPECIFIED) {
            // Elect to keep old image if discretionary.
            frame.dispose = DISPOSAL_NONE
        }
        frame.transparency = (packed and GCE_MASK_TRANSPARENT_COLOR_FLAG) != 0
        // Delay in hundredths of a second -> milliseconds.
        var delayInHundredthsOfASecond = readShort()
        if (delayInHundredthsOfASecond < MIN_FRAME_DELAY) {
            delayInHundredthsOfASecond = DEFAULT_FRAME_DELAY
        }
        frame.delay = delayInHundredthsOfASecond * DELAY_MULTIPLIER_MS
        // Transparent color index.
        frame.transIndex = read()
        // Block terminator.
        read()
    }

    private fun readBitmap() {
        val h = header!!
        val frame = h.currentFrame!!
        frame.ix = readShort()
        frame.iy = readShort()
        frame.iw = readShort()
        frame.ih = readShort()

        val packed = read()
        val lctFlag = (packed and DESCRIPTOR_MASK_LCT_FLAG) != 0
        val lctSize = 1 shl ((packed and DESCRIPTOR_MASK_LCT_SIZE) + 1)
        frame.interlace = (packed and DESCRIPTOR_MASK_INTERLACE_FLAG) != 0
        if (!err() && !isValidImageDimensions(frame.iw, frame.ih)) {
            h.status = STATUS_FORMAT_ERROR
        }
        frame.lct = if (lctFlag && !err()) readColorTable(lctSize) else null

        // Save decoding start position relative to the start of the configured GIF slice.
        frame.bufferFrameStart = pos - startOffset

        // Advance past LZW pixel sub-blocks without decoding.
        skipImageData()

        if (err()) {
            return
        }

        h.frameCount++
        h.frames.add(frame)
        h.currentFrame = null
    }

    private fun readNetscapeExt() {
        val h = header!!
        do {
            readBlock()
            if (blockSize >= NETSCAPE_SUB_BLOCK_SIZE && block[0].toInt() == 1) {
                val b1 = block[1].toInt() and MASK_INT_LOWEST_BYTE
                val b2 = block[2].toInt() and MASK_INT_LOWEST_BYTE
                h.loopCount = (b2 shl SHIFT_8) or b1
            }
        } while (blockSize > 0 && !err())
    }

    private fun readHeader() {
        val h = header!!
        val id =
            buildString(GIF_HEADER_ID_LENGTH) {
                for (i in 0 until GIF_HEADER_ID_LENGTH) {
                    append(read().toChar())
                }
            }
        if (!id.startsWith(GIF_MAGIC_PREFIX)) {
            h.status = STATUS_FORMAT_ERROR
            return
        }
        readLSD()
        if (h.gctFlag && !err()) {
            val gct = readColorTable(h.gctSize)
            h.gct = gct
            if (gct != null) {
                h.bgColor = gct[h.bgIndex]
            }
        }
    }

    private fun readLSD() {
        val h = header!!
        h.width = readShort()
        h.height = readShort()
        val packed = read()
        h.gctFlag = (packed and LSD_MASK_GCT_FLAG) != 0
        h.gctSize = 1 shl ((packed and LSD_MASK_GCT_SIZE) + 1)
        h.bgIndex = read()
        h.pixelAspect = read()
        if (!err() && !isValidImageDimensions(h.width, h.height)) {
            h.status = STATUS_FORMAT_ERROR
        }
    }

    private fun readColorTable(nColors: Int): IntArray? {
        val data = rawData
        val nBytes = RGB_BYTES_PER_COLOR * nColors
        if (data == null || limit - pos < nBytes) {
            if (data != null) {
                if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                    CoreLogger.d(TAG, "Format Error Reading Color Table")
                }
                header!!.status = STATUS_FORMAT_ERROR
            }
            return null
        }

        // Allocate full 256-entry table to avoid bounds checks during pixel lookup.
        val tab = IntArray(MAX_BLOCK_SIZE)
        var i = 0
        while (i < nColors) {
            val r = data[pos++].toInt() and MASK_INT_LOWEST_BYTE
            val g = data[pos++].toInt() and MASK_INT_LOWEST_BYTE
            val b = data[pos++].toInt() and MASK_INT_LOWEST_BYTE
            tab[i++] = OPAQUE_ALPHA_MASK or (r shl SHIFT_16) or (g shl SHIFT_8) or b
        }
        return tab
    }

    private fun skipImageData() {
        // lzwMinCodeSize
        read()
        // data sub-blocks
        skip()
    }

    private fun skip() {
        var size: Int
        do {
            size = read()
            pos += minOf(size, maxOf(0, limit - pos))
        } while (size > 0)
    }

    private fun readBlock() {
        blockSize = read()
        if (blockSize > 0) {
            val data = rawData
            if (data == null || limit - pos < blockSize) {
                if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                    CoreLogger.d(
                        TAG,
                        "Error Reading Block blockSize: $blockSize, remaining: ${limit - pos}",
                    )
                }
                header!!.status = STATUS_FORMAT_ERROR
            } else {
                data.copyInto(
                    destination = block,
                    destinationOffset = 0,
                    startIndex = pos,
                    endIndex = pos + blockSize,
                )
                pos += blockSize
            }
        }
    }

    private fun read(): Int {
        val data = rawData
        if (data == null || pos >= limit) {
            header!!.status = STATUS_FORMAT_ERROR
            return 0
        }
        return data[pos++].toInt() and MASK_INT_LOWEST_BYTE
    }

    /**
     * Reads the next 16-bit little-endian value as an unsigned integer (`0..65535`) per the GIF89a
     * specification.
     */
    private fun readShort(): Int {
        val data = rawData
        if (data == null || limit - pos < SHORT_BYTE_SIZE) {
            header!!.status = STATUS_FORMAT_ERROR
            return 0
        }
        val b0 = data[pos++].toInt() and MASK_INT_LOWEST_BYTE
        val b1 = data[pos++].toInt() and MASK_INT_LOWEST_BYTE
        return b0 or (b1 shl SHIFT_8)
    }

    private fun err(): Boolean = header!!.status != STATUS_OK

    private fun isValidImageDimensions(width: Int, height: Int): Boolean =
        width > 0 && height > 0 && width.toLong() * height.toLong() <= MAX_GIF_PIXEL_COUNT

    public companion object {
        private const val TAG = "GifHeaderParser"

        private const val MASK_INT_LOWEST_BYTE = 0x000000FF

        /** Identifies the beginning of an Image Descriptor. */
        private const val IMAGE_SEPARATOR = 0x2C

        /** Identifies the beginning of an extension block. */
        private const val EXTENSION_INTRODUCER = 0x21

        /** Single-byte trailer indicating the end of the GIF Data Stream. */
        private const val TRAILER = 0x3B

        private const val LABEL_GRAPHIC_CONTROL_EXTENSION = 0xF9
        private const val LABEL_APPLICATION_EXTENSION = 0xFF
        private const val LABEL_COMMENT_EXTENSION = 0xFE
        private const val LABEL_PLAIN_TEXT_EXTENSION = 0x01

        private const val GCE_MASK_DISPOSAL_METHOD = 0b00011100
        private const val GCE_DISPOSAL_METHOD_SHIFT = 2
        private const val GCE_MASK_TRANSPARENT_COLOR_FLAG = 0b00000001

        private const val DESCRIPTOR_MASK_LCT_FLAG = 0b10000000
        private const val DESCRIPTOR_MASK_INTERLACE_FLAG = 0b01000000
        private const val DESCRIPTOR_MASK_LCT_SIZE = 0b00000111

        private const val LSD_MASK_GCT_FLAG = 0b10000000
        private const val LSD_MASK_GCT_SIZE = 0b00000111

        /** Minimum frame delay in hundredths of a second (`2` -> 20 ms). */
        internal const val MIN_FRAME_DELAY: Int = 2

        /** Default frame delay in hundredths of a second (`10` -> 100 ms) used below minimum. */
        internal const val DEFAULT_FRAME_DELAY: Int = 10

        internal const val MAX_GIF_PIXEL_COUNT: Long = 16L * 1024L * 1024L

        private const val MAX_BLOCK_SIZE = 256
        private const val ANIMATED_CHECK_MAX_FRAMES = 2
        private const val GIF_HEADER_ID_LENGTH = 6
        private const val GIF_MAGIC_PREFIX = "GIF"
        private const val NETSCAPE_APP_ID = "NETSCAPE2.0"
        private const val NETSCAPE_APP_ID_LENGTH = 11
        private const val NETSCAPE_SUB_BLOCK_SIZE = 3
        private const val DELAY_MULTIPLIER_MS = 10
        private const val RGB_BYTES_PER_COLOR = 3
        private const val OPAQUE_ALPHA_MASK = 0xFF000000.toInt()
        private const val SHORT_BYTE_SIZE = 2
        private const val SHIFT_8 = 8
        private const val SHIFT_16 = 16
    }
}
