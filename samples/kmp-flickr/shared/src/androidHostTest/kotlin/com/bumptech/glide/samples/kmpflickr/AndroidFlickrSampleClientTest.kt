package com.bumptech.glide.samples.kmpflickr

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.samples.kmpflickr.api.FlickrApi
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Android Robolectric implementation of [FlickrSampleClientTestBase] validating
 * [FlickrSampleClient], [AndroidFlickrPlatformContext], and CIO engine creation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidFlickrSampleClientTest : FlickrSampleClientTestBase() {
    override fun createPlatformContext(): FlickrPlatformContext {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cacheId = cacheCounter.incrementAndGet()
        return AndroidFlickrPlatformContext(
            context = context,
            diskCacheDirectoryName = "kmp_flickr_client_android_test_$cacheId",
        )
    }

    @Test
    fun androidPlatformContextRetainsApplicationContextAndCustomCacheDirectory() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val platformContext =
            AndroidFlickrPlatformContext(
                context = appContext,
                diskCacheDirectoryName = "custom_flickr_cache",
            )
        assertSame(appContext, platformContext.context)
        assertEquals("custom_flickr_cache", platformContext.diskCacheDirectoryName)

        val engine = createPlatformHttpClientEngine()
        assertNotNull(engine)
        engine.close()
    }

    @Test
    fun modeIsolationSeparatesAndroidDiskCacheDirectories() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val baseContext = AndroidFlickrPlatformContext(context = appContext)
        val offlineContext =
            assertIs<AndroidFlickrPlatformContext>(
                baseContext.isolatedForMode(isOfflineMode = true)
            )
        val liveContext =
            assertIs<AndroidFlickrPlatformContext>(
                baseContext.isolatedForMode(isOfflineMode = false)
            )
        assertNotEquals(offlineContext.diskCacheDirectoryName, liveContext.diskCacheDirectoryName)
        assertEquals(
            offlineContext.diskCacheDirectoryName,
            assertIs<AndroidFlickrPlatformContext>(offlineContext.isolatedForMode(true))
                .diskCacheDirectoryName,
        )
    }

    @Test
    fun flickrApiReadsSystemPropertyOnResetAndClearsOverride() {
        try {
            System.setProperty("flickr.api.key", "  android-prop-key  ")
            FlickrApi.resetApiKeyForTest()
            assertEquals("android-prop-key", FlickrApi.getApiKey())
        } finally {
            System.clearProperty("flickr.api.key")
            FlickrApi.resetApiKeyForTest()
        }
    }

    private companion object {
        private val cacheCounter = AtomicInteger(0)
    }
}
