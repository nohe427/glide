package com.bumptech.glide.samples.kmpflickr.api

import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import okio.BufferedSource

/**
 * Multiplatform [CoreModelLoader] mapping [FlickrPhoto] directly to size-appropriate Flickr photo
 * URLs (with larger sizes registered as `alternateKeys` for disk-cache reuse) and delegating HTTP
 * fetching to `:glide-ktor`'s `CoreGlideUrl -> BufferedSource` loader.
 */
class FlickrModelLoader(private val urlLoader: CoreModelLoader<CoreGlideUrl, BufferedSource>) :
    CoreModelLoader<FlickrPhoto, BufferedSource> {
    override fun handles(model: FlickrPhoto): Boolean = true

    override fun buildLoadData(
        model: FlickrPhoto,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreModelLoader.LoadData<BufferedSource>? {
        val primaryUrl = FlickrApi.getPhotoUrl(model, width, height)
        val primaryGlideUrl = CoreGlideUrl(primaryUrl)
        val delegated =
            urlLoader.buildLoadData(primaryGlideUrl, width, height, options) ?: return null
        val alternateKeys =
            FlickrApi.getAlternateUrls(model, width, height).map { CoreGlideUrl(it) }
        return CoreModelLoader.LoadData(
            sourceKey = delegated.sourceKey,
            alternateKeys = alternateKeys,
            fetcher = delegated.fetcher,
        )
    }

    /** [CoreModelLoaderFactory] producing [FlickrModelLoader] backed by `CoreGlideUrl`. */
    class Factory : CoreModelLoaderFactory<FlickrPhoto, BufferedSource> {
        override fun build(
            multiFactory: CoreMultiModelLoaderFactory
        ): CoreModelLoader<FlickrPhoto, BufferedSource> =
            FlickrModelLoader(multiFactory.build(CoreGlideUrl::class, BufferedSource::class))

        override fun teardown() = Unit
    }
}
