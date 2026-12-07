package com.bumptech.glide.samples.equivalence

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.Glide
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.samples.equivalence.EquivalencePixels.asAndroidBitmap
import com.bumptech.glide.samples.equivalence.EquivalencePixels.toPixelBuffer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Smoke test proving `:samples:kmp-equivalence-tests` loads both `:library` and `:glide-core`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EquivalenceHarnessSmokeTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @AfterTest
    fun tearDown() {
        EquivalenceGlide.tearDownLegacyGlide(context)
    }

    @Test
    fun bothLegacyLibraryAndKmpCoreDecodeIdenticalPngFixture() = runBlocking {
        val pngBytes = EquivalenceFixtures.createQuadrantPngBytes(FIXTURE_SIZE, FIXTURE_SIZE)
        EquivalenceGlide.initLegacyGlide(context)
        val outcome =
            EquivalenceGlide.awaitLegacyLoad(Glide.with(context).asBitmap().load(pngBytes))
        val legacyBitmap = requireNotNull(outcome.value) { "Legacy load failed: ${outcome.error}" }

        val httpClient = EquivalenceGlide.createKmpHttpClient(emptyMap())
        val core = EquivalenceGlide.createKmpGlideCore(context, httpClient)
        try {
            val result =
                core.execute(ImageRequest(model = pngBytes, transcodeClass = PlatformImage::class))
            val success = assertIs<GlideResult.Success<PlatformImage>>(result)
            success.use {
                val kmpBitmap = it.value.asAndroidBitmap()
                assertEquals(legacyBitmap.width, kmpBitmap.width)
                assertEquals(legacyBitmap.height, kmpBitmap.height)
                EquivalencePixels.assertBitmapParity(
                    expected = legacyBitmap.toPixelBuffer(),
                    actual = kmpBitmap.toPixelBuffer(),
                    label = "smoke quadrant PNG",
                )
            }
        } finally {
            core.clearDiskCache()
            core.shutdown()
        }
    }

    @Test
    fun sharedTestResourcesAreAccessibleOnClasspath() {
        val svgText = EquivalenceFixtures.loadResourceText("android_toy_h.svg")
        assertTrue(svgText.contains("<svg"))

        val gifBytes = EquivalenceFixtures.loadResourceBytes("large_giphy_logo.gif")
        assertTrue(gifBytes.size > GIF_HEADER_LEN)

        val disposalGifBytes =
            EquivalenceFixtures.loadResourceBytes("transparent_disposal_background.gif")
        assertTrue(disposalGifBytes.size > GIF_HEADER_LEN)
    }

    private companion object {
        private const val FIXTURE_SIZE = 16
        private const val GIF_HEADER_LEN = 6
    }
}
