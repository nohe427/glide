package com.bumptech.glide.core.load

/** Preferred color space for decoding wide-gamut or standard-gamut images. */
public enum class CorePreferredColorSpace {
    /** Prefers decoding images using the sRGB color space. */
    SRGB,

    /** Prefers decoding images using the Display P3 wide-gamut color space. */
    DISPLAY_P3,
}
