package com.bumptech.glide.core.load.model

import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.data.WasmFetchDataFetcher
import okio.BufferedSource

/**
 * Default WebAssembly [CoreModelLoader] translating [CoreGlideUrl] into a [BufferedSource] via
 * [WasmFetchDataFetcher].
 */
public class WasmFetchModelLoader : CoreModelLoader<CoreGlideUrl, BufferedSource> {
    override fun handles(model: CoreGlideUrl): Boolean = true

    override fun buildLoadData(
        model: CoreGlideUrl,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreModelLoader.LoadData<BufferedSource> =
        CoreModelLoader.LoadData(sourceKey = model, fetcher = WasmFetchDataFetcher(model))

    /** [CoreModelLoaderFactory] producing [WasmFetchModelLoader] instances. */
    public class Factory : CoreModelLoaderFactory<CoreGlideUrl, BufferedSource> {
        private val loader = WasmFetchModelLoader()

        override fun build(
            multiFactory: CoreMultiModelLoaderFactory
        ): CoreModelLoader<CoreGlideUrl, BufferedSource> = loader

        override fun teardown() {
            // Stateless loader.
        }
    }
}
