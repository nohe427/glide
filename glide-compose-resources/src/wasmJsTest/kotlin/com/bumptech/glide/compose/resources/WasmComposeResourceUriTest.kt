@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.compose.resources

import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.WasmPlatformImage
import com.bumptech.glide.core.load.BufferedSourceEncoder
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.cache.createWasmDiskCache
import com.bumptech.glide.core.load.resource.bitmap.CoreDefaultImageHeaderParser
import com.bumptech.glide.core.load.resource.bitmap.WasmImageDecoder
import com.bumptech.glide.core.registry.MutableTypeHierarchy
import com.bumptech.glide.core.request.target.CoreTarget
import kotlin.coroutines.resume
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.runTest
import okio.BufferedSource

class WasmUriRoutingIntegrationTest : BaseUriRoutingIntegrationTest()

class WasmComposeResourceUriReaderAndCancellationTest {
    @Test
    fun wasmFallbackWithoutHttpLoaderReportsRemoteDataSourceAndDiskCaches() = runTest {
        withTestComposeResourcesEnvironment {
            val core = buildNoHttpFallbackCore()
            core.clearDiskCache()
            core.clearMemory()
            try {
                val url =
                    "http://localhost/composeResources/glide_test_resources/" +
                        "drawable/test_raster.png"
                assertFallbackLoadSource(core, url, CoreDataSource.REMOTE)
                core.clearMemory()
                assertFallbackLoadSource(core, url, CoreDataSource.DATA_DISK_CACHE)
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }
        }
    }

    private fun buildNoHttpFallbackCore(): GlideCore =
        GlideCore.builder()
            .diskCache(createWasmDiskCache("wasm-compose-fallback-test"))
            .installComposeResources()
            .components {
                (typeHierarchy as? MutableTypeHierarchy)?.registerSubtype(
                    WasmPlatformImage::class,
                    PlatformImage::class,
                )
                register(CoreDefaultImageHeaderParser())
                append(BufferedSource::class, BufferedSourceEncoder())
                append(
                    CoreRegistry.BUCKET_BITMAP,
                    BufferedSource::class,
                    WasmPlatformImage::class,
                    WasmImageDecoder({ getImageHeaderParsers() }, coreArrayPool()),
                )
            }
            .build()

    private suspend fun assertFallbackLoadSource(
        core: GlideCore,
        url: String,
        expectedSource: CoreDataSource,
    ) {
        val result =
            core.execute(
                ImageRequest.builder(url, PlatformImage::class)
                    .config {
                        override(CoreTarget.SIZE_ORIGINAL)
                        diskCacheStrategy(CoreDiskCacheStrategy.AUTOMATIC)
                    }
                    .build()
            )
        val success = assertIs<GlideResult.Success<PlatformImage>>(result)
        try {
            assertEquals(expectedSource, success.dataSource)
            assertEquals(RASTER_DIM, success.value.width)
        } finally {
            success.release()
        }
    }

    @Test
    fun wasmReaderSupportsRootRelativeComposePathAndRejectsGeneralUrls() = runTest {
        withTestComposeResourcesEnvironment {
            val core = createPlatformTestGlideCore()
            core.clearDiskCache()
            core.clearMemory()
            try {
                val result =
                    core.execute(
                        ImageRequest.builder(
                                "/composeResources/glide_test_resources/drawable/test_raster.png",
                                PlatformImage::class,
                            )
                            .config { override(CoreTarget.SIZE_ORIGINAL) }
                            .build()
                    )
                val success = assertIs<GlideResult.Success<PlatformImage>>(result)
                try {
                    assertEquals(CoreDataSource.LOCAL, success.dataSource)
                    assertEquals(RASTER_DIM, success.value.width)
                } finally {
                    success.release()
                }
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }

            val reader = createDefaultComposeResourceUriReader()
            assertFailsWith<IllegalArgumentException> {
                reader.readUriBytes("https://example.com/icon.png")
            }
            assertFailsWith<IllegalArgumentException> {
                reader.readUriBytes("file:///tmp/my photos/icon.png")
            }
        }
    }

    @Test
    fun fetchWasmResourceUriBytesAbortsControllerWhenCancelledDuringArrayBuffer() = runTest {
        withTestComposeResourcesEnvironment {
            val state = jsInstallPendingArrayBufferFetchMock()
            try {
                val deferred =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        fetchWasmResourceUriBytes("/composeResources/sample/drawable/icon.png")
                    }
                awaitMicrotaskYield()
                assertTrue(jsArrayBufferStarted(state), "Expected response.arrayBuffer() to begin")
                assertFalse(jsWasAborted(state), "Signal must not be aborted before cancellation")

                deferred.cancel()
                awaitMicrotaskYield()

                assertTrue(
                    jsWasAborted(state),
                    "Expected AbortController.abort() when cancelled during arrayBuffer()",
                )
                assertFailsWith<CancellationException> { deferred.await() }
            } finally {
                jsRestoreFetchMock(state)
            }
        }
    }

    @Test
    fun fetchWasmResourceUriBytesAbortsControllerWhenCancelledDuringFetchAndSuccess() = runTest {
        val sampleUri = "/composeResources/sample/drawable/icon.png"
        withTestComposeResourcesEnvironment {
            val state = jsInstallPendingFetchMock()
            try {
                val deferred =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        fetchWasmResourceUriBytes(sampleUri)
                    }
                awaitMicrotaskYield()
                assertFalse(jsWasAborted(state))

                deferred.cancel()
                awaitMicrotaskYield()

                assertTrue(
                    jsWasAborted(state),
                    "Expected AbortController.abort() when cancelled during fetch()",
                )
                assertFailsWith<CancellationException> { deferred.await() }
            } finally {
                jsRestoreFetchMock(state)
            }

            val expected = TestRes.readBytes("drawable/test_raster.png")
            val successUrl =
                "http://localhost/composeResources/glide_test_resources/drawable/test_raster.png"
            val actual = fetchWasmResourceUriBytes(successUrl)
            assertContentEquals(expected, actual)
        }
    }

    private fun coreArrayPool() =
        com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool()

    private suspend fun awaitMicrotaskYield() {
        suspendCancellableCoroutine<Unit> { continuation ->
            jsQueueMicrotask {
                if (continuation.isActive) {
                    continuation.resume(Unit)
                }
            }
        }
    }

    private companion object {
        private const val RASTER_DIM = 2
    }
}

private fun jsQueueMicrotask(action: () -> Unit): Unit =
    js("{ globalThis.queueMicrotask(action); }")

private fun jsInstallPendingArrayBufferFetchMock(): JsAny =
    js(
        """(() => {
            const state = {
                prevFetch: globalThis.fetch,
                prevWindowFetch: globalThis.window ? globalThis.window.fetch : undefined,
                aborted: false,
                arrayBufferStarted: false,
            };
            const mockFetch = async (_url, init) => {
                const signal = init && init.signal;
                if (signal && typeof signal.addEventListener === 'function') {
                    signal.addEventListener('abort', () => { state.aborted = true; });
                }
                return {
                    ok: true,
                    status: 200,
                    arrayBuffer: () => {
                        state.arrayBufferStarted = true;
                        return new Promise(() => {});
                    },
                };
            };
            globalThis.fetch = mockFetch;
            if (globalThis.window) globalThis.window.fetch = mockFetch;
            return state;
        })()"""
    )

private fun jsInstallPendingFetchMock(): JsAny =
    js(
        """(() => {
            const state = {
                prevFetch: globalThis.fetch,
                prevWindowFetch: globalThis.window ? globalThis.window.fetch : undefined,
                aborted: false,
                arrayBufferStarted: false,
            };
            const mockFetch = (_url, init) => {
                const signal = init && init.signal;
                if (signal && typeof signal.addEventListener === 'function') {
                    signal.addEventListener('abort', () => { state.aborted = true; });
                }
                return new Promise(() => {});
            };
            globalThis.fetch = mockFetch;
            if (globalThis.window) globalThis.window.fetch = mockFetch;
            return state;
        })()"""
    )

private fun jsArrayBufferStarted(state: JsAny): Boolean = js("Boolean(state.arrayBufferStarted)")

private fun jsWasAborted(state: JsAny): Boolean = js("Boolean(state.aborted)")

private fun jsRestoreFetchMock(state: JsAny): Unit =
    js(
        """{
            globalThis.fetch = state.prevFetch;
            if (globalThis.window) globalThis.window.fetch = state.prevWindowFetch;
        }"""
    )
