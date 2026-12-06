package com.bumptech.glide.core.provider

import com.bumptech.glide.core.concurrent.AtomicRef
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.util.CoreMultiClassKey
import kotlin.reflect.KClass

/**
 * Thread-safe cache mapping `(modelClass, resourceClass, transcodeClass)` triples to the resolved
 * list of registered intermediate resource classes.
 */
public class CoreModelToResourceClassCache {
    private val lock = ReentrantLock()
    private val resourceClassKeyRef = AtomicRef<CoreMultiClassKey?>(null)
    private val registeredResourceClassCache = HashMap<CoreMultiClassKey, List<KClass<*>>>()

    /**
     * Returns the cached list of registered resource classes for ([modelClass], [resourceClass],
     * [transcodeClass]), or `null` if not cached.
     */
    public fun get(
        modelClass: KClass<*>,
        resourceClass: KClass<*>,
        transcodeClass: KClass<*>,
    ): List<KClass<*>>? {
        val key = resourceClassKeyRef.getAndSet(null) ?: CoreMultiClassKey()
        key.set(modelClass, resourceClass, transcodeClass)
        val result = lock.withLock { registeredResourceClassCache[key] }
        resourceClassKeyRef.value = key
        return result
    }

    /** Stores [resourceClasses] for ([modelClass], [resourceClass], [transcodeClass]). */
    public fun put(
        modelClass: KClass<*>,
        resourceClass: KClass<*>,
        transcodeClass: KClass<*>,
        resourceClasses: List<KClass<*>>,
    ) {
        lock.withLock {
            registeredResourceClassCache[
                CoreMultiClassKey(modelClass, resourceClass, transcodeClass)] = resourceClasses
        }
    }

    /** Clears all cached entries. */
    public fun clear() {
        lock.withLock { registeredResourceClassCache.clear() }
    }
}
