package com.bumptech.glide.core.load.model

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreGlideException
import kotlin.reflect.KClass

/**
 * Composite [CoreModelLoader] that delegates across multiple registered loaders for the same
 * `(Model, Data)` pair and falls through fetchers sequentially on failure.
 */
internal class CoreMultiModelLoader<Model : Any, Data : Any>(
    private val modelLoaders: List<CoreModelLoader<Model, Data>>
) : CoreModelLoader<Model, Data> {
    override fun buildLoadData(
        model: Model,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreModelLoader.LoadData<Data>? {
        var sourceKey: CoreKey? = null
        val fetchers = ArrayList<CoreDataFetcher<Data>>(modelLoaders.size)
        for (i in modelLoaders.indices) {
            val loader = modelLoaders[i]
            if (loader.handles(model)) {
                val loadData = loader.buildLoadData(model, width, height, options)
                if (loadData != null) {
                    sourceKey = loadData.sourceKey
                    fetchers.add(loadData.fetcher)
                }
            }
        }
        return if (fetchers.isNotEmpty() && sourceKey != null) {
            CoreModelLoader.LoadData(sourceKey, MultiFetcher(fetchers))
        } else {
            null
        }
    }

    override fun handles(model: Model): Boolean {
        for (i in modelLoaders.indices) {
            if (modelLoaders[i].handles(model)) {
                return true
            }
        }
        return false
    }

    override fun toString(): String = "CoreMultiModelLoader{modelLoaders=$modelLoaders}"

    private class MultiFetcher<Data : Any>(private val fetchers: List<CoreDataFetcher<Data>>) :
        CoreDataFetcher<Data>, CoreDataFetcher.DataCallback<Data> {
        private var currentIndex: Int = 0
        private var priority: CorePriority? = null
        private var callback: CoreDataFetcher.DataCallback<in Data>? = null
        private var exceptions: MutableList<Throwable>? = null
        private var isCancelled: Boolean = false

        init {
            require(fetchers.isNotEmpty()) { "fetchers must not be empty" }
        }

        override fun loadData(
            priority: CorePriority,
            callback: CoreDataFetcher.DataCallback<in Data>,
        ) {
            this.priority = priority
            this.callback = callback
            if (exceptions == null) {
                exceptions = ArrayList()
            }
            fetchers[currentIndex].loadData(priority, this)
            if (isCancelled) {
                cancel()
            }
        }

        override fun cleanup() {
            exceptions = null
            for (i in fetchers.indices) {
                fetchers[i].cleanup()
            }
        }

        override fun cancel() {
            isCancelled = true
            for (i in fetchers.indices) {
                fetchers[i].cancel()
            }
        }

        override val dataClass: KClass<Data>
            get() = fetchers[0].dataClass

        override val dataSource: CoreDataSource
            get() = fetchers[0].dataSource

        override fun onDataReady(data: Data?) {
            if (data != null) {
                checkNotNull(callback).onDataReady(data)
            } else {
                startNextOrFail()
            }
        }

        override fun onLoadFailed(e: Exception) {
            checkNotNull(exceptions).add(e)
            startNextOrFail()
        }

        private fun startNextOrFail() {
            if (isCancelled) {
                return
            }
            if (currentIndex < fetchers.size - 1) {
                currentIndex++
                loadData(checkNotNull(priority), checkNotNull(callback))
            } else {
                val collected = ArrayList(checkNotNull(exceptions))
                checkNotNull(callback).onLoadFailed(CoreGlideException("Fetch failed", collected))
            }
        }
    }
}
