package com.bumptech.glide.core.load

/**
 * Preferred pixel format for decoded images. Represents a preference rather than a strict
 * requirement when decoders or image formats cannot satisfy the requested configuration.
 */
public enum class CoreDecodeFormat {
    /** Prefer 32-bit ARGB_8888 decoding when possible. */
    PREFER_ARGB_8888,

    /** Prefer 16-bit RGB_565 decoding for opaque images without alpha. */
    PREFER_RGB_565;

    public companion object {
        /** The default value for [CoreDecodeFormat]. */
        public val DEFAULT: CoreDecodeFormat = PREFER_ARGB_8888
    }
}
