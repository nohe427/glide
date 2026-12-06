package com.bumptech.glide.core

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.engine.cache.CoreMemoryCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AndroidMemoryPressureBridgeTest {
    @Suppress("DEPRECATION")
    @Test
    fun mapTrimMemoryLevelMapsAndroidLevelsToMemoryPressure() {
        val complete =
            AndroidMemoryPressureBridge.mapTrimMemoryLevel(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        assertEquals(MemoryPressure.BACKGROUND, complete)

        val moderate =
            AndroidMemoryPressureBridge.mapTrimMemoryLevel(ComponentCallbacks2.TRIM_MEMORY_MODERATE)
        assertEquals(MemoryPressure.BACKGROUND, moderate)

        val background =
            AndroidMemoryPressureBridge.mapTrimMemoryLevel(
                ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
            )
        assertEquals(MemoryPressure.BACKGROUND, background)

        val uiHidden =
            AndroidMemoryPressureBridge.mapTrimMemoryLevel(
                ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
            )
        assertEquals(MemoryPressure.UI_HIDDEN, uiHidden)

        val runningCritical =
            AndroidMemoryPressureBridge.mapTrimMemoryLevel(
                ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
            )
        assertEquals(MemoryPressure.RUNNING_CRITICAL, runningCritical)

        val runningLow =
            AndroidMemoryPressureBridge.mapTrimMemoryLevel(
                ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
            )
        assertNull(runningLow)

        val runningModerate =
            AndroidMemoryPressureBridge.mapTrimMemoryLevel(
                ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE
            )
        assertNull(runningModerate)
    }

    @Suppress("DEPRECATION")
    @Test
    fun bridgeEnforcesStrict687ClearAndTrimOrderBeforePoolsAndArrayPool() {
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
        try {
            val bridge = AndroidMemoryPressureBridge(glideCore)

            bridge.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
            bridge.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            bridge.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
            bridge.onLowMemory()
            bridge.onConfigurationChanged(Configuration())

            assertEquals(
                listOf(
                    "memoryCache.trimMemory:BACKGROUND",
                    "pool.trimMemory:BACKGROUND",
                    "memoryCache.trimMemory:UI_HIDDEN",
                    "pool.trimMemory:UI_HIDDEN",
                    "memoryCache.trimMemory:RUNNING_CRITICAL",
                    "pool.trimMemory:RUNNING_CRITICAL",
                    "memoryCache.clearMemory",
                    "pool.clearMemory",
                ),
                events,
            )
            assertEquals(0, arrayPool.currentSize)
        } finally {
            glideCore.shutdown()
        }
    }

    @Test
    fun registerAndUnregisterAreIdempotentAndReceiveContextCallbacks() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val received = ArrayList<MemoryPressure>()
        var lowMemoryCount = 0
        val bridge =
            AndroidMemoryPressureBridge(
                onTrimMemoryPressure = { received.add(it) },
                onLowMemoryCallback = { lowMemoryCount++ },
            )

        assertFalse(bridge.isRegistered)
        bridge.register(context)
        assertTrue(bridge.isRegistered)
        // Second register must be idempotent (callback fires once, not twice).
        bridge.register(context)

        val application = context as Application
        application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        application.onLowMemory()

        assertEquals(listOf(MemoryPressure.BACKGROUND), received)
        assertEquals(1, lowMemoryCount)

        bridge.unregister(context)
        assertFalse(bridge.isRegistered)
        bridge.unregister(context)

        application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals(listOf(MemoryPressure.BACKGROUND), received)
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
    }
}
