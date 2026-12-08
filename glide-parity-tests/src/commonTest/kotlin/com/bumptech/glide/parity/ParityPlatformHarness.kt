package com.bumptech.glide.parity

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideCore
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
