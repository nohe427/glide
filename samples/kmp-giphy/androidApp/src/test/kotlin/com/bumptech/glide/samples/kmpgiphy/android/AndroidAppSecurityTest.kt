package com.bumptech.glide.samples.kmpgiphy.android

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.samples.kmpgiphy.data.GiphyApi
import com.bumptech.glide.samples.kmpgiphy.data.GiphyGifBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34])
class AndroidAppSecurityTest {
    @Test
    fun manifestDisallowsCleartextTrafficAndDropsNetworkSecurityConfig() {
        assertTrue(Build.VERSION.SDK_INT in listOf(API_23, API_34))
        val context = ApplicationProvider.getApplicationContext<Context>()
        val flags = context.applicationInfo.flags
        assertEquals(0, flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC)
        assertEquals(
            0,
            context.resources.getIdentifier("network_security_config", "xml", context.packageName),
        )
        assertTrue(GiphyGifBytes.OFFLINE_HOST.startsWith("https://"))
        for (item in GiphyApi.defaultTrendingCatalog()) {
            assertTrue(item.images.original.url.startsWith("https://"))
            assertTrue(item.images.fixedWidth.url.startsWith("https://"))
            assertTrue(item.images.fixedHeight.url.startsWith("https://"))
        }
    }

    private companion object {
        private const val API_23 = 23
        private const val API_34 = 34
    }
}
