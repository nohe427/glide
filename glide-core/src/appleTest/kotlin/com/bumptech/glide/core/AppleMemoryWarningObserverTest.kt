package com.bumptech.glide.core

import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.engine.cache.CoreMemoryCache
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import platform.Foundation.NSNotificationCenter

class AppleMemoryWarningObserverTest {
    @Test
    fun notificationsTriggerClearAndTrimInStrict687OrderAndStopAfterUnregister() {
        val events = ArrayList<String>()
        val recordingMemoryCache = RecordingMemoryCache(events)
        val arrayPool = CoreLruArrayPool(ARRAY_POOL_MAX_BYTES)
        arrayPool.put(ByteArray(SAMPLE_ARRAY_BYTES))
        val poolCleaner =
            object : CoreMemoryPoolCleaner {
                override fun clearMemory() {
                    events.add("pool.clearMemory")
                }

                override fun trimMemory(pressure: MemoryPressure) {
                    events.add("pool.trimMemory:$pressure")
                }
            }

        val glideCore =
            GlideCore.Builder()
                .memoryCache(recordingMemoryCache)
                .arrayPool(arrayPool)
                .registerPoolCleaner(poolCleaner)
                .build()

        val center = NSNotificationCenter()
        val warningName = "com.bumptech.glide.test.MemoryWarning"
        val backgroundName = "com.bumptech.glide.test.EnterBackground"
        val observer =
            AppleMemoryWarningObserver(
                glideCore = glideCore,
                notificationCenter = center,
                memoryWarningNotificationName = warningName,
                enterBackgroundNotificationName = backgroundName,
            )

        try {
            assertFalse(observer.isRegistered)
            observer.register()
            assertTrue(observer.isRegistered)
            // Idempotent re-register must not duplicate notifications.
            observer.register()

            center.postNotificationName(backgroundName, `object` = null)
            center.postNotificationName(warningName, `object` = null)

            assertEquals(
                listOf(
                    "memoryCache.trimMemory:UI_HIDDEN",
                    "pool.trimMemory:UI_HIDDEN",
                    "memoryCache.clearMemory",
                    "pool.clearMemory",
                ),
                events,
            )
            assertEquals(0, arrayPool.currentSize)

            observer.unregister()
            assertFalse(observer.isRegistered)
            // Idempotent unregister must be a safe no-op.
            observer.unregister()

            center.postNotificationName(warningName, `object` = null)
            center.postNotificationName(backgroundName, `object` = null)
            assertEquals(EXPECTED_EVENT_COUNT, events.size)
        } finally {
            observer.unregister()
            glideCore.shutdown()
        }
    }

    private class RecordingMemoryCache(private val events: MutableList<String>) : CoreMemoryCache {
        override val currentSize: Long = 0L
        override val maxSize: Long = CACHE_MAX_BYTES

        override fun setSizeMultiplier(multiplier: Float) {
            events.add("memoryCache.setSizeMultiplier:$multiplier")
        }

        override fun remove(key: CoreKey): CoreResource<*>? = null

        override fun put(key: CoreKey, resource: CoreResource<*>?): CoreResource<*>? = null

        override fun setResourceRemovedListener(
            listener: CoreMemoryCache.ResourceRemovedListener?
        ) {
            // No-op.
        }

        override fun clearMemory() {
            events.add("memoryCache.clearMemory")
        }

        override fun trimMemory(pressure: MemoryPressure) {
            events.add("memoryCache.trimMemory:$pressure")
        }
    }

    private companion object {
        private const val ARRAY_POOL_MAX_BYTES = 1024 * 1024
        private const val SAMPLE_ARRAY_BYTES = 256
        private const val CACHE_MAX_BYTES = 1024L
        private const val EXPECTED_EVENT_COUNT = 4
    }
}
