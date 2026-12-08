package com.bumptech.glide.compose.resources

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.cache.Sha256Digest
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.coroutines.cancellation.CancellationException
import kotlin.reflect.KClass
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okio.Buffer
import okio.BufferedSource
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.InternalResourceApi
import org.jetbrains.compose.resources.ResourceEnvironment
import org.jetbrains.compose.resources.getDrawableResourceBytes
import org.jetbrains.compose.resources.getSystemResourceEnvironment
import org.jetbrains.compose.resources.readResourceBytes

/**
 * Multiplatform [CoreModelLoader] resolving Compose Multiplatform [DrawableResource] models into
 * encoded [BufferedSource] streams asynchronously off the UI thread.
 *
 * Uses [ComposeResourceOptions.RESOURCE_ENVIRONMENT] / [ComposeResourceOptions.RESOURCE_QUALIFIERS]
 * when supplied by a Compose request manager, or falls back to [getSystemResourceEnvironment] when
 * [DrawableResource] is passed directly without wrapping. Detects XML vector `.xml` drawables and
 * fails with [XmlVectorResourceException] so callers receive a clear diagnostic instead of a silent
 * raster decode failure.
 */
public class DrawableResourceModelLoader
internal constructor(
    private val externalLoadScope: CoroutineScope?,
    private val bytesLoader: (suspend (ResourceEnvironment, DrawableResource) -> ByteArray)? = null,
) : CoreModelLoader<DrawableResource, BufferedSource> {
    /**
     * Creates a [DrawableResourceModelLoader] using [getDrawableResourceBytes] and an optional
     * supervised [loadScope].
     */
    public constructor(
        loadScope: CoroutineScope? = null
    ) : this(externalLoadScope = loadScope, bytesLoader = null)

    override fun handles(model: DrawableResource): Boolean = true

    override fun buildLoadData(
        model: DrawableResource,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreModelLoader.LoadData<BufferedSource> {
        val optionEnvironment = options.get(ComposeResourceOptions.RESOURCE_ENVIRONMENT)
        val resolvedEnvironment = optionEnvironment ?: getSystemResourceEnvironment()
        val resolvedQualifiers =
            options.get(ComposeResourceOptions.RESOURCE_QUALIFIERS)
                ?: resolveQualifiersFromEnvironment(resolvedEnvironment)
                ?: if (optionEnvironment == null) {
                    currentSystemDrawableResourceQualifiers()
                } else {
                    null
                }
        val key =
            DrawableResourceKey(
                resource = model,
                environment = resolvedEnvironment,
                qualifiers = resolvedQualifiers,
            )
        return buildLoadDataForKey(key)
    }

    /**
     * Builds [CoreModelLoader.LoadData] for an explicit [DrawableResourceModel] carrying its
     * remembered [ResourceEnvironment] and [DrawableResourceQualifiers].
     */
    public fun buildLoadData(
        model: DrawableResourceModel,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreModelLoader.LoadData<BufferedSource> {
        val optionEnvironment = options.get(ComposeResourceOptions.RESOURCE_ENVIRONMENT)
        val optionQualifiers =
            if (optionEnvironment == null || optionEnvironment == model.environment) {
                options.get(ComposeResourceOptions.RESOURCE_QUALIFIERS)
            } else {
                null
            }
        val resolvedQualifiers =
            model.qualifiers
                ?: resolveQualifiersFromEnvironment(model.environment)
                ?: optionQualifiers
        val key =
            DrawableResourceKey(
                resource = model.resource,
                environment = model.environment,
                qualifiers = resolvedQualifiers,
            )
        return buildLoadDataForKey(key)
    }

    private fun buildLoadDataForKey(
        key: DrawableResourceKey
    ): CoreModelLoader.LoadData<BufferedSource> {
        val resourceLabel =
            key.resourceIdentity?.id ?: "DrawableResource#${key.resource.hashCode()}"
        return CoreModelLoader.LoadData(
            sourceKey = key,
            fetcher =
                ComposeBytesFetcher(
                    resourceLabel = resourceLabel,
                    externalLoadScope = externalLoadScope,
                    bytesLoader = {
                        bytesLoader?.invoke(key.environment, key.resource)
                            ?: getDrawableResourceBytes(key.environment, key.resource)
                    },
                ),
        )
    }

    /** [CoreModelLoaderFactory] producing [DrawableResourceModelLoader] instances. */
    public class Factory : CoreModelLoaderFactory<DrawableResource, BufferedSource> {
        private val loader: DrawableResourceModelLoader

        /** Creates a [Factory] backed by [getDrawableResourceBytes]. */
        public constructor() : this(externalLoadScope = null, bytesLoader = null)

        internal constructor(
            loadScope: CoroutineScope
        ) : this(externalLoadScope = loadScope, bytesLoader = null)

        internal constructor(
            externalLoadScope: CoroutineScope?,
            bytesLoader: (suspend (ResourceEnvironment, DrawableResource) -> ByteArray)?,
        ) {
            loader =
                DrawableResourceModelLoader(
                    externalLoadScope = externalLoadScope,
                    bytesLoader = bytesLoader,
                )
        }

        override fun build(
            multiFactory: CoreMultiModelLoaderFactory
        ): CoreModelLoader<DrawableResource, BufferedSource> = loader

        override fun teardown() {
            // Supervised module scope is owned and cancelled by ComposeResourcesGlideModule.
        }
    }
}

/**
 * [CoreModelLoader] adapting [DrawableResourceModel] instances to [DrawableResourceModelLoader].
 */
public class DrawableResourceWrapperModelLoader(private val delegate: DrawableResourceModelLoader) :
    CoreModelLoader<DrawableResourceModel, BufferedSource> {
    override fun handles(model: DrawableResourceModel): Boolean = true

    override fun buildLoadData(
        model: DrawableResourceModel,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreModelLoader.LoadData<BufferedSource> =
        delegate.buildLoadData(model = model, width = width, height = height, options = options)

    /** [CoreModelLoaderFactory] producing [DrawableResourceWrapperModelLoader] instances. */
    public class Factory : CoreModelLoaderFactory<DrawableResourceModel, BufferedSource> {
        private val loader: DrawableResourceWrapperModelLoader

        /** Creates a [Factory] backed by [getDrawableResourceBytes]. */
        public constructor() : this(externalLoadScope = null, bytesLoader = null)

        internal constructor(
            loadScope: CoroutineScope
        ) : this(externalLoadScope = loadScope, bytesLoader = null)

        internal constructor(
            externalLoadScope: CoroutineScope?,
            bytesLoader: (suspend (ResourceEnvironment, DrawableResource) -> ByteArray)?,
        ) {
            loader =
                DrawableResourceWrapperModelLoader(
                    DrawableResourceModelLoader(
                        externalLoadScope = externalLoadScope,
                        bytesLoader = bytesLoader,
                    )
                )
        }

        override fun build(
            multiFactory: CoreMultiModelLoaderFactory
        ): CoreModelLoader<DrawableResourceModel, BufferedSource> = loader

        override fun teardown() {
            // Supervised module scope is owned and cancelled by ComposeResourcesGlideModule.
        }
    }
}

/**
 * [CoreModelLoader] loading Compose Resource URI strings produced by `Res.getUri(...)` (such as
 * `file:///android_asset/...`, `file:/...`, `jar:file:...`, and `composeResources/...` paths) into
 * [BufferedSource] streams asynchronously off the UI thread.
 *
 * HTTP/HTTPS URIs produced by `Res.getUri(...)` on WasmJs continue to route through `:glide-core`'s
 * `HttpUrlStringModelLoader` (or `:glide-ktor`).
 */
public class ComposeResourceUriModelLoader
internal constructor(
    private val uriReader: ComposeResourceUriReader,
    private val externalLoadScope: CoroutineScope?,
    private val allowHttpFallback: Boolean = false,
) : CoreModelLoader<String, BufferedSource> {
    /** Creates a [ComposeResourceUriModelLoader] using the platform default URI reader. */
    public constructor(
        loadScope: CoroutineScope? = null
    ) : this(
        uriReader = createDefaultComposeResourceUriReader(),
        externalLoadScope = loadScope,
        allowHttpFallback = false,
    )

    override fun handles(model: String): Boolean =
        isSupportedResourceUri(model) ||
            isPlatformSupportedComposeResourceUri(model) ||
            (allowHttpFallback && ComposeResourceUriPatterns.isHttpComposeResourceUri(model))

    override fun buildLoadData(
        model: String,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreModelLoader.LoadData<BufferedSource>? {
        if (!handles(model)) {
            return null
        }
        return CoreModelLoader.LoadData(
            sourceKey = CoreObjectKey(model),
            fetcher =
                ComposeBytesFetcher(
                    resourceLabel = model,
                    externalLoadScope = externalLoadScope,
                    dataSource = resolveUriDataSource(model),
                    bytesLoader = { uriReader.readUriBytes(model) },
                ),
        )
    }

    /** [CoreModelLoaderFactory] producing [ComposeResourceUriModelLoader] instances. */
    public class Factory : CoreModelLoaderFactory<String, BufferedSource> {
        private val uriReader: ComposeResourceUriReader
        private val externalLoadScope: CoroutineScope?

        /** Creates a [Factory] backed by the platform default URI reader. */
        public constructor() :
            this(uriReader = createDefaultComposeResourceUriReader(), externalLoadScope = null)

        internal constructor(
            loadScope: CoroutineScope,
            uriReader: ComposeResourceUriReader = createDefaultComposeResourceUriReader(),
        ) : this(uriReader = uriReader, externalLoadScope = loadScope)

        internal constructor(
            uriReader: ComposeResourceUriReader,
            externalLoadScope: CoroutineScope?,
        ) {
            this.uriReader = uriReader
            this.externalLoadScope = externalLoadScope
        }

        override fun build(
            multiFactory: CoreMultiModelLoaderFactory
        ): CoreModelLoader<String, BufferedSource> {
            val allowHttpFallback =
                supportsHttpComposeResourceFallback() && !hasHttpStringLoader(multiFactory)
            return ComposeResourceUriModelLoader(
                uriReader = uriReader,
                externalLoadScope = externalLoadScope,
                allowHttpFallback = allowHttpFallback,
            )
        }

        override fun teardown() {
            // Supervised module scope is owned and cancelled by ComposeResourcesGlideModule.
        }
    }

    public companion object {
        private const val HTTP_FALLBACK_PROBE = "http://localhost/composeResources/probe.png"
        private const val HTTPS_FALLBACK_PROBE = "https://localhost/composeResources/probe.png"

        /**
         * Returns `true` if [uri] matches a Compose Multiplatform local/packaged resource URI.
         *
         * HTTP/HTTPS URLs (even containing `/composeResources/`) and general non-Compose `file:/`
         * URIs return `false` so they route through `:glide-core` / `:glide-ktor` loaders.
         */
        public fun isSupportedResourceUri(uri: String): Boolean {
            val trimmed = uri.trim()
            if (trimmed.isEmpty()) {
                return false
            }
            return ComposeResourceUriPatterns.isAndroidAssetUri(trimmed) ||
                ComposeResourceUriPatterns.isComposeFileUri(trimmed) ||
                ComposeResourceUriPatterns.isComposeJarUri(trimmed) ||
                ComposeResourceUriPatterns.isRelativeComposeResourcePath(trimmed)
        }

        private fun resolveUriDataSource(uri: String): CoreDataSource =
            if (ComposeResourceUriPatterns.isHttpUri(uri)) {
                CoreDataSource.REMOTE
            } else {
                CoreDataSource.LOCAL
            }

        @Suppress("SwallowedException")
        private fun hasHttpStringLoader(multiFactory: CoreMultiModelLoaderFactory): Boolean =
            try {
                val otherLoader = multiFactory.build(String::class, BufferedSource::class)
                otherLoader.handles(HTTP_FALLBACK_PROBE) ||
                    otherLoader.handles(HTTPS_FALLBACK_PROBE)
            } catch (_: com.bumptech.glide.core.CoreRegistry.MissingComponentException) {
                false
            }
    }
}

/**
 * [CoreModelLoader] adapting raw [ByteArray] payloads (such as bytes obtained from
 * `Res.readBytes(...)` or `getDrawableResourceBytes(...)`) into [BufferedSource] for platform
 * raster decoders while rejecting XML vector payloads with [XmlVectorResourceException].
 */
public class ComposeResourceByteArrayModelLoader : CoreModelLoader<ByteArray, BufferedSource> {
    override fun handles(model: ByteArray): Boolean = true

    override fun buildLoadData(
        model: ByteArray,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreModelLoader.LoadData<BufferedSource> =
        CoreModelLoader.LoadData(
            sourceKey = ByteArrayResourceKey.fromBytes(model),
            fetcher = ByteArrayBufferedSourceFetcher(model),
        )

    /** [CoreModelLoaderFactory] producing [ComposeResourceByteArrayModelLoader] instances. */
    public class Factory : CoreModelLoaderFactory<ByteArray, BufferedSource> {
        private val loader = ComposeResourceByteArrayModelLoader()

        override fun build(
            multiFactory: CoreMultiModelLoaderFactory
        ): CoreModelLoader<ByteArray, BufferedSource> = loader

        override fun teardown() {
            // Stateless loader.
        }
    }
}

private class ByteArrayBufferedSourceFetcher(private val bytes: ByteArray) :
    CoreDataFetcher<BufferedSource> {
    private var activeSource: BufferedSource? = null

    override val dataClass: KClass<BufferedSource> = BufferedSource::class

    override val dataSource: CoreDataSource = CoreDataSource.LOCAL

    override fun loadData(
        priority: CorePriority,
        callback: CoreDataFetcher.DataCallback<in BufferedSource>,
    ) {
        try {
            ComposeResourceFormatDetector.requireRasterBytes(
                bytes = bytes,
                resourceLabel = "ByteArray(${bytes.size} bytes)",
            )
            val buffer = Buffer().write(bytes)
            activeSource = buffer
            callback.onDataReady(buffer)
        } catch (e: IllegalArgumentException) {
            callback.onLoadFailed(e)
        }
    }

    override fun cleanup() {
        closeSourceQuietly(activeSource)
        activeSource = null
    }

    override fun cancel() {
        cleanup()
    }
}

private class ByteArrayResourceKey(private val byteCount: Int, private val sha256: ByteArray) :
    CoreKey {
    override fun updateDiskCacheKey(digest: KeyDigest) {
        digest.updateUtf8(KEY_PREFIX)
        digest.updateInt(byteCount)
        digest.update(sha256)
    }

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is ByteArrayResourceKey &&
                byteCount == other.byteCount &&
                sha256.contentEquals(other.sha256))

    override fun hashCode(): Int = HASH_MULTIPLIER * byteCount + sha256.contentHashCode()

    override fun toString(): String = "ByteArrayResourceKey(bytes=$byteCount)"

    companion object {
        private const val HASH_MULTIPLIER = 31
        private const val KEY_PREFIX = "com.bumptech.glide.compose.resources.ByteArrayResourceKey:"

        fun fromBytes(bytes: ByteArray): ByteArrayResourceKey {
            val sha256 = Sha256Digest().apply { update(bytes) }.digest()
            return ByteArrayResourceKey(byteCount = bytes.size, sha256 = sha256)
        }
    }
}

private class ComposeBytesFetcher(
    private val resourceLabel: String,
    private val externalLoadScope: CoroutineScope?,
    private val bytesLoader: suspend () -> ByteArray,
    override val dataSource: CoreDataSource = CoreDataSource.LOCAL,
) : CoreDataFetcher<BufferedSource> {
    private val stateLock = ReentrantLock()
    private val cancelled = AtomicBoolean(false)
    private var callbackDelivered = false
    private var activeJob: Job? = null
    private var activeSource: BufferedSource? = null
    private var ownedScope: CoroutineScope? = null

    override val dataClass: KClass<BufferedSource> = BufferedSource::class

    @Suppress("TooGenericExceptionCaught")
    override fun loadData(
        priority: CorePriority,
        callback: CoreDataFetcher.DataCallback<in BufferedSource>,
    ) {
        if (cancelled.value) {
            return
        }
        val scope = resolveLoadScope()
        if (!scope.isActive) {
            notifyLoadFailedOnce(
                callback,
                CancellationException("Compose resource load scope inactive"),
            )
            return
        }
        val launchedJob =
            scope.launch {
                try {
                    val bytes = bytesLoader()
                    ComposeResourceFormatDetector.requireRasterBytes(bytes, resourceLabel)
                    val buffer = Buffer().write(bytes)
                    val deliver =
                        stateLock.withLock {
                            if (cancelled.value || callbackDelivered) {
                                false
                            } else {
                                callbackDelivered = true
                                activeSource = buffer
                                true
                            }
                        }
                    if (deliver) {
                        callback.onDataReady(buffer)
                    } else {
                        closeSourceQuietly(buffer)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    notifyLoadFailedOnce(callback, t)
                }
            }
        launchedJob.invokeOnCompletion { cause ->
            if (cause != null) {
                notifyLoadFailedOnce(callback, cause)
            }
        }
        val keepJob =
            stateLock.withLock {
                if (cancelled.value) {
                    false
                } else {
                    activeJob = launchedJob
                    true
                }
            }
        if (!keepJob) {
            launchedJob.cancel()
        }
    }

    private fun notifyLoadFailedOnce(
        callback: CoreDataFetcher.DataCallback<in BufferedSource>,
        throwable: Throwable,
    ) {
        val shouldDeliver =
            stateLock.withLock {
                if (cancelled.value || callbackDelivered) {
                    false
                } else {
                    callbackDelivered = true
                    true
                }
            }
        if (shouldDeliver) {
            val failure =
                (throwable as? Exception)
                    ?: RuntimeException("Compose resource load failed", throwable)
            callback.onLoadFailed(failure)
        }
    }

    override fun cleanup() {
        var sourceToClose: BufferedSource? = null
        var scopeToCancel: CoroutineScope? = null
        stateLock.withLock {
            sourceToClose = activeSource
            activeSource = null
            scopeToCancel = ownedScope
            ownedScope = null
        }
        closeSourceQuietly(sourceToClose)
        scopeToCancel?.cancel()
    }

    override fun cancel() {
        cancelled.value = true
        var jobToCancel: Job? = null
        var sourceToClose: BufferedSource? = null
        var scopeToCancel: CoroutineScope? = null
        stateLock.withLock {
            jobToCancel = activeJob
            activeJob = null
            sourceToClose = activeSource
            activeSource = null
            scopeToCancel = ownedScope
            ownedScope = null
        }
        jobToCancel?.cancel()
        closeSourceQuietly(sourceToClose)
        scopeToCancel?.cancel()
    }

    private fun resolveLoadScope(): CoroutineScope {
        if (externalLoadScope != null) {
            return externalLoadScope
        }
        return stateLock.withLock {
            val existing = ownedScope
            if (existing != null) {
                existing
            } else {
                val created =
                    CoroutineScope(SupervisorJob() + GlideDispatchers.default().sourceDispatcher)
                ownedScope = created
                created
            }
        }
    }
}

@OptIn(InternalResourceApi::class)
internal suspend fun readComposeResourcePathBytes(path: String): ByteArray = readResourceBytes(path)

@Suppress("TooGenericExceptionCaught")
private fun closeSourceQuietly(source: BufferedSource?) {
    if (source != null) {
        try {
            source.close()
        } catch (_: Exception) {
            // Best-effort close.
        }
    }
}
