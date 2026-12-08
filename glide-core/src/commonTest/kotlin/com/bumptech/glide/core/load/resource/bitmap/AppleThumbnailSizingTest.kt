package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.request.target.CoreTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

public class AppleThumbnailSizingTest {
    @Test
    public fun sizeOriginalAndInvalidDimensionsReturnNull() {
        assertNull(
            AppleThumbnailSizing.calculateMaxPixelSize(
                sourceWidth = SOURCE_WIDE,
                sourceHeight = SOURCE_TALL,
                requestedWidth = CoreTarget.SIZE_ORIGINAL,
                requestedHeight = CoreTarget.SIZE_ORIGINAL,
            )
        )
        assertNull(
            AppleThumbnailSizing.calculateMaxPixelSize(
                sourceWidth = 0,
                sourceHeight = SOURCE_TALL,
                requestedWidth = TARGET_200,
                requestedHeight = TARGET_200,
            )
        )
        assertNull(
            AppleThumbnailSizing.calculateMaxPixelSize(
                sourceWidth = SOURCE_WIDE,
                sourceHeight = -1,
                requestedWidth = TARGET_200,
                requestedHeight = TARGET_200,
            )
        )
    }

    @Test
    public fun computesBoundedMaxPixelSizeAcrossDownsampleStrategies() {
        assertMaxPixelSize(TARGET_200, TARGET_200, CoreDownsampleStrategy.FIT_CENTER, TARGET_200)
        assertMaxPixelSize(
            TARGET_200,
            TARGET_200,
            CoreDownsampleStrategy.CENTER_OUTSIDE,
            EXPECTED_400,
        )
        assertMaxPixelSize(TARGET_200, TARGET_200, CoreDownsampleStrategy.CENTER_INSIDE, TARGET_200)
        assertMaxPixelSize(TARGET_300, TARGET_300, CoreDownsampleStrategy.AT_MOST, EXPECTED_250)
        assertMaxPixelSize(TARGET_200, TARGET_200, CoreDownsampleStrategy.AT_LEAST, EXPECTED_500)
        assertMaxPixelSize(TARGET_200, TARGET_200, CoreDownsampleStrategy.NONE, null)
    }

    private fun assertMaxPixelSize(
        targetWidth: Int,
        targetHeight: Int,
        strategy: CoreDownsampleStrategy,
        expected: Int?,
    ) {
        assertEquals(
            expected,
            AppleThumbnailSizing.calculateMaxPixelSize(
                sourceWidth = SOURCE_WIDE,
                sourceHeight = SOURCE_TALL,
                requestedWidth = targetWidth,
                requestedHeight = targetHeight,
                strategy = strategy,
            ),
        )
    }

    @Test
    public fun neverUpscalesWhenRequestedExceedsSourceDimensions() {
        assertNull(
            AppleThumbnailSizing.calculateMaxPixelSize(
                sourceWidth = SOURCE_WIDE,
                sourceHeight = SOURCE_TALL,
                requestedWidth = TARGET_2000,
                requestedHeight = TARGET_2000,
                strategy = CoreDownsampleStrategy.FIT_CENTER,
            )
        )
        assertNull(
            AppleThumbnailSizing.calculateMaxPixelSize(
                sourceWidth = SOURCE_WIDE,
                sourceHeight = SOURCE_TALL,
                requestedWidth = TARGET_2000,
                requestedHeight = TARGET_2000,
                strategy = CoreDownsampleStrategy.CENTER_INSIDE,
            )
        )
    }

    @Test
    public fun swapsDimensionsForExifOrientationsFiveThroughEight() {
        for (orientation in 1..4) {
            assertFalse(AppleThumbnailSizing.isRotated90Or270(orientation))
        }
        for (orientation in 5..8) {
            assertTrue(AppleThumbnailSizing.isRotated90Or270(orientation))
        }

        // Raw 1000x500 with orientation 6 (90deg) has oriented dimensions 500x1000.
        // Requesting 100x500 with FIT_CENTER:
        // oriented scale = min(100/500, 500/1000) = min(0.2, 0.5) = 0.2 -> maxPixelSize = 200.
        val options =
            CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.FIT_CENTER)
        assertEquals(
            TARGET_200,
            AppleThumbnailSizing.calculateMaxPixelSize(
                sourceWidth = SOURCE_WIDE,
                sourceHeight = SOURCE_TALL,
                requestedWidth = TARGET_100,
                requestedHeight = EXPECTED_500,
                orientation = EXIF_ROTATE_90,
                options = options,
            ),
        )

        // Without rotation (orientation 1), raw 1000x500 into 100x500 has scale = 0.1 -> 100.
        assertEquals(
            TARGET_100,
            AppleThumbnailSizing.calculateMaxPixelSize(
                sourceWidth = SOURCE_WIDE,
                sourceHeight = SOURCE_TALL,
                requestedWidth = TARGET_100,
                requestedHeight = EXPECTED_500,
                orientation = EXIF_NORMAL,
                options = options,
            ),
        )
    }

    @Test
    public fun halfUpRoundingPreventsFloat32OvershootAndMatchesAndroidJvmParity() {
        // 100f / 149f * 149f == 100.0000076f in float32; must round to 100, not 101.
        for (strategy in
            listOf(CoreDownsampleStrategy.FIT_CENTER, CoreDownsampleStrategy.CENTER_INSIDE)) {
            assertEquals(
                TARGET_100,
                AppleThumbnailSizing.calculateMaxPixelSize(
                    sourceWidth = ODD_149,
                    sourceHeight = ODD_149,
                    requestedWidth = TARGET_100,
                    requestedHeight = TARGET_100,
                    strategy = strategy,
                ),
                "Square 149->100 overshoot under $strategy",
            )
            assertEquals(
                TARGET_100,
                AppleThumbnailSizing.calculateMaxPixelSize(
                    sourceWidth = ODD_149,
                    sourceHeight = TARGET_100,
                    requestedWidth = TARGET_100,
                    requestedHeight = TARGET_100,
                    strategy = strategy,
                ),
                "Landscape 149x100->100 overshoot under $strategy",
            )
            assertEquals(
                TARGET_100,
                AppleThumbnailSizing.calculateMaxPixelSize(
                    sourceWidth = TARGET_100,
                    sourceHeight = ODD_149,
                    requestedWidth = TARGET_200,
                    requestedHeight = TARGET_100,
                    strategy = strategy,
                ),
                "Portrait 100x149->200x100 overshoot under $strategy",
            )
            assertEquals(
                TARGET_200,
                AppleThumbnailSizing.calculateMaxPixelSize(
                    sourceWidth = ODD_298,
                    sourceHeight = ODD_149,
                    requestedWidth = TARGET_200,
                    requestedHeight = TARGET_100,
                    strategy = strategy,
                ),
                "Landscape 298x149->200x100 overshoot under $strategy",
            )
        }

        // 320x240 into 100x100 CENTER_OUTSIDE: 100f / 240f * 320f = 133.33334f -> 133 (not 134).
        assertEquals(
            CENTER_OUTSIDE_LANDSCAPE_W,
            AppleThumbnailSizing.calculateMaxPixelSize(
                sourceWidth = LANDSCAPE_320,
                sourceHeight = LANDSCAPE_240,
                requestedWidth = TARGET_100,
                requestedHeight = TARGET_100,
                strategy = CoreDownsampleStrategy.CENTER_OUTSIDE,
            ),
        )
    }

    private companion object {
        private const val SOURCE_WIDE = 1000
        private const val SOURCE_TALL = 500
        private const val ODD_149 = 149
        private const val ODD_298 = 298
        private const val LANDSCAPE_320 = 320
        private const val LANDSCAPE_240 = 240
        private const val CENTER_OUTSIDE_LANDSCAPE_W = 133
        private const val TARGET_100 = 100
        private const val TARGET_200 = 200
        private const val TARGET_300 = 300
        private const val TARGET_2000 = 2000
        private const val EXPECTED_250 = 250
        private const val EXPECTED_400 = 400
        private const val EXPECTED_500 = 500
        private const val EXIF_NORMAL = 1
        private const val EXIF_ROTATE_90 = 6
    }
}
