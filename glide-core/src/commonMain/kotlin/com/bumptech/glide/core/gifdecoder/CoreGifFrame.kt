package com.bumptech.glide.core.gifdecoder

/**
 * Model class housing parsed metadata for a single GIF frame.
 *
 * Matches `com.bumptech.glide.gifdecoder.GifFrame` per the GIF89a specification.
 */
public class CoreGifFrame {
    /** Left X offset of this frame within the logical screen. */
    public var ix: Int = 0

    /** Top Y offset of this frame within the logical screen. */
    public var iy: Int = 0

    /** Width of this frame in pixels. */
    public var iw: Int = 0

    /** Height of this frame in pixels. */
    public var ih: Int = 0

    /** Whether this frame's image data is stored in a four-pass interlaced layout. */
    public var interlace: Boolean = false

    /** Whether [transIndex] designates a transparent color index for this frame. */
    public var transparency: Boolean = false

    /**
     * Disposal method indicating how the canvas should be treated after displaying this frame
     * ([DISPOSAL_UNSPECIFIED], [DISPOSAL_NONE], [DISPOSAL_BACKGROUND], or [DISPOSAL_PREVIOUS]).
     */
    public var dispose: Int = DISPOSAL_UNSPECIFIED

    /** Color table index treated as transparent when [transparency] is `true`. */
    public var transIndex: Int = 0

    /** Display duration for this frame in milliseconds. */
    public var delay: Int = 0

    /** Byte offset in the raw GIF buffer where LZW image data for this frame begins. */
    public var bufferFrameStart: Int = 0

    /** Local color table (packed ARGB_8888 integers), or `null` if using the global color table. */
    public var lct: IntArray? = null

    public companion object {
        /** GIF Disposal Method 0: No disposal specified. */
        public const val DISPOSAL_UNSPECIFIED: Int = 0

        /** GIF Disposal Method 1: Do not dispose; leave canvas from previous frame in place. */
        public const val DISPOSAL_NONE: Int = 1

        /** GIF Disposal Method 2: Restore the area used by the graphic to the background color. */
        public const val DISPOSAL_BACKGROUND: Int = 2

        /** GIF Disposal Method 3: Restore the area overwritten by the graphic to previous frame. */
        public const val DISPOSAL_PREVIOUS: Int = 3
    }
}
