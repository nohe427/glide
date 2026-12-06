package com.bumptech.glide.core.load.model

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass

/**
 * Multiplatform [CoreModelLoader] that decodes `data:image/...;base64,...` RFC 2397 Data URLs via
 * [CoreDataUrlLoader] into a [ByteArray].
 */
public class CoreDataUrlModelLoader : CoreModelLoader<String, ByteArray> {
    override fun handles(model: String): Boolean = CoreDataUrlLoader.handles(model)

    override fun buildLoadData(
        model: String,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreModelLoader.LoadData<ByteArray>? {
        if (!handles(model)) {
            return null
        }
        return CoreModelLoader.LoadData(
            sourceKey = CoreObjectKey(model),
            fetcher = DataUrlByteArrayFetcher(model),
        )
    }

    /** [CoreModelLoaderFactory] producing [CoreDataUrlModelLoader] instances. */
    public class Factory : CoreModelLoaderFactory<String, ByteArray> {
        private val loader = CoreDataUrlModelLoader()

        override fun build(
            multiFactory: CoreMultiModelLoaderFactory
        ): CoreModelLoader<String, ByteArray> = loader

        override fun teardown() {
            // Stateless loader.
        }
    }

    private class DataUrlByteArrayFetcher(private val dataUrl: String) :
        CoreDataFetcher<ByteArray> {
        override fun loadData(
            priority: CorePriority,
            callback: CoreDataFetcher.DataCallback<in ByteArray>,
        ) {
            try {
                callback.onDataReady(CoreDataUrlLoader.decode(dataUrl))
            } catch (e: IllegalArgumentException) {
                callback.onLoadFailed(e)
            }
        }

        override fun cleanup() {
            // No open resources.
        }

        override fun cancel() {
            // Synchronous decode.
        }

        override val dataClass: KClass<ByteArray> = ByteArray::class
        override val dataSource: CoreDataSource = CoreDataSource.LOCAL
    }
}
