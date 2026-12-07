package com.bumptech.glide.samples.equivalence.flickr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import com.bumptech.glide.Glide
import com.bumptech.glide.Priority
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.request.transition.Transition
import com.bumptech.glide.samples.equivalence.EquivalenceGlide
import com.bumptech.glide.samples.equivalence.EquivalencePixels.toPixelBuffer
import com.bumptech.glide.samples.equivalence.PixelBuffer
import com.bumptech.glide.samples.flickr.FlickrGlideModule
import com.bumptech.glide.samples.flickr.api.Api
import com.bumptech.glide.samples.flickr.api.Photo
import com.bumptech.glide.samples.kmpflickr.AndroidFlickrPlatformContext
import com.bumptech.glide.samples.kmpflickr.FlickrSampleClient
import com.bumptech.glide.samples.kmpflickr.api.FlickrFixtures
import com.bumptech.glide.samples.kmpflickr.api.FlickrPhoto
import com.bumptech.glide.samples.kmpflickr.api.FlickrPhotoFixture
import com.bumptech.glide.samples.kmpflickr.api.FlickrRequestKind
import com.bumptech.glide.samples.kmpflickr.api.FlickrRequestTracker
import com.bumptech.glide.samples.kmpflickr.api.createOfflineFlickrMockEngine
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.lang.reflect.InvocationTargetException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import org.json.JSONObject

/** Reflective bridge to package-private legacy `:samples:flickr` API helpers. */
internal object LegacyFlickrBridge {
    private val parserClass =
        Class.forName("com.bumptech.glide.samples.flickr.api.PhotoJsonStringParser")
    private val parserConstructor =
        parserClass.getDeclaredConstructor().apply { isAccessible = true }
    private val parseMethod =
        parserClass.getDeclaredMethod("parse", String::class.java).apply { isAccessible = true }

    private val getCacheableUrlMethod =
        Api::class.java.getDeclaredMethod("getCacheableUrl", Photo::class.java).apply {
            isAccessible = true
        }
    private val getSearchUrlMethod =
        Api::class
            .java
            .getDeclaredMethod("getSearchUrl", String::class.java, Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
    private val getRecentUrlMethod =
        Api::class.java.getDeclaredMethod("getRecentUrl").apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    fun parsePhotos(response: String): List<Photo> = invokeUnwrapping {
        val parser = parserConstructor.newInstance()
        parseMethod.invoke(parser, response) as List<Photo>
    }

    fun getCacheableUrl(photo: Photo): String = invokeUnwrapping {
        getCacheableUrlMethod.invoke(null, photo) as String
    }

    fun getSearchUrl(text: String, requireSafeOverQuality: Boolean): String = invokeUnwrapping {
        getSearchUrlMethod.invoke(null, text, requireSafeOverQuality) as String
    }

    fun getRecentUrl(): String = invokeUnwrapping { getRecentUrlMethod.invoke(null) as String }

    fun toLegacyPhoto(photo: FlickrPhoto): Photo {
        val json =
            JSONObject()
                .put("id", photo.id)
                .put("owner", photo.owner)
                .put("title", photo.title)
                .put("server", photo.server)
                .put("farm", photo.farm)
                .put("secret", photo.secret)
        return Photo(json)
    }

    fun assertPhotoParity(legacy: Photo, kmp: FlickrPhoto) {
        assertEquals(legacy.id, kmp.id, "Photo.id mismatch")
        assertEquals(legacy.title, kmp.title, "Photo.title mismatch for id=${legacy.id}")
        assertEquals(legacy.server, kmp.server, "Photo.server mismatch for id=${legacy.id}")
        assertEquals(legacy.farm, kmp.farm, "Photo.farm mismatch for id=${legacy.id}")
        assertEquals(legacy.secret, kmp.secret, "Photo.secret mismatch for id=${legacy.id}")
    }

    private inline fun <T> invokeUnwrapping(block: () -> T): T =
        try {
            block()
        } catch (e: InvocationTargetException) {
            throw e.targetException ?: e
        }
}

/** Recorded offline URL request handled by [LegacyFlickrUrlLoaderFactory]. */
internal data class LegacyUrlFetchRecord(
    val url: String,
    val sizeKey: String?,
    val succeeded: Boolean,
)

/**
 * Deterministic offline `ModelLoader<GlideUrl, InputStream>` for legacy `:samples:flickr` Glide
 * loads, serving [FlickrFixtures] PNG bytes (or optional custom payloads) and optional gating
 * latches for progressive thumbnail testing.
 */
internal class LegacyFlickrUrlLoaderFactory(
    private val catalog: List<FlickrPhotoFixture> = FlickrFixtures.defaultCatalog(),
    private val customBytesByPath: Map<String, ByteArray> = emptyMap(),
    private val gateBySizeKey: Map<String, CountDownLatch> = emptyMap(),
    private val onRequestStart: ((String, String?) -> Unit)? = null,
) : ModelLoaderFactory<GlideUrl, InputStream> {
    val records: MutableList<LegacyUrlFetchRecord> = Collections.synchronizedList(ArrayList())

    override fun build(multiFactory: MultiModelLoaderFactory): ModelLoader<GlideUrl, InputStream> =
        object : ModelLoader<GlideUrl, InputStream> {
            override fun buildLoadData(
                model: GlideUrl,
                width: Int,
                height: Int,
                options: Options,
            ): ModelLoader.LoadData<InputStream> =
                ModelLoader.LoadData(
                    model,
                    OfflineUrlFetcher(
                        urlString = model.toStringUrl(),
                        catalog = catalog,
                        customBytesByPath = customBytesByPath,
                        gateBySizeKey = gateBySizeKey,
                        onRequestStart = onRequestStart,
                        records = records,
                    ),
                )

            override fun handles(model: GlideUrl): Boolean = true
        }

    override fun teardown() = Unit

    private class OfflineUrlFetcher(
        private val urlString: String,
        private val catalog: List<FlickrPhotoFixture>,
        private val customBytesByPath: Map<String, ByteArray>,
        private val gateBySizeKey: Map<String, CountDownLatch>,
        private val onRequestStart: ((String, String?) -> Unit)?,
        private val records: MutableList<LegacyUrlFetchRecord>,
    ) : DataFetcher<InputStream> {
        @Volatile private var cancelled = false
        private var stream: InputStream? = null

        override fun loadData(
            priority: Priority,
            callback: DataFetcher.DataCallback<in InputStream>,
        ) {
            val encodedPath = extractPath(urlString)
            val sizeKey = FlickrFixtures.extractSizeKey(encodedPath)
            onRequestStart?.invoke(urlString, sizeKey)
            val gate = sizeKey?.let { gateBySizeKey[it] }
            if (gate != null) {
                gate.await(GATE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            }
            if (cancelled) {
                return
            }
            val customBytes = customBytesByPath[encodedPath] ?: customBytesByPath[urlString]
            val bytes = customBytes ?: FlickrFixtures.imageBytesForPath(encodedPath, catalog)
            if (bytes != null) {
                records.add(
                    LegacyUrlFetchRecord(url = urlString, sizeKey = sizeKey, succeeded = true)
                )
                val opened = ByteArrayInputStream(bytes)
                stream = opened
                callback.onDataReady(opened)
            } else {
                records.add(
                    LegacyUrlFetchRecord(url = urlString, sizeKey = sizeKey, succeeded = false)
                )
                callback.onLoadFailed(IllegalStateException("Simulated HTTP 500 for $urlString"))
            }
        }

        override fun cleanup() {
            stream?.close()
            stream = null
        }

        override fun cancel() {
            cancelled = true
        }

        override fun getDataClass(): Class<InputStream> = InputStream::class.java

        override fun getDataSource(): DataSource = DataSource.REMOTE
    }

    private companion object {
        private const val GATE_TIMEOUT_SECONDS = 10L

        private fun extractPath(urlString: String): String {
            val schemeEnd = urlString.indexOf("://")
            val hostStart = if (schemeEnd >= 0) schemeEnd + 3 else 0
            val pathStart = urlString.indexOf('/', hostStart)
            return if (pathStart >= 0) urlString.substring(pathStart) else urlString
        }
    }
}

internal fun initLegacyFlickrGlide(
    context: Context,
    urlLoaderFactory: LegacyFlickrUrlLoaderFactory,
): Glide {
    val module = FlickrGlideModule()
    val glide =
        EquivalenceGlide.initLegacyGlide(context) { builder ->
            module.applyOptions(context, builder)
        }
    module.registerComponents(context, glide, glide.registry)
    glide.registry.replace(GlideUrl::class.java, InputStream::class.java, urlLoaderFactory)
    return glide
}

internal data class KmpFlickrOfflineConfig(
    val tracker: FlickrRequestTracker = FlickrRequestTracker(),
    val catalog: List<FlickrPhotoFixture> = FlickrFixtures.defaultCatalog(),
    val customBytesByPath: Map<String, ByteArray> = emptyMap(),
    val onBeforeResponse: (suspend (HttpRequestData) -> Unit)? = null,
)

internal fun createOfflineKmpFlickrClient(
    context: Context,
    cacheDirName: String,
    config: KmpFlickrOfflineConfig = KmpFlickrOfflineConfig(),
): FlickrSampleClient {
    val baseEngine =
        createOfflineFlickrMockEngine(
            catalog = config.catalog,
            tracker = config.tracker,
            onBeforeResponse = config.onBeforeResponse,
        )
    val engine =
        if (config.customBytesByPath.isEmpty()) {
            baseEngine
        } else {
            buildCustomBytesMockEngine(baseEngine, config)
        }
    val platformContext =
        AndroidFlickrPlatformContext(context, diskCacheDirectoryName = cacheDirName)
    return FlickrSampleClient.create(
            platformContext = platformContext,
            httpClientEngine = engine,
            tracker = config.tracker,
        )
        .also { client -> client.requestManager.glideCore.registerShutdownHook { engine.close() } }
}

private fun buildCustomBytesMockEngine(
    baseEngine: MockEngine,
    config: KmpFlickrOfflineConfig,
): MockEngine {
    val baseHandler = baseEngine.config.requestHandlers.first()
    return MockEngine { request ->
            val urlString = request.url.toString()
            val encodedPath = request.url.encodedPath
            val customBytes =
                config.customBytesByPath[encodedPath] ?: config.customBytesByPath[urlString]
            if (customBytes != null) {
                config.onBeforeResponse?.invoke(request)
                config.tracker.record(
                    url = urlString,
                    kind = FlickrRequestKind.PHOTO_OTHER,
                    statusCode = HttpStatusCode.OK.value,
                    succeeded = true,
                    sizeKey = FlickrFixtures.extractSizeKey(encodedPath),
                )
                respond(
                    content = customBytes,
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "image/png"),
                )
            } else {
                baseHandler.invoke(this, request)
            }
        }
        .also { baseEngine.close() }
}

internal data class LegacyBitmapResult(
    val pixels: PixelBuffer?,
    val dataSource: DataSource?,
    val error: GlideException?,
)

internal fun awaitLegacyBitmap(
    context: Context,
    requestBuilder: RequestBuilder<Bitmap>,
    width: Int,
    height: Int,
    clearTarget: Boolean = false,
): LegacyBitmapResult {
    var resolvedSource: DataSource? = null
    var resolvedPixels: PixelBuffer? = null
    var resolvedError: GlideException? = null
    var finished = false
    val target =
        object : CustomTarget<Bitmap>(width, height) {
            override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                resolvedPixels = resource.toPixelBuffer()
                finished = true
            }

            override fun onLoadFailed(errorDrawable: Drawable?) {
                finished = true
            }

            override fun onLoadCleared(placeholder: Drawable?) = Unit
        }
    requestBuilder
        .addListener(
            object : RequestListener<Bitmap> {
                override fun onLoadFailed(
                    e: GlideException?,
                    model: Any?,
                    target: Target<Bitmap>,
                    isFirstResource: Boolean,
                ): Boolean {
                    resolvedError = e
                    return false
                }

                override fun onResourceReady(
                    resource: Bitmap,
                    model: Any,
                    target: Target<Bitmap>,
                    dataSource: DataSource,
                    isFirstResource: Boolean,
                ): Boolean {
                    resolvedSource = dataSource
                    return false
                }
            }
        )
        .into(target)
    EquivalenceGlide.awaitCondition { finished }
    if (clearTarget) {
        Glide.with(context).clear(target)
        EquivalenceGlide.drainMainLooper()
    }
    return LegacyBitmapResult(resolvedPixels, resolvedSource, resolvedError)
}

internal fun extractUrlPath(urlString: String): String {
    val schemeEnd = urlString.indexOf("://")
    val hostStart = if (schemeEnd >= 0) schemeEnd + SCHEME_PREFIX_LEN else 0
    val pathStart = urlString.indexOf('/', hostStart)
    return if (pathStart >= 0) urlString.substring(pathStart) else urlString
}

private const val SCHEME_PREFIX_LEN = 3

internal fun cleanupKmpFlickrCache(context: Context, cacheDirName: String) {
    val baseContext = context.applicationContext ?: context
    File(baseContext.cacheDir, cacheDirName).deleteRecursively()
}
