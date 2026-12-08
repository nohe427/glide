package com.bumptech.glide.ktor

import com.bumptech.glide.core.load.CoreHttpException
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder

internal expect fun isBrowserFetchEngine(httpClient: HttpClient): Boolean

internal expect fun configurePlatformSingleHopRequest(
    request: HttpRequestBuilder,
    httpClient: HttpClient,
)

internal expect fun mapPlatformFetchThrowable(throwable: Throwable, url: String): CoreHttpException?
