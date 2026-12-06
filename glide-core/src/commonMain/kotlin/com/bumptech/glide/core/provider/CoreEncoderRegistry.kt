package com.bumptech.glide.core.provider

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.registry.TypeHierarchy
import com.bumptech.glide.core.registry.createDefaultTypeHierarchy
import kotlin.reflect.KClass

/**
 * Thread-safe ordered registry of [CoreEncoder]s capable of encoding source data types, matching
 * subtypes via [typeHierarchy].
 */
public class CoreEncoderRegistry(
    private val typeHierarchy: TypeHierarchy = createDefaultTypeHierarchy()
) {
    private val lock = ReentrantLock()
    private val encoders = ArrayList<Entry<*>>()

    /**
     * Returns the highest-priority [CoreEncoder] registered for [dataClass] or any of its
     * supertypes according to [typeHierarchy], or `null` if none is registered.
     */
    @Suppress("UNCHECKED_CAST")
    public fun <T : Any> getEncoder(dataClass: KClass<T>): CoreEncoder<T>? =
        lock.withLock {
            for (i in encoders.indices) {
                val entry = encoders[i]
                if (entry.handles(dataClass, typeHierarchy)) {
                    return@withLock entry.encoder as CoreEncoder<T>
                }
            }
            null
        }

    /** Appends [encoder] for [dataClass] after all previously registered encoders. */
    public fun <T : Any> append(dataClass: KClass<T>, encoder: CoreEncoder<T>) {
        lock.withLock { encoders.add(Entry(dataClass, encoder)) }
    }

    /** Prepends [encoder] for [dataClass] ahead of all previously registered encoders. */
    public fun <T : Any> prepend(dataClass: KClass<T>, encoder: CoreEncoder<T>) {
        lock.withLock { encoders.add(0, Entry(dataClass, encoder)) }
    }

    private class Entry<T : Any>(private val dataClass: KClass<T>, val encoder: CoreEncoder<T>) {
        fun handles(requestedDataClass: KClass<*>, typeHierarchy: TypeHierarchy): Boolean =
            typeHierarchy.isAssignableFrom(dataClass, requestedDataClass)
    }
}
