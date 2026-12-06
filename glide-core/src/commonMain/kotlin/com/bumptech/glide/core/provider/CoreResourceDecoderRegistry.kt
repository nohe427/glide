package com.bumptech.glide.core.provider

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.registry.TypeHierarchy
import com.bumptech.glide.core.registry.createDefaultTypeHierarchy
import kotlin.reflect.KClass

/**
 * Thread-safe bucket-prioritized registry of [CoreResourceDecoder]s.
 *
 * Matching routes through [typeHierarchy] with contravariant data-type matching and covariant
 * resource-type matching, matching Glide's `ResourceDecoderRegistry`.
 */
public class CoreResourceDecoderRegistry(
    private val typeHierarchy: TypeHierarchy = createDefaultTypeHierarchy()
) {
    private val lock = ReentrantLock()
    private val bucketPriorityList = ArrayList<String>()
    private val decoders = HashMap<String, MutableList<Entry<*, *>>>()

    /**
     * Replaces the bucket evaluation order with [buckets], retaining any previously known buckets
     * not present in [buckets] at the end in their previous relative order.
     */
    public fun setBucketPriorityList(buckets: List<String>) {
        lock.withLock {
            val previousBuckets = ArrayList(bucketPriorityList)
            bucketPriorityList.clear()
            for (bucket in buckets) {
                bucketPriorityList.add(bucket)
            }
            for (previousBucket in previousBuckets) {
                if (previousBucket !in buckets) {
                    bucketPriorityList.add(previousBucket)
                }
            }
        }
    }

    /**
     * Returns all [CoreResourceDecoder]s in bucket-priority order capable of decoding [dataClass]
     * into a subtype of [resourceClass].
     */
    @Suppress("UNCHECKED_CAST")
    public fun <T : Any, R : Any> getDecoders(
        dataClass: KClass<T>,
        resourceClass: KClass<R>,
    ): List<CoreResourceDecoder<T, R>> =
        lock.withLock {
            val result = ArrayList<CoreResourceDecoder<T, R>>()
            for (bucket in bucketPriorityList) {
                val entries = decoders[bucket] ?: continue
                for (entry in entries) {
                    if (entry.handles(dataClass, resourceClass, typeHierarchy)) {
                        result.add(entry.decoder as CoreResourceDecoder<T, R>)
                    }
                }
            }
            result
        }

    /**
     * Returns distinct registered resource classes in bucket-priority order that can be decoded
     * from [dataClass] and assigned to [resourceClass].
     */
    @Suppress("UNCHECKED_CAST")
    public fun <R : Any> getResourceClasses(
        dataClass: KClass<*>,
        resourceClass: KClass<R>,
    ): List<KClass<R>> =
        lock.withLock {
            val result = ArrayList<KClass<R>>()
            for (bucket in bucketPriorityList) {
                val entries = decoders[bucket] ?: continue
                for (entry in entries) {
                    val registeredResourceClass = entry.resourceClass as KClass<R>
                    if (
                        entry.handles(dataClass, resourceClass, typeHierarchy) &&
                            registeredResourceClass !in result
                    ) {
                        result.add(registeredResourceClass)
                    }
                }
            }
            result
        }

    /** Appends [decoder] for [dataClass] -> [resourceClass] at the end of [bucket]. */
    public fun <T : Any, R : Any> append(
        bucket: String,
        decoder: CoreResourceDecoder<T, R>,
        dataClass: KClass<T>,
        resourceClass: KClass<R>,
    ) {
        lock.withLock {
            getOrAddEntryListUnlocked(bucket).add(Entry(dataClass, resourceClass, decoder))
        }
    }

    /** Prepends [decoder] for [dataClass] -> [resourceClass] at the start of [bucket]. */
    public fun <T : Any, R : Any> prepend(
        bucket: String,
        decoder: CoreResourceDecoder<T, R>,
        dataClass: KClass<T>,
        resourceClass: KClass<R>,
    ) {
        lock.withLock {
            getOrAddEntryListUnlocked(bucket).add(0, Entry(dataClass, resourceClass, decoder))
        }
    }

    private fun getOrAddEntryListUnlocked(bucket: String): MutableList<Entry<*, *>> {
        if (bucket !in bucketPriorityList) {
            bucketPriorityList.add(bucket)
        }
        return decoders.getOrPut(bucket) { ArrayList() }
    }

    private class Entry<T : Any, R : Any>(
        private val dataClass: KClass<T>,
        val resourceClass: KClass<R>,
        val decoder: CoreResourceDecoder<T, R>,
    ) {
        fun handles(
            requestedDataClass: KClass<*>,
            requestedResourceClass: KClass<*>,
            typeHierarchy: TypeHierarchy,
        ): Boolean =
            typeHierarchy.isAssignableFrom(dataClass, requestedDataClass) &&
                typeHierarchy.isAssignableFrom(requestedResourceClass, resourceClass)
    }
}
