@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.compose.test

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import com.bumptech.glide.core.GlideCore

/**
 * Returns `true` when the runtime provides full browser DOM/Canvas/`createImageBitmap` image
 * decoding and canvas pixel rendering (`false` when running under `wasmJsNodeTest`, `true` in
 * `wasmJsBrowserTest` headless Chromium and all native/JVM targets).
 */
internal expect fun isBrowserOrNativePixelEnvironmentAvailable(): Boolean

/** Captures the rendered semantics node pixels via the target Compose test runtime. */
internal expect fun SemanticsNodeInteraction.captureNodeToImage(): ImageBitmap

/** Builds a real [GlideCore] configured with platform decoders and a `NoOpDiskCache`. */
internal expect fun createRealPlatformGlideCore(): GlideCore

/**
 * Suspends until [condition] becomes `true`, pumping browser event-loop timers on `wasmJs` so real
 * asynchronous `createImageBitmap` Promises resolve during Compose UI tests.
 */
internal expect suspend fun ComposeUiTest.awaitUiCondition(
    timeoutMillis: Long = DEFAULT_UI_WAIT_TIMEOUT_MS,
    condition: () -> Boolean,
)

private const val DEFAULT_UI_WAIT_TIMEOUT_MS = 15_000L
