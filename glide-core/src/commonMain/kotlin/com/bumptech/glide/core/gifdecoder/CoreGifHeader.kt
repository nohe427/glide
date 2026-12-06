package com.bumptech.glide.core.gifdecoder

/**
 * Parsed GIF header containing frame count, logical screen dimensions, global color table, and
 * per-frame descriptors.
 *
 * Can be shared across multiple [CoreGifDecoder] instances.
 */
public class CoreGifHeader {
    /** Global color table (packed ARGB_8888 integers), or `null` if none is present. */
    public var gct: IntArray? = null

    /** Global status code of GIF header parsing (see [CoreGifDecoder.STATUS_OK], etc.). */
    public var status: Int = CoreGifDecoder.STATUS_OK

    /** Number of frames parsed from the GIF stream. */
    public var frameCount: Int = 0

    /** Frame currently being parsed by [CoreGifHeaderParser], if any. */
    public var currentFrame: CoreGifFrame? = null

    /** Ordered list of parsed frames. */
    public val frames: MutableList<CoreGifFrame> = mutableListOf()

    /** Logical screen width in pixels. */
    public var width: Int = 0

    /** Logical screen height in pixels. */
    public var height: Int = 0

    /** Whether a global color table is present. */
    public var gctFlag: Boolean = false

    /** Number of entries in the global color table (`2^(exponent + 1)`). */
    public var gctSize: Int = 0

    /** Background color index into the color table. */
    public var bgIndex: Int = 0

    /** Pixel aspect ratio byte from the logical screen descriptor. */
    public var pixelAspect: Int = 0

    /** Packed ARGB_8888 background color resolved from [gct] and [bgIndex]. */
    public var bgColor: Int = 0

    /**
     * Netscape application extension loop count, [NETSCAPE_LOOP_COUNT_FOREVER] (`0`), or
     * [NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST] (`-1`).
     */
    public var loopCount: Int = NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST

    /** Returns the number of frames parsed from the GIF stream (alias for [frameCount]). */
    public val numFrames: Int
        get() = frameCount

    public companion object {
        /** The Netscape loop count meaning loop forever. */
        public const val NETSCAPE_LOOP_COUNT_FOREVER: Int = 0

        /** Indicates that this header has no Netscape loop count extension. */
        public const val NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST: Int = -1
    }
}
