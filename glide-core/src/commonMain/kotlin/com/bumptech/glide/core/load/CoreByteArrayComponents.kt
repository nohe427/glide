package com.bumptech.glide.core.load

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import okio.Buffer
import okio.BufferedSource
import okio.FileSystem
import okio.Path

internal fun CoreRegistry.registerDefaultByteArrayComponents(fileSystem: FileSystem? = null) {
    append(ByteArray::class, ByteArray::class, CoreByteArrayModelLoader.byteArrayFactory())
    append(
        ByteArray::class,
        BufferedSource::class,
        CoreByteArrayModelLoader.bufferedSourceFactory(),
    )
    append(BufferedSource::class, ByteArray::class, BufferedSourceToByteArrayDecoder())
    append(ByteArray::class, ByteArray::class, ByteArrayToByteArrayDecoder())
    if (fileSystem != null) {
        append(Path::class, ByteArray::class, CorePathToByteArrayDecoder(fileSystem))
    }
}

/**
 * Default [CoreModelLoader] that adapts in-memory [ByteArray] models into [Data] via [converter]
 * (matching legacy `ByteArrayLoader` with [CoreDataSource.LOCAL] semantics).
 */
internal class CoreByteArrayModelLoader<Data : Any>(
    private val dataClass: KClass<Data>,
    private val converter: (ByteArray) -> Data,
) : CoreModelLoader<ByteArray, Data> {
    override fun buildLoadData(
        model: ByteArray,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreModelLoader.LoadData<Data> =
        CoreModelLoader.LoadData(
            sourceKey = CoreObjectKey(model),
            fetcher = ByteArrayDataFetcher(model, dataClass, converter),
        )

    override fun handles(model: ByteArray): Boolean = true

    internal class Factory<Data : Any>(
        private val dataClass: KClass<Data>,
        private val converter: (ByteArray) -> Data,
    ) : CoreModelLoaderFactory<ByteArray, Data> {
        private val loader = CoreByteArrayModelLoader(dataClass, converter)

        override fun build(
            multiFactory: CoreMultiModelLoaderFactory
        ): CoreModelLoader<ByteArray, Data> = loader

        override fun teardown() = Unit
    }

    private class ByteArrayDataFetcher<Data : Any>(
        private val model: ByteArray,
        override val dataClass: KClass<Data>,
        private val converter: (ByteArray) -> Data,
    ) : CoreDataFetcher<Data> {
        override fun loadData(
            priority: CorePriority,
            callback: CoreDataFetcher.DataCallback<in Data>,
        ) {
            callback.onDataReady(converter(model))
        }

        override fun cleanup() = Unit

        override fun cancel() = Unit

        override val dataSource: CoreDataSource = CoreDataSource.LOCAL
    }

    internal companion object {
        fun byteArrayFactory(): CoreModelLoaderFactory<ByteArray, ByteArray> =
            Factory(ByteArray::class) { it }

        fun bufferedSourceFactory(): CoreModelLoaderFactory<ByteArray, BufferedSource> =
            Factory(BufferedSource::class) { bytes -> Buffer().write(bytes) }
    }
}

/** [CoreResource] wrapping a decoded [ByteArray] payload. */
internal class ByteArrayResource(private val bytes: ByteArray) : CoreResource<ByteArray> {
    override val resourceClass: KClass<ByteArray> = ByteArray::class

    override fun get(): ByteArray = bytes

    override val size: Int = bytes.size

    override fun recycle() = Unit
}

/** [CoreResourceDecoder] draining a non-empty [BufferedSource] into a [ByteArrayResource]. */
internal class BufferedSourceToByteArrayDecoder : CoreResourceDecoder<BufferedSource, ByteArray> {
    override fun handles(source: BufferedSource, options: CoreOptions): Boolean =
        !source.peek().exhausted()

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

/** [CoreResourceDecoder] copying a non-empty raw [ByteArray] into a [ByteArrayResource]. */
internal class ByteArrayToByteArrayDecoder : CoreResourceDecoder<ByteArray, ByteArray> {
    override fun handles(source: ByteArray, options: CoreOptions): Boolean = source.isNotEmpty()

    override fun decode(
        source: ByteArray,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<ByteArray>? = if (source.isEmpty()) null else ByteArrayResource(source.copyOf())
}

/**
 * [CoreResourceDecoder] reading a regular file [Path] on [fileSystem] into a [ByteArrayResource].
 */
internal class CorePathToByteArrayDecoder(private val fileSystem: FileSystem) :
    CoreResourceDecoder<Path, ByteArray> {
    override fun handles(source: Path, options: CoreOptions): Boolean =
        fileSystem.metadataOrNull(source)?.isRegularFile == true

    override fun decode(
        source: Path,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<ByteArray>? {
        if (fileSystem.metadataOrNull(source)?.isRegularFile != true) {
            return null
        }
        val bytes = fileSystem.read(source) { readByteArray() }
        return if (bytes.isEmpty()) null else ByteArrayResource(bytes)
    }
}
