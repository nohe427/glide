package com.bumptech.glide.samples.kmpflickr.api

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.util.CoreLruCache
import kotlin.concurrent.Volatile

/**
 * Pure-KMP Flickr REST endpoint & photo URL builder matching legacy `:samples:flickr`'s `Api`.
 *
 * Uses `https://` URLs for modern Android/JVM/KMP compatibility and caches constructed photo URLs
 * in a thread-safe [CoreLruCache] keyed by [UrlCacheKey].
 */
@Suppress("TooManyFunctions")
object FlickrApi {
    const val MAX_ITEMS_PER_PAGE: Int = 300
    const val MAX_URLS_TO_CACHE: Int = 2000

    private const val EDGE_SQUARE_THUMB = 75
    private const val EDGE_THUMB_100 = 100
    private const val EDGE_SQUARE_150 = 150
    private const val EDGE_SMALL_240 = 240
    private const val EDGE_MEDIUM_320 = 320
    private const val EDGE_MEDIUM_640 = 640
    private const val EDGE_LARGE_1024 = 1024

    const val SQUARE_THUMB_SIZE: Int = EDGE_SQUARE_THUMB
    const val MEDIUM_PREVIEW_SIZE: Int = EDGE_MEDIUM_320
    const val FULL_RES_SIZE: Int = EDGE_LARGE_1024

    private const val SIZE_KEY_SQUARE_75 = "s"
    private const val SIZE_KEY_THUMB_100 = "t"
    private const val SIZE_KEY_SQUARE_150 = "q"
    private const val SIZE_KEY_SMALL_240 = "m"
    private const val SIZE_KEY_MEDIUM_320 = "n"
    private const val SIZE_KEY_MEDIUM_640 = "z"
    private const val SIZE_KEY_LARGE_1024 = "b"

    private const val REST_BASE_URL = "https://api.flickr.com/services/rest/"
    private const val SAFE_SEARCH_PARAM = "&is_commons=1"
    private const val PER_PAGE_PARAM = "&per_page=$MAX_ITEMS_PER_PAGE"

    val SIZE_KEYS_BY_EDGE: List<Pair<Int, String>> =
        listOf(
            EDGE_SQUARE_THUMB to SIZE_KEY_SQUARE_75,
            EDGE_THUMB_100 to SIZE_KEY_THUMB_100,
            EDGE_SQUARE_150 to SIZE_KEY_SQUARE_150,
            EDGE_SMALL_240 to SIZE_KEY_SMALL_240,
            EDGE_MEDIUM_320 to SIZE_KEY_MEDIUM_320,
            EDGE_MEDIUM_640 to SIZE_KEY_MEDIUM_640,
            EDGE_LARGE_1024 to SIZE_KEY_LARGE_1024,
        )

    private val cachedUrls = CoreLruCache<UrlCacheKey, String>(MAX_URLS_TO_CACHE.toLong())
    private val apiKeyLock = ReentrantLock()
    @Volatile private var apiKeyConfig = ApiKeyConfig(resolveInitialApiKey())
    @Volatile private var hasExplicitApiKeyOverride: Boolean = false

    /** Current number of cached photo URLs in the LRU cache. */
    val cachedUrlCount: Long
        get() = cachedUrls.currentSize

    /** Returns the currently configured Flickr API key, or an empty string if unconfigured. */
    fun getApiKey(): String = apiKeyConfig.raw

    /**
     * Applies a build-time API key (such as `BuildConfig.FLICKR_API_KEY`) unless an explicit
     * runtime override has already been set via [setApiKey] or [apiKey] is null/blank.
     */
    fun configureApiKey(apiKey: String?) {
        val normalized = normalizeApiKey(apiKey)
        if (normalized.isNotEmpty()) {
            apiKeyLock.withLock {
                if (!hasExplicitApiKeyOverride && apiKeyConfig.raw != normalized) {
                    apiKeyConfig = ApiKeyConfig(normalized)
                }
            }
        }
    }

    /** Explicitly sets the Flickr API key used for REST requests. */
    fun setApiKey(apiKey: String?) {
        val normalized = normalizeApiKey(apiKey)
        apiKeyLock.withLock {
            hasExplicitApiKeyOverride = true
            if (apiKeyConfig.raw != normalized) {
                apiKeyConfig = ApiKeyConfig(normalized)
            }
        }
    }

    /** Resets any explicit runtime API key override back to environment/BuildConfig defaults. */
    fun resetApiKeyForTest() {
        val initial = resolveInitialApiKey()
        apiKeyLock.withLock {
            hasExplicitApiKeyOverride = false
            if (apiKeyConfig.raw != initial) {
                apiKeyConfig = ApiKeyConfig(initial)
            }
        }
    }

    /** Clears all cached photo URLs from the LRU cache. */
    fun clearUrlCache() {
        cachedUrls.clearMemory()
    }

    /**
     * Selects the smallest Flickr size key whose longest edge is `>= max(width, height)`, or `"b"`
     * (`1024px`) for unbounded/[CoreTarget.SIZE_ORIGINAL] dimensions.
     */
    fun getSizeKey(width: Int, height: Int): String {
        var resolved = SIZE_KEY_LARGE_1024
        if (!isOriginalOrUnbounded(width, height)) {
            val largestEdge = maxOf(width, height)
            val match = SIZE_KEYS_BY_EDGE.firstOrNull { (edge, _) -> largestEdge <= edge }
            if (match != null) {
                resolved = match.second
            }
        }
        return resolved
    }

    /**
     * Returns all Flickr size keys strictly larger than the size key selected for [width] x
     * [height], in ascending order.
     */
    fun getLargerSizeKeys(width: Int, height: Int): List<String> {
        if (isOriginalOrUnbounded(width, height)) {
            return emptyList()
        }
        val largestEdge = maxOf(width, height)
        var skippedFirstMatch = false
        val result = ArrayList<String>()
        for ((edge, key) in SIZE_KEYS_BY_EDGE) {
            if (largestEdge <= edge) {
                if (!skippedFirstMatch) {
                    skippedFirstMatch = true
                } else {
                    result.add(key)
                }
            }
        }
        return result
    }

    /** Builds the size-independent cacheable prefix URL for [photo]. */
    fun getCacheableUrl(photo: FlickrPhoto): String {
        val farm = photo.farm
        return if (farm.isBlank() || farm == "0") {
            "https://live.staticflickr.com/${photo.server}/${photo.id}_${photo.secret}_"
        } else {
            "https://farm$farm.staticflickr.com/${photo.server}/${photo.id}_${photo.secret}_"
        }
    }

    /** Returns the sized Flickr photo URL for [photo] at [width] x [height]. */
    fun getPhotoUrl(photo: FlickrPhoto, width: Int, height: Int): String =
        getPhotoUrl(photo, getSizeKey(width, height))

    /** Returns the Flickr photo URL for [photo] and an explicit [sizeKey]. */
    fun getPhotoUrl(photo: FlickrPhoto, sizeKey: String): String {
        val cacheKey = UrlCacheKey(photo = photo, sizeKey = sizeKey)
        val cached = cachedUrls.get(cacheKey)
        if (cached != null) {
            return cached
        }
        val computed = "${photo.partialUrl}$sizeKey.jpg"
        cachedUrls.put(cacheKey, computed)
        return computed
    }

    /** Returns larger-resolution alternate URLs for [photo] relative to [width] x [height]. */
    fun getAlternateUrls(photo: FlickrPhoto, width: Int, height: Int): List<String> =
        getLargerSizeKeys(width, height).map { sizeKey -> getPhotoUrl(photo, sizeKey) }

    /** Builds the Flickr REST API search URL for [text]. */
    fun getSearchUrl(text: String, requireSafeOverQuality: Boolean = false): String {
        val encodedText = encodeQueryComponent(text)
        val safeParam = if (requireSafeOverQuality) SAFE_SEARCH_PARAM else ""
        val searchBase = getUrlForMethod("flickr.photos.search")
        return "$searchBase&text=$encodedText$PER_PAGE_PARAM$safeParam"
    }

    /** Builds the Flickr REST API recent photos URL. */
    fun getRecentUrl(): String = "${getUrlForMethod("flickr.photos.getRecent")}$PER_PAGE_PARAM"

    private fun getUrlForMethod(method: String): String =
        "$REST_BASE_URL?method=$method&format=json&api_key=${apiKeyConfig.encoded}"
}

private const val API_KEY_PROPERTY = "flickr.api.key"
private const val API_KEY_ENV = "FLICKR_API_KEY"
private const val URL_HEX_SHIFT = 4
private const val URL_HEX_MASK = 0x0F
private const val BYTE_MASK = 0xFF
private const val HEX_DIGITS = "0123456789ABCDEF"

private class ApiKeyConfig(val raw: String) {
    val encoded: String = encodeQueryComponent(raw)
}

internal expect fun readFlickrSystemProperty(name: String): String?

internal expect fun readFlickrEnvironmentVariable(name: String): String?

private fun resolveInitialApiKey(): String {
    val fromProp = normalizeApiKey(readFlickrSystemProperty(API_KEY_PROPERTY))
    val fromEnv = normalizeApiKey(readFlickrEnvironmentVariable(API_KEY_ENV))
    return when {
        fromProp.isNotEmpty() -> fromProp
        fromEnv.isNotEmpty() -> fromEnv
        else -> normalizeApiKey(FlickrBuildConfig.FLICKR_API_KEY)
    }
}

private fun normalizeApiKey(value: String?): String = value?.trim().orEmpty()

private fun isOriginalOrUnbounded(width: Int, height: Int): Boolean =
    width == CoreTarget.SIZE_ORIGINAL ||
        height == CoreTarget.SIZE_ORIGINAL ||
        (width <= 0 && height <= 0)

private fun encodeQueryComponent(value: String): String {
    if (value.isEmpty()) {
        return ""
    }
    val bytes = value.encodeToByteArray()
    val sb = StringBuilder(bytes.size)
    for (byte in bytes) {
        val code = byte.toInt() and BYTE_MASK
        if (isUnreservedUrlByte(code)) {
            sb.append(code.toChar())
        } else {
            sb.append('%')
            sb.append(HEX_DIGITS[(code ushr URL_HEX_SHIFT) and URL_HEX_MASK])
            sb.append(HEX_DIGITS[code and URL_HEX_MASK])
        }
    }
    return sb.toString()
}

private fun isUnreservedUrlByte(code: Int): Boolean =
    code in 'A'.code..'Z'.code ||
        code in 'a'.code..'z'.code ||
        code in '0'.code..'9'.code ||
        code == '-'.code ||
        code == '_'.code ||
        code == '.'.code ||
        code == '~'.code
