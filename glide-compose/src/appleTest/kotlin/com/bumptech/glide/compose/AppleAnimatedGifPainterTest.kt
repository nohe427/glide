@file:OptIn(ExperimentalCoroutinesApi::class)
@file:Suppress("MagicNumber")

package com.bumptech.glide.compose

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.FilterQuality
import com.bumptech.glide.core.ApplePlatformImage
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.withAppleDefaults
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath

class AppleAnimatedGifPainterTest {
    @Test
    fun appleGifPlatformImageConvertsToManagedAnimatedPainterAndSupportsDisableAnimation() =
        runTest {
            val cacheDir =
                "${FileSystem.SYSTEM_TEMPORARY_DIRECTORY}/glide_apple_anim_${cacheDirSuffix()}"
                    .toPath()
            val core = GlideCore.Builder().withAppleDefaults(cacheDirectory = cacheDir).build()
            try {
                val gifBytes = createRedBlueTwoFrameGifBytes()
                val animatedResult =
                    core.execute(
                        ImageRequest(model = gifBytes, transcodeClass = PlatformImage::class)
                    )
                val animatedSuccess = assertIs<GlideResult.Success<PlatformImage>>(animatedResult)
                try {
                    val appleImage = assertIs<ApplePlatformImage>(animatedSuccess.value)
                    assertTrue(appleImage.isAnimated)
                    val painter =
                        assertIs<ManagedAnimatedImagePainter>(
                            appleImage.toPainter(FilterQuality.Low)
                        )
                    assertEquals(Size(2f, 2f), painter.intrinsicSize)
                    painter.onRemembered()
                    assertTrue(painter.isAnimationRunning)
                    painter.stopAnimation()
                    assertFalse(painter.isAnimationRunning)
                    painter.onForgotten()
                    assertTrue(painter.isDisposed)
                } finally {
                    animatedSuccess.release()
                }

                val staticConfig =
                    RequestConfig.builder()
                        .option(CoreGifDecoder.DISABLE_ANIMATION_OPTION, true)
                        .build()
                val staticResult =
                    core.execute(
                        ImageRequest(
                            model = gifBytes,
                            transcodeClass = PlatformImage::class,
                            config = staticConfig,
                        )
                    )
                val staticSuccess = assertIs<GlideResult.Success<PlatformImage>>(staticResult)
                try {
                    assertFalse(staticSuccess.value.isAnimated)
                    assertIs<AppleBitmapPainter>(staticSuccess.value.toPainter())
                } finally {
                    staticSuccess.release()
                }
            } finally {
                core.clearDiskCache()
                core.shutdown()
                FileSystem.SYSTEM.deleteRecursively(cacheDir)
            }
        }

    private fun cacheDirSuffix(): String = kotlin.random.Random.nextLong().toString().trimStart('-')
}
