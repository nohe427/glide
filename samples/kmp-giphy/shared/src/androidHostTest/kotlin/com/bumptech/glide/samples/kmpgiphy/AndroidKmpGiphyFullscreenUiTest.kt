package com.bumptech.glide.samples.kmpgiphy

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.samples.kmpgiphy.data.AndroidGiphyPlatformContext
import com.bumptech.glide.samples.kmpgiphy.data.GiphyPlatformContext
import java.util.concurrent.atomic.AtomicInteger
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Executes [KmpGiphyFullscreenUiTest] under Android Robolectric. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidKmpGiphyFullscreenUiTest : KmpGiphyFullscreenUiTest() {
    override fun createPlatformContext(): GiphyPlatformContext {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cacheId = cacheCounter.incrementAndGet()
        return AndroidGiphyPlatformContext(
            context = context,
            diskCacheDirectoryName = "kmp_giphy_android_fullscreen_test_$cacheId",
        )
    }

    private companion object {
        private val cacheCounter = AtomicInteger(0)
    }
}
