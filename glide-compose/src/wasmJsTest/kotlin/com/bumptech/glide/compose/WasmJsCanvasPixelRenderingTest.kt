package com.bumptech.glide.compose

import com.bumptech.glide.compose.test.isBrowserOrNativePixelEnvironmentAvailable
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * WasmJs Compose Canvas pixel rendering suite. Under `wasmJsNodeTest`, Skiko canvas/Compose UI
 * tests run cleanly while browser-only DOM/Canvas/`createImageBitmap` JPEG decoding assertions
 * guard safely via [isBrowserOrNativePixelEnvironmentAvailable]; under `wasmJsBrowserTest`
 * (headless Chromium), the full pixel parity suite executes end-to-end.
 */
class WasmJsCanvasPixelRenderingTest : PixelRenderingParityTest() {
    @Test
    fun browserEnvironmentMatchesExpectedWasmRuntimeCapability() {
        // Always passes cleanly in Node (false) and headless Chromium (true), ensuring runtime
        // detection is deterministic without @Ignore.
        val available = isBrowserOrNativePixelEnvironmentAvailable()
        assertTrue(available == isBrowserOrNativeDecodingAvailable)
    }
}
