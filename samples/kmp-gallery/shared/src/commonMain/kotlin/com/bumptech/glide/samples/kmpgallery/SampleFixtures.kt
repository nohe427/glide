package com.bumptech.glide.samples.kmpgallery

import okio.ByteString.Companion.decodeBase64

/** Format category of an offline gallery fixture item. */
enum class SampleImageFormat(val label: String, val contentType: String) {
    PNG(label = "PNG", contentType = "image/png"),
    JPEG(label = "JPEG", contentType = "image/jpeg"),
    ANIMATED_GIF(label = "GIF", contentType = "image/gif"),
    ERROR(label = "ERROR", contentType = "text/plain"),
}

/** Deterministic gallery item backed by offline embedded fixtures in [SampleFixtures]. */
data class GalleryItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val url: String,
    val format: SampleImageFormat,
    val isAnimated: Boolean = format == SampleImageFormat.ANIMATED_GIF,
)

/**
 * Embedded, valid binary PNG, JPEG, and multi-frame animated GIF89a fixtures served offline via
 * Ktor `MockEngine` so the sample and Compose UI tests perform zero external network calls.
 */
object SampleFixtures {
    const val OFFLINE_HOST: String = "https://offline.glide.sample"
    const val ERROR_ITEM_ID: String = "error-3"
    const val ANIMATED_GIF_ITEM_ID: String = "gif-2"
    const val PRIMARY_PNG_ITEM_ID: String = "png-0"
    const val PRIMARY_JPEG_ITEM_ID: String = "jpg-1"
    const val FIXTURE_DIMENSION_PX: Int = 16
    const val ANIMATED_GIF_FRAME_COUNT: Int = 2

    private const val DEFAULT_CATALOG_SIZE = 24
    private const val ERROR_ITEM_INDEX = 3
    private const val VIOLET_PNG_INDEX_A = 6
    private const val VIOLET_PNG_INDEX_B = 12
    private const val FORMAT_CYCLE_COUNT = 3
    private const val CYCLE_INDEX_PNG = 0
    private const val CYCLE_INDEX_JPEG = 1

    // 16x16 valid RGBA PNG (teal checker).
    private const val PNG_TEAL_BASE64 =
        "iVBORw0KGgoAAAANSUhEUgAAABAAAAAQCAYAAAAf8/9hAAAAJ0lEQVR42mMwmrPo" +
            "PzLmKqlCwYTkGYaBAaRqQJcfDgaMpoPRdADEAIp6Mx+V/qJjAAAAAElFTkSuQmCC"

    // 16x16 valid RGBA PNG (violet checker).
    private const val PNG_VIOLET_BASE64 =
        "iVBORw0KGgoAAAANSUhEUgAAABAAAAAQCAYAAAAf8/9hAAAAJ0lEQVR42mOo01/3" +
            "HxmHsbehYELyDMPAAFI1oMsPBwNG08FoOgBiABWEHh8+gAuSAAAAAElFTkSuQmCC"

    // 16x16 valid RGB JPEG (coral checker).
    private const val JPEG_CORAL_BASE64 =
        "/9j/4AAQSkZJRgABAgAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkS" +
            "Ew8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/2wBD" +
            "AQkJCQwLDBgNDRgyIRwhMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIy" +
            "MjIyMjIyMjIyMjIyMjIyMjIyMjL/wAARCAAQABADASIAAhEBAxEB/8QAHwAA" +
            "AQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQA" +
            "AAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcY" +
            "GRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4" +
            "eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJ" +
            "ytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEB" +
            "AQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEE" +
            "BSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygp" +
            "KjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaH" +
            "iImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX" +
            "2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwC7/wAgT/pt53/A" +
            "cY/P1o/5An/Tbzv+A4x+frR/yBP+m3nf8Bxj8/Wj/kCf9NvO/wCA4x+frX5x" +
            "v53/AB/yt+J+gb+d/wAf8rH/2Q=="

    // 16x16 valid 2-frame animated GIF89a with NETSCAPE2.0 infinite loop (250ms per frame).
    private const val ANIMATED_GIF_BASE64 =
        "R0lGODlhEAAQAPEAAD9Rtf+zAACWiP///yH/C05FVFNDQVBFMi4wAwEAAAAh+QQE" +
            "GQAAACwAAAAAEAAQAAACG8SMp7md+FyTEVJ5a73Z7d09HzaKoXJaJboiBQAh" +
            "+QQEGQAAACwAAAAAEAAQAAACG8yMp7md+FyTEVJ5a73Z7d09HzaKoXJaJboiBQA7"

    val pngTealBytes: ByteArray by lazy { decodeFixture(PNG_TEAL_BASE64) }
    val pngVioletBytes: ByteArray by lazy { decodeFixture(PNG_VIOLET_BASE64) }
    val jpegCoralBytes: ByteArray by lazy { decodeFixture(JPEG_CORAL_BASE64) }
    val animatedGifBytes: ByteArray by lazy { decodeFixture(ANIMATED_GIF_BASE64) }

    /** Deterministic offline catalog exercising PNG, JPEG, animated GIF, error, and preloading. */
    fun defaultCatalog(count: Int = DEFAULT_CATALOG_SIZE): List<GalleryItem> =
        buildCatalog(count = count) { index, format ->
            when (format) {
                SampleImageFormat.ERROR -> "$OFFLINE_HOST/item/$index-error.png"
                SampleImageFormat.PNG -> "$OFFLINE_HOST/item/$index.png"
                SampleImageFormat.JPEG -> "$OFFLINE_HOST/item/$index.jpg"
                SampleImageFormat.ANIMATED_GIF -> "$OFFLINE_HOST/item/$index.gif"
            }
        }

    /**
     * Live HTTP/HTTPS catalog serving static image assets hosted under [baseUrl] for browser
     * `fetch()` mode without synthetic `offline.glide.sample` hosts.
     */
    fun liveCatalog(baseUrl: String, count: Int = DEFAULT_CATALOG_SIZE): List<GalleryItem> {
        val cleanBase = baseUrl.trimEnd('/')
        return buildCatalog(count = count) { index, format ->
            when (format) {
                SampleImageFormat.ERROR -> "$cleanBase/live-assets/missing-error-$index.png"
                SampleImageFormat.PNG -> {
                    val asset =
                        if (index == VIOLET_PNG_INDEX_A || index == VIOLET_PNG_INDEX_B) {
                            "png-violet.png"
                        } else {
                            "png-teal.png"
                        }
                    "$cleanBase/live-assets/$asset?item=$index"
                }
                SampleImageFormat.JPEG -> "$cleanBase/live-assets/jpg-coral.jpg?item=$index"
                SampleImageFormat.ANIMATED_GIF -> "$cleanBase/live-assets/gif-anim.gif?item=$index"
            }
        }
    }

    private inline fun buildCatalog(
        count: Int,
        urlForItem: (index: Int, format: SampleImageFormat) -> String,
    ): List<GalleryItem> =
        List(count) { index ->
            when {
                index == ERROR_ITEM_INDEX ->
                    GalleryItem(
                        id = ERROR_ITEM_ID,
                        title = "Simulated Error #$index",
                        subtitle = "Deterministic failure fixture",
                        url = urlForItem(index, SampleImageFormat.ERROR),
                        format = SampleImageFormat.ERROR,
                    )
                index % FORMAT_CYCLE_COUNT == CYCLE_INDEX_PNG ->
                    GalleryItem(
                        id = "png-$index",
                        title = "PNG Sample #$index",
                        subtitle = "Lossless 16x16 RGBA PNG fixture",
                        url = urlForItem(index, SampleImageFormat.PNG),
                        format = SampleImageFormat.PNG,
                    )
                index % FORMAT_CYCLE_COUNT == CYCLE_INDEX_JPEG ->
                    GalleryItem(
                        id = "jpg-$index",
                        title = "JPEG Sample #$index",
                        subtitle = "Baseline 16x16 RGB JPEG fixture",
                        url = urlForItem(index, SampleImageFormat.JPEG),
                        format = SampleImageFormat.JPEG,
                    )
                else ->
                    GalleryItem(
                        id = "gif-$index",
                        title = "Animated GIF #$index",
                        subtitle = "2-frame looping GIF89a fixture",
                        url = urlForItem(index, SampleImageFormat.ANIMATED_GIF),
                        format = SampleImageFormat.ANIMATED_GIF,
                        isAnimated = true,
                    )
            }
        }

    /**
     * Resolves an offline synthetic request path into `(bytes, contentType)`, or `null` on error.
     */
    fun payloadForPath(encodedPath: String): Pair<ByteArray, String>? {
        val normalized = encodedPath.lowercase()
        return when {
            normalized.contains("error") -> null
            normalized.endsWith(".png") -> {
                val useViolet = normalized.contains("6.png") || normalized.contains("12.png")
                val bytes = if (useViolet) pngVioletBytes else pngTealBytes
                bytes to SampleImageFormat.PNG.contentType
            }
            normalized.endsWith(".jpg") || normalized.endsWith(".jpeg") ->
                jpegCoralBytes to SampleImageFormat.JPEG.contentType
            normalized.endsWith(".gif") ->
                animatedGifBytes to SampleImageFormat.ANIMATED_GIF.contentType
            else -> null
        }
    }

    private fun decodeFixture(base64: String): ByteArray =
        requireNotNull(base64.decodeBase64()) { "Failed to decode embedded sample fixture." }
            .toByteArray()
}
