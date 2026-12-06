package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.load.CoreOption
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

@Suppress("TooManyFunctions")
public class CoreDownsampleStrategyTest {
    @Test
    public fun atMost_withSourceSmallerInOneDimension_returnsScaleFactorForLargestDimension() {
        assertEquals(1f, CoreDownsampleStrategy.AT_MOST.getScaleFactor(100, 200, 200, 200))
        assertEquals(1f, CoreDownsampleStrategy.AT_MOST.getScaleFactor(200, 100, 200, 200))
        assertEquals(1 / 2f, CoreDownsampleStrategy.AT_MOST.getScaleFactor(270, 480, 724, 440))
        assertEquals(1 / 2f, CoreDownsampleStrategy.AT_MOST.getScaleFactor(400, 200, 200, 200))
        assertEquals(1 / 4f, CoreDownsampleStrategy.AT_MOST.getScaleFactor(800, 200, 200, 200))
    }

    @Test
    public fun atMost_withSourceExactlyEqualToRequested_returnsScaleFactorOfOne() {
        assertEquals(1f, CoreDownsampleStrategy.AT_MOST.getScaleFactor(100, 100, 100, 100))
        assertEquals(1f, CoreDownsampleStrategy.AT_MOST.getScaleFactor(1234, 452, 1234, 452))
        assertEquals(1f, CoreDownsampleStrategy.AT_MOST.getScaleFactor(341, 122, 341, 122))
    }

    @Test
    public fun atMost_withSourceLessThanTwiceRequestedSize_returnsScaleFactorOfTwo() {
        assertEquals(1 / 2f, CoreDownsampleStrategy.AT_MOST.getScaleFactor(150, 150, 100, 100))
        assertEquals(1 / 2f, CoreDownsampleStrategy.AT_MOST.getScaleFactor(101, 101, 100, 100))
        assertEquals(1 / 2f, CoreDownsampleStrategy.AT_MOST.getScaleFactor(199, 199, 100, 100))
    }

    @Test
    public fun atMost_withSourceGreaterThanRequestedSize_returnsPowerOfTwoScaleFactor() {
        assertEquals(1 / 2f, CoreDownsampleStrategy.AT_MOST.getScaleFactor(200, 200, 100, 100))
        assertEquals(1 / 4f, CoreDownsampleStrategy.AT_MOST.getScaleFactor(300, 300, 100, 100))
        assertEquals(1 / 4f, CoreDownsampleStrategy.AT_MOST.getScaleFactor(400, 400, 100, 100))
        assertEquals(1 / 16f, CoreDownsampleStrategy.AT_MOST.getScaleFactor(1000, 200, 100, 100))
        assertEquals(1 / 16f, CoreDownsampleStrategy.AT_MOST.getScaleFactor(1000, 1000, 100, 100))
    }

    @Test
    public fun atMost_withSourceGreaterInOneDimension_returnsScaleFactorOfLargestDimension() {
        assertEquals(1 / 2f, CoreDownsampleStrategy.AT_MOST.getScaleFactor(101, 200, 100, 100))
        assertEquals(1 / 2f, CoreDownsampleStrategy.AT_MOST.getScaleFactor(199, 200, 100, 100))
        assertEquals(1 / 4f, CoreDownsampleStrategy.AT_MOST.getScaleFactor(400, 200, 100, 100))
        assertEquals(1 / 16f, CoreDownsampleStrategy.AT_MOST.getScaleFactor(1000, 400, 100, 100))
    }

    @Test
    public fun atLeast_withSourceSmallerInOneDimension_returnsScaleFactorOfOne() {
        assertEquals(1f, CoreDownsampleStrategy.AT_LEAST.getScaleFactor(100, 200, 200, 200))
        assertEquals(1f, CoreDownsampleStrategy.AT_LEAST.getScaleFactor(200, 100, 200, 200))
        assertEquals(1f, CoreDownsampleStrategy.AT_LEAST.getScaleFactor(270, 480, 724, 440))
    }

    @Test
    public fun atLeast_withSourceExactlyEqualToRequested_returnsScaleFactorOfOne() {
        assertEquals(1f, CoreDownsampleStrategy.AT_LEAST.getScaleFactor(100, 100, 100, 100))
        assertEquals(1f, CoreDownsampleStrategy.AT_LEAST.getScaleFactor(1234, 452, 1234, 452))
        assertEquals(1f, CoreDownsampleStrategy.AT_LEAST.getScaleFactor(341, 122, 341, 122))
    }

    @Test
    public fun atLeast_withSourceLessThanTwiceRequestedSize_returnsScaleFactorOfOne() {
        assertEquals(1f, CoreDownsampleStrategy.AT_LEAST.getScaleFactor(150, 150, 100, 100))
        assertEquals(1f, CoreDownsampleStrategy.AT_LEAST.getScaleFactor(101, 101, 100, 100))
        assertEquals(1f, CoreDownsampleStrategy.AT_LEAST.getScaleFactor(199, 199, 100, 100))
    }

    @Test
    public fun atLeast_withSourceGreaterThanRequestedSize_returnsPowerOfTwoScaleFactor() {
        assertEquals(1 / 2f, CoreDownsampleStrategy.AT_LEAST.getScaleFactor(200, 200, 100, 100))
        assertEquals(1 / 2f, CoreDownsampleStrategy.AT_LEAST.getScaleFactor(300, 300, 100, 100))
        assertEquals(1 / 4f, CoreDownsampleStrategy.AT_LEAST.getScaleFactor(400, 400, 100, 100))
        assertEquals(1 / 2f, CoreDownsampleStrategy.AT_LEAST.getScaleFactor(1000, 200, 100, 100))
        assertEquals(1 / 8f, CoreDownsampleStrategy.AT_LEAST.getScaleFactor(1000, 1000, 100, 100))
    }

    @Test
    public fun atLeast_withSourceGreaterInOneDimension_returnsScaleFactorOfSmallestDimension() {
        assertEquals(1f, CoreDownsampleStrategy.AT_LEAST.getScaleFactor(101, 200, 100, 100))
        assertEquals(1f, CoreDownsampleStrategy.AT_LEAST.getScaleFactor(199, 200, 100, 100))
        assertEquals(1 / 2f, CoreDownsampleStrategy.AT_LEAST.getScaleFactor(400, 200, 100, 100))
        assertEquals(1 / 4f, CoreDownsampleStrategy.AT_LEAST.getScaleFactor(1000, 400, 100, 100))
    }

    @Test
    public fun fitCenter_scalesImageToFitWithinRequestedBounds() {
        assertEquals(
            300 / 200f,
            CoreDownsampleStrategy.FIT_CENTER.getScaleFactor(100, 200, 300, 300),
        )
        assertEquals(
            440 / 480f,
            CoreDownsampleStrategy.FIT_CENTER.getScaleFactor(270, 480, 724, 440),
        )
        assertEquals(1f, CoreDownsampleStrategy.FIT_CENTER.getScaleFactor(100, 100, 100, 100))
    }

    @Test
    public fun centerInside_matchesFitCenterWithoutUpscaling() {
        assertEquals(1f, CoreDownsampleStrategy.CENTER_INSIDE.getScaleFactor(100, 200, 300, 300))
        assertEquals(
            440 / 480f,
            CoreDownsampleStrategy.CENTER_INSIDE.getScaleFactor(270, 480, 724, 440),
        )
        assertEquals(1f, CoreDownsampleStrategy.CENTER_INSIDE.getScaleFactor(100, 100, 100, 100))
    }

    @Test
    public fun centerOutside_scalesImageToFitAroundRequestedBounds() {
        assertEquals(
            300 / 100f,
            CoreDownsampleStrategy.CENTER_OUTSIDE.getScaleFactor(100, 200, 300, 300),
        )
        assertEquals(
            724 / 270f,
            CoreDownsampleStrategy.CENTER_OUTSIDE.getScaleFactor(270, 480, 724, 440),
        )
        assertEquals(1f, CoreDownsampleStrategy.CENTER_OUTSIDE.getScaleFactor(100, 100, 100, 100))
    }

    @Test
    public fun none_alwaysReturnsOne() {
        assertEquals(1f, CoreDownsampleStrategy.NONE.getScaleFactor(100, 100, 100, 100))
        assertEquals(1f, CoreDownsampleStrategy.NONE.getScaleFactor(200, 200, 100, 100))
        assertEquals(1f, CoreDownsampleStrategy.NONE.getScaleFactor(100, 100, 200, 200))
    }

    @Test
    public fun roundingAndOptionKeyMatchGlideContract() {
        assertEquals(
            CoreSampleSizeRounding.MEMORY,
            CoreDownsampleStrategy.AT_MOST.getSampleSizeRounding(200, 200, 100, 100),
        )
        assertEquals(
            CoreSampleSizeRounding.QUALITY,
            CoreDownsampleStrategy.AT_LEAST.getSampleSizeRounding(200, 200, 100, 100),
        )
        assertEquals(
            CoreSampleSizeRounding.QUALITY,
            CoreDownsampleStrategy.FIT_CENTER.getSampleSizeRounding(200, 200, 100, 100),
        )
        assertEquals(
            CoreSampleSizeRounding.QUALITY,
            CoreDownsampleStrategy.CENTER_INSIDE.getSampleSizeRounding(200, 200, 100, 100),
        )
        assertEquals(
            CoreSampleSizeRounding.QUALITY,
            CoreDownsampleStrategy.CENTER_INSIDE.getSampleSizeRounding(100, 100, 200, 200),
        )
        assertEquals(
            CoreSampleSizeRounding.QUALITY,
            CoreDownsampleStrategy.CENTER_OUTSIDE.getSampleSizeRounding(200, 200, 100, 100),
        )
        assertEquals(
            CoreSampleSizeRounding.QUALITY,
            CoreDownsampleStrategy.NONE.getSampleSizeRounding(200, 200, 100, 100),
        )

        assertSame(CoreDownsampleStrategy.CENTER_OUTSIDE, CoreDownsampleStrategy.DEFAULT)
        assertEquals(
            "com.bumptech.glide.load.resource.bitmap.Downsampler.DownsampleStrategy",
            CoreDownsampleStrategy.OPTION_KEY,
        )
        assertEquals(
            CoreOption.memory<CoreDownsampleStrategy>(
                "com.bumptech.glide.load.resource.bitmap.Downsampler.DownsampleStrategy"
            ),
            CoreDownsampleStrategy.OPTION,
        )
        assertSame(CoreDownsampleStrategy.DEFAULT, CoreDownsampleStrategy.OPTION.defaultValue)
    }
}
