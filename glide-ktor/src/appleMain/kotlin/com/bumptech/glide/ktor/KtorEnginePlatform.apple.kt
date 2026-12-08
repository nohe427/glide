package com.bumptech.glide.ktor

import com.bumptech.glide.core.load.CoreHttpException
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder

internal actual fun isBrowserFetchEngine(httpClient: HttpClient): Boolean = false

internal actual fun configurePlatformSingleHopRequest(
    request: HttpRequestBuilder,
    httpClient: HttpClient,
): Unit = Unit

internal actual fun mapPlatformFetchThrowable(
    throwable: Throwable,
    url: String,
): CoreHttpException? = null
