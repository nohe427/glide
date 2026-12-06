package com.bumptech.glide.core.load.model

import com.bumptech.glide.core.load.CoreOptions
import okio.BufferedSource

/**
 * Convenience [CoreModelLoader] handling `http://` and `https://` [String] URLs by wrapping them in
 * [CoreGlideUrl] and delegating to the registered `CoreModelLoader<CoreGlideUrl, BufferedSource>`.
 */
public class HttpUrlStringModelLoader(
    private val urlLoader: CoreModelLoader<CoreGlideUrl, BufferedSource>
) : CoreModelLoader<String, BufferedSource> {
    override fun handles(model: String): Boolean =
        model.startsWith("http://", ignoreCase = true) ||
            model.startsWith("https://", ignoreCase = true)

    override fun buildLoadData(
        model: String,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreModelLoader.LoadData<BufferedSource>? {
        if (!handles(model)) {
            return null
        }
        return urlLoader.buildLoadData(CoreGlideUrl(model), width, height, options)
    }

    /** [CoreModelLoaderFactory] producing [HttpUrlStringModelLoader] instances. */
    public class Factory : CoreModelLoaderFactory<String, BufferedSource> {
        override fun build(
            multiFactory: CoreMultiModelLoaderFactory
        ): CoreModelLoader<String, BufferedSource> =
            HttpUrlStringModelLoader(multiFactory.build(CoreGlideUrl::class, BufferedSource::class))

        override fun teardown() {
            // No stateful resources.
        }
    }
}
