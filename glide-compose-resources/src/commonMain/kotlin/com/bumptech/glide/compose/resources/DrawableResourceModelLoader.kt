package com.bumptech.glide.compose.resources

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.concurrent.ReentrantLock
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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
    private val bytesLoader: suspend (ResourceEnvironment, DrawableResource) -> ByteArray,
) : CoreModelLoader<DrawableResource, BufferedSource> {
    /**
     * Creates a [DrawableResourceModelLoader] using [getDrawableResourceBytes] and an optional
     * supervised [loadScope].
     */
    public constructor(
        loadScope: CoroutineScope? = null
    ) : this(externalLoadScope = loadScope, bytesLoader = ::getDrawableResourceBytes)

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
        val resolvedQualifiers =
            model.qualifiers ?: options.get(ComposeResourceOptions.RESOURCE_QUALIFIERS)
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
    ): CoreModelLoader.LoadData<BufferedSource> =
        CoreModelLoader.LoadData(
            sourceKey = key,
            fetcher =
                ComposeBytesFetcher(
                    resourceLabel = "DrawableResource#${key.resource.hashCode()}",
                    externalLoadScope = externalLoadScope,
                    bytesLoader = { bytesLoader(key.environment, key.resource) },
                ),
        )

    /** [CoreModelLoaderFactory] producing [DrawableResourceModelLoader] instances. */
    public class Factory : CoreModelLoaderFactory<DrawableResource, BufferedSource> {
        private val loader: DrawableResourceModelLoader

        /** Creates a [Factory] backed by [getDrawableResourceBytes]. */
        public constructor() :
            this(externalLoadScope = null, bytesLoader = ::getDrawableResourceBytes)

        internal constructor(
            loadScope: CoroutineScope
        ) : this(externalLoadScope = loadScope, bytesLoader = ::getDrawableResourceBytes)

        internal constructor(
            externalLoadScope: CoroutineScope?,
            bytesLoader: suspend (ResourceEnvironment, DrawableResource) -> ByteArray,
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
        public constructor() :
            this(externalLoadScope = null, bytesLoader = ::getDrawableResourceBytes)

        internal constructor(
            loadScope: CoroutineScope
        ) : this(externalLoadScope = loadScope, bytesLoader = ::getDrawableResourceBytes)

        internal constructor(
            externalLoadScope: CoroutineScope?,
            bytesLoader: suspend (ResourceEnvironment, DrawableResource) -> ByteArray,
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
) : CoreModelLoader<String, BufferedSource> {
    /** Creates a [ComposeResourceUriModelLoader] using the platform default URI reader. */
    public constructor(
        loadScope: CoroutineScope? = null
    ) : this(uriReader = createDefaultComposeResourceUriReader(), externalLoadScope = loadScope)

    override fun handles(model: String): Boolean = isSupportedResourceUri(model)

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
                    bytesLoader = { uriReader.readUriBytes(model) },
                ),
        )
    }

    /** [CoreModelLoaderFactory] producing [ComposeResourceUriModelLoader] instances. */
    public class Factory : CoreModelLoaderFactory<String, BufferedSource> {
        private val loader: ComposeResourceUriModelLoader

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
            loader =
                ComposeResourceUriModelLoader(
                    uriReader = uriReader,
                    externalLoadScope = externalLoadScope,
                )
        }

        override fun build(
            multiFactory: CoreMultiModelLoaderFactory
        ): CoreModelLoader<String, BufferedSource> = loader

        override fun teardown() {
            // Supervised module scope is owned and cancelled by ComposeResourcesGlideModule.
        }
    }

    public companion object {
        private const val ANDROID_ASSET_PREFIX = "file:///android_asset/"
        private const val FILE_URI_PREFIX = "file:/"
        private const val JAR_FILE_URI_PREFIX = "jar:file:"
        private const val HTTP_PREFIX = "http://"
        private const val HTTPS_PREFIX = "https://"
        private const val COMPOSE_RESOURCES_PREFIX = "composeResources/"
        private const val RELATIVE_COMPOSE_RESOURCES_PREFIX = "./composeResources/"
        private const val COMPOSE_RESOURCES_PATH_SEGMENT = "/composeResources/"

        /** Returns `true` if [uri] matches a Compose Multiplatform local/packaged resource URI. */
        public fun isSupportedResourceUri(uri: String): Boolean {
            val isLocalScheme =
                uri.startsWith(ANDROID_ASSET_PREFIX, ignoreCase = true) ||
                    uri.startsWith(FILE_URI_PREFIX, ignoreCase = true) ||
                    uri.startsWith(JAR_FILE_URI_PREFIX, ignoreCase = true)
            val isRelativePath =
                uri.startsWith(COMPOSE_RESOURCES_PREFIX) ||
                    uri.startsWith(RELATIVE_COMPOSE_RESOURCES_PREFIX)
            val isServedComposeResource =
                (uri.startsWith(HTTP_PREFIX, ignoreCase = true) ||
                    uri.startsWith(HTTPS_PREFIX, ignoreCase = true)) &&
                    uri.contains(COMPOSE_RESOURCES_PATH_SEGMENT)
            return isLocalScheme || isRelativePath || isServedComposeResource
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
) : CoreDataFetcher<BufferedSource> {
    private val stateLock = ReentrantLock()
    private val cancelled = AtomicBoolean(false)
    private var activeJob: Job? = null
    private var activeSource: BufferedSource? = null
    private var ownedScope: CoroutineScope? = null

    override val dataClass: KClass<BufferedSource> = BufferedSource::class

    override val dataSource: CoreDataSource = CoreDataSource.LOCAL

    @Suppress("TooGenericExceptionCaught")
    override fun loadData(
        priority: CorePriority,
        callback: CoreDataFetcher.DataCallback<in BufferedSource>,
    ) {
        if (cancelled.value) {
            return
        }
        val scope = resolveLoadScope()
        val launchedJob =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val bytes = bytesLoader()
                    ComposeResourceFormatDetector.requireRasterBytes(bytes, resourceLabel)
                    val buffer = Buffer().write(bytes)
                    val shouldDeliver =
                        stateLock.withLocalLock {
                            if (cancelled.value) {
                                false
                            } else {
                                activeSource = buffer
                                true
                            }
                        }
                    if (shouldDeliver) {
                        callback.onDataReady(buffer)
                    } else {
                        closeSourceQuietly(buffer)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!cancelled.value) {
                        callback.onLoadFailed(e)
                    }
                }
            }

        val shouldStart =
            stateLock.withLocalLock {
                if (cancelled.value) {
                    false
                } else {
                    activeJob = launchedJob
                    true
                }
            }
        if (shouldStart) {
            launchedJob.start()
        } else {
            launchedJob.cancel()
        }
    }

    override fun cleanup() {
        var sourceToClose: BufferedSource? = null
        var scopeToCancel: CoroutineScope? = null
        stateLock.withLocalLock {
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
        stateLock.withLocalLock {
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
        return stateLock.withLocalLock {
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

internal inline fun <T> ReentrantLock.withLocalLock(action: () -> T): T {
    lock()
    try {
        return action()
    } finally {
        unlock()
    }
}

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
