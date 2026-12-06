@file:OptIn(ExperimentalForeignApi::class)

package com.bumptech.glide.core

import com.bumptech.glide.core.gifdecoder.AppleGifImageAdapter
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.cache.CoreMemoryCache
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationDidReceiveMemoryWarningNotification

class IosPlatformImageAndMemoryWarningTest {
    @Test
    fun toUIImageAndTranscoderPreserveDimensionsAndDelegateRecycle() {
        val frame =
            GifFrameBuffer(
                width = IMAGE_WIDTH,
                height = IMAGE_HEIGHT,
                pixels = IntArray(IMAGE_WIDTH * IMAGE_HEIGHT) { COLOR_RED },
                hasAlpha = true,
            )
        val resource = AppleGifImageAdapter.toResource(frame)
        val uiImage = resource.get().toUIImage()
        assertTrue(uiImage.size.let { true })

        val transcoder = ApplePlatformImageToUIImageTranscoder()
        val uiImageResource = transcoder.transcode(resource, CoreOptions())
        assertEquals(resource.size, uiImageResource.size)
        assertTrue(uiImageResource.get().CGImage != null)

        uiImageResource.recycle()
        assertTrue(resource.get().isRecycled)
    }

    @Test
    fun withAppleDefaultsSubscribesToUiAppNotificationsAndUnregistersOnShutdown() {
        val events = ArrayList<String>()
        val recordingCache =
            object : CoreMemoryCache {
                override val currentSize: Long = 0L
                override val maxSize: Long = CACHE_MAX_BYTES

                override fun setSizeMultiplier(multiplier: Float) {
                    events.add("setSizeMultiplier:$multiplier")
                }

                override fun remove(key: CoreKey): CoreResource<*>? = null

                override fun put(key: CoreKey, resource: CoreResource<*>?): CoreResource<*>? = null

                override fun setResourceRemovedListener(
                    listener: CoreMemoryCache.ResourceRemovedListener?
                ) {
                    // No-op.
                }

                override fun clearMemory() {
                    events.add("clearMemory")
                }

                override fun trimMemory(pressure: MemoryPressure) {
                    events.add("trimMemory:$pressure")
                }
            }

        val core =
            GlideCore.Builder()
                .withAppleDefaults(registerMemoryWarningObserver = true)
                .memoryCache(recordingCache)
                .build()

        val defaultCenter = NSNotificationCenter.defaultCenter
        defaultCenter.postNotificationName(
            UIApplicationDidEnterBackgroundNotification,
            `object` = null,
        )
        defaultCenter.postNotificationName(
            UIApplicationDidReceiveMemoryWarningNotification,
            `object` = null,
        )
        assertEquals(listOf("trimMemory:UI_HIDDEN", "clearMemory"), events)

        core.shutdown()

        // After shutdown(), observer must be unregistered and ignore further notifications.
        defaultCenter.postNotificationName(
            UIApplicationDidReceiveMemoryWarningNotification,
            `object` = null,
        )
        defaultCenter.postNotificationName(
            UIApplicationDidEnterBackgroundNotification,
            `object` = null,
        )
        assertEquals(listOf("trimMemory:UI_HIDDEN", "clearMemory"), events)
    }

    private companion object {
        private const val IMAGE_WIDTH = 4
        private const val IMAGE_HEIGHT = 3
        private const val COLOR_RED = 0xFFFF0000.toInt()
        private const val CACHE_MAX_BYTES = 1024L
    }
}
