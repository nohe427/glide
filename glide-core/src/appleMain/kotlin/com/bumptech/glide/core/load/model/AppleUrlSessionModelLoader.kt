package com.bumptech.glide.core.load.model

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.data.AppleUrlSessionDataFetcher
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import okio.BufferedSource
import okio.FileSystem
import okio.Path

/**
 * Default Apple [CoreModelLoader] translating [CoreGlideUrl] into a [BufferedSource] via
 * [AppleUrlSessionDataFetcher].
 */
public class AppleUrlSessionModelLoader(
    private val defaultTimeoutMs: Int = AppleUrlSessionDataFetcher.DEFAULT_TIMEOUT_MS,
    private val stripSensitiveHeadersOnCrossOriginRedirects: Boolean = true,
) : CoreModelLoader<CoreGlideUrl, BufferedSource> {
    override fun handles(model: CoreGlideUrl): Boolean = true

    override fun buildLoadData(
        model: CoreGlideUrl,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreModelLoader.LoadData<BufferedSource> {
        val timeoutMs = options.get(TIMEOUT) ?: defaultTimeoutMs
        return CoreModelLoader.LoadData(
            sourceKey = model,
            fetcher =
                AppleUrlSessionDataFetcher(
                    glideUrl = model,
                    timeoutMs = timeoutMs,
                    stripSensitiveHeadersOnCrossOriginRedirects =
                        stripSensitiveHeadersOnCrossOriginRedirects,
                ),
        )
    }

    /** [CoreModelLoaderFactory] producing [AppleUrlSessionModelLoader] instances. */
    public class Factory(
        private val defaultTimeoutMs: Int = AppleUrlSessionDataFetcher.DEFAULT_TIMEOUT_MS,
        private val stripSensitiveHeadersOnCrossOriginRedirects: Boolean = true,
    ) : CoreModelLoaderFactory<CoreGlideUrl, BufferedSource> {
        private val loader =
            AppleUrlSessionModelLoader(
                defaultTimeoutMs = defaultTimeoutMs,
                stripSensitiveHeadersOnCrossOriginRedirects =
                    stripSensitiveHeadersOnCrossOriginRedirects,
            )

        override fun build(
            multiFactory: CoreMultiModelLoaderFactory
        ): CoreModelLoader<CoreGlideUrl, BufferedSource> = loader

        override fun teardown() {
            // Stateless loader.
        }
    }

    public companion object {
        /**
         * Request option controlling request timeout in milliseconds, matching Glide's
         * `HttpGlideUrlLoader.TIMEOUT`.
         */
        public val TIMEOUT: CoreOption<Int> =
            CoreOption.memory(
                "com.bumptech.glide.load.model.stream.HttpGlideUrlLoader.Timeout",
                AppleUrlSessionDataFetcher.DEFAULT_TIMEOUT_MS,
            )
    }
}

/**
 * Passthrough [CoreModelLoader] for local filesystem [Path] models backed by an existing regular
 * file on [FileSystem.SYSTEM], enabling zero-copy `CGImageSourceCreateWithURL` decoding from disk
 * cache snapshots while cleanly deferring to stream fallbacks for virtual filesystems.
 */
public class AppleExistingFilePathModelLoader : CoreModelLoader<Path, Path> {
    override fun handles(model: Path): Boolean =
        FileSystem.SYSTEM.metadataOrNull(model)?.isRegularFile == true

    override fun buildLoadData(
        model: Path,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreModelLoader.LoadData<Path>? {
        if (!handles(model)) {
            return null
        }
        return CoreModelLoader.LoadData(
            sourceKey = CoreObjectKey(model),
            fetcher = PassthroughPathFetcher(model),
        )
    }

    /** [CoreModelLoaderFactory] producing [AppleExistingFilePathModelLoader] instances. */
    public class Factory : CoreModelLoaderFactory<Path, Path> {
        private val loader = AppleExistingFilePathModelLoader()

        override fun build(multiFactory: CoreMultiModelLoaderFactory): CoreModelLoader<Path, Path> =
            loader

        override fun teardown() {
            // Stateless loader.
        }
    }

    private class PassthroughPathFetcher(private val path: Path) : CoreDataFetcher<Path> {
        override fun loadData(
            priority: CorePriority,
            callback: CoreDataFetcher.DataCallback<in Path>,
        ) {
            callback.onDataReady(path)
        }

        override fun cleanup() {
            // No open handles.
        }

        override fun cancel() {
            // Synchronous passthrough.
        }

        override val dataClass: KClass<Path> = Path::class
        override val dataSource: CoreDataSource = CoreDataSource.LOCAL
    }
}
