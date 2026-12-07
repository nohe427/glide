package com.bumptech.glide.ktor

import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder

internal expect fun isBrowserFetchEngine(httpClient: HttpClient): Boolean

internal expect fun configurePlatformSingleHopRequest(
    request: HttpRequestBuilder,
    httpClient: HttpClient,
)
