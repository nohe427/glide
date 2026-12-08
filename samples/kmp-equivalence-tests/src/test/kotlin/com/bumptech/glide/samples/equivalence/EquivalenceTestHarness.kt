package com.bumptech.glide.samples.equivalence

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Looper
import androidx.compose.ui.graphics.ImageBitmap
import com.bumptech.glide.Glide
import com.bumptech.glide.GlideBuilder
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.compose.resources.installComposeResources
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.toAndroidBitmap
import com.bumptech.glide.core.withAndroidDefaults
import com.bumptech.glide.ktor.installKtor
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.request.transition.Transition
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import org.robolectric.Shadows

/** Common ARGB color constants shared across equivalence test fixtures. */
object EquivalenceColors {
    const val RED: Int = 0xFFFF0000.toInt()
    const val GREEN: Int = 0xFF00FF00.toInt()
    const val BLUE: Int = 0xFF0000FF.toInt()
    const val YELLOW: Int = 0xFFFFFF00.toInt()
    const val CYAN: Int = 0xFF00FFFF.toInt()
    const val MAGENTA: Int = 0xFFFF00FF.toInt()
    const val WHITE: Int = 0xFFFFFFFF.toInt()
    const val BLACK: Int = 0xFF000000.toInt()
}

/** Immutable snapshot of decoded or captured ARGB pixel dimensions and data. */
data class PixelBuffer(val width: Int, val height: Int, val pixels: IntArray) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PixelBuffer) return false
        return width == other.width && height == other.height && pixels.contentEquals(other.pixels)
    }

    override fun hashCode(): Int {
        var result = width
        result = HASH_MULTIPLIER * result + height
        result = HASH_MULTIPLIER * result + pixels.contentHashCode()
        return result
    }

    private companion object {
        private const val HASH_MULTIPLIER = 31
    }
}

/** Deterministic offline HTTP response payload served by [EquivalenceGlide.createKmpHttpClient]. */
data class HttpFixtureResponse(
    val bytes: ByteArray,
    val contentType: String,
    val status: HttpStatusCode = HttpStatusCode.OK,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HttpFixtureResponse) return false
        return contentType == other.contentType &&
            status == other.status &&
            bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = HASH_MULTIPLIER * result + contentType.hashCode()
        result = HASH_MULTIPLIER * result + status.hashCode()
        return result
    }

    private companion object {
        private const val HASH_MULTIPLIER = 31
    }
}

/** Classpath fixture loader and programmatic raster image builders for side-by-side tests. */
object EquivalenceFixtures {
    private const val DEFAULT_PNG_QUALITY = 100
    private const val DEFAULT_JPEG_QUALITY = 95
    private const val HALF_DIVISOR = 2

    /** Loads raw bytes for a test resource on the Robolectric unit-test classpath. */
    fun loadResourceBytes(resourceName: String): ByteArray {
        val normalized = resourceName.trimStart('/')
        val classLoader = checkNotNull(EquivalenceFixtures::class.java.classLoader)
        val stream =
            requireNotNull(classLoader.getResourceAsStream(normalized)) {
                "Missing test classpath fixture: $normalized"
            }
        return stream.use { it.readBytes() }
    }

    /** Loads a UTF-8 text fixture from the Robolectric unit-test classpath. */
    fun loadResourceText(resourceName: String): String =
        loadResourceBytes(resourceName).decodeToString()

    /** Creates an ARGB_8888 [Bitmap] filled uniformly with [argb]. */
    fun createSolidBitmap(width: Int, height: Int, argb: Int): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(argb) }

    /**
     * Creates an ARGB_8888 [Bitmap] divided into four distinct quadrants: top-left red, top-right
     * green, bottom-left blue, bottom-right yellow.
     */
    fun createQuadrantBitmap(width: Int, height: Int): Bitmap {
        val pixels =
            IntArray(width * height) { index ->
                val x = index % width
                val y = index / width
                when {
                    x < width / HALF_DIVISOR && y < height / HALF_DIVISOR -> EquivalenceColors.RED
                    x >= width / HALF_DIVISOR && y < height / HALF_DIVISOR ->
                        EquivalenceColors.GREEN
                    x < width / HALF_DIVISOR && y >= height / HALF_DIVISOR -> EquivalenceColors.BLUE
                    else -> EquivalenceColors.YELLOW
                }
            }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    /** Encodes a solid [argb] image as lossless PNG bytes. */
    fun createSolidPngBytes(width: Int, height: Int, argb: Int): ByteArray =
        compressBitmap(createSolidBitmap(width, height, argb), Bitmap.CompressFormat.PNG)

    /** Encodes a 4-quadrant test pattern as lossless PNG bytes. */
    fun createQuadrantPngBytes(width: Int, height: Int): ByteArray =
        compressBitmap(createQuadrantBitmap(width, height), Bitmap.CompressFormat.PNG)

    /** Encodes a solid [argb] image as JPEG bytes with the given [quality]. */
    fun createSolidJpegBytes(
        width: Int,
        height: Int,
        argb: Int,
        quality: Int = DEFAULT_JPEG_QUALITY,
    ): ByteArray =
        compressBitmap(createSolidBitmap(width, height, argb), Bitmap.CompressFormat.JPEG, quality)

    /** Writes [bytes] into [fileName] inside [directory] and returns the created [File]. */
    fun writeTempFile(directory: File, fileName: String, bytes: ByteArray): File {
        directory.mkdirs()
        return File(directory, fileName).apply { writeBytes(bytes) }
    }

    private fun compressBitmap(
        bitmap: Bitmap,
        format: Bitmap.CompressFormat,
        quality: Int = DEFAULT_PNG_QUALITY,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        try {
            bitmap.compress(format, quality, output)
        } finally {
            bitmap.recycle()
        }
        return output.toByteArray()
    }
}

/** Result returned by [EquivalenceGlide.awaitLegacyLoad] for a `:library` [RequestBuilder]. */
data class LegacyLoadOutcome<T>(
    val value: T?,
    val dataSource: DataSource?,
    val error: GlideException?,
) {
    val isSuccess: Boolean
        get() = value != null && error == null
}

/** Lifecycle and engine builders for legacy `:library` [Glide] and KMP [GlideCore]. */
object EquivalenceGlide {
    private const val DEFAULT_WAIT_TIMEOUT_MS = 10_000L
    private const val LOOPER_POLL_INTERVAL_MS = 5L
    private const val NANOS_PER_MILLISECOND = 1_000_000L

    /**
     * Resets any previous [Glide] singleton, initializes a fresh instance via [Glide.init], and
     * returns it. Call [tearDownLegacyGlide] in `@After`.
     */
    fun initLegacyGlide(context: Context, configure: (GlideBuilder) -> Unit = {}): Glide {
        // Pre-warm Paint and Typeface on the Robolectric main thread so legacy Glide's background
        // executor threads never trigger ShadowNativeTypeface.<clinit> off-thread under NATIVE
        // mode.
        Paint()
        Typeface.DEFAULT
        val appContext = context.applicationContext ?: context
        Glide.tearDown()
        val builder = GlideBuilder()
        configure(builder)
        Glide.init(appContext, builder)
        return Glide.get(appContext)
    }

    /** Clears pending Glide requests and tears down the legacy [Glide] singleton. */
    fun tearDownLegacyGlide(context: Context? = null) {
        if (context != null) {
            val appContext = context.applicationContext ?: context
            val manager = Glide.with(appContext)
            manager.onStop()
            manager.onDestroy()
        }
        drainMainLooper()
        Glide.tearDown()
    }

    /**
     * Builds an offline Ktor [HttpClient] backed by [MockEngine], matching full URLs first and then
     * encoded paths against [routes]. Unmatched URLs return HTTP 404.
     */
    fun createKmpHttpClient(
        routes: Map<String, HttpFixtureResponse>,
        delayMillis: Long = 0L,
        onRequest: ((String) -> Unit)? = null,
    ): HttpClient =
        HttpClient(
            MockEngine { request ->
                if (delayMillis > 0L) {
                    delay(delayMillis)
                }
                val fullUrl = request.url.toString()
                val encodedPath = request.url.encodedPath
                onRequest?.invoke(fullUrl)
                val match = routes[fullUrl] ?: routes[encodedPath]
                if (match != null) {
                    respond(
                        content = match.bytes,
                        status = match.status,
                        headers = headersOf(HttpHeaders.ContentType, match.contentType),
                    )
                } else {
                    respond(
                        content = "Not found: $fullUrl",
                        status = HttpStatusCode.NotFound,
                        headers = headersOf(HttpHeaders.ContentType, "text/plain"),
                    )
                }
            }
        )

    /**
     * Builds a [GlideCore] configured with Android platform defaults, `:glide-ktor`, and
     * `:glide-compose-resources` inside an isolated disk cache directory.
     */
    fun createKmpGlideCore(
        context: Context,
        httpClient: HttpClient,
        diskCacheDirName: String = "equiv_kmp_cache_${System.nanoTime()}",
        closeClientOnShutdown: Boolean = true,
        configure: (GlideCore.Builder) -> Unit = {},
    ): GlideCore {
        val appContext = context.applicationContext ?: context
        val builder =
            GlideCore.Builder()
                .withAndroidDefaults(
                    context = appContext,
                    diskCacheDirectoryName = diskCacheDirName,
                    registerMemoryPressureBridge = false,
                )
                .installKtor(httpClient = httpClient, closeClientOnShutdown = closeClientOnShutdown)
                .installComposeResources(appContext)
        configure(builder)
        return builder.build()
    }

    /** Flushes all pending tasks posted to the Robolectric main [Looper]. */
    fun drainMainLooper() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    /**
     * Polls [condition] while pumping the Robolectric main [Looper] until it returns `true` or
     * [timeoutMillis] elapses.
     */
    fun awaitCondition(
        timeoutMillis: Long = DEFAULT_WAIT_TIMEOUT_MS,
        failureMessage: String = "Timed out waiting for Robolectric condition",
        condition: () -> Boolean,
    ) {
        val deadlineNanos = System.nanoTime() + timeoutMillis * NANOS_PER_MILLISECOND
        while (System.nanoTime() < deadlineNanos) {
            drainMainLooper()
            if (condition()) {
                return
            }
            Thread.sleep(LOOPER_POLL_INTERVAL_MS)
        }
        drainMainLooper()
        assertTrue(condition(), failureMessage)
    }

    /**
     * Executes a `:library` [RequestBuilder] under Robolectric using a [CustomTarget] and pumps the
     * main [Looper] until completion or [timeoutMillis].
     */
    fun <T : Any> awaitLegacyLoad(
        requestBuilder: RequestBuilder<T>,
        width: Int = Target.SIZE_ORIGINAL,
        height: Int = Target.SIZE_ORIGINAL,
        timeoutMillis: Long = DEFAULT_WAIT_TIMEOUT_MS,
    ): LegacyLoadOutcome<T> {
        var finished = false
        var loadedValue: T? = null
        var loadedSource: DataSource? = null
        var loadError: GlideException? = null

        val listener =
            object : RequestListener<T> {
                override fun onLoadFailed(
                    e: GlideException?,
                    model: Any?,
                    target: Target<T>,
                    isFirstResource: Boolean,
                ): Boolean {
                    loadError = e
                    finished = true
                    return false
                }

                override fun onResourceReady(
                    resource: T,
                    model: Any,
                    target: Target<T>,
                    dataSource: DataSource,
                    isFirstResource: Boolean,
                ): Boolean {
                    loadedValue = resource
                    loadedSource = dataSource
                    finished = true
                    return false
                }
            }

        val target =
            object : CustomTarget<T>(width, height) {
                override fun onResourceReady(resource: T, transition: Transition<in T>?) {
                    if (loadedValue == null) {
                        loadedValue = resource
                    }
                    finished = true
                }

                override fun onLoadFailed(errorDrawable: Drawable?) {
                    finished = true
                }

                override fun onLoadCleared(placeholder: Drawable?) = Unit
            }

        requestBuilder.addListener(listener).into(target)
        awaitCondition(
            timeoutMillis = timeoutMillis,
            failureMessage = "Timed out waiting for legacy Glide request",
        ) {
            finished
        }
        return LegacyLoadOutcome(value = loadedValue, dataSource = loadedSource, error = loadError)
    }
}

/** Bitmap conversion and pixel-level parity assertions for Robolectric tests. */
object EquivalencePixels {
    private const val DEFAULT_COLOR_TOLERANCE = 4
    private const val DEFAULT_GRID_DIVISIONS = 4
    private const val DEFAULT_GRID_DIFF = 8.0
    private const val RGB_MASK = 0x00FFFFFF
    private const val BYTE_MASK = 0xFF
    private const val SHIFT_ALPHA = 24
    private const val SHIFT_RED = 16
    private const val SHIFT_GREEN = 8

    /** Unwraps an [AndroidPlatformImage]'s underlying Android [Bitmap]. */
    fun PlatformImage.asAndroidBitmap(): Bitmap =
        when (val androidImage = assertIs<AndroidPlatformImage>(this)) {
            is AndroidPlatformImage.BitmapImage -> androidImage.bitmap
            is AndroidPlatformImage.DrawableImage ->
                CoreGifDecoder.fromPlatformImage(androidImage)?.let { decoder ->
                    try {
                        if (decoder.currentFrameIndex < 0) {
                            decoder.advance()
                        }
                        decoder.getNextFrame()?.toAndroidBitmap()
                    } finally {
                        decoder.clear()
                    }
                } ?: androidImage.drawable.renderToBitmap()
        }

    /** Renders any Android [Drawable] (including `PictureDrawable` or `GifDrawable`) to ARGB. */
    fun Drawable.renderToBitmap(
        width: Int = intrinsicWidth.coerceAtLeast(1),
        height: Int = intrinsicHeight.coerceAtLeast(1),
    ): Bitmap {
        if (this is BitmapDrawable && bitmap != null) {
            val existing = bitmap
            if (existing.width == width && existing.height == height) {
                return existing
            }
        }
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val previousBounds = Rect(bounds)
        setBounds(0, 0, width, height)
        draw(canvas)
        bounds = previousBounds
        return out
    }

    /** Copies all ARGB pixels from this [Bitmap] into a [PixelBuffer]. */
    fun Bitmap.toPixelBuffer(): PixelBuffer {
        val argbBitmap =
            if (config == Bitmap.Config.ARGB_8888) this else copy(Bitmap.Config.ARGB_8888, false)
        val pixels = IntArray(argbBitmap.width * argbBitmap.height)
        argbBitmap.getPixels(pixels, 0, argbBitmap.width, 0, 0, argbBitmap.width, argbBitmap.height)
        return PixelBuffer(argbBitmap.width, argbBitmap.height, pixels)
    }

    /** Copies all ARGB pixels from this Compose [ImageBitmap] into a [PixelBuffer]. */
    fun ImageBitmap.toPixelBuffer(): PixelBuffer {
        val pixels = IntArray(width * height)
        readPixels(pixels)
        return PixelBuffer(width, height, pixels)
    }

    /** Asserts that [pixels] contains at least one non-zero RGB pixel. */
    fun assertNonEmptyPixels(pixels: IntArray, label: String = "rendered image") {
        assertTrue(pixels.isNotEmpty(), "$label pixel array was empty")
        assertTrue(
            pixels.any { (it and RGB_MASK) != 0 },
            "$label rendered only transparent/black pixels",
        )
    }

    /** Asserts that each ARGB channel of [actualArgb] matches [expectedArgb] within [tolerance]. */
    fun assertColorNear(
        expectedArgb: Int,
        actualArgb: Int,
        tolerance: Int = DEFAULT_COLOR_TOLERANCE,
        label: String = "pixel",
    ) {
        val expA = (expectedArgb ushr SHIFT_ALPHA) and BYTE_MASK
        val expR = (expectedArgb ushr SHIFT_RED) and BYTE_MASK
        val expG = (expectedArgb ushr SHIFT_GREEN) and BYTE_MASK
        val expB = expectedArgb and BYTE_MASK

        val actA = (actualArgb ushr SHIFT_ALPHA) and BYTE_MASK
        val actR = (actualArgb ushr SHIFT_RED) and BYTE_MASK
        val actG = (actualArgb ushr SHIFT_GREEN) and BYTE_MASK
        val actB = actualArgb and BYTE_MASK

        assertTrue(
            abs(expA - actA) <= tolerance &&
                abs(expR - actR) <= tolerance &&
                abs(expG - actG) <= tolerance &&
                abs(expB - actB) <= tolerance,
            "$label expected ARGB=($expA,$expR,$expG,$expB) within ±$tolerance, " +
                "got ($actA,$actR,$actG,$actB)",
        )
    }

    /** Asserts that two [PixelBuffer]s have matching dimensions and pixel values within bounds. */
    fun assertBitmapParity(
        expected: PixelBuffer,
        actual: PixelBuffer,
        maxChannelDiff: Int = DEFAULT_COLOR_TOLERANCE,
        minMatchingFraction: Double = 1.0,
        label: String = "bitmap",
    ) {
        assertEquals(expected.width, actual.width, "$label width mismatch")
        assertEquals(expected.height, actual.height, "$label height mismatch")
        assertEquals(expected.pixels.size, actual.pixels.size, "$label pixel count mismatch")
        if (minMatchingFraction >= 1.0) {
            for (index in expected.pixels.indices) {
                assertColorNear(
                    expectedArgb = expected.pixels[index],
                    actualArgb = actual.pixels[index],
                    tolerance = maxChannelDiff,
                    label = "$label[$index]",
                )
            }
            return
        }
        var matching = 0
        for (index in expected.pixels.indices) {
            if (isColorNear(expected.pixels[index], actual.pixels[index], maxChannelDiff)) {
                matching++
            }
        }
        val fraction = matching.toDouble() / expected.pixels.size.toDouble()
        assertTrue(
            fraction >= minMatchingFraction,
            "$label matching fraction $fraction < required $minMatchingFraction " +
                "($matching/${expected.pixels.size} within ±$maxChannelDiff)",
        )
    }

    /** Samples a pixel at normalized `[0, 1]` coordinates inside [buffer]. */
    fun sampleNormalized(buffer: PixelBuffer, normX: Float, normY: Float): Int {
        val x = (normX * buffer.width).toInt().coerceIn(0, buffer.width - 1)
        val y = (normY * buffer.height).toInt().coerceIn(0, buffer.height - 1)
        return buffer.pixels[y * buffer.width + x]
    }

    /**
     * Compares two [PixelBuffer]s by averaging RGB channels over a `divisions x divisions` grid.
     * Useful when comparing rasterizers with slightly different anti-aliasing or scaling filters.
     */
    fun assertGridRgbParity(
        expected: PixelBuffer,
        actual: PixelBuffer,
        divisions: Int = DEFAULT_GRID_DIVISIONS,
        maxChannelDiff: Double = DEFAULT_GRID_DIFF,
        label: String = "grid",
    ) {
        assertEquals(expected.width, actual.width, "$label width mismatch")
        assertEquals(expected.height, actual.height, "$label height mismatch")
        val expGrid = computeGridRgbAverages(expected, divisions)
        val actGrid = computeGridRgbAverages(actual, divisions)
        for (index in expGrid.indices) {
            val dr = abs(expGrid[index][0] - actGrid[index][0])
            val dg = abs(expGrid[index][1] - actGrid[index][1])
            val db = abs(expGrid[index][2] - actGrid[index][2])
            assertTrue(
                dr <= maxChannelDiff && dg <= maxChannelDiff && db <= maxChannelDiff,
                "$label cell[$index] diff (R=$dr, G=$dg, B=$db) exceeded ±$maxChannelDiff",
            )
        }
    }

    private fun isColorNear(expectedArgb: Int, actualArgb: Int, tolerance: Int): Boolean {
        val expA = (expectedArgb ushr SHIFT_ALPHA) and BYTE_MASK
        val expR = (expectedArgb ushr SHIFT_RED) and BYTE_MASK
        val expG = (expectedArgb ushr SHIFT_GREEN) and BYTE_MASK
        val expB = expectedArgb and BYTE_MASK

        val actA = (actualArgb ushr SHIFT_ALPHA) and BYTE_MASK
        val actR = (actualArgb ushr SHIFT_RED) and BYTE_MASK
        val actG = (actualArgb ushr SHIFT_GREEN) and BYTE_MASK
        val actB = actualArgb and BYTE_MASK

        return abs(expA - actA) <= tolerance &&
            abs(expR - actR) <= tolerance &&
            abs(expG - actG) <= tolerance &&
            abs(expB - actB) <= tolerance
    }

    private fun computeGridRgbAverages(buffer: PixelBuffer, divisions: Int): List<DoubleArray> {
        val result = ArrayList<DoubleArray>(divisions * divisions)
        for (gy in 0 until divisions) {
            val yStart = (gy * buffer.height) / divisions
            val yEnd = ((gy + 1) * buffer.height) / divisions
            for (gx in 0 until divisions) {
                val xStart = (gx * buffer.width) / divisions
                val xEnd = ((gx + 1) * buffer.width) / divisions
                result.add(averageBoxRgb(buffer, xStart, xEnd, yStart, yEnd))
            }
        }
        return result
    }

    private fun averageBoxRgb(
        buffer: PixelBuffer,
        xStart: Int,
        xEnd: Int,
        yStart: Int,
        yEnd: Int,
    ): DoubleArray {
        var rSum = 0L
        var gSum = 0L
        var bSum = 0L
        var count = 0L
        for (y in yStart until yEnd) {
            val rowOffset = y * buffer.width
            for (x in xStart until xEnd) {
                val argb = buffer.pixels[rowOffset + x]
                rSum += (argb ushr SHIFT_RED) and BYTE_MASK
                gSum += (argb ushr SHIFT_GREEN) and BYTE_MASK
                bSum += argb and BYTE_MASK
                count++
            }
        }
        val safeCount = count.coerceAtLeast(1L).toDouble()
        return doubleArrayOf(rSum / safeCount, gSum / safeCount, bSum / safeCount)
    }
}
