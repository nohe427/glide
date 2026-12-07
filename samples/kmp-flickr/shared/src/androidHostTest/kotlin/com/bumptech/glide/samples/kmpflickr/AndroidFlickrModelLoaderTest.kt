package com.bumptech.glide.samples.kmpflickr

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.samples.kmpflickr.api.FlickrPipelineIntegrationTestBase
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertIs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Android Robolectric implementation of [FlickrPipelineIntegrationTestBase] validating decoded
 * [AndroidPlatformImage.BitmapImage] dimensions and tier marker pixels for `s` vs `b` fixtures.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidFlickrModelLoaderTest : FlickrPipelineIntegrationTestBase() {
    override fun createPlatformContext(): FlickrPlatformContext {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cacheId = cacheCounter.incrementAndGet()
        return AndroidFlickrPlatformContext(
            context = context,
            diskCacheDirectoryName = "kmp_flickr_loader_android_test_$cacheId",
        )
    }

    override fun assertDecodedImage(
        image: PlatformImage,
        expectedWidth: Int,
        expectedHeight: Int,
        expectedMarkerArgb: Int,
    ) {
        val bitmapImage = assertIs<AndroidPlatformImage.BitmapImage>(image)
        assertEquals(expectedWidth, bitmapImage.width)
        assertEquals(expectedHeight, bitmapImage.height)
        assertEquals(expectedMarkerArgb, bitmapImage.bitmap.getPixel(0, 0))
    }

    private companion object {
        private val cacheCounter = AtomicInteger(0)
    }
}
