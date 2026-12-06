package com.bumptech.glide.core.provider

import com.bumptech.glide.core.concurrent.AtomicRef
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.engine.CoreDecodePath
import com.bumptech.glide.core.load.engine.CoreLoadPath
import com.bumptech.glide.core.load.resource.transcode.CoreUnitTranscoder
import com.bumptech.glide.core.util.CoreMultiClassKey
import kotlin.reflect.KClass

/**
 * Thread-safe cache mapping `(dataClass, resourceClass, transcodeClass)` triples to resolved
 * [CoreLoadPath] instances, including negative caching via a sentinel empty-path marker.
 */
public class CoreLoadPathCache {
    private val lock = ReentrantLock()
    private val cache = HashMap<CoreMultiClassKey, CoreLoadPath<*, *, *>>()
    private val keyRef = AtomicRef<CoreMultiClassKey?>(null)

    /**
     * Returns `true` if [path] is the internal sentinel returned by [get] indicating that a
     * previous lookup confirmed no load paths exist for those types.
     */
    public fun isEmptyLoadPath(path: CoreLoadPath<*, *, *>?): Boolean = NO_PATHS_SIGNAL == path

    /**
     * Returns the cached [CoreLoadPath] for ([dataClass], [resourceClass], [transcodeClass]),
     * `null` on cache miss, or the empty-path sentinel (check via [isEmptyLoadPath]) on a cached
     * negative lookup.
     */
    @Suppress("UNCHECKED_CAST")
    public fun <Data : Any, TResource : Any, Transcode : Any> get(
        dataClass: KClass<Data>,
        resourceClass: KClass<TResource>,
        transcodeClass: KClass<Transcode>,
    ): CoreLoadPath<Data, TResource, Transcode>? {
        val key = getKey(dataClass, resourceClass, transcodeClass)
        val result = lock.withLock { cache[key] }
        keyRef.value = key
        return result as CoreLoadPath<Data, TResource, Transcode>?
    }

    /**
     * Caches [loadPath] for ([dataClass], [resourceClass], [transcodeClass]), storing the negative
     * lookup sentinel when [loadPath] is `null`.
     */
    public fun put(
        dataClass: KClass<*>,
        resourceClass: KClass<*>,
        transcodeClass: KClass<*>,
        loadPath: CoreLoadPath<*, *, *>?,
    ) {
        lock.withLock {
            cache[CoreMultiClassKey(dataClass, resourceClass, transcodeClass)] =
                loadPath ?: NO_PATHS_SIGNAL
        }
    }

    private fun getKey(
        dataClass: KClass<*>,
        resourceClass: KClass<*>,
        transcodeClass: KClass<*>,
    ): CoreMultiClassKey {
        val key = keyRef.getAndSet(null) ?: CoreMultiClassKey()
        key.set(dataClass, resourceClass, transcodeClass)
        return key
    }

    private companion object {
        private val NO_PATHS_SIGNAL: CoreLoadPath<Any, Any, Any> =
            CoreLoadPath(
                dataClass = Any::class,
                resourceClass = Any::class,
                transcodeClass = Any::class,
                decodePaths =
                    listOf(
                        CoreDecodePath(
                            dataClass = Any::class,
                            resourceClass = Any::class,
                            transcodeClass = Any::class,
                            decoders = emptyList(),
                            transcoder = CoreUnitTranscoder(),
                        )
                    ),
            )
    }
}
