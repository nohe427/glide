package com.bumptech.glide.core.load.model

import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.registry.TypeHierarchy
import com.bumptech.glide.core.registry.createDefaultTypeHierarchy
import kotlin.reflect.KClass

/**
 * Thread-safe ordered registry of [CoreModelLoaderFactory] registrations with per-model-class
 * caching of built [CoreModelLoader]s.
 */
public class CoreModelLoaderRegistry
public constructor(private val multiModelLoaderFactory: CoreMultiModelLoaderFactory) {
    private val lock = ReentrantLock()
    private val cache = ModelLoaderCache()

    /** Creates a [CoreModelLoaderRegistry] backed by a new [CoreMultiModelLoaderFactory]. */
    public constructor(
        typeHierarchy: TypeHierarchy = createDefaultTypeHierarchy()
    ) : this(CoreMultiModelLoaderFactory(typeHierarchy))

    /** Appends [factory] for ([modelClass], [dataClass]) and invalidates the loader cache. */
    public fun <Model : Any, Data : Any> append(
        modelClass: KClass<Model>,
        dataClass: KClass<Data>,
        factory: CoreModelLoaderFactory<out Model, out Data>,
    ) {
        lock.withLock {
            multiModelLoaderFactory.append(modelClass, dataClass, factory)
            cache.clear()
        }
    }

    /** Prepends [factory] for ([modelClass], [dataClass]) and invalidates the loader cache. */
    public fun <Model : Any, Data : Any> prepend(
        modelClass: KClass<Model>,
        dataClass: KClass<Data>,
        factory: CoreModelLoaderFactory<out Model, out Data>,
    ) {
        lock.withLock {
            multiModelLoaderFactory.prepend(modelClass, dataClass, factory)
            cache.clear()
        }
    }

    /**
     * Removes all factories matching ([modelClass], [dataClass]), invokes
     * [CoreModelLoaderFactory.teardown] on each, and invalidates the loader cache.
     */
    public fun <Model : Any, Data : Any> remove(
        modelClass: KClass<Model>,
        dataClass: KClass<Data>,
    ) {
        lock.withLock {
            tearDown(multiModelLoaderFactory.remove(modelClass, dataClass))
            cache.clear()
        }
    }

    /**
     * Replaces all factories matching ([modelClass], [dataClass]) with [factory], invokes
     * [CoreModelLoaderFactory.teardown] on removed factories, and invalidates the loader cache.
     */
    public fun <Model : Any, Data : Any> replace(
        modelClass: KClass<Model>,
        dataClass: KClass<Data>,
        factory: CoreModelLoaderFactory<out Model, out Data>,
    ) {
        lock.withLock {
            tearDown(multiModelLoaderFactory.replace(modelClass, dataClass, factory))
            cache.clear()
        }
    }

    /**
     * Returns all registered [CoreModelLoader]s matching [model]'s runtime class that report
     * `handles(model) == true`.
     *
     * @throws CoreRegistry.NoModelLoaderAvailableException if no loader is registered for [model]'s
     *   class or none handles this specific [model] instance.
     */
    @Suppress("UNCHECKED_CAST")
    public fun <A : Any> getModelLoaders(model: A): List<CoreModelLoader<A, *>> {
        val modelLoaders = getModelLoadersForClass(model::class as KClass<A>)
        if (modelLoaders.isEmpty()) {
            throw CoreRegistry.NoModelLoaderAvailableException(model)
        }
        val size = modelLoaders.size
        var isEmpty = true
        var filteredLoaders: MutableList<CoreModelLoader<A, *>>? = null
        for (i in 0 until size) {
            val loader = modelLoaders[i]
            if (loader.handles(model)) {
                if (isEmpty) {
                    filteredLoaders = ArrayList(size - i)
                    isEmpty = false
                }
                checkNotNull(filteredLoaders).add(loader)
            }
        }
        val result = filteredLoaders
        if (result.isNullOrEmpty()) {
            throw CoreRegistry.NoModelLoaderAvailableException(model, modelLoaders)
        }
        return result
    }

    /** Builds a [CoreModelLoader] for ([modelClass], [dataClass]). */
    public fun <Model : Any, Data : Any> build(
        modelClass: KClass<Model>,
        dataClass: KClass<Data>,
    ): CoreModelLoader<Model, Data> =
        lock.withLock { multiModelLoaderFactory.build(modelClass, dataClass) }

    /** Returns distinct data classes produced by factories matching [modelClass]. */
    public fun getDataClasses(modelClass: KClass<*>): List<KClass<*>> =
        lock.withLock { multiModelLoaderFactory.getDataClasses(modelClass) }

    private fun <A : Any> getModelLoadersForClass(
        modelClass: KClass<A>
    ): List<CoreModelLoader<A, *>> =
        lock.withLock {
            var loaders = cache.get(modelClass)
            if (loaders == null) {
                loaders = multiModelLoaderFactory.build(modelClass).toList()
                cache.put(modelClass, loaders)
            }
            loaders
        }

    private fun <Model : Any, Data : Any> tearDown(
        factories: List<CoreModelLoaderFactory<out Model, out Data>>
    ) {
        for (i in factories.indices) {
            factories[i].teardown()
        }
    }

    private class ModelLoaderCache {
        private val cachedModelLoaders = HashMap<KClass<*>, Entry<*>>()

        fun clear() {
            cachedModelLoaders.clear()
        }

        fun <Model : Any> put(modelClass: KClass<Model>, loaders: List<CoreModelLoader<Model, *>>) {
            val previous = cachedModelLoaders.put(modelClass, Entry(loaders))
            check(previous == null) { "Already cached loaders for model: $modelClass" }
        }

        @Suppress("UNCHECKED_CAST")
        fun <Model : Any> get(modelClass: KClass<Model>): List<CoreModelLoader<Model, *>>? {
            val entry = cachedModelLoaders[modelClass] as Entry<Model>?
            return entry?.loaders
        }

        private class Entry<Model : Any>(val loaders: List<CoreModelLoader<Model, *>>)
    }
}
