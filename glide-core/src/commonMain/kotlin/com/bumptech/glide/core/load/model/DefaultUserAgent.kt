package com.bumptech.glide.core.load.model

/** Returns the platform's default HTTP User-Agent string, or `null` if unavailable. */
internal expect fun defaultUserAgent(): String?
