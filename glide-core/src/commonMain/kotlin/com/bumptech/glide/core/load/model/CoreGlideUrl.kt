package com.bumptech.glide.core.load.model

import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.util.CoreUriEncoder
import kotlin.concurrent.Volatile

/**
 * Multiplatform wrapper for HTTP/HTTPS URL strings with lazy RFC-3986 percent-encoding and optional
 * [CoreHeaders].
 */
public open class CoreGlideUrl(
    url: String,
    private val headers: CoreHeaders = CoreHeaders.DEFAULT,
) : CoreKey {
    private val stringUrl: String = url
    @Volatile private var safeStringUrl: String? = null
    @Volatile private var cacheKeyBytes: ByteArray? = null
    private var cachedHashCode: Int = 0

    init {
        require(url.isNotEmpty()) { "URL must not be empty" }
    }

    /**
     * Returns a properly RFC-3986 escaped URL string matching `android.net.Uri.encode` with
     * [ALLOWED_URI_CHARS].
     */
    public fun toStringUrl(): String {
        var encoded = safeStringUrl
        if (encoded.isNullOrEmpty()) {
            encoded = CoreUriEncoder.encode(stringUrl, ALLOWED_URI_CHARS)
            safeStringUrl = encoded
        }
        return encoded
    }

    /** Returns the HTTP headers associated with this URL. */
    public fun getHeaders(): Map<String, String> = headers.getHeaders()

    /**
     * Returns an inexpensive unescaped string suitable for use as a disk cache key. Does not
     * include headers.
     */
    public open fun getCacheKey(): String = stringUrl

    override fun toString(): String = getCacheKey()

    override fun updateDiskCacheKey(digest: KeyDigest) {
        digest.update(getCacheKeyBytes())
    }

    private fun getCacheKeyBytes(): ByteArray {
        var bytes = cacheKeyBytes
        if (bytes == null) {
            bytes = getCacheKey().encodeToByteArray()
            cacheKeyBytes = bytes
        }
        return bytes
    }

    override fun equals(other: Any?): Boolean =
        other is CoreGlideUrl && getCacheKey() == other.getCacheKey() && headers == other.headers

    override fun hashCode(): Int {
        if (cachedHashCode == 0) {
            var result = getCacheKey().hashCode()
            result = HASH_MULTIPLIER * result + headers.hashCode()
            cachedHashCode = result
        }
        return cachedHashCode
    }

    public companion object {
        /** Characters preserved unescaped by [toStringUrl], matching Glide's `GlideUrl`. */
        public const val ALLOWED_URI_CHARS: String = "@#&=*+-_.,:!?()/~'%;$[]"

        private const val HASH_MULTIPLIER = 31
    }
}
