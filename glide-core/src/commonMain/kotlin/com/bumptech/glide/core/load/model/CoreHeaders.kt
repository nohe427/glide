package com.bumptech.glide.core.load.model

/**
 * Wrapper for a set of HTTP headers to include in a Glide network request.
 *
 * Implementations must implement [equals] and [hashCode] so they can participate in cache keys.
 */
public interface CoreHeaders {
    /** Returns a non-null map containing the HTTP headers to apply to a request. */
    public fun getHeaders(): Map<String, String>

    public companion object {
        /** An empty [CoreHeaders] instance with no headers. */
        public val NONE: CoreHeaders =
            object : CoreHeaders {
                override fun getHeaders(): Map<String, String> = emptyMap()
            }

        /** A [CoreHeaders] instance containing platform default headers. */
        public val DEFAULT: CoreHeaders = CoreLazyHeaders.Builder().build()
    }
}
