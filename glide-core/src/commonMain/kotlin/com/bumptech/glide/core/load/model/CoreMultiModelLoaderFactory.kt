package com.bumptech.glide.core.load.model

import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.registry.TypeHierarchy
import com.bumptech.glide.core.registry.createDefaultTypeHierarchy
import kotlin.reflect.KClass

/**
 * Thread-safe factory capable of building [CoreModelLoader] instances (including composite
 * multi-loaders) for registered `(Model, Data)` pairs, with recursion cycle-breaking protection
 * matching Glide's `MultiModelLoaderFactory`.
 */
public class CoreMultiModelLoaderFactory(
    private val typeHierarchy: TypeHierarchy = createDefaultTypeHierarchy()
) {
    private val lock = ReentrantLock()
    private val entries = ArrayList<Entry<*, *>>()
    private val alreadyUsedEntries = HashSet<Entry<*, *>>()

    /** Appends [factory] for ([modelClass], [dataClass]) after all existing factories. */
    public fun <Model : Any, Data : Any> append(
        modelClass: KClass<Model>,
        dataClass: KClass<Data>,
        factory: CoreModelLoaderFactory<out Model, out Data>,
    ) {
        lock.withLock { addUnlocked(modelClass, dataClass, factory, append = true) }
    }

    /** Prepends [factory] for ([modelClass], [dataClass]) ahead of all existing factories. */
    public fun <Model : Any, Data : Any> prepend(
        modelClass: KClass<Model>,
        dataClass: KClass<Data>,
        factory: CoreModelLoaderFactory<out Model, out Data>,
    ) {
        lock.withLock { addUnlocked(modelClass, dataClass, factory, append = false) }
    }

    /**
     * Removes all factories matching ([modelClass], [dataClass]), appends [factory], and returns
     * the removed factories for teardown.
     */
    public fun <Model : Any, Data : Any> replace(
        modelClass: KClass<Model>,
        dataClass: KClass<Data>,
        factory: CoreModelLoaderFactory<out Model, out Data>,
    ): List<CoreModelLoaderFactory<out Model, out Data>> =
        lock.withLock {
            val removed = removeUnlocked(modelClass, dataClass)
            addUnlocked(modelClass, dataClass, factory, append = true)
            removed
        }

    /** Removes and returns all factories matching ([modelClass], [dataClass]). */
    public fun <Model : Any, Data : Any> remove(
        modelClass: KClass<Model>,
        dataClass: KClass<Data>,
    ): List<CoreModelLoaderFactory<out Model, out Data>> =
        lock.withLock { removeUnlocked(modelClass, dataClass) }

    /**
     * Builds all [CoreModelLoader]s matching [modelClass], skipping any entries already active on
     * the current recursive build stack to prevent infinite recursion.
     */
    @Suppress("TooGenericExceptionCaught")
    public fun <Model : Any> build(modelClass: KClass<Model>): List<CoreModelLoader<Model, *>> =
        lock.withLock {
            try {
                val loaders = ArrayList<CoreModelLoader<Model, *>>()
                for (entry in entries) {
                    if (entry in alreadyUsedEntries) {
                        continue
                    }
                    if (entry.handles(modelClass, typeHierarchy)) {
                        alreadyUsedEntries.add(entry)
                        loaders.add(buildEntry<Model, Any>(entry))
                        alreadyUsedEntries.remove(entry)
                    }
                }
                loaders
            } catch (t: Throwable) {
                // Ensure recursion guard state is never left poisoned after any failure.
                alreadyUsedEntries.clear()
                throw t
            }
        }

    /** Returns distinct data classes produced by factories matching [modelClass]. */
    public fun getDataClasses(modelClass: KClass<*>): List<KClass<*>> =
        lock.withLock {
            val result = ArrayList<KClass<*>>()
            for (entry in entries) {
                if (entry.dataClass !in result && entry.handles(modelClass, typeHierarchy)) {
                    result.add(entry.dataClass)
                }
            }
            result
        }

    /**
     * Builds a single or composite [CoreModelLoader] for ([modelClass], [dataClass]).
     *
     * If all matching entries were skipped due to cycle breaking on the current call stack, returns
     * a no-op empty loader; otherwise throws [CoreRegistry.NoModelLoaderAvailableException] when no
     * loader matches.
     */
    @Suppress("TooGenericExceptionCaught")
    public fun <Model : Any, Data : Any> build(
        modelClass: KClass<Model>,
        dataClass: KClass<Data>,
    ): CoreModelLoader<Model, Data> =
        lock.withLock {
            try {
                val loaders = ArrayList<CoreModelLoader<Model, Data>>()
                var ignoredAnyEntries = false
                for (entry in entries) {
                    if (entry in alreadyUsedEntries) {
                        ignoredAnyEntries = true
                        continue
                    }
                    if (entry.handles(modelClass, dataClass, typeHierarchy)) {
                        alreadyUsedEntries.add(entry)
                        loaders.add(buildEntry(entry))
                        alreadyUsedEntries.remove(entry)
                    }
                }
                when {
                    loaders.size > 1 -> CoreMultiModelLoader(loaders)
                    loaders.size == 1 -> loaders[0]
                    ignoredAnyEntries -> emptyModelLoader()
                    else ->
                        throw CoreRegistry.NoModelLoaderAvailableException(modelClass, dataClass)
                }
            } catch (t: Throwable) {
                // Ensure recursion guard state is never left poisoned after any failure.
                alreadyUsedEntries.clear()
                throw t
            }
        }

    private fun <Model : Any, Data : Any> addUnlocked(
        modelClass: KClass<Model>,
        dataClass: KClass<Data>,
        factory: CoreModelLoaderFactory<out Model, out Data>,
        append: Boolean,
    ) {
        val entry = Entry(modelClass, dataClass, factory)
        entries.add(if (append) entries.size else 0, entry)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <Model : Any, Data : Any> removeUnlocked(
        modelClass: KClass<Model>,
        dataClass: KClass<Data>,
    ): List<CoreModelLoaderFactory<out Model, out Data>> {
        val removed = ArrayList<CoreModelLoaderFactory<out Model, out Data>>()
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.handles(modelClass, dataClass, typeHierarchy)) {
                iterator.remove()
                removed.add(entry.factory as CoreModelLoaderFactory<out Model, out Data>)
            }
        }
        return removed
    }

    @Suppress("UNCHECKED_CAST")
    private fun <Model : Any, Data : Any> buildEntry(
        entry: Entry<*, *>
    ): CoreModelLoader<Model, Data> = entry.factory.build(this) as CoreModelLoader<Model, Data>

    private class Entry<Model : Any, Data : Any>(
        private val modelClass: KClass<Model>,
        val dataClass: KClass<Data>,
        val factory: CoreModelLoaderFactory<out Model, out Data>,
    ) {
        fun handles(
            requestedModelClass: KClass<*>,
            requestedDataClass: KClass<*>,
            typeHierarchy: TypeHierarchy,
        ): Boolean =
            handles(requestedModelClass, typeHierarchy) &&
                typeHierarchy.isAssignableFrom(dataClass, requestedDataClass)

        fun handles(requestedModelClass: KClass<*>, typeHierarchy: TypeHierarchy): Boolean =
            typeHierarchy.isAssignableFrom(modelClass, requestedModelClass)
    }

    private object EmptyModelLoader : CoreModelLoader<Any, Any> {
        override fun buildLoadData(
            model: Any,
            width: Int,
            height: Int,
            options: CoreOptions,
        ): CoreModelLoader.LoadData<Any>? = null

        override fun handles(model: Any): Boolean = false
    }

    private companion object {
        @Suppress("UNCHECKED_CAST")
        private fun <Model : Any, Data : Any> emptyModelLoader(): CoreModelLoader<Model, Data> =
            EmptyModelLoader as CoreModelLoader<Model, Data>
    }
}
