package com.bumptech.glide.ktor

import io.ktor.client.HttpClient
import io.ktor.client.engine.js.JsClientEngineConfig
import io.ktor.client.fetchOptions
import io.ktor.client.request.HttpRequestBuilder
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.toJsString

internal actual fun isBrowserFetchEngine(httpClient: HttpClient): Boolean =
    httpClient.engineConfig is JsClientEngineConfig

@OptIn(ExperimentalWasmJsInterop::class)
internal actual fun configurePlatformSingleHopRequest(
    request: HttpRequestBuilder,
    httpClient: HttpClient,
) {
    if (isBrowserFetchEngine(httpClient)) {
        request.fetchOptions { redirect = "follow".toJsString() }
    }
}
