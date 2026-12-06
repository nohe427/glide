package com.bumptech.glide.core.provider

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreResourceEncoder
import com.bumptech.glide.core.registry.TypeHierarchy
import com.bumptech.glide.core.registry.createDefaultTypeHierarchy
import kotlin.reflect.KClass

/**
 * Thread-safe ordered registry of [CoreResourceEncoder]s capable of encoding decoded resources,
 * matching resource subtypes via [typeHierarchy].
 */
public class CoreResourceEncoderRegistry(
    private val typeHierarchy: TypeHierarchy = createDefaultTypeHierarchy()
) {
    private val lock = ReentrantLock()
    private val encoders = ArrayList<Entry<*>>()

    /** Appends [encoder] for [resourceClass] after all previously registered resource encoders. */
    public fun <Z : Any> append(resourceClass: KClass<Z>, encoder: CoreResourceEncoder<Z>) {
        lock.withLock { encoders.add(Entry(resourceClass, encoder)) }
    }

    /**
     * Prepends [encoder] for [resourceClass] ahead of all previously registered resource encoders.
     */
    public fun <Z : Any> prepend(resourceClass: KClass<Z>, encoder: CoreResourceEncoder<Z>) {
        lock.withLock { encoders.add(0, Entry(resourceClass, encoder)) }
    }

    /**
     * Returns the highest-priority [CoreResourceEncoder] registered for [resourceClass] or any of
     * its supertypes according to [typeHierarchy], or `null` if none is registered.
     */
    @Suppress("UNCHECKED_CAST")
    public fun <Z : Any> get(resourceClass: KClass<Z>): CoreResourceEncoder<Z>? =
        lock.withLock {
            for (i in encoders.indices) {
                val entry = encoders[i]
                if (entry.handles(resourceClass, typeHierarchy)) {
                    return@withLock entry.encoder as CoreResourceEncoder<Z>
                }
            }
            null
        }

    private class Entry<T : Any>(
        private val resourceClass: KClass<T>,
        val encoder: CoreResourceEncoder<T>,
    ) {
        fun handles(requestedResourceClass: KClass<*>, typeHierarchy: TypeHierarchy): Boolean =
            typeHierarchy.isAssignableFrom(resourceClass, requestedResourceClass)
    }
}
