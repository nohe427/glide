@file:Suppress("TooManyFunctions")

package com.bumptech.glide.samples.kmpflickr

import androidx.compose.runtime.Composable
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.core.CoreMemoryCategory
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.MemoryPressure
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.samples.kmpflickr.api.FlickrFixtures
import com.bumptech.glide.samples.kmpflickr.api.FlickrPhotoFixture
import com.bumptech.glide.samples.kmpflickr.api.FlickrPhotoSearchService
import com.bumptech.glide.samples.kmpflickr.api.FlickrRequestTracker
import com.bumptech.glide.samples.kmpflickr.api.createOfflineFlickrMockEngine
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineCapability
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.utils.io.InternalAPI
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import okio.IOException

private const val HTTPS_SCHEME = "https"

/** Platform context required to initialize platform-default [GlideCore] pipelines. */
interface FlickrPlatformContext

/** Remembers a platform-appropriate [FlickrPlatformContext] in Compose. */
@Composable expect fun rememberFlickrPlatformContext(): FlickrPlatformContext

/**
 * Returns a [FlickrPlatformContext] with mode-isolated disk cache storage so Offline and Live
 * clients never open overlapping caches on the same directory.
 */
internal expect fun FlickrPlatformContext.isolatedForMode(
    isOfflineMode: Boolean
): FlickrPlatformContext

/** Creates a live platform-native Ktor [HttpClientEngine] (CIO on Android and Desktop JVM). */
expect fun createPlatformHttpClientEngine(): HttpClientEngine

/** Creates a live platform-native Ktor [HttpClient]. */
fun createPlatformHttpClient(): HttpClient = HttpClient(createPlatformHttpClientEngine())

/**
 * Wraps this [HttpClientEngine] so non-HTTPS requests (including initial `http://` URLs and
 * `https://` -> `http://` redirects) are rejected before invoking [HttpClientEngine.execute].
 */
internal fun HttpClientEngine.requireHttpsEngine(): HttpClientEngine =
    HttpsOnlyHttpClientEngine(this)

private class HttpsOnlyHttpClientEngine(private val delegate: HttpClientEngine) : HttpClientEngine {
    override val dispatcher: CoroutineDispatcher
        get() = delegate.dispatcher

    override val config: HttpClientEngineConfig
        get() = delegate.config

    override val supportedCapabilities: Set<HttpClientEngineCapability<*>>
        get() = delegate.supportedCapabilities

    override val coroutineContext: CoroutineContext
        get() = delegate.coroutineContext

    @InternalAPI
    override suspend fun execute(data: HttpRequestData): HttpResponseData {
        val protocol = data.url.protocol.name
        if (!protocol.equals(HTTPS_SCHEME, ignoreCase = true)) {
            throw IOException(
                "Cleartext or non-HTTPS traffic ($protocol) to ${data.url.host} is not " +
                    "permitted: HTTPS is required"
            )
        }
        if (data.url.host.isBlank()) {
            throw IOException("Non-HTTPS or hostless URL is not permitted: HTTPS host required")
        }
        return delegate.execute(data)
    }

    override fun close() {
        delegate.close()
    }
}

/** Creates an offline Ktor [HttpClient] backed by [createOfflineFlickrMockEngine]. */
@Suppress("LongParameterList")
fun createOfflineFlickrHttpClient(
    catalog: List<FlickrPhotoFixture> = FlickrFixtures.defaultCatalog(),
    tracker: FlickrRequestTracker? = null,
    responseDelayMillis: Long = 0L,
    apiDelayMillis: Long = responseDelayMillis,
    thumbnailDelayMillis: Long = responseDelayMillis,
    fullResDelayMillis: Long = responseDelayMillis,
): HttpClient =
    HttpClient(
        createOfflineFlickrMockEngine(
            catalog = catalog,
            tracker = tracker,
            responseDelayMillis = responseDelayMillis,
            apiDelayMillis = apiDelayMillis,
            thumbnailDelayMillis = thumbnailDelayMillis,
            fullResDelayMillis = fullResDelayMillis,
        )
    )

/**
 * Creates a [GlideCore] instance configured with platform defaults (`withAndroidDefaults` or
 * `withJvmDefaults`), `:glide-ktor`'s `installKtor(httpClient)`, `:glide-compose-resources`'s
 * `installComposeResources(...)`, and [com.bumptech.glide.samples.kmpflickr.api.FlickrModelLoader].
 */
expect fun createFlickrGlideCore(
    platformContext: FlickrPlatformContext,
    httpClient: HttpClient,
    closeClientOnShutdown: Boolean = false,
): GlideCore

/**
 * Creates a [GlideRequestManager] backed by [createFlickrGlideCore] using an existing [httpClient].
 */
fun createFlickrGlideRequestManager(
    platformContext: FlickrPlatformContext,
    httpClient: HttpClient,
    defaultConfig: RequestConfig = RequestConfig.DEFAULT,
    closeClientOnShutdown: Boolean = false,
): GlideRequestManager =
    GlideRequestManager(
        glideCore =
            createFlickrGlideCore(
                platformContext = platformContext,
                httpClient = httpClient,
                closeClientOnShutdown = closeClientOnShutdown,
            ),
        defaultConfig = defaultConfig,
    )

/**
 * Creates a [GlideRequestManager] wired with either an injected [httpClientEngine] (for tests /
 * custom mock engines), an offline [createOfflineFlickrMockEngine] (default when
 * [useOfflineMockByDefault] is `true`), or the live platform [createPlatformHttpClientEngine].
 */
@Suppress("LongParameterList")
fun createFlickrGlideRequestManager(
    platformContext: FlickrPlatformContext,
    httpClientEngine: HttpClientEngine? = null,
    useOfflineMockByDefault: Boolean = true,
    tracker: FlickrRequestTracker? = null,
    responseDelayMillis: Long = 0L,
    defaultConfig: RequestConfig = RequestConfig.DEFAULT,
): GlideRequestManager {
    val ownsEngine = httpClientEngine == null
    val resolvedEngine =
        httpClientEngine
            ?: if (useOfflineMockByDefault) {
                createOfflineFlickrMockEngine(
                    tracker = tracker,
                    responseDelayMillis = responseDelayMillis,
                )
            } else {
                createPlatformHttpClientEngine()
            }
    val client = HttpClient(resolvedEngine)
    val core =
        createFlickrGlideCore(
            platformContext = platformContext,
            httpClient = client,
            closeClientOnShutdown = true,
        )
    if (ownsEngine) {
        core.registerShutdownHook { resolvedEngine.close() }
    }
    return GlideRequestManager(glideCore = core, defaultConfig = defaultConfig)
}

/** Snapshot of in-memory Glide cache metrics exposed to the sample UI and tests. */
data class FlickrCacheStats(
    val memoryCacheCurrentSizeBytes: Long,
    val memoryCacheMaxSizeBytes: Long,
    val memoryCategory: CoreMemoryCategory,
)

/**
 * Returns a [FlickrCacheStats] snapshot from this [GlideRequestManager]'s underlying [GlideCore].
 */
fun GlideRequestManager.flickrCacheStats(): FlickrCacheStats =
    FlickrCacheStats(
        memoryCacheCurrentSizeBytes = glideCore.memoryCache.currentSize,
        memoryCacheMaxSizeBytes = glideCore.memoryCache.maxSize,
        memoryCategory = glideCore.memoryCategory,
    )

/** Clears all inactive entries from this [GlideRequestManager]'s memory cache and pools. */
fun GlideRequestManager.clearMemory() {
    glideCore.clearMemory()
}

/** Trims this [GlideRequestManager]'s memory cache and pools according to [pressure]. */
fun GlideRequestManager.trimMemory(pressure: MemoryPressure = MemoryPressure.UI_HIDDEN) {
    glideCore.trimMemory(pressure)
}

/** Clears all entries from this [GlideRequestManager]'s disk cache. */
suspend fun GlideRequestManager.clearDiskCache() {
    glideCore.clearDiskCache()
}

/**
 * Cohesive sample client bundling a shared [GlideRequestManager], [FlickrPhotoSearchService], and
 * [FlickrRequestTracker] over a single Ktor engine (offline `MockEngine` by default, or live
 * platform engine / injected test engine).
 */
class FlickrSampleClient
private constructor(
    val requestManager: GlideRequestManager,
    val searchService: FlickrPhotoSearchService,
    val requestTracker: FlickrRequestTracker,
    val isOfflineMode: Boolean,
    private val ownedEngine: HttpClientEngine?,
) : AutoCloseable {
    /** Returns the current memory cache byte usage, capacity, and memory category. */
    fun cacheStats(): FlickrCacheStats = requestManager.flickrCacheStats()

    /** Clears all entries from the underlying Glide memory cache and pools. */
    fun clearMemory() {
        requestManager.clearMemory()
    }

    /** Trims the underlying Glide memory cache and pools for [pressure]. */
    fun trimMemory(pressure: MemoryPressure = MemoryPressure.UI_HIDDEN) {
        requestManager.trimMemory(pressure)
    }

    /** Clears all entries from the underlying Glide disk cache. */
    suspend fun clearDiskCache() {
        requestManager.clearDiskCache()
    }

    /** Shuts down [GlideCore], Ktor client resources, and any owned engine. */
    fun shutdown() {
        searchService.close()
        requestManager.glideCore.shutdown()
        ownedEngine?.close()
    }

    override fun close() {
        shutdown()
    }

    companion object {
        /**
         * Creates a configured [FlickrSampleClient].
         *
         * When [httpClientEngine] is omitted, creates an offline [MockEngine] if [isOfflineMode] is
         * `true` or the live platform engine if `false`. When [httpClientEngine] is injected, the
         * caller retains ownership of [httpClientEngine].
         */
        @Suppress("LongParameterList")
        fun create(
            platformContext: FlickrPlatformContext,
            isOfflineMode: Boolean = true,
            httpClientEngine: HttpClientEngine? = null,
            tracker: FlickrRequestTracker = FlickrRequestTracker(),
            responseDelayMillis: Long = 0L,
            defaultConfig: RequestConfig = RequestConfig.DEFAULT,
        ): FlickrSampleClient {
            val ownsEngine = httpClientEngine == null
            val resolvedEngine =
                httpClientEngine
                    ?: if (isOfflineMode) {
                        createOfflineFlickrMockEngine(
                            tracker = tracker,
                            responseDelayMillis = responseDelayMillis,
                        )
                    } else {
                        createPlatformHttpClientEngine()
                    }
            val effectiveOffline =
                if (httpClientEngine != null) httpClientEngine is MockEngine else isOfflineMode
            val sharedClient = HttpClient(resolvedEngine)
            val requestManager =
                createFlickrGlideRequestManager(
                    platformContext = platformContext,
                    httpClient = sharedClient,
                    defaultConfig = defaultConfig,
                    closeClientOnShutdown = true,
                )
            val searchService =
                FlickrPhotoSearchService(
                    httpClient = sharedClient,
                    isOffline = effectiveOffline,
                    ownsHttpClient = false,
                    tracker = tracker,
                    recordApiRequestsDirectly = !effectiveOffline,
                )
            return FlickrSampleClient(
                requestManager = requestManager,
                searchService = searchService,
                requestTracker = tracker,
                isOfflineMode = effectiveOffline,
                ownedEngine = if (ownsEngine) resolvedEngine else null,
            )
        }
    }
}
