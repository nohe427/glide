@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.compose

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.test.GlideComposeTestScope
import com.bumptech.glide.compose.test.TestPlatformImageFactory
import com.bumptech.glide.compose.test.assertDisplaysImageSize
import com.bumptech.glide.compose.test.assertSuccessRequestState
import com.bumptech.glide.compose.test.onNodeWithDefaultContentDescription
import com.bumptech.glide.compose.test.runGlideComposeTest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope

abstract class GlideImageContentScaleTransformTest {
    @Test
    fun defaultContentScaleMappings_applyExpectedDownsampleStrategies() = runGlideComposeTest {
        val sampleImage = TestPlatformImageFactory.createSolid(SRC_W, SRC_H, COLOR_BLUE)
        val cases = defaultMappingCases()
        for (item in cases) {
            fakeRequestManager.succeed("default-${item.label}", sampleImage, CoreDataSource.LOCAL)
        }

        var activeIndex by mutableStateOf(0)
        setContentWithDescription { description ->
            val current = cases[activeIndex]
            key(activeIndex) {
                GlideImage(
                    model = "default-${current.label}",
                    contentDescription = description,
                    modifier = Modifier.size(VIEW_W_DP.dp, VIEW_H_DP.dp),
                    contentScale = current.contentScale,
                )
            }
        }

        for (i in cases.indices) {
            activeIndex = i
            advanceUntilRequestIdle()
            assertDefaultScaleCase(cases[i])
        }
    }

    @Test
    fun requestBuilderTransformAndOptions_overrideDefaultContentScaleMappings() =
        runGlideComposeTest {
            val sampleImage = TestPlatformImageFactory.createSolid(SRC_W, SRC_H, COLOR_GREEN)
            val customTransform = ResizeMarkerTransformation(TRANSFORMED_W, TRANSFORMED_H)
            val overrideCases = overrideMappingCases(customTransform)
            for (item in overrideCases) {
                fakeRequestManager.succeed(item.model, sampleImage, CoreDataSource.LOCAL)
            }

            var activeIndex by mutableStateOf(0)
            setContentWithDescription { description ->
                val current = overrideCases[activeIndex]
                key(activeIndex) {
                    GlideImage(
                        model = current.model,
                        contentDescription = description,
                        modifier = Modifier.size(VIEW_W_DP.dp, VIEW_H_DP.dp),
                        contentScale = current.contentScale,
                        requestBuilderTransform = current.transform,
                    )
                }
            }

            for (i in overrideCases.indices) {
                activeIndex = i
                advanceUntilRequestIdle()
                assertOverrideScaleCase(overrideCases[i])
            }

            val customRecord = fakeRequestManager.requestsFor("custom-transform-override").single()
            assertEquals(customTransform, customRecord.config.transformations[PlatformImage::class])
        }

    private fun GlideComposeTestScope.assertDefaultScaleCase(expected: ContentScaleExpectation) {
        onNodeWithDefaultContentDescription()
            .assertSuccessRequestState()
            .assertDisplaysImageSize(SRC_W, SRC_H)
        val recorded = fakeRequestManager.requestsFor("default-${expected.label}").single()
        if (expected.expectedStrategy == null) {
            assertEquals(
                CoreOptions(),
                recorded.config.options,
                "Expected no default downsample strategy for ${expected.label}",
            )
            assertTrue(
                recorded.config.transformations.isEmpty(),
                "Expected no default transformations for ${expected.label}",
            )
        } else {
            assertNotEquals(
                CoreOptions(),
                recorded.config.options,
                "Expected explicit downsample option for ${expected.label}",
            )
            assertEquals(
                expected.expectedStrategy,
                recorded.config.options.get(CoreDownsampleStrategy.OPTION),
                "Unexpected downsample strategy for ${expected.label}",
            )
        }
    }

    private fun GlideComposeTestScope.assertOverrideScaleCase(expected: OverrideCase) {
        onNodeWithDefaultContentDescription()
            .assertSuccessRequestState()
            .assertDisplaysImageSize(expected.expectedW, expected.expectedH)
        val recorded = fakeRequestManager.requestsFor(expected.model).single()
        assertEquals(
            expected.expectedStrategy,
            recorded.config.options.get(CoreDownsampleStrategy.OPTION),
            "Unexpected override strategy for ${expected.model}",
        )
    }

    private fun defaultMappingCases(): List<ContentScaleExpectation> =
        listOf(
            ContentScaleExpectation(
                "Crop",
                ContentScale.Crop,
                CoreDownsampleStrategy.CENTER_OUTSIDE,
            ),
            ContentScaleExpectation("Fit", ContentScale.Fit, CoreDownsampleStrategy.CENTER_INSIDE),
            ContentScaleExpectation(
                "Inside",
                ContentScale.Inside,
                CoreDownsampleStrategy.CENTER_INSIDE,
            ),
            ContentScaleExpectation("None", ContentScale.None, null),
            ContentScaleExpectation("FillBounds", ContentScale.FillBounds, null),
            ContentScaleExpectation("FillWidth", ContentScale.FillWidth, null),
            ContentScaleExpectation("FillHeight", ContentScale.FillHeight, null),
        )

    private fun overrideMappingCases(
        customTransform: ResizeMarkerTransformation
    ): List<OverrideCase> =
        listOf(
            OverrideCase(
                model = "fit-to-crop",
                contentScale = ContentScale.Fit,
                expectedStrategy = CoreDownsampleStrategy.CENTER_OUTSIDE,
                expectedW = SRC_W,
                expectedH = SRC_H,
                transform = { it.centerCrop() },
            ),
            OverrideCase(
                model = "inside-to-crop",
                contentScale = ContentScale.Inside,
                expectedStrategy = CoreDownsampleStrategy.CENTER_OUTSIDE,
                expectedW = SRC_W,
                expectedH = SRC_H,
                transform = { it.centerCrop() },
            ),
            OverrideCase(
                model = "crop-to-inside",
                contentScale = ContentScale.Crop,
                expectedStrategy = CoreDownsampleStrategy.CENTER_INSIDE,
                expectedW = SRC_W,
                expectedH = SRC_H,
                transform = { it.centerInside() },
            ),
            OverrideCase(
                model = "crop-to-fit-center",
                contentScale = ContentScale.Crop,
                expectedStrategy = CoreDownsampleStrategy.FIT_CENTER,
                expectedW = SRC_W,
                expectedH = SRC_H,
                transform = { it.fitCenter() },
            ),
            OverrideCase(
                model = "crop-to-dont-transform",
                contentScale = ContentScale.Crop,
                expectedStrategy = CoreDownsampleStrategy.NONE,
                expectedW = SRC_W,
                expectedH = SRC_H,
                transform = { it.dontTransform() },
            ),
            OverrideCase(
                model = "custom-transform-override",
                contentScale = ContentScale.Fit,
                expectedStrategy = CoreDownsampleStrategy.CENTER_INSIDE,
                expectedW = TRANSFORMED_W,
                expectedH = TRANSFORMED_H,
                transform = { it.transform(PlatformImage::class, customTransform) },
            ),
        )

    @Test
    fun nonPixelPainter_acrossAllEightContentScales_doesNotThrowAndDisplaysCleanly() =
        runGlideComposeTest {
            val cases = allContentScaleCases()
            for (i in cases.indices) {
                fakeRequestManager.succeed(
                    "non-pixel-$i",
                    NonPixelPlatformImage(SRC_W, SRC_H),
                    CoreDataSource.LOCAL,
                )
            }

            var activeIndex by mutableStateOf(0)
            setContentWithDescription { description ->
                val (label, scale) = cases[activeIndex]
                key(label) {
                    GlideImage(
                        model = "non-pixel-$activeIndex",
                        contentDescription = description,
                        modifier = Modifier.size(CUSTOM_BOX_W_DP.dp, CUSTOM_BOX_H_DP.dp),
                        contentScale = scale,
                    )
                }
            }

            for (i in cases.indices) {
                activeIndex = i
                advanceUntilRequestIdle()
                onNodeWithDefaultContentDescription()
                    .assertSuccessRequestState()
                    .assertDisplaysImageSize(SRC_W, SRC_H)
            }
        }

    @Test
    fun animatedPainter_acrossAllEightContentScales_playsAndPausesWithLifecycle() =
        runGlideComposeTest {
            val cases = allContentScaleCases()
            val sampleImage = TestPlatformImageFactory.createSolid(SRC_W, SRC_H, COLOR_RED)
            for (i in cases.indices) {
                fakeRequestManager.succeed("animated-$i", sampleImage, CoreDataSource.LOCAL)
            }

            val transitionFactory = TrackingAnimatableTransitionFactory()
            var activeIndex by mutableStateOf(0)
            setContentWithDescription { description ->
                val (label, scale) = cases[activeIndex]
                key(label) {
                    GlideImage(
                        model = "animated-$activeIndex",
                        contentDescription = description,
                        modifier = Modifier.size(CUSTOM_BOX_W_DP.dp, CUSTOM_BOX_H_DP.dp),
                        contentScale = scale,
                        transition = transitionFactory,
                    )
                }
            }

            for (i in cases.indices) {
                startLifecycle()
                activeIndex = i
                advanceUntilRequestIdle()
                val (_, _) = cases[i]
                onNodeWithDefaultContentDescription()
                    .assertSuccessRequestState()
                    .assertDisplaysImageSize(SRC_W, SRC_H)

                val animPainter = assertNotNull(transitionFactory.lastPainter)
                assertTrue(animPainter.isAnimationRunning)

                stopLifecycle()
                advanceUntilRequestIdle()
                assertFalse(animPainter.isAnimationRunning)

                startLifecycle()
                advanceUntilRequestIdle()
                assertTrue(animPainter.isAnimationRunning)
            }
        }

    private fun allContentScaleCases(): List<Pair<String, ContentScale>> {
        val customScale =
            object : ContentScale {
                override fun computeScaleFactor(srcSize: Size, dstSize: Size) =
                    ContentScale.Fit.computeScaleFactor(srcSize, dstSize)
            }
        return listOf(
            "Crop" to ContentScale.Crop,
            "FillBounds" to ContentScale.FillBounds,
            "FillHeight" to ContentScale.FillHeight,
            "FillWidth" to ContentScale.FillWidth,
            "Fit" to ContentScale.Fit,
            "Inside" to ContentScale.Inside,
            "None" to ContentScale.None,
            "Custom" to customScale,
        )
    }

    private data class ContentScaleExpectation(
        val label: String,
        val contentScale: ContentScale,
        val expectedStrategy: CoreDownsampleStrategy?,
    )

    private data class OverrideCase(
        val model: String,
        val contentScale: ContentScale,
        val expectedStrategy: CoreDownsampleStrategy,
        val expectedW: Int,
        val expectedH: Int,
        val transform: GlideRequestBuilderTransform,
    )

    private data class NonPixelPlatformImage(
        override val width: Int,
        override val height: Int,
        override val byteSize: Int = NON_PIXEL_BYTE_SIZE,
    ) : PlatformImage

    private class ResizeMarkerTransformation(private val targetW: Int, private val targetH: Int) :
        CoreTransformation<PlatformImage> {
        override fun transform(
            resource: CoreResource<PlatformImage>,
            outWidth: Int,
            outHeight: Int,
        ): CoreResource<PlatformImage> {
            val transformed = TestPlatformImageFactory.createSolid(targetW, targetH, COLOR_GREEN)
            return object : CoreResource<PlatformImage> {
                override val resourceClass: KClass<PlatformImage> = PlatformImage::class
                override val size: Int = transformed.byteSize

                override fun get(): PlatformImage = transformed

                override fun recycle() = Unit
            }
        }

        override fun updateDiskCacheKey(digest: KeyDigest) {
            digest.update("$TRANSFORM_ID:${targetW}x$targetH".encodeToByteArray())
        }

        override fun equals(other: Any?): Boolean =
            other is ResizeMarkerTransformation &&
                targetW == other.targetW &&
                targetH == other.targetH

        override fun hashCode(): Int = HASH_MULT * targetW + targetH
    }

    private class TrackingAnimatableTransitionFactory : Transition.Factory {
        var lastPainter: TrackingAnimatablePainter? = null

        override fun build(): Transition =
            object : Transition {
                override fun createPainter(
                    placeholder: Painter?,
                    target: Painter,
                    dataSource: CoreDataSource,
                    scope: CoroutineScope,
                ): Painter = TrackingAnimatablePainter(target).also { lastPainter = it }
            }
    }

    private class TrackingAnimatablePainter(private val delegate: Painter) :
        Painter(), RememberObserver, GlideAnimatablePainter {
        override var isAnimationRunning: Boolean = false
            private set

        override val intrinsicSize: Size
            get() = delegate.intrinsicSize

        override fun DrawScope.onDraw() {
            with(delegate) { draw(size) }
        }

        override fun onRemembered() {
            (delegate as? RememberObserver)?.onRemembered()
            startAnimation()
        }

        override fun onForgotten() {
            stopAnimation()
            (delegate as? RememberObserver)?.onForgotten()
        }

        override fun onAbandoned() {
            stopAnimation()
            (delegate as? RememberObserver)?.onAbandoned()
        }

        override fun startAnimation() {
            isAnimationRunning = true
        }

        override fun stopAnimation() {
            isAnimationRunning = false
        }
    }

    private companion object {
        private const val VIEW_W_DP = 25
        private const val VIEW_H_DP = 30
        private const val CUSTOM_BOX_W_DP = 200
        private const val CUSTOM_BOX_H_DP = 100
        private const val SRC_W = 48
        private const val SRC_H = 36
        private const val TRANSFORMED_W = 72
        private const val TRANSFORMED_H = 54
        private const val NON_PIXEL_BYTE_SIZE = 64
        private const val HASH_MULT = 31
        private const val COLOR_RED = 0xFFFF0000.toInt()
        private const val COLOR_GREEN = 0xFF00FF00.toInt()
        private const val COLOR_BLUE = 0xFF0000FF.toInt()
        private const val TRANSFORM_ID = "content-scale-resize-marker"
    }
}
