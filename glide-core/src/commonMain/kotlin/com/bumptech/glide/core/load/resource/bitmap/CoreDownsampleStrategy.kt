package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.load.CoreOption
import kotlin.math.ceil

/** Indicates whether to prefer downsampling or scaling for lower memory usage or higher quality. */
public enum class CoreSampleSizeRounding {
    /**
     * Prefer to round the sample size up so that the image is downsampled to smaller than the
     * requested size to use less memory.
     */
    MEMORY,

    /**
     * Prefer to round the sample size down so that the image is downsampled to larger than the
     * requested size to maintain quality at the expense of extra memory usage.
     */
    QUALITY,
}

/**
 * Indicates the algorithm to use when downsampling images.
 *
 * Matches the scaling math, power-of-two sample size rounding, and disk-sensitive [OPTION] key
 * string of `com.bumptech.glide.load.resource.bitmap.DownsampleStrategy`.
 */
public abstract class CoreDownsampleStrategy {
    /**
     * Returns a float in `(0, +infinity)` indicating a scale factor to apply to the source width
     * and height when displayed in the requested width and height.
     *
     * @param sourceWidth The width in pixels of the image to be downsampled.
     * @param sourceHeight The height in pixels of the image to be downsampled.
     * @param requestedWidth The width in pixels of the target the image will be displayed in.
     * @param requestedHeight The height in pixels of the target the image will be displayed in.
     */
    public abstract fun getScaleFactor(
        sourceWidth: Int,
        sourceHeight: Int,
        requestedWidth: Int,
        requestedHeight: Int,
    ): Float

    /**
     * Returns a [CoreSampleSizeRounding] to resolve rounding errors and conflicts between scaling
     * for the width and the height of the image.
     *
     * @param sourceWidth The width in pixels of the image to be downsampled.
     * @param sourceHeight The height in pixels of the image to be downsampled.
     * @param requestedWidth The width in pixels of the target the image will be displayed in.
     * @param requestedHeight The height in pixels of the target the image will be displayed in.
     */
    public abstract fun getSampleSizeRounding(
        sourceWidth: Int,
        sourceHeight: Int,
        requestedWidth: Int,
        requestedHeight: Int,
    ): CoreSampleSizeRounding

    private class FitCenter : CoreDownsampleStrategy() {
        override fun getScaleFactor(
            sourceWidth: Int,
            sourceHeight: Int,
            requestedWidth: Int,
            requestedHeight: Int,
        ): Float {
            val widthPercentage = requestedWidth / sourceWidth.toFloat()
            val heightPercentage = requestedHeight / sourceHeight.toFloat()
            return minOf(widthPercentage, heightPercentage)
        }

        override fun getSampleSizeRounding(
            sourceWidth: Int,
            sourceHeight: Int,
            requestedWidth: Int,
            requestedHeight: Int,
        ): CoreSampleSizeRounding = CoreSampleSizeRounding.QUALITY
    }

    private class CenterOutside : CoreDownsampleStrategy() {
        override fun getScaleFactor(
            sourceWidth: Int,
            sourceHeight: Int,
            requestedWidth: Int,
            requestedHeight: Int,
        ): Float {
            val widthPercentage = requestedWidth / sourceWidth.toFloat()
            val heightPercentage = requestedHeight / sourceHeight.toFloat()
            return maxOf(widthPercentage, heightPercentage)
        }

        override fun getSampleSizeRounding(
            sourceWidth: Int,
            sourceHeight: Int,
            requestedWidth: Int,
            requestedHeight: Int,
        ): CoreSampleSizeRounding = CoreSampleSizeRounding.QUALITY
    }

    private class AtLeast : CoreDownsampleStrategy() {
        override fun getScaleFactor(
            sourceWidth: Int,
            sourceHeight: Int,
            requestedWidth: Int,
            requestedHeight: Int,
        ): Float {
            val minIntegerFactor =
                minOf(sourceHeight / requestedHeight, sourceWidth / requestedWidth)
            return if (minIntegerFactor == 0) 1f else 1f / minIntegerFactor.takeHighestOneBit()
        }

        override fun getSampleSizeRounding(
            sourceWidth: Int,
            sourceHeight: Int,
            requestedWidth: Int,
            requestedHeight: Int,
        ): CoreSampleSizeRounding = CoreSampleSizeRounding.QUALITY
    }

    private class AtMost : CoreDownsampleStrategy() {
        override fun getScaleFactor(
            sourceWidth: Int,
            sourceHeight: Int,
            requestedWidth: Int,
            requestedHeight: Int,
        ): Float {
            val maxIntegerFactor =
                ceil(
                        maxOf(
                                sourceHeight / requestedHeight.toFloat(),
                                sourceWidth / requestedWidth.toFloat(),
                            )
                            .toDouble()
                    )
                    .toInt()
            val lesserOrEqualSampleSize = maxOf(1, maxIntegerFactor.takeHighestOneBit())
            val greaterOrEqualSampleSize =
                lesserOrEqualSampleSize shl
                    (if (lesserOrEqualSampleSize < maxIntegerFactor) 1 else 0)
            return 1f / greaterOrEqualSampleSize
        }

        override fun getSampleSizeRounding(
            sourceWidth: Int,
            sourceHeight: Int,
            requestedWidth: Int,
            requestedHeight: Int,
        ): CoreSampleSizeRounding = CoreSampleSizeRounding.MEMORY
    }

    private class None : CoreDownsampleStrategy() {
        override fun getScaleFactor(
            sourceWidth: Int,
            sourceHeight: Int,
            requestedWidth: Int,
            requestedHeight: Int,
        ): Float = 1f

        override fun getSampleSizeRounding(
            sourceWidth: Int,
            sourceHeight: Int,
            requestedWidth: Int,
            requestedHeight: Int,
        ): CoreSampleSizeRounding = CoreSampleSizeRounding.QUALITY
    }

    private class CenterInside : CoreDownsampleStrategy() {
        override fun getScaleFactor(
            sourceWidth: Int,
            sourceHeight: Int,
            requestedWidth: Int,
            requestedHeight: Int,
        ): Float =
            minOf(
                1f,
                FIT_CENTER.getScaleFactor(
                    sourceWidth,
                    sourceHeight,
                    requestedWidth,
                    requestedHeight,
                ),
            )

        override fun getSampleSizeRounding(
            sourceWidth: Int,
            sourceHeight: Int,
            requestedWidth: Int,
            requestedHeight: Int,
        ): CoreSampleSizeRounding =
            if (getScaleFactor(sourceWidth, sourceHeight, requestedWidth, requestedHeight) == 1f) {
                CoreSampleSizeRounding.QUALITY
            } else {
                FIT_CENTER.getSampleSizeRounding(
                    sourceWidth,
                    sourceHeight,
                    requestedWidth,
                    requestedHeight,
                )
            }
    }

    public companion object {
        /**
         * Downsamples so the image's smallest dimension is between the given dimensions and 2x the
         * given dimensions, with no size restrictions on the image's largest dimension.
         *
         * Does not upscale if the requested dimensions are larger than the original dimensions.
         */
        public val AT_LEAST: CoreDownsampleStrategy = AtLeast()

        /**
         * Downsamples so the image's largest dimension is between 1/2 the given dimensions and the
         * given dimensions, with no size restrictions on the image's smallest dimension.
         *
         * Does not upscale if the requested dimensions are larger than the original dimensions.
         */
        public val AT_MOST: CoreDownsampleStrategy = AtMost()

        /**
         * Scales, maintaining the original aspect ratio, so that one of the image's dimensions is
         * exactly equal to the requested size and the other dimension is less than or equal to the
         * requested size.
         */
        public val FIT_CENTER: CoreDownsampleStrategy = FitCenter()

        /** Identical to [FIT_CENTER], but never upscales. */
        public val CENTER_INSIDE: CoreDownsampleStrategy = CenterInside()

        /**
         * Scales, maintaining the original aspect ratio, so that one of the image's dimensions is
         * exactly equal to the requested size and the other dimension is greater than or equal to
         * the requested size.
         */
        public val CENTER_OUTSIDE: CoreDownsampleStrategy = CenterOutside()

        /** Performs no downsampling or scaling. */
        public val NONE: CoreDownsampleStrategy = None()

        /** Default downsampling strategy ([CENTER_OUTSIDE]). */
        public val DEFAULT: CoreDownsampleStrategy = CENTER_OUTSIDE

        /**
         * Exact option key retained verbatim to avoid breaking cache keys for images loaded with
         * existing versions of Glide.
         */
        public const val OPTION_KEY: String =
            "com.bumptech.glide.load.resource.bitmap.Downsampler.DownsampleStrategy"

        /**
         * Indicates the [CoreDownsampleStrategy] option used to calculate the sample size for
         * downsampling an image given original and target dimensions.
         */
        public val OPTION: CoreOption<CoreDownsampleStrategy> =
            CoreOption.memory(OPTION_KEY, DEFAULT)
    }
}
