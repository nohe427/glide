package com.bumptech.glide.core.load.data

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import kotlin.reflect.KClass

/**
 * Thread-safe registry mapping data types to [CoreDataRewinder.Factory] instances.
 *
 * Exact runtime class lookups execute in `O(1)` time; fallback subtype matches use
 * [KClass.isInstance], which works identically across JVM, Android, Apple, and WasmJs without
 * requiring reflection.
 */
public class CoreDataRewinderRegistry {
    private val lock = ReentrantLock()
    private val rewinders = HashMap<KClass<*>, CoreDataRewinder.Factory<*>>()

    /** Registers [factory] for its [CoreDataRewinder.Factory.dataClass]. */
    public fun register(factory: CoreDataRewinder.Factory<*>) {
        lock.withLock { rewinders[factory.dataClass] = factory }
    }

    /**
     * Builds a [CoreDataRewinder] for [data], falling back to a no-op default rewinder when no
     * matching factory is registered.
     */
    @Suppress("UNCHECKED_CAST")
    public fun <T : Any> build(data: T): CoreDataRewinder<T> {
        val factory =
            lock.withLock {
                var result: CoreDataRewinder.Factory<T>? =
                    rewinders[data::class] as CoreDataRewinder.Factory<T>?
                if (result == null) {
                    for (registeredFactory in rewinders.values) {
                        if (registeredFactory.dataClass.isInstance(data)) {
                            result = registeredFactory as CoreDataRewinder.Factory<T>
                            break
                        }
                    }
                }
                result ?: (DEFAULT_FACTORY as CoreDataRewinder.Factory<T>)
            }
        return factory.build(data)
    }

    private class DefaultRewinder(private val data: Any) : CoreDataRewinder<Any> {
        override fun rewindAndGet(): Any = data

        override fun cleanup() {
            // No-op.
        }
    }

    private companion object {
        private val DEFAULT_FACTORY: CoreDataRewinder.Factory<Any> =
            object : CoreDataRewinder.Factory<Any> {
                override fun build(data: Any): CoreDataRewinder<Any> = DefaultRewinder(data)

                override val dataClass: KClass<Any>
                    get() = throw UnsupportedOperationException("Not implemented")
            }
    }
}
