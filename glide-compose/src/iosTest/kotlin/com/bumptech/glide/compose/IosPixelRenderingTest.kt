@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.test.NormalizedSample
import com.bumptech.glide.compose.test.PixelColors
import com.bumptech.glide.compose.test.assertNormalizedSamples
import com.bumptech.glide.compose.test.captureNodeToImage
import com.bumptech.glide.compose.test.createQuadrantPlatformImage
import com.bumptech.glide.compose.test.runGlideComposeTest
import com.bumptech.glide.core.load.CoreDataSource
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * iOS Simulator pixel rendering runner extending [PixelRenderingParityTest] with explicit `@2x` and
 * `@3x` Retina [LocalDensity] pixel coordinate scaling assertions.
 */
class IosPixelRenderingTest : PixelRenderingParityTest() {
    @Test
    fun retina2xAnd3xDensityScalesCapturedPixelDimensionsAndNormalizedQuadrants() =
        runGlideComposeTest {
            val quadrantImage = createQuadrantPlatformImage(QUAD_SRC_W, QUAD_SRC_W)
            fakeRequestManager.succeed(MODEL_QUADRANT, quadrantImage, CoreDataSource.LOCAL)

            setContent {
                Column {
                    RetinaQuadrantBox(RETINA_2X, TAG_RETINA_2X)
                    RetinaQuadrantBox(RETINA_3X, TAG_RETINA_3X)
                }
            }

            advanceUntilRequestIdle()
            verifyRetinaCapture(
                tag = TAG_RETINA_2X,
                scaleFactor = RETINA_2X_INT,
                samples =
                    listOf(
                        NormalizedSample(FRAC_25, FRAC_25, PixelColors.RED, "@2x top-left"),
                        NormalizedSample(FRAC_75, FRAC_75, PixelColors.YELLOW, "@2x bottom-right"),
                    ),
            )
            verifyRetinaCapture(
                tag = TAG_RETINA_3X,
                scaleFactor = RETINA_3X_INT,
                samples =
                    listOf(
                        NormalizedSample(FRAC_75, FRAC_25, PixelColors.GREEN, "@3x top-right"),
                        NormalizedSample(FRAC_25, FRAC_75, PixelColors.BLUE, "@3x bottom-left"),
                    ),
            )
        }

    @Composable
    private fun RetinaQuadrantBox(densityScale: Float, tag: String) {
        CompositionLocalProvider(LocalDensity provides Density(densityScale)) {
            Box(modifier = Modifier.size(RETINA_BOX_DP.dp).background(Color.Magenta).testTag(tag)) {
                GlideImage(
                    model = MODEL_QUADRANT,
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.matchParentSize(),
                )
            }
        }
    }

    private fun com.bumptech.glide.compose.test.GlideComposeTestScope.verifyRetinaCapture(
        tag: String,
        scaleFactor: Int,
        samples: List<NormalizedSample>,
    ) {
        val img = onNodeWithTag(tag).captureNodeToImage()
        assertEquals(RETINA_BOX_DP * scaleFactor, img.width, "@${scaleFactor}x Retina width")
        assertEquals(RETINA_BOX_DP * scaleFactor, img.height, "@${scaleFactor}x Retina height")
        assertNormalizedSamples(img, samples, ALPHA_AA_TOLERANCE)
    }

    private companion object {
        private const val RETINA_2X = 2f
        private const val RETINA_3X = 3f
        private const val RETINA_2X_INT = 2
        private const val RETINA_3X_INT = 3
        private const val RETINA_BOX_DP = 20
        private const val TAG_RETINA_2X = "retina_2x"
        private const val TAG_RETINA_3X = "retina_3x"
    }
}
