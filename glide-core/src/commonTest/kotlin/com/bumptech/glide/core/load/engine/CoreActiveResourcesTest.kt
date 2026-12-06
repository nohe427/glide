package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

public class CoreActiveResourcesTest {
    private class SimpleResource(private val data: String) : CoreResource<String> {
        override val resourceClass: KClass<String> = String::class

        override fun get(): String = data

        override val size: Int = data.length

        override fun recycle() {
            // No-op test resource.
        }
    }

    @Test
    public fun activateGetDeactivateAndOverwriteWorkAcrossAllPlatforms() {
        val released = ArrayList<Pair<CoreKey, CoreEngineResource<*>>>()
        val listener = CoreEngineResource.ResourceListener { k, r -> released.add(k to r) }
        val activeResources =
            CoreActiveResources(isActiveResourceRetentionAllowed = true, listener = listener)
        try {
            val key1 = CoreObjectKey("k1")
            val key2 = CoreObjectKey("k2")
            val res1 =
                CoreEngineResource(
                    resource = SimpleResource("one"),
                    isMemoryCacheable = true,
                    isRecyclable = true,
                    key = key1,
                    listener = listener,
                )
            val res1Replacement =
                CoreEngineResource(
                    resource = SimpleResource("one-v2"),
                    isMemoryCacheable = true,
                    isRecyclable = true,
                    key = key1,
                    listener = listener,
                )
            val res2 =
                CoreEngineResource(
                    resource = SimpleResource("two"),
                    isMemoryCacheable = false,
                    isRecyclable = true,
                    key = key2,
                    listener = listener,
                )

            assertNull(activeResources.get(key1))

            activeResources.activate(key1, res1)
            activeResources.activate(key2, res2)
            assertSame(res1, activeResources.get(key1))
            assertSame(res2, activeResources.get(key2))

            // Overwriting key1 replaces entry cleanly without triggering reclamation.
            activeResources.activate(key1, res1Replacement)
            assertSame(res1Replacement, activeResources.get(key1))
            assertEquals(0, released.size)

            // Deactivating key1 removes it without triggering reclamation.
            activeResources.deactivate(key1)
            assertNull(activeResources.get(key1))
            assertSame(res2, activeResources.get(key2))
            assertEquals(0, released.size)
        } finally {
            activeResources.shutdown()
        }
    }

    @Test
    public fun shutdownClearsTrackedResources() {
        val listener = CoreEngineResource.ResourceListener { _, _ -> }
        val activeResources =
            CoreActiveResources(isActiveResourceRetentionAllowed = true, listener = listener)
        val key = CoreObjectKey("k-shutdown")
        val res =
            CoreEngineResource(
                resource = SimpleResource("val"),
                isMemoryCacheable = true,
                isRecyclable = true,
                key = key,
                listener = listener,
            )

        activeResources.activate(key, res)
        assertSame(res, activeResources.get(key))

        activeResources.shutdown()
        assertNull(activeResources.get(key))
    }
}
