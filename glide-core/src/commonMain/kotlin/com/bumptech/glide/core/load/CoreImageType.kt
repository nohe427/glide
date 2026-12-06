package com.bumptech.glide.core.load

/**
 * The format of the image data, including whether the image may contain transparent pixels.
 *
 * Matches the enum entries and semantics of `com.bumptech.glide.load.ImageHeaderParser.ImageType`.
 */
public enum class CoreImageType(
    /** Whether images of this type may contain an alpha channel or transparent pixels. */
    public val hasAlpha: Boolean
) {
    /** GIF image. */
    GIF(true),

    /** JPEG image. */
    JPEG(false),

    /** Camera RAW image. */
    RAW(false),

    /** PNG image with alpha. */
    PNG_A(true),

    /** PNG image without alpha. */
    PNG(false),

    /** WebP image with alpha. */
    WEBP_A(true),

    /** WebP image without alpha. */
    WEBP(false),

    /** Animated WebP image. */
    ANIMATED_WEBP(true),

    /** AVIF image (may contain alpha). */
    AVIF(true),

    /** Animated AVIF image (may contain alpha). */
    ANIMATED_AVIF(true),

    /** HEIF image (may contain alpha). */
    HEIF(true),

    /** Animated HEIF image (may contain alpha). */
    ANIMATED_HEIF(true),

    /** Unrecognized image format. */
    UNKNOWN(false);

    /**
     * Returns `true` if this image type is any WebP variant ([WEBP], [WEBP_A], [ANIMATED_WEBP]).
     */
    public val isWebp: Boolean
        get() = this == WEBP || this == WEBP_A || this == ANIMATED_WEBP
}
