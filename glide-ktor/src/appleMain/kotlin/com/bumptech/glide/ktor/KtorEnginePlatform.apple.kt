package com.bumptech.glide.ktor

import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder

internal actual fun isBrowserFetchEngine(httpClient: HttpClient): Boolean = false

internal actual fun configurePlatformSingleHopRequest(
    request: HttpRequestBuilder,
    httpClient: HttpClient,
): Unit = Unit
