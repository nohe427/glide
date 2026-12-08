package com.bumptech.glide.parity

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import io.ktor.client.HttpClient
import kotlin.reflect.KClass
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.BufferedSource

/**
 * Base class for `commonTest` parity test suites.
 *
 * On `androidHostTest`, its actual declaration is annotated with `@RunWith(RobolectricTestRunner)`
 * (which is `@Inherited`), enabling real native `BitmapFactory` decoding under Robolectric without
 * leaking any platform imports into `commonTest`.
 */
internal expect abstract class PlatformParityTestBase()

/** Identifies the runtime platform executing the parity suite. */
internal enum class ParityPlatform {
    ANDROID,
    JVM,
    APPLE,
    WASM_JS,
}

/** Platform-neutral packed ARGB_8888 pixel snapshot extracted from a decoded [PlatformImage]. */
internal class DecodedRgbaImage(val width: Int, val height: Int, val argbPixels: IntArray) {
    init {
        require(width > 0 && height > 0) { "Invalid decoded dimensions: ${width}x$height" }
        require(argbPixels.size == width * height) {
            "Expected ${width * height} pixels, got ${argbPixels.size}"
        }
    }

    fun pixel(x: Int, y: Int): Int = argbPixels[y * width + x]
}

/**
 * Stable in-memory model key wrapping raw encoded image bytes so `commonTest` suites can feed
 * fixture payloads through the full `GlideCore` pipeline (memory cache, engine, decoders) without
 * re-encoding binary fixtures as Base64 data URLs.
 */
internal class ParityBytePayload(val id: String, val bytes: ByteArray) : CoreKey {
    override fun updateDiskCacheKey(digest: KeyDigest) {
        digest.update(id.encodeToByteArray())
    }

    override fun equals(other: Any?): Boolean = other is ParityBytePayload && id == other.id

    override fun hashCode(): Int = id.hashCode()

    override fun toString(): String = "ParityBytePayload(id=$id, size=${bytes.size})"
}

/** [CoreModelLoader] supplying [BufferedSource] streams for [ParityBytePayload] fixtures. */
internal class ParityBytePayloadModelLoader : CoreModelLoader<ParityBytePayload, BufferedSource> {
    override fun handles(model: ParityBytePayload): Boolean = model.bytes.isNotEmpty()

    override fun buildLoadData(
        model: ParityBytePayload,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreModelLoader.LoadData<BufferedSource> =
        CoreModelLoader.LoadData(sourceKey = model, fetcher = ParityBytesDataFetcher(model.bytes))

    class Factory : CoreModelLoaderFactory<ParityBytePayload, BufferedSource> {
        override fun build(
            multiFactory: CoreMultiModelLoaderFactory
        ): CoreModelLoader<ParityBytePayload, BufferedSource> = ParityBytePayloadModelLoader()

        override fun teardown() {
            // No resources to release.
        }
    }

    private class ParityBytesDataFetcher(private val bytes: ByteArray) :
        CoreDataFetcher<BufferedSource> {
        override val dataClass: KClass<BufferedSource> = BufferedSource::class

        override val dataSource: CoreDataSource = CoreDataSource.LOCAL

        override fun loadData(
            priority: CorePriority,
            callback: CoreDataFetcher.DataCallback<in BufferedSource>,
        ) {
            callback.onDataReady(Buffer().write(bytes))
        }

        override fun cleanup() {
            // In-memory buffer requires no explicit cleanup.
        }

        override fun cancel() {
            // Synchronous in-memory load cannot be cancelled mid-flight.
        }
    }
}

/**
 * Cross-platform test harness wiring real platform defaults (`withAndroidDefaults`,
 * `withJvmDefaults`, `withAppleDefaults`, `withWasmDefaults`) and extracting real ARGB_8888 pixel
 * grids from decoded [PlatformImage] instances.
 */
internal expect object ParityPlatformHarness {
    val platform: ParityPlatform

    /**
     * `true` on platforms whose image decoders downsample exclusively via power-of-two
     * `inSampleSize` / subsampling without sub-pow2 target scaling; `false` on platforms that scale
     * down to exact non-power-of-two target dimensions (Android `BitmapFactory` via
     * `inScaled`/`inDensity`/`inTargetDensity`, JVM `ImageIO` + Java2D, Apple
     * `CGImageSourceCreateThumbnailAtIndex`, and browser `createImageBitmap`).
     */
    val usesPowerOfTwoSubsampling: Boolean

    /**
     * `true` on targets where `with*Defaults()` creates a non-NoOp disk cache (`AndroidDiskCache`,
     * `JvmDiskCache`, `AppleDiskCache`, or browser `CacheStorageDiskCache` when available).
     */
    val expectsRealDiskCache: Boolean

    fun createGlideCore(
        memoryCacheBytes: Long? = null,
        arrayPoolBytes: Int? = null,
        httpClient: HttpClient? = null,
    ): GlideCore

    /**
     * Creates a [GlideCore] instance using unmodified production `with*Defaults()` (real default
     * disk cache, memory cache / array pool sizing, decoders, and OS memory-pressure bridges).
     */
    fun createProductionDefaultsGlideCore(): GlideCore

    /** Shuts down [glideCore] and removes any isolated parity temp disk cache directory/bucket. */
    fun shutdown(glideCore: GlideCore)

    fun extractRgbaPixels(image: PlatformImage): DecodedRgbaImage
}

private val DISK_CACHE_SETTLE_TIMEOUT = 10.seconds
private val DISK_CACHE_POLL_INTERVAL = 20.milliseconds

/**
 * Polls [core] with `onlyRetrieveFromCache(true)` until the asynchronous background disk write
 * completes and returns a [GlideResult.Success] originating from [expectedDataSource], without
 * falling back to source/HTTP fetches while the write finishes.
 */
internal suspend fun awaitDiskCacheHit(
    core: GlideCore,
    request: ImageRequest<PlatformImage>,
    expectedDataSource: CoreDataSource,
    timeout: Duration = DISK_CACHE_SETTLE_TIMEOUT,
    pollInterval: Duration = DISK_CACHE_POLL_INTERVAL,
): GlideResult.Success<PlatformImage> {
    val cacheOnlyRequest = request.copy { config { onlyRetrieveFromCache(true) } }
    val mark = TimeSource.Monotonic.markNow()
    var lastOutcome = "not-executed"
    while (mark.elapsedNow() < timeout) {
        core.clearMemory()
        when (val candidate = core.execute(cacheOnlyRequest)) {
            is GlideResult.Success -> {
                if (candidate.dataSource == expectedDataSource) {
                    return candidate
                }
                lastOutcome = "Success(${candidate.dataSource})"
                candidate.release()
            }
            is GlideResult.Failure -> {
                lastOutcome = "Failure(${candidate.exception.message})"
            }
        }
        withContext(Dispatchers.Default) { delay(pollInterval) }
    }
    error(
        "Expected cache-only hit from $expectedDataSource for ${request.model} within $timeout, " +
            "last outcome was $lastOutcome"
    )
}
