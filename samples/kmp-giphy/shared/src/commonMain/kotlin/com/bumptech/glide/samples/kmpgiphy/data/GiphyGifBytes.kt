package com.bumptech.glide.samples.kmpgiphy.data

import com.bumptech.glide.core.gifdecoder.CoreGifFrame
import com.bumptech.glide.core.gifdecoder.CoreGifHeader
import kotlin.math.ln
import kotlin.math.roundToInt
import okio.Buffer

/**
 * Pure-KMP deterministic GIF89a multi-frame builder and embedded fixture store for offline Giphy
 * catalog playback and error testing.
 */
object GiphyGifBytes {
    const val CONTENT_TYPE_GIF: String = "image/gif"
    const val OFFLINE_HOST: String = "https://offline.giphy.sample"
    const val BROKEN_GIF_ID: String = "broken-corrupt-gif"
    const val HTTP_ERROR_GIF_ID: String = "http-500-error-gif"

    private const val DEFAULT_FRAME_DELAY_HUNDREDTHS = 12
    private const val FRAME_COUNT_THREE = 3
    private const val FRAME_COUNT_FOUR = 4
    private const val DELAY_10 = 10
    private const val DELAY_11 = 11
    private const val DELAY_12 = 12
    private const val DELAY_14 = 14
    private const val LOOP_ONCE = 1
    private const val LOOP_TWICE = 2
    private const val VARIANT_ORIGINAL = "original"
    private const val VARIANT_FIXED_WIDTH = "fixed_width"
    private const val VARIANT_FIXED_HEIGHT = "fixed_height"
    private const val CORRUPT_DIM_BYTE: Byte = 0x10
    private const val CORRUPT_ZERO_BYTE: Byte = 0x00

    private val corruptPayloadBytes: ByteArray =
        byteArrayOf(
            'G'.code.toByte(),
            'I'.code.toByte(),
            'F'.code.toByte(),
            '8'.code.toByte(),
            '9'.code.toByte(),
            'a'.code.toByte(),
            CORRUPT_DIM_BYTE,
            CORRUPT_ZERO_BYTE,
            CORRUPT_DIM_BYTE,
            CORRUPT_ZERO_BYTE,
        )

    private val fixtureCatalogSpecs: List<FixtureSpec> =
        listOf(
            FixtureSpec(
                id = "neon-pulse",
                title = "Neon Pulse",
                tags = listOf("trending", "neon", "loop", "forever", "infinite", "disposal-none"),
                disposalMethod = CoreGifFrame.DISPOSAL_NONE,
                netscapeLoopCount = CoreGifHeader.NETSCAPE_LOOP_COUNT_FOREVER,
                frameCount = FRAME_COUNT_THREE,
                delayHundredths = DELAY_12,
                palette = PalettePresets.NEON,
                originalSize = Dimensions(width = 96, height = 72),
                fixedWidthSize = Dimensions(width = 64, height = 48),
                fixedHeightSize = Dimensions(width = 48, height = 64),
            ),
            FixtureSpec(
                id = "ocean-wave",
                title = "Ocean Wave",
                tags = listOf("trending", "ocean", "loop", "finite", "disposal-background"),
                disposalMethod = CoreGifFrame.DISPOSAL_BACKGROUND,
                netscapeLoopCount = LOOP_TWICE,
                frameCount = FRAME_COUNT_THREE,
                delayHundredths = DELAY_10,
                palette = PalettePresets.OCEAN,
                originalSize = Dimensions(width = 88, height = 66),
                fixedWidthSize = Dimensions(width = 72, height = 40),
                fixedHeightSize = Dimensions(width = 40, height = 72),
            ),
            FixtureSpec(
                id = "forest-spark",
                title = "Forest Spark",
                tags =
                    listOf("nature", "forest", "loop", "forever", "infinite", "disposal-previous"),
                disposalMethod = CoreGifFrame.DISPOSAL_PREVIOUS,
                netscapeLoopCount = CoreGifHeader.NETSCAPE_LOOP_COUNT_FOREVER,
                frameCount = FRAME_COUNT_THREE,
                delayHundredths = DELAY_14,
                palette = PalettePresets.FOREST,
                originalSize = Dimensions(width = 92, height = 68),
                fixedWidthSize = Dimensions(width = 68, height = 44),
                fixedHeightSize = Dimensions(width = 44, height = 68),
            ),
            FixtureSpec(
                id = "sunset-synth",
                title = "Sunset Synth",
                tags = listOf("retro", "synth", "loop", "finite", "disposal-none"),
                disposalMethod = CoreGifFrame.DISPOSAL_NONE,
                netscapeLoopCount = LOOP_TWICE,
                frameCount = FRAME_COUNT_FOUR,
                delayHundredths = DELAY_10,
                palette = PalettePresets.SUNSET,
                originalSize = Dimensions(width = 100, height = 76),
                fixedWidthSize = Dimensions(width = 80, height = 48),
                fixedHeightSize = Dimensions(width = 48, height = 80),
            ),
            FixtureSpec(
                id = "cyber-bounce",
                title = "Cyber Bounce",
                tags =
                    listOf(
                        "trending",
                        "cyber",
                        "loop",
                        "forever",
                        "infinite",
                        "disposal-background",
                    ),
                disposalMethod = CoreGifFrame.DISPOSAL_BACKGROUND,
                netscapeLoopCount = CoreGifHeader.NETSCAPE_LOOP_COUNT_FOREVER,
                frameCount = FRAME_COUNT_THREE,
                delayHundredths = DELAY_11,
                palette = PalettePresets.CYBER,
                originalSize = Dimensions(width = 84, height = 64),
                fixedWidthSize = Dimensions(width = 60, height = 36),
                fixedHeightSize = Dimensions(width = 36, height = 60),
            ),
            FixtureSpec(
                id = "amber-orbit",
                title = "Amber Orbit",
                tags = listOf("space", "amber", "loop", "finite", "disposal-previous"),
                disposalMethod = CoreGifFrame.DISPOSAL_PREVIOUS,
                netscapeLoopCount = LOOP_ONCE,
                frameCount = FRAME_COUNT_THREE,
                delayHundredths = DELAY_12,
                palette = PalettePresets.AMBER,
                originalSize = Dimensions(width = 90, height = 70),
                fixedWidthSize = Dimensions(width = 66, height = 42),
                fixedHeightSize = Dimensions(width = 42, height = 66),
            ),
        )

    private val payloadsByPath: Map<String, Pair<ByteArray, String>> by lazy {
        buildMap {
            for (spec in fixtureCatalogSpecs) {
                put(pathFor(spec.id, VARIANT_ORIGINAL), encodeSpec(spec, spec.originalSize))
                put(pathFor(spec.id, VARIANT_FIXED_WIDTH), encodeSpec(spec, spec.fixedWidthSize))
                put(pathFor(spec.id, VARIANT_FIXED_HEIGHT), encodeSpec(spec, spec.fixedHeightSize))
            }
            for (variant in listOf(VARIANT_ORIGINAL, VARIANT_FIXED_WIDTH, VARIANT_FIXED_HEIGHT)) {
                put(pathFor(BROKEN_GIF_ID, variant), corruptPayloadBytes to CONTENT_TYPE_GIF)
            }
        }
    }

    internal val catalogResults: List<GiphyResult> by lazy {
        val validItems =
            fixtureCatalogSpecs.map { spec ->
                GiphyResult(
                    id = spec.id,
                    title = spec.title,
                    tags = spec.tags,
                    images =
                        GiphyUrlSet(
                            original = imageFor(spec.id, VARIANT_ORIGINAL, spec.originalSize),
                            fixedWidth =
                                imageFor(spec.id, VARIANT_FIXED_WIDTH, spec.fixedWidthSize),
                            fixedHeight =
                                imageFor(spec.id, VARIANT_FIXED_HEIGHT, spec.fixedHeightSize),
                        ),
                    isBroken = false,
                )
            }
        val brokenItems =
            listOf(
                GiphyResult(
                    id = BROKEN_GIF_ID,
                    title = "Broken Corrupt GIF",
                    tags = listOf("broken", "corrupt", "error"),
                    images = brokenUrlSet(BROKEN_GIF_ID),
                    isBroken = true,
                ),
                GiphyResult(
                    id = HTTP_ERROR_GIF_ID,
                    title = "HTTP 500 Error GIF",
                    tags = listOf("broken", "http-error", "error"),
                    images = brokenUrlSet(HTTP_ERROR_GIF_ID),
                    isBroken = true,
                ),
            )
        validItems + brokenItems
    }

    /** Returns the deterministic corrupt/truncated GIF byte array for decoder failure tests. */
    val corruptGifBytes: ByteArray
        get() = corruptPayloadBytes.copyOf()

    /**
     * Resolves an offline request URL path (e.g. `/gifs/neon-pulse/fixed_width.gif`) into `(bytes,
     * "image/gif")`, or `null` for HTTP error or unknown paths.
     */
    fun payloadForUrlPath(path: String): Pair<ByteArray, String>? {
        val cleanPath = path.substringBefore('?').lowercase()
        val normalizedPath = if (cleanPath.startsWith("/")) cleanPath else "/$cleanPath"
        return payloadsByPath[normalizedPath]
    }

    /**
     * Encodes a deterministic valid multi-frame GIF89a payload using a 4-color global color table,
     * Netscape 2.0 loop count, explicit per-frame disposal mode, and distinct pixel regions across
     * frames.
     */
    @Suppress("LongParameterList")
    fun buildAnimatedGif(
        width: Int,
        height: Int,
        palette: IntArray,
        disposalMethod: Int,
        netscapeLoopCount: Int,
        frameCount: Int = FRAME_COUNT_THREE,
        frameDelayHundredths: Int = DEFAULT_FRAME_DELAY_HUNDREDTHS,
    ): ByteArray =
        Gif89aEncoder.encode(
            width = width,
            height = height,
            palette = palette,
            disposalMethod = disposalMethod,
            netscapeLoopCount = netscapeLoopCount,
            frameCount = frameCount,
            frameDelayHundredths = frameDelayHundredths,
        )

    private fun encodeSpec(spec: FixtureSpec, dims: Dimensions): Pair<ByteArray, String> {
        val bytes =
            buildAnimatedGif(
                width = dims.width,
                height = dims.height,
                palette = spec.palette,
                disposalMethod = spec.disposalMethod,
                netscapeLoopCount = spec.netscapeLoopCount,
                frameCount = spec.frameCount,
                frameDelayHundredths = spec.delayHundredths,
            )
        return bytes to CONTENT_TYPE_GIF
    }

    private fun pathFor(id: String, variant: String): String = "/gifs/$id/$variant.gif"

    private fun imageFor(id: String, variant: String, dims: Dimensions): GiphyImage =
        GiphyImage(
            url = "$OFFLINE_HOST${pathFor(id, variant)}",
            width = dims.width,
            height = dims.height,
        )

    private fun brokenUrlSet(id: String): GiphyUrlSet =
        GiphyUrlSet(
            original = imageFor(id, VARIANT_ORIGINAL, BrokenSizes.ORIGINAL),
            fixedWidth = imageFor(id, VARIANT_FIXED_WIDTH, BrokenSizes.FIXED_WIDTH),
            fixedHeight = imageFor(id, VARIANT_FIXED_HEIGHT, BrokenSizes.FIXED_HEIGHT),
        )

    private object BrokenSizes {
        private const val ORIGINAL_SIDE = 80
        private const val SMALL_SIDE = 48
        private const val LARGE_SIDE = 64

        val ORIGINAL = Dimensions(width = ORIGINAL_SIDE, height = ORIGINAL_SIDE)
        val FIXED_WIDTH = Dimensions(width = LARGE_SIDE, height = SMALL_SIDE)
        val FIXED_HEIGHT = Dimensions(width = SMALL_SIDE, height = LARGE_SIDE)
    }

    private object PalettePresets {
        private const val NEON_BG = 0xFF0F172A.toInt()
        private const val NEON_PRIMARY = 0xFF38BDF8.toInt()
        private const val NEON_SECONDARY = 0xFFF43F5E.toInt()
        private const val NEON_ACCENT = 0xFF22C55E.toInt()
        private const val OCEAN_BG = 0xFF082F49.toInt()
        private const val OCEAN_PRIMARY = 0xFF06B6D4.toInt()
        private const val OCEAN_SECONDARY = 0xFFF97316.toInt()
        private const val OCEAN_ACCENT = 0xFFFACC15.toInt()
        private const val FOREST_BG = 0xFF052E16.toInt()
        private const val FOREST_PRIMARY = 0xFF10B981.toInt()
        private const val FOREST_SECONDARY = 0xFFE11D48.toInt()
        private const val FOREST_ACCENT = 0xFFA855F7.toInt()
        private const val SUNSET_BG = 0xFF1E1B4B.toInt()
        private const val SUNSET_PRIMARY = 0xFFEC4899.toInt()
        private const val SUNSET_SECONDARY = 0xFFF59E0B.toInt()
        private const val SUNSET_ACCENT = 0xFF60A5FA.toInt()
        private const val CYBER_BG = 0xFF171717.toInt()
        private const val CYBER_PRIMARY = 0xFFD946EF.toInt()
        private const val CYBER_SECONDARY = 0xFF84CC16.toInt()
        private const val CYBER_ACCENT = 0xFF14B8A6.toInt()
        private const val AMBER_BG = 0xFF18181B.toInt()
        private const val AMBER_PRIMARY = 0xFFF59E0B.toInt()
        private const val AMBER_SECONDARY = 0xFF3B82F6.toInt()
        private const val AMBER_ACCENT = 0xFFF43F5E.toInt()

        val NEON = intArrayOf(NEON_BG, NEON_PRIMARY, NEON_SECONDARY, NEON_ACCENT)
        val OCEAN = intArrayOf(OCEAN_BG, OCEAN_PRIMARY, OCEAN_SECONDARY, OCEAN_ACCENT)
        val FOREST = intArrayOf(FOREST_BG, FOREST_PRIMARY, FOREST_SECONDARY, FOREST_ACCENT)
        val SUNSET = intArrayOf(SUNSET_BG, SUNSET_PRIMARY, SUNSET_SECONDARY, SUNSET_ACCENT)
        val CYBER = intArrayOf(CYBER_BG, CYBER_PRIMARY, CYBER_SECONDARY, CYBER_ACCENT)
        val AMBER = intArrayOf(AMBER_BG, AMBER_PRIMARY, AMBER_SECONDARY, AMBER_ACCENT)
    }

    private data class Dimensions(val width: Int, val height: Int)

    @Suppress("LongParameterList")
    private class FixtureSpec(
        val id: String,
        val title: String,
        val tags: List<String>,
        val disposalMethod: Int,
        val netscapeLoopCount: Int,
        val frameCount: Int,
        val delayHundredths: Int,
        val palette: IntArray,
        val originalSize: Dimensions,
        val fixedWidthSize: Dimensions,
        val fixedHeightSize: Dimensions,
    )
}

@Suppress("TooManyFunctions")
private object Gif89aEncoder {
    private const val GIF89A_HEADER = "GIF89a"
    private const val NETSCAPE_APP_ID = "NETSCAPE2.0"
    private const val COLOR_RESOLUTION_BITS = 1 shl 5
    private const val GCT_FLAG = 0x80
    private const val LCT_FLAG = 0x80
    private const val INTERLACE_FLAG = 0x40
    private const val SIZE_MASK = 0x07
    private const val BYTE_MASK = 0xFF
    private const val SHIFT_8 = 8
    private const val SHIFT_16 = 16
    private const val EXTENSION_INTRODUCER = 0x21
    private const val APPLICATION_EXTENSION_LABEL = 0xFF
    private const val NETSCAPE_BLOCK_SIZE = 0x0B
    private const val NETSCAPE_SUB_BLOCK_SIZE = 0x03
    private const val NETSCAPE_LOOP_SUB_BLOCK_ID = 0x01
    private const val GCE_LABEL = 0xF9
    private const val GCE_BLOCK_SIZE = 0x04
    private const val DISPOSAL_SHIFT = 2
    private const val IMAGE_SEPARATOR = 0x2C
    private const val BLOCK_TERMINATOR = 0x00
    private const val TRAILER = 0x3B
    private const val MAX_SUB_BLOCK_BYTES = 255
    private const val BITS_PER_BYTE = 8
    private const val MIN_CODE_SIZE_4_COLORS = 2
    private const val GCT_SIZE_EXPONENT_4_COLORS = 1
    private const val PALETTE_MIN_COLORS = 4
    private const val COLOR_INDEX_BG: Byte = 0
    private const val COLOR_INDEX_PRIMARY: Byte = 1
    private const val COLOR_INDEX_SECONDARY: Byte = 2
    private const val COLOR_INDEX_ACCENT: Byte = 3
    private const val MIN_DELAY_HUNDREDTHS = 2
    private const val FRAME_COUNT_THREE = 3
    private const val FRAME_COUNT_FOUR = 4
    private const val HALF_DIVISOR = 2
    private const val QUARTER_DIVISOR = 4
    private const val FRAME_INDEX_ZERO = 0
    private const val FRAME_INDEX_ONE = 1
    private const val FRAME_INDEX_TWO = 2

    private data class FrameSpec(
        val left: Int,
        val top: Int,
        val width: Int,
        val height: Int,
        val colorIndex: Byte,
        val disposalMethod: Int,
        val delayHundredths: Int,
    )

    @Suppress("LongParameterList")
    fun encode(
        width: Int,
        height: Int,
        palette: IntArray,
        disposalMethod: Int,
        netscapeLoopCount: Int,
        frameCount: Int,
        frameDelayHundredths: Int,
    ): ByteArray {
        require(width >= QUARTER_DIVISOR && height >= QUARTER_DIVISOR) {
            "GIF dimensions must be at least ${QUARTER_DIVISOR}x$QUARTER_DIVISOR"
        }
        require(palette.size >= PALETTE_MIN_COLORS) {
            "GIF palette must contain at least $PALETTE_MIN_COLORS ARGB colors"
        }
        require(frameCount >= 2) { "Animated GIF must have at least 2 frames" }

        val buffer = Buffer()
        writeHeaderAndLsd(buffer, width, height)
        writeRgbColorTable(buffer, palette.copyOf(PALETTE_MIN_COLORS))
        if (netscapeLoopCount >= 0) {
            writeNetscapeLoopExtension(buffer, netscapeLoopCount)
        }
        val delay = frameDelayHundredths.coerceAtLeast(MIN_DELAY_HUNDREDTHS)
        val specs = buildFrameSpecs(width, height, disposalMethod, frameCount, delay)
        for (frame in specs) {
            writeFrame(buffer, frame)
        }
        buffer.writeByte(TRAILER)
        return buffer.readByteArray()
    }

    private fun buildFrameSpecs(
        width: Int,
        height: Int,
        disposalMethod: Int,
        frameCount: Int,
        delayHundredths: Int,
    ): List<FrameSpec> =
        when (disposalMethod) {
            CoreGifFrame.DISPOSAL_BACKGROUND ->
                buildDisposalBackgroundFrames(width, height, frameCount, delayHundredths)
            CoreGifFrame.DISPOSAL_PREVIOUS ->
                buildDisposalPreviousFrames(width, height, frameCount, delayHundredths)
            else -> buildDisposalNoneFrames(width, height, frameCount, delayHundredths)
        }

    private fun buildDisposalNoneFrames(
        width: Int,
        height: Int,
        frameCount: Int,
        delayHundredths: Int,
    ): List<FrameSpec> {
        val halfW = (width / HALF_DIVISOR).coerceAtLeast(1)
        val halfH = (height / HALF_DIVISOR).coerceAtLeast(1)
        return List(frameCount) { idx ->
            when (idx % FRAME_COUNT_FOUR) {
                FRAME_INDEX_ZERO ->
                    FrameSpec(
                        left = 0,
                        top = 0,
                        width = width,
                        height = height,
                        colorIndex = COLOR_INDEX_PRIMARY,
                        disposalMethod = CoreGifFrame.DISPOSAL_NONE,
                        delayHundredths = delayHundredths,
                    )
                FRAME_INDEX_ONE ->
                    FrameSpec(
                        left = 0,
                        top = 0,
                        width = halfW,
                        height = height,
                        colorIndex = COLOR_INDEX_SECONDARY,
                        disposalMethod = CoreGifFrame.DISPOSAL_NONE,
                        delayHundredths = delayHundredths,
                    )
                FRAME_INDEX_TWO ->
                    FrameSpec(
                        left = halfW,
                        top = halfH,
                        width = (width - halfW).coerceAtLeast(1),
                        height = (height - halfH).coerceAtLeast(1),
                        colorIndex = COLOR_INDEX_ACCENT,
                        disposalMethod = CoreGifFrame.DISPOSAL_NONE,
                        delayHundredths = delayHundredths,
                    )
                else ->
                    FrameSpec(
                        left = halfW,
                        top = 0,
                        width = (width - halfW).coerceAtLeast(1),
                        height = halfH,
                        colorIndex = COLOR_INDEX_BG,
                        disposalMethod = CoreGifFrame.DISPOSAL_NONE,
                        delayHundredths = delayHundredths,
                    )
            }
        }
    }

    private fun buildDisposalBackgroundFrames(
        width: Int,
        height: Int,
        frameCount: Int,
        delayHundredths: Int,
    ): List<FrameSpec> {
        val halfW = (width / HALF_DIVISOR).coerceAtLeast(1)
        val halfH = (height / HALF_DIVISOR).coerceAtLeast(1)
        return List(frameCount) { idx ->
            val isLast = idx == frameCount - 1
            val disposal =
                if (isLast) CoreGifFrame.DISPOSAL_NONE else CoreGifFrame.DISPOSAL_BACKGROUND
            when (idx % FRAME_COUNT_THREE) {
                FRAME_INDEX_ZERO ->
                    FrameSpec(
                        left = 0,
                        top = 0,
                        width = width,
                        height = height,
                        colorIndex = COLOR_INDEX_PRIMARY,
                        disposalMethod = disposal,
                        delayHundredths = delayHundredths,
                    )
                FRAME_INDEX_ONE ->
                    FrameSpec(
                        left = 0,
                        top = 0,
                        width = halfW,
                        height = halfH,
                        colorIndex = COLOR_INDEX_SECONDARY,
                        disposalMethod = disposal,
                        delayHundredths = delayHundredths,
                    )
                else ->
                    FrameSpec(
                        left = halfW,
                        top = halfH,
                        width = (width - halfW).coerceAtLeast(1),
                        height = (height - halfH).coerceAtLeast(1),
                        colorIndex = COLOR_INDEX_ACCENT,
                        disposalMethod = disposal,
                        delayHundredths = delayHundredths,
                    )
            }
        }
    }

    private fun buildDisposalPreviousFrames(
        width: Int,
        height: Int,
        frameCount: Int,
        delayHundredths: Int,
    ): List<FrameSpec> {
        val quarterW = (width / QUARTER_DIVISOR).coerceAtLeast(1)
        val quarterH = (height / QUARTER_DIVISOR).coerceAtLeast(1)
        val halfW = (width / HALF_DIVISOR).coerceAtLeast(1)
        val halfH = (height / HALF_DIVISOR).coerceAtLeast(1)
        return List(frameCount) { idx ->
            when (idx % FRAME_COUNT_THREE) {
                FRAME_INDEX_ZERO ->
                    FrameSpec(
                        left = 0,
                        top = 0,
                        width = width,
                        height = height,
                        colorIndex = COLOR_INDEX_PRIMARY,
                        disposalMethod = CoreGifFrame.DISPOSAL_NONE,
                        delayHundredths = delayHundredths,
                    )
                FRAME_INDEX_ONE ->
                    FrameSpec(
                        left = quarterW,
                        top = quarterH,
                        width = halfW,
                        height = halfH,
                        colorIndex = COLOR_INDEX_SECONDARY,
                        disposalMethod = CoreGifFrame.DISPOSAL_PREVIOUS,
                        delayHundredths = delayHundredths,
                    )
                else ->
                    FrameSpec(
                        left = 0,
                        top = 0,
                        width = quarterW,
                        height = quarterH,
                        colorIndex = COLOR_INDEX_ACCENT,
                        disposalMethod = CoreGifFrame.DISPOSAL_NONE,
                        delayHundredths = delayHundredths,
                    )
            }
        }
    }

    private fun writeHeaderAndLsd(out: Buffer, width: Int, height: Int) {
        out.writeUtf8(GIF89A_HEADER)
        out.writeShortLe(width)
        out.writeShortLe(height)
        val packed = GCT_FLAG or COLOR_RESOLUTION_BITS or (GCT_SIZE_EXPONENT_4_COLORS and SIZE_MASK)
        out.writeByte(packed)
        out.writeByte(COLOR_INDEX_BG.toInt())
        out.writeByte(0)
    }

    private fun writeRgbColorTable(out: Buffer, rgbColors: IntArray) {
        for (color in rgbColors) {
            out.writeByte((color shr SHIFT_16) and BYTE_MASK)
            out.writeByte((color shr SHIFT_8) and BYTE_MASK)
            out.writeByte(color and BYTE_MASK)
        }
    }

    private fun writeNetscapeLoopExtension(out: Buffer, loopCount: Int) {
        out.writeByte(EXTENSION_INTRODUCER)
        out.writeByte(APPLICATION_EXTENSION_LABEL)
        out.writeByte(NETSCAPE_BLOCK_SIZE)
        out.writeUtf8(NETSCAPE_APP_ID)
        out.writeByte(NETSCAPE_SUB_BLOCK_SIZE)
        out.writeByte(NETSCAPE_LOOP_SUB_BLOCK_ID)
        out.writeShortLe(loopCount)
        out.writeByte(BLOCK_TERMINATOR)
    }

    private fun writeFrame(out: Buffer, frame: FrameSpec) {
        writeGraphicsControlExtension(out, frame.delayHundredths, frame.disposalMethod)
        writeImageDescriptor(out, frame.left, frame.top, frame.width, frame.height)
        val pixels = ByteArray(frame.width * frame.height) { frame.colorIndex }
        writeLzwImageData(out, MIN_CODE_SIZE_4_COLORS, pixels)
    }

    private fun writeGraphicsControlExtension(
        out: Buffer,
        delayHundredths: Int,
        disposalMethod: Int,
    ) {
        out.writeByte(EXTENSION_INTRODUCER)
        out.writeByte(GCE_LABEL)
        out.writeByte(GCE_BLOCK_SIZE)
        val packed = (disposalMethod and SIZE_MASK) shl DISPOSAL_SHIFT
        out.writeByte(packed)
        out.writeShortLe(delayHundredths)
        out.writeByte(0)
        out.writeByte(BLOCK_TERMINATOR)
    }

    private fun writeImageDescriptor(
        out: Buffer,
        left: Int,
        top: Int,
        width: Int,
        height: Int,
        hasLct: Boolean = false,
        numColors: Int = 0,
        interlace: Boolean = false,
    ) {
        var packed = 0
        if (hasLct && numColors > 0) {
            val sizeExponent = (ln(numColors.toDouble()) / ln(2.0)).roundToInt() - 1
            packed = packed or LCT_FLAG or (sizeExponent and SIZE_MASK)
        }
        if (interlace) {
            packed = packed or INTERLACE_FLAG
        }
        out.writeByte(IMAGE_SEPARATOR)
        out.writeShortLe(left)
        out.writeShortLe(top)
        out.writeShortLe(width)
        out.writeShortLe(height)
        out.writeByte(packed)
    }

    private fun writeLzwImageData(out: Buffer, minCodeSize: Int, pixelIndices: ByteArray) {
        out.writeByte(minCodeSize)
        val encodedBytes = encodeLzwCodes(minCodeSize, pixelIndices)
        var offset = 0
        while (offset < encodedBytes.size) {
            val chunk = minOf(MAX_SUB_BLOCK_BYTES, encodedBytes.size - offset)
            out.writeByte(chunk)
            for (i in 0 until chunk) {
                out.writeByte(encodedBytes[offset + i].toInt() and BYTE_MASK)
            }
            offset += chunk
        }
        out.writeByte(BLOCK_TERMINATOR)
    }

    private fun encodeLzwCodes(minCodeSize: Int, pixelIndices: ByteArray): List<Byte> {
        val clearCode = 1 shl minCodeSize
        val eoiCode = clearCode + 1
        val codeSize = minCodeSize + 1
        val maxEntriesBeforeResize = (1 shl codeSize) - (clearCode + 2)
        val bitStream = ArrayList<Byte>()
        var bitBuffer = 0
        var bitCount = 0

        fun emitCode(code: Int) {
            bitBuffer = bitBuffer or (code shl bitCount)
            bitCount += codeSize
            while (bitCount >= BITS_PER_BYTE) {
                bitStream.add((bitBuffer and BYTE_MASK).toByte())
                bitBuffer = bitBuffer ushr BITS_PER_BYTE
                bitCount -= BITS_PER_BYTE
            }
        }

        emitCode(clearCode)
        var emittedSinceClear = 0
        for (pixel in pixelIndices) {
            emitCode(pixel.toInt() and BYTE_MASK)
            emittedSinceClear++
            if (emittedSinceClear >= maxEntriesBeforeResize) {
                emitCode(clearCode)
                emittedSinceClear = 0
            }
        }
        emitCode(eoiCode)
        if (bitCount > 0) {
            bitStream.add((bitBuffer and BYTE_MASK).toByte())
        }
        return bitStream
    }
}
