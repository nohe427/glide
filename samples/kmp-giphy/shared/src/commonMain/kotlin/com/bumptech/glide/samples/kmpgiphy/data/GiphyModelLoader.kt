package com.bumptech.glide.samples.kmpgiphy.data

import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideCoreModule
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.request.target.CoreTarget
import kotlin.math.abs
import kotlin.reflect.KClass
import okio.BufferedSource
import okio.FileSystem
import okio.IOException
import okio.Path

/**
 * Size-aware [CoreModelLoader] translating [GiphyResult] into a [BufferedSource] via [urlLoader].
 *
 * Mirrors `samples/giphy/GiphyModelLoader.java` dimension selection: picks `fixedHeight` when
 * `abs(width - fixedHeight.width) + abs(height - fixedHeight.height) < abs(width -
 * fixedWidth.width) + abs(height - fixedWidth.height)` (with non-empty URLs), otherwise falls back
 * across `fixedWidth`, `fixedHeight`, and `original`, or picks the first non-empty URL starting
 * with `original` when dimensions are [CoreTarget.SIZE_ORIGINAL] or non-positive.
 */
class GiphyModelLoader(private val urlLoader: CoreModelLoader<CoreGlideUrl, BufferedSource>) :
    CoreModelLoader<GiphyResult, BufferedSource> {
    override fun handles(model: GiphyResult): Boolean = true

    override fun buildLoadData(
        model: GiphyResult,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreModelLoader.LoadData<BufferedSource>? {
        val selectedUrl = selectUrl(model, width, height) ?: return null
        return urlLoader.buildLoadData(CoreGlideUrl(selectedUrl), width, height, options)
    }

    /** Selects the best rendition URL for [model] given target [width] and [height]. */
    fun selectUrl(model: GiphyResult, width: Int, height: Int): String? {
        if (!hasPositiveDimensions(width, height)) {
            return firstNonEmptyUrl(
                model.images.original.url,
                model.images.fixedWidth.url,
                model.images.fixedHeight.url,
            )
        }
        val fixedHeight = model.images.fixedHeight
        val fixedWidth = model.images.fixedWidth
        val fixedHeightDiff = dimensionDifference(fixedHeight, width, height)
        val fixedWidthDiff = dimensionDifference(fixedWidth, width, height)
        return when {
            fixedHeightDiff < fixedWidthDiff && fixedHeight.url.isNotEmpty() -> fixedHeight.url
            fixedWidth.url.isNotEmpty() -> fixedWidth.url
            fixedHeight.url.isNotEmpty() -> fixedHeight.url
            model.images.original.url.isNotEmpty() -> model.images.original.url
            else -> null
        }
    }

    private fun hasPositiveDimensions(width: Int, height: Int): Boolean =
        isPositiveDimension(width) && isPositiveDimension(height)

    private fun isPositiveDimension(dimension: Int): Boolean =
        dimension > 0 && dimension != CoreTarget.SIZE_ORIGINAL

    private fun dimensionDifference(image: GiphyImage, width: Int, height: Int): Long {
        if (image.url.isEmpty()) {
            return Long.MAX_VALUE
        }
        return abs(width.toLong() - image.width.toLong()) +
            abs(height.toLong() - image.height.toLong())
    }

    private fun firstNonEmptyUrl(vararg urls: String): String? =
        urls.firstOrNull { it.isNotEmpty() }

    /** [CoreModelLoaderFactory] producing [GiphyModelLoader] instances. */
    class Factory : CoreModelLoaderFactory<GiphyResult, BufferedSource> {
        override fun build(
            multiFactory: CoreMultiModelLoaderFactory
        ): CoreModelLoader<GiphyResult, BufferedSource> =
            GiphyModelLoader(multiFactory.build(CoreGlideUrl::class, BufferedSource::class))

        override fun teardown() {
            // Stateless factory.
        }
    }
}

/**
 * [GlideCoreModule] registering [GiphyModelLoader] and raw `ByteArray` decoders (`BufferedSource ->
 * ByteArray` and `Path -> ByteArray`) so `glideCore.execute(ImageRequest(url, ByteArray::class))`
 * retrieves raw animated GIF bytes through `:glide-core`'s memory/disk caches and Ktor pipeline.
 */
object GiphyGlideModule : GlideCoreModule {
    override fun registerComponents(core: GlideCore, registry: CoreRegistry) {
        registry.append(GiphyResult::class, BufferedSource::class, GiphyModelLoader.Factory())
        registry.append(BufferedSource::class, ByteArray::class, BufferedSourceByteArrayDecoder())
        registry.append(Path::class, ByteArray::class, PathByteArrayDecoder())
    }
}

private class ByteArrayResource(private val bytes: ByteArray) : CoreResource<ByteArray> {
    override val resourceClass: KClass<ByteArray> = ByteArray::class

    override fun get(): ByteArray = bytes

    override val size: Int
        get() = bytes.size

    override fun recycle() {
        // GC-managed ByteArray requires no explicit disposal.
    }
}

internal class BufferedSourceByteArrayDecoder : CoreResourceDecoder<BufferedSource, ByteArray> {
    override fun handles(source: BufferedSource, options: CoreOptions): Boolean =
        try {
            !source.peek().exhausted()
        } catch (_: IOException) {
            false
        }

    override fun decode(
        source: BufferedSource,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<ByteArray>? {
        val bytes = source.readByteArray()
        return if (bytes.isEmpty()) null else ByteArrayResource(bytes)
    }
}

internal class PathByteArrayDecoder(private val fileSystem: FileSystem = platformFileSystem()) :
    CoreResourceDecoder<Path, ByteArray> {
    override fun handles(source: Path, options: CoreOptions): Boolean =
        try {
            fileSystem.metadataOrNull(source)?.isRegularFile == true
        } catch (_: IOException) {
            false
        }

    override fun decode(
        source: Path,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<ByteArray>? {
        val bytes =
            if (handles(source, options)) {
                fileSystem.read(source) { readByteArray() }
            } else {
                ByteArray(0)
            }
        return if (bytes.isEmpty()) null else ByteArrayResource(bytes)
    }
}
