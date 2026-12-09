@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.ktor

import com.bumptech.glide.core.load.CoreHttpException
import io.ktor.client.HttpClient
import io.ktor.client.engine.js.JsClientEngineConfig
import io.ktor.client.engine.js.JsError
import io.ktor.client.fetch.RequestInit
import io.ktor.client.fetchOptions
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.HttpSendPipeline
import io.ktor.client.utils.buildHeaders
import io.ktor.client.utils.wrapHeaders
import io.ktor.http.content.OutgoingContent
import io.ktor.util.AttributeKey
import io.ktor.util.Attributes
import io.ktor.util.pipeline.PipelinePhase
import kotlin.coroutines.cancellation.CancellationException
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsException
import kotlin.js.js
import kotlin.js.toJsString

private const val FETCH_OPTIONS_ATTR_NAME = "FetchOptions"
private const val FOLLOW_REDIRECT_MARKER_HEADER = "x-glide-wasm-follow-redirect"
private const val REDIRECT_FOLLOW = "follow"
private const val KTOR_FETCH_ERROR_MESSAGE = "Fail to fetch"

private val WasmRedirectPhase = PipelinePhase("GlideWasmRedirect")
private val WasmRedirectHookInstalledKey = AttributeKey<Boolean>("GlideWasmRedirectHookInstalled")
private val WasmSingleHopRequestKey = AttributeKey<Boolean>("GlideWasmSingleHopRequest")

private val FollowRedirectRequestInit: RequestInit.() -> Unit = {
    redirect = REDIRECT_FOLLOW.toJsString()
}

internal actual fun isBrowserFetchEngine(httpClient: HttpClient): Boolean =
    httpClient.engineConfig is JsClientEngineConfig

internal actual fun configurePlatformSingleHopRequest(
    request: HttpRequestBuilder,
    httpClient: HttpClient,
) {
    if (!isBrowserFetchEngine(httpClient)) {
        return
    }
    ensureWasmRedirectHook(httpClient)
    request.attributes.put(WasmSingleHopRequestKey, true)
}

internal actual fun mapPlatformFetchThrowable(
    throwable: Throwable,
    url: String,
): CoreHttpException? {
    if (throwable is CancellationException) {
        return null
    }
    val isFetchFailure =
        throwable is JsError || throwable is JsException || isKtorFetchError(throwable)
    return if (isFetchFailure) {
        CoreHttpException("Failed to fetch $url", CoreHttpException.UNKNOWN, throwable)
    } else {
        null
    }
}

private fun isKtorFetchError(throwable: Throwable): Boolean {
    if (throwable::class != Error::class) {
        return false
    }
    val cause = throwable.cause
    return cause is JsError || cause is JsException || throwable.message == KTOR_FETCH_ERROR_MESSAGE
}

private fun ensureWasmRedirectHook(httpClient: HttpClient) {
    if (!httpClient.attributes.contains(WasmRedirectHookInstalledKey)) {
        httpClient.attributes.computeIfAbsent(WasmRedirectHookInstalledKey) {
            httpClient.sendPipeline.insertPhaseBefore(
                HttpSendPipeline.Phases.Engine,
                WasmRedirectPhase,
            )
            httpClient.sendPipeline.intercept(WasmRedirectPhase) { subject ->
                if (context.attributes.contains(WasmSingleHopRequestKey)) {
                    if (!hasFetchOptionsAttribute(context.attributes)) {
                        context.fetchOptions(FollowRedirectRequestInit)
                    } else if (subject is OutgoingContent) {
                        ensureGlobalFetchRedirectHook()
                        proceedWith(
                            subject.wrapHeaders { existing ->
                                buildHeaders {
                                    appendAll(existing)
                                    append(FOLLOW_REDIRECT_MARKER_HEADER, "1")
                                }
                            }
                        )
                    }
                }
            }
            true
        }
    }
}

private fun ensureGlobalFetchRedirectHook(): Unit =
    js(
        """{
        if (typeof globalThis === "undefined" || typeof globalThis.fetch !== "function") return;
        const currentFetch = globalThis.fetch;
        if (currentFetch.__glideWasmRedirectHook) return;
        const wrappedFetch = function(input, init) {
            const headers = init && init.headers;
            if (headers) {
                if (typeof headers.has === "function" && typeof headers.delete === "function") {
                    if (headers.has("x-glide-wasm-follow-redirect")) {
                        headers.delete("x-glide-wasm-follow-redirect");
                        init.redirect = "follow";
                    }
                } else if (
                    Object.prototype.hasOwnProperty.call(headers, "x-glide-wasm-follow-redirect")
                ) {
                    delete headers["x-glide-wasm-follow-redirect"];
                    init.redirect = "follow";
                }
            }
            return currentFetch.apply(this, arguments);
        };
        wrappedFetch.__glideWasmRedirectHook = true;
        globalThis.fetch = wrappedFetch;
    }"""
    )

private fun hasFetchOptionsAttribute(attributes: Attributes): Boolean =
    attributes.allKeys.any { it.name == FETCH_OPTIONS_ATTR_NAME }
