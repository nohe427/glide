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
    public fun <Model : Any> build(modelClass: KClass<Model>): List<CoreModelLoader<Model, *>> =
        lock.withLock {
            if (entries.isEmpty()) {
                return@withLock emptyList()
            }
            var singleLoader: CoreModelLoader<Model, *>? = null
            var loaders: ArrayList<CoreModelLoader<Model, *>>? = null
            for (i in entries.indices) {
                val entry = entries[i]
                if (alreadyUsedEntries.isNotEmpty() && entry in alreadyUsedEntries) {
                    continue
                }
                if (entry.handles(modelClass, typeHierarchy)) {
                    val built = buildGuarded<Model, Any>(entry)
                    if (loaders != null) {
                        loaders.add(built)
                    } else if (singleLoader == null) {
                        singleLoader = built
                    } else {
                        val first = singleLoader
                        loaders =
                            ArrayList<CoreModelLoader<Model, *>>(entries.size).apply {
                                add(first)
                                add(built)
                            }
                    }
                }
            }
            when {
                loaders != null -> loaders
                singleLoader != null -> listOf(singleLoader)
                else -> emptyList()
            }
        }

    /** Returns distinct data classes produced by factories matching [modelClass]. */
    public fun getDataClasses(modelClass: KClass<*>): List<KClass<*>> =
        lock.withLock {
            val result = ArrayList<KClass<*>>()
            for (i in entries.indices) {
                val entry = entries[i]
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
    public fun <Model : Any, Data : Any> build(
        modelClass: KClass<Model>,
        dataClass: KClass<Data>,
    ): CoreModelLoader<Model, Data> =
        lock.withLock {
            var singleLoader: CoreModelLoader<Model, Data>? = null
            var loaders: ArrayList<CoreModelLoader<Model, Data>>? = null
            var ignoredAnyEntries = false
            for (i in entries.indices) {
                val entry = entries[i]
                if (alreadyUsedEntries.isNotEmpty() && entry in alreadyUsedEntries) {
                    ignoredAnyEntries = true
                    continue
                }
                if (entry.handles(modelClass, dataClass, typeHierarchy)) {
                    val built = buildGuarded<Model, Data>(entry)
                    if (loaders != null) {
                        loaders.add(built)
                    } else if (singleLoader == null) {
                        singleLoader = built
                    } else {
                        val first = singleLoader
                        loaders =
                            ArrayList<CoreModelLoader<Model, Data>>(entries.size).apply {
                                add(first)
                                add(built)
                            }
                    }
                }
            }
            when {
                loaders != null -> CoreMultiModelLoader(loaders)
                singleLoader != null -> singleLoader
                ignoredAnyEntries -> emptyModelLoader()
                else -> throw CoreRegistry.NoModelLoaderAvailableException(modelClass, dataClass)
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
    private fun <Model : Any, Data : Any> buildGuarded(
        entry: Entry<*, *>
    ): CoreModelLoader<Model, Data> {
        alreadyUsedEntries.add(entry)
        try {
            return entry.factory.build(this) as CoreModelLoader<Model, Data>
        } finally {
            alreadyUsedEntries.remove(entry)
        }
    }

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
