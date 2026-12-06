package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.request.target.CoreTarget
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Pure multiplatform sizing helper calculating `kCGImageSourceThumbnailMaxPixelSize` for Apple
 * ImageIO (`CGImageSourceCreateThumbnailAtIndex`) from source dimensions, EXIF orientation,
 * requested target dimensions, and [CoreDownsampleStrategy].
 */
public object AppleThumbnailSizing {
    private const val EXIF_ORIENTATION_TRANSPOSE = 5
    private const val EXIF_ORIENTATION_ROTATE_90 = 6
    private const val EXIF_ORIENTATION_TRANSVERSE = 7
    private const val EXIF_ORIENTATION_ROTATE_270 = 8

    /**
     * Returns `true` if EXIF [orientation] rotates the image by 90 or 270 degrees (orientations
     * 5..8), swapping its effective width and height.
     */
    public fun isRotated90Or270(orientation: Int): Boolean =
        orientation == EXIF_ORIENTATION_TRANSPOSE ||
            orientation == EXIF_ORIENTATION_ROTATE_90 ||
            orientation == EXIF_ORIENTATION_TRANSVERSE ||
            orientation == EXIF_ORIENTATION_ROTATE_270

    /**
     * Calculates the bounded `kCGImageSourceThumbnailMaxPixelSize` for decoding an image of
     * [sourceWidth] x [sourceHeight] with EXIF [orientation] into [requestedWidth] x
     * [requestedHeight] using [CoreDownsampleStrategy.OPTION] from [options].
     *
     * Returns `null` when decoding at full original resolution (for example when both requested
     * dimensions are [CoreTarget.SIZE_ORIGINAL] / non-positive, when the strategy is
     * [CoreDownsampleStrategy.NONE], or when the computed scale factor is `>= 1f`).
     */
    @Suppress("LongParameterList")
    public fun calculateMaxPixelSize(
        sourceWidth: Int,
        sourceHeight: Int,
        requestedWidth: Int,
        requestedHeight: Int,
        orientation: Int = 1,
        options: CoreOptions,
    ): Int? {
        val strategy = options.get(CoreDownsampleStrategy.OPTION) ?: CoreDownsampleStrategy.DEFAULT
        return calculateMaxPixelSize(
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            requestedWidth = requestedWidth,
            requestedHeight = requestedHeight,
            orientation = orientation,
            strategy = strategy,
        )
    }

    /**
     * Calculates the bounded `kCGImageSourceThumbnailMaxPixelSize` using an explicit [strategy].
     *
     * Returns `null` when no downsampling should occur (full original resolution).
     */
    @Suppress("LongParameterList", "ReturnCount")
    public fun calculateMaxPixelSize(
        sourceWidth: Int,
        sourceHeight: Int,
        requestedWidth: Int,
        requestedHeight: Int,
        orientation: Int = 1,
        strategy: CoreDownsampleStrategy = CoreDownsampleStrategy.DEFAULT,
    ): Int? {
        if (sourceWidth <= 0 || sourceHeight <= 0) {
            return null
        }
        val rotated = isRotated90Or270(orientation)
        val orientedWidth = if (rotated) sourceHeight else sourceWidth
        val orientedHeight = if (rotated) sourceWidth else sourceHeight

        val hasWidth = isValidRequestedDimension(requestedWidth)
        val hasHeight = isValidRequestedDimension(requestedHeight)
        if (!hasWidth && !hasHeight) {
            return null
        }

        val targetWidth = if (hasWidth) requestedWidth else orientedWidth
        val targetHeight = if (hasHeight) requestedHeight else orientedHeight
        val scaleFactor =
            strategy.getScaleFactor(orientedWidth, orientedHeight, targetWidth, targetHeight)
        if (scaleFactor <= 0f || scaleFactor >= 1f) {
            return null
        }

        val maxSourceDimension = maxOf(orientedWidth, orientedHeight)
        val rounding =
            strategy.getSampleSizeRounding(orientedWidth, orientedHeight, targetWidth, targetHeight)
        val bounded =
            roundScaledDimension(scaleFactor * maxSourceDimension, rounding)
                .coerceIn(1, maxSourceDimension)
        return bounded.takeIf { it < maxSourceDimension }
    }

    private fun isValidRequestedDimension(dimension: Int): Boolean =
        dimension != CoreTarget.SIZE_ORIGINAL && dimension > 0

    private fun roundScaledDimension(scaledMax: Float, rounding: CoreSampleSizeRounding): Int =
        when (rounding) {
            CoreSampleSizeRounding.MEMORY -> floor(scaledMax).toInt()
            CoreSampleSizeRounding.QUALITY -> ceil(scaledMax).toInt()
        }
}
