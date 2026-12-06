package com.bumptech.glide.core.load

import okio.IOException

/**
 * Multiplatform HTTP fetch exception exposing the HTTP [statusCode] or [UNKNOWN] (`-1`) when a
 * transport error prevented receiving a status code.
 */
public class CoreHttpException(
    message: String,
    /** HTTP response status code, or [UNKNOWN] (`-1`) if unavailable. */
    public val statusCode: Int = UNKNOWN,
    cause: Throwable? = null,
) : IOException("$message, status code: $statusCode", cause) {
    /** Creates an exception for [statusCode] with a default message. */
    public constructor(statusCode: Int) : this("Http request failed", statusCode)

    public companion object {
        /** Status code used when a network or redirect error occurred before an HTTP status. */
        public const val UNKNOWN: Int = -1
    }
}
