package com.bumptech.glide.samples.kmpflickr.android

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.samples.kmpflickr.api.FlickrApi
import com.bumptech.glide.samples.kmpflickr.api.FlickrFixtures
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidAppSecurityAndConfigTest {
    @BeforeTest
    fun setUp() {
        System.clearProperty("flickr.api.key")
        FlickrApi.resetApiKeyForTest()
    }

    @AfterTest
    fun tearDown() {
        System.clearProperty("flickr.api.key")
        FlickrApi.resetApiKeyForTest()
    }

    @Config(sdk = [23, 34])
    @Test
    fun manifestDisallowsCleartextTrafficAndDropsNetworkSecurityConfig() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val flags = context.applicationInfo.flags
        assertEquals(0, flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC)
        assertEquals(
            0,
            context.resources.getIdentifier("network_security_config", "xml", context.packageName),
        )
        assertTrue(FlickrApi.getRecentUrl().startsWith("https://"))
        assertTrue(FlickrApi.getSearchUrl("airplane").startsWith("https://"))
        assertTrue(FlickrFixtures.PRIMARY_PHOTO.thumbnailUrl.startsWith("https://"))
        assertTrue(FlickrFixtures.PRIMARY_PHOTO.fullUrl.startsWith("https://"))
    }

    @Test
    fun buildConfigExternalizesApiKeyWithoutHardcodedSecretAndPreservesExplicitOverride() {
        assertNotNull(BuildConfig.FLICKR_API_KEY)
        assertEquals(FlickrApi.getApiKey(), BuildConfig.FLICKR_API_KEY)

        FlickrApi.setApiKey("explicit-test-key")
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            assertEquals("explicit-test-key", FlickrApi.getApiKey())
        } finally {
            controller.destroy()
        }
    }
}
