package com.bumptech.glide.core.load.model

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.data.HttpUrlConnectionDataFetcher
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import okio.BufferedSource
import okio.Path

/**
 * Default JVM / Android [CoreModelLoader] translating [CoreGlideUrl] into a [BufferedSource] via
 * [HttpUrlConnectionDataFetcher].
 */
public class HttpUrlConnectionModelLoader(
    private val defaultTimeoutMs: Int = HttpUrlConnectionDataFetcher.DEFAULT_TIMEOUT_MS,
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
                HttpUrlConnectionDataFetcher(
                    glideUrl = model,
                    timeoutMs = timeoutMs,
                    stripSensitiveHeadersOnCrossOriginRedirects =
                        stripSensitiveHeadersOnCrossOriginRedirects,
                ),
        )
    }

    /** [CoreModelLoaderFactory] producing [HttpUrlConnectionModelLoader] instances. */
    public class Factory(
        private val defaultTimeoutMs: Int = HttpUrlConnectionDataFetcher.DEFAULT_TIMEOUT_MS,
        private val stripSensitiveHeadersOnCrossOriginRedirects: Boolean = true,
    ) : CoreModelLoaderFactory<CoreGlideUrl, BufferedSource> {
        private val loader =
            HttpUrlConnectionModelLoader(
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
         * Request option controlling connect and read timeout in milliseconds, matching Glide's
         * `HttpGlideUrlLoader.TIMEOUT`.
         */
        public val TIMEOUT: CoreOption<Int> =
            CoreOption.memory(
                "com.bumptech.glide.load.model.stream.HttpGlideUrlLoader.Timeout",
                HttpUrlConnectionDataFetcher.DEFAULT_TIMEOUT_MS,
            )
    }
}

/**
 * Convenience [CoreModelLoader] handling `http://` and `https://` [String] URLs by wrapping them in
 * [CoreGlideUrl] and delegating to [HttpUrlConnectionModelLoader].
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

/**
 * Passthrough [CoreModelLoader] for local filesystem [Path] models backed by an existing regular
 * file (`path.toFile().isFile`), enabling zero-copy direct file decoding from disk cache snapshots
 * while cleanly deferring to stream fallbacks for virtual/in-memory filesystems.
 */
public class ExistingFilePathModelLoader : CoreModelLoader<Path, Path> {
    override fun handles(model: Path): Boolean = model.toFile().isFile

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

    /** [CoreModelLoaderFactory] producing [ExistingFilePathModelLoader] instances. */
    public class Factory : CoreModelLoaderFactory<Path, Path> {
        private val loader = ExistingFilePathModelLoader()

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
