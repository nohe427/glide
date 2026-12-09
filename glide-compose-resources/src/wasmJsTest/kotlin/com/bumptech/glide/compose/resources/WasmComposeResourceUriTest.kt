@file:OptIn(ExperimentalWasmJsInterop::class)
@file:Suppress("MagicNumber", "TooManyFunctions")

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
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.runTest
import okio.BufferedSource
import org.jetbrains.compose.resources.getSystemResourceEnvironment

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

    @Test
    fun wasmSystemQualifiersUse96DpiBucketingAndMatchSystemEnvironment() = runTest {
        withTestComposeResourcesEnvironment {
            val savedWindowState = jsSaveWindowEnvMock()
            try {
                jsSetWindowEnv(dpr = 2.0, dark = true, lang = "fr-FR")
                val systemEnv = getSystemResourceEnvironment()
                val qualifiers = currentSystemDrawableResourceQualifiers()
                assertEquals(resolveQualifiersFromEnvironment(systemEnv), qualifiers)
                assertEquals(DPI_HDPI, qualifiers.densityDpi)
                assertTrue(qualifiers.isDarkTheme)
                assertEquals("fr", qualifiers.language)
                assertEquals("FR", qualifiers.region)

                val modelKey = DrawableResourceModel(TestRes.drawable.test_raster).toKey()
                val envKey = DrawableResourceKey(TestRes.drawable.test_raster, systemEnv, null)
                assertEquals(envKey, modelKey)

                jsSetWindowEnv(dpr = 3.0, dark = false, lang = "zh-Hans-CN")
                val xhdpiQualifiers = currentSystemDrawableResourceQualifiers()
                assertEquals(
                    resolveQualifiersFromEnvironment(getSystemResourceEnvironment()),
                    xhdpiQualifiers,
                )
                assertEquals(DPI_XHDPI, xhdpiQualifiers.densityDpi)
                assertFalse(xhdpiQualifiers.isDarkTheme)
                assertEquals("zh", xhdpiQualifiers.language)
                assertEquals("Hans", xhdpiQualifiers.script)
                assertEquals("CN", xhdpiQualifiers.region)
            } finally {
                jsRestoreWindowEnvMock(savedWindowState)
            }
        }
    }

    @Test
    fun wasmRejectsTraversalAndBackslashesWithoutIssuingFetch() = runTest {
        withTestComposeResourcesEnvironment {
            assertTrue(
                isPlatformSupportedComposeResourceUri(
                    "/composeResources/glide_test_resources/drawable/test_raster.png"
                )
            )
            val spyState = jsInstallFetchSpyMock()
            try {
                val reader = createDefaultComposeResourceUriReader()
                val unsafeRootPaths =
                    listOf(
                        "/composeResources/../../api/private",
                        "/composeResources/%2e%2e/api/private",
                        "/composeResources/a\\b.png",
                    )
                for (path in unsafeRootPaths) {
                    assertFalse(
                        isPlatformSupportedComposeResourceUri(path),
                        "Expected unsafe root path rejected: $path",
                    )
                    assertFailsWith<IllegalArgumentException>("Expected reader rejection: $path") {
                        reader.readUriBytes(path)
                    }
                }

                val unsafeOtherPaths =
                    listOf(
                        "composeResources/../../api/private",
                        "./composeResources/%2e%2e/api/private",
                        "http://localhost/composeResources/../../api/private",
                        "https://cdn.example.com/composeResources/%2e%2e/api/private",
                        "http://composeResources/api/private",
                    )
                for (uri in unsafeOtherPaths) {
                    assertFailsWith<IllegalArgumentException>("Expected reader rejection: $uri") {
                        reader.readUriBytes(uri)
                    }
                }
                assertEquals(0, jsFetchCallCount(spyState))
            } finally {
                jsRestoreFetchMock(spyState)
            }
        }
    }

    @Test
    fun jsArrayBufferToByteArrayCoversChunkBoundariesAndLargePayloads() = runTest {
        withTestComposeResourcesEnvironment {
            val sizes =
                listOf(
                    0,
                    1,
                    2,
                    7,
                    8,
                    9,
                    15,
                    16,
                    17,
                    63,
                    64,
                    65,
                    1023,
                    1024,
                    65_535,
                    65_536,
                    65_537,
                    131_071,
                    131_072,
                    131_073,
                    262_144,
                    1_048_576,
                )
            for (size in sizes) {
                val expected = buildDeterministicBytes(size)
                assertContentEquals(
                    expected,
                    jsArrayBufferToByteArray(jsBuildDeterministicArrayBuffer(size)),
                    "jsArrayBufferToByteArray mismatch for size=$size",
                )
            }

            for (size in listOf(0, 1, 65_535, 65_536, 65_537, 262_144, 1_048_576)) {
                val expected = buildDeterministicBytes(size)
                val fetchState = jsInstallStaticPayloadFetchMock(size)
                try {
                    val actual =
                        fetchWasmResourceUriBytes("/composeResources/test/payload_$size.bin")
                    assertContentEquals(
                        expected,
                        actual,
                        "fetchWasmResourceUriBytes mismatch for size=$size",
                    )
                } finally {
                    jsRestoreFetchMock(fetchState)
                }
            }
        }
    }

    @Test
    fun jsArrayBufferToByteArrayPreservesFullByteRangeAcrossTailLengths() {
        val allBytes = ByteArray(256) { it.toByte() }
        for (tail in 0..7) {
            val input =
                ByteArray(allBytes.size + tail) { idx ->
                    if (idx < allBytes.size) allBytes[idx] else (0xFF - idx).toByte()
                }
            assertContentEquals(
                input,
                jsArrayBufferToByteArray(jsBuildArrayBufferFromByteArray(input)),
                "Full 0..255 byte range mismatch for tail=$tail",
            )
        }
    }

    @Test
    fun jsArrayBufferToByteArrayUsesChunkedBulkCopyWithZeroPerByteReads() = runTest {
        withTestComposeResourcesEnvironment {
            val savedUint8 = jsSaveUint8ArrayConstructor()
            try {
                val counter = jsInstallUint8ArrayCountingWrapper()
                val cases =
                    listOf(0 to 0, 1 to 1, 65_536 to 1, 65_537 to 2, 262_144 to 4, 1_048_576 to 16)
                for ((size, expectedChunks) in cases) {
                    val expected = buildDeterministicBytes(size)
                    val arrayBuffer = jsBuildDeterministicArrayBuffer(size)

                    jsResetUint8ArrayCounters(counter)
                    val directActual = jsArrayBufferToByteArray(arrayBuffer)
                    assertContentEquals(expected, directActual)
                    assertEquals(0, jsReadCounterInt(counter, "indexReads"))
                    assertEquals(expectedChunks, jsReadCounterInt(counter, "subarrayCalls"))
                    assertEquals(1, jsReadCounterInt(counter, "newFromBufferCalls"))
                    assertEquals(1, jsReadCounterInt(counter, "lengthReads"))

                    val fetchState = jsInstallStaticPayloadFetchMock(size)
                    try {
                        jsResetUint8ArrayCounters(counter)
                        val fetchedActual =
                            fetchWasmResourceUriBytes("/composeResources/test/chunk_$size.bin")
                        assertContentEquals(expected, fetchedActual)
                        val newFromBuf = jsReadCounterInt(counter, "newFromBufferCalls")
                        val lenReads = jsReadCounterInt(counter, "lengthReads")
                        val idxReads = jsReadCounterInt(counter, "indexReads")
                        val subCalls = jsReadCounterInt(counter, "subarrayCalls")
                        assertEquals(0, idxReads)
                        assertEquals(expectedChunks, subCalls)
                        assertEquals(1, newFromBuf)
                        assertEquals(1, lenReads)
                        val totalInterop = newFromBuf + lenReads + idxReads + subCalls
                        println(
                            "INTEROP_COUNT size=$size newFromBuf=$newFromBuf lenReads=$lenReads " +
                                "indexReads=$idxReads subarrayCalls=$subCalls " +
                                "totalInterop=$totalInterop"
                        )
                    } finally {
                        jsRestoreFetchMock(fetchState)
                    }
                }
            } finally {
                jsRestoreUint8ArrayConstructor(savedUint8)
            }
        }
    }

    @Test
    fun jsArrayBufferToByteArrayFallsBackWhenLinearMemoryIsUnavailableOrDetached() = runTest {
        val originalProvider = wasmResourceLinearMemoryProvider
        val testSizes = listOf(0, 1, 17, 65_537, 131_073)
        try {
            val brokenProviders: List<() -> JsAny?> =
                listOf(
                    { null },
                    { error("Simulated missing wasmMemory") },
                    { jsCreateMemoryWithoutBuffer() },
                    { jsCreateMemoryWithThrowingBufferGetter() },
                    { jsCreateMemoryWithDetachedBuffer() },
                    { jsCreateFailAfterFirstReadMemory(originalProvider()!!) },
                )
            for (provider in brokenProviders) {
                wasmResourceLinearMemoryProvider = provider
                for (size in testSizes) {
                    val expected = buildDeterministicBytes(size)
                    val buffer = jsBuildDeterministicArrayBuffer(size)
                    assertContentEquals(expected, jsArrayBufferToByteArray(buffer))
                }
            }
        } finally {
            wasmResourceLinearMemoryProvider = originalProvider
        }

        val memory = wasmResourceLinearMemoryProvider()!!
        val preGrow = buildDeterministicBytes(131_073)
        assertContentEquals(
            preGrow,
            jsArrayBufferToByteArray(jsBuildDeterministicArrayBuffer(131_073)),
        )
        val prevBuffer = jsReadMemoryBuffer(memory)
        val grewPages = jsGrowWasmMemory(memory, 1)
        assertTrue(grewPages >= 0, "Expected WebAssembly.Memory.grow(1) to succeed")
        assertEquals(0, jsArrayBufferByteLength(prevBuffer))
        val postGrow = buildDeterministicBytes(131_073)
        assertContentEquals(
            postGrow,
            jsArrayBufferToByteArray(jsBuildDeterministicArrayBuffer(131_073)),
        )
    }

    @Test
    fun wasmResourceFetchInteropThroughputSmokeLogsTimingsDeterministically() = runTest {
        withTestComposeResourcesEnvironment {
            for (size in listOf(0, 262_144, 1_048_576)) {
                val expected = buildDeterministicBytes(size)
                val ab = jsBuildDeterministicArrayBuffer(size)
                val iters = if (size >= 1_048_576) 10 else 20
                repeat(3) { assertEquals(size, jsArrayBufferToByteArray(ab).size) }
                val directPerfStart = jsPerformanceNow()
                val directMonoStart = TimeSource.Monotonic.markNow()
                var lastDirect = ByteArray(0)
                repeat(iters) { lastDirect = jsArrayBufferToByteArray(ab) }
                val directPerfMs = (jsPerformanceNow() - directPerfStart) / iters
                val directMonoMs = directMonoStart.elapsedNow().inWholeMicroseconds / 1000.0 / iters
                assertContentEquals(expected, lastDirect)

                val fetchState = jsInstallStaticPayloadFetchMock(size)
                try {
                    repeat(3) {
                        val warmup =
                            fetchWasmResourceUriBytes("/composeResources/test/bench_$size.bin")
                        assertEquals(size, warmup.size)
                    }
                    val perfStart = jsPerformanceNow()
                    val monoStart = TimeSource.Monotonic.markNow()
                    var lastFetched = ByteArray(0)
                    repeat(iters) {
                        lastFetched =
                            fetchWasmResourceUriBytes("/composeResources/test/bench_$size.bin")
                    }
                    val fetchPerfMs = (jsPerformanceNow() - perfStart) / iters
                    val fetchMonoMs = monoStart.elapsedNow().inWholeMicroseconds / 1000.0 / iters
                    assertContentEquals(expected, lastFetched)
                    println(
                        "BENCH_TIMING size=$size iters=$iters " +
                            "directPerfMs=$directPerfMs directMonoMs=$directMonoMs " +
                            "fetchPerfMs=$fetchPerfMs fetchMonoMs=$fetchMonoMs"
                    )
                } finally {
                    jsRestoreFetchMock(fetchState)
                }
            }
        }
    }

    @Test
    fun fetchWasmResourceUriBytesRejectsCleanlyWithoutHangingOnExoticJsErrors() =
        runTest(timeout = 5.seconds) {
            withTestComposeResourcesEnvironment {
                val expectedSubstrings =
                    listOf(
                        "nullProtoEmpty" to "",
                        "nullProtoWithMessage" to "null-proto error",
                        "symbol" to "Symbol(boom-symbol)",
                        "throwingMessageGetter" to "",
                        "throwingToString" to "",
                        "throwingMessageObjectToString" to "",
                        "throwingProxy" to "",
                        "nullValue" to "Unknown JS error",
                        "undefinedValue" to "Unknown JS error",
                        "stringValue" to "string-rejection-error",
                        "errorObject" to "standard-js-error",
                    )
                for ((kind, expectedSubstring) in expectedSubstrings) {
                    assertRejectingFetchKind(kind, rejectOnArrayBuffer = false, expectedSubstring)
                    assertRejectingFetchKind(kind, rejectOnArrayBuffer = true, expectedSubstring)
                }

                for (nonThenableKind in listOf("nonThenable", "throwingThenGetter")) {
                    val state = jsInstallNonThenableFetchMock(nonThenableKind)
                    try {
                        assertFailsWith<IllegalStateException>(
                            "Expected IllegalStateException for $nonThenableKind"
                        ) {
                            fetchWasmResourceUriBytes("/composeResources/test/$nonThenableKind.png")
                        }
                    } finally {
                        jsRestoreFetchMock(state)
                    }
                }
            }
        }

    private suspend fun assertRejectingFetchKind(
        kind: String,
        rejectOnArrayBuffer: Boolean,
        expectedSubstring: String,
    ) {
        val state = jsInstallRejectingFetchMock(kind, rejectOnArrayBuffer = rejectOnArrayBuffer)
        val stage = if (rejectOnArrayBuffer) "arrayBuffer()" else "fetch()"
        try {
            val ex =
                assertFailsWith<IllegalStateException>(
                    "Expected rejection during $stage for kind=$kind"
                ) {
                    fetchWasmResourceUriBytes("/composeResources/test/${stage}_$kind.png")
                }
            val msg = ex.message.orEmpty()
            assertTrue(msg.isNotEmpty(), "Expected non-empty message for $stage kind=$kind")
            if (expectedSubstring.isNotEmpty()) {
                assertTrue(
                    msg.contains(expectedSubstring),
                    "Expected '$expectedSubstring' in '$msg' for $stage kind=$kind",
                )
            }
        } finally {
            jsRestoreFetchMock(state)
        }
    }

    @Test
    fun awaitJsPromiseSingleShotResumptionHandlesDoubleSettlementAndCancellation() =
        runTest(timeout = 5.seconds) {
            val doubleRejectThenable = jsCreateDoubleRejectThenable()
            val rejectEx =
                assertFailsWith<IllegalStateException> { awaitJsPromise(doubleRejectThenable) }
            assertTrue(rejectEx.message.orEmpty().isNotEmpty())

            val fulfillThenReject = jsCreateFulfillThenRejectThenable()
            val value = awaitJsPromise(fulfillThenReject)
            assertTrue(value != null)

            val rejectThenThrow = jsCreateRejectThenThrowThenable()
            assertFailsWith<IllegalStateException> { awaitJsPromise(rejectThenThrow) }

            val deferredReject = jsCreateDeferredRejectPromise()
            var cancelled = false
            val job =
                async(start = CoroutineStart.UNDISPATCHED) {
                    awaitJsPromise(jsDeferredPromise(deferredReject)) { cancelled = true }
                }
            job.cancel()
            jsTriggerDeferredRejectNullProto(deferredReject)
            awaitMicrotaskYield()
            assertTrue(cancelled)
            assertFailsWith<CancellationException> { job.await() }
        }

    private fun buildDeterministicBytes(size: Int): ByteArray =
        ByteArray(size) { index -> ((index * 31 + 17) and 0xFF).toByte() }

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
        private const val DPI_HDPI = 240
        private const val DPI_XHDPI = 320
    }
}

private fun jsSaveWindowEnvMock(): JsAny =
    js(
        """(() => ({
            dpr: globalThis.window.devicePixelRatio,
            lang: globalThis.window.navigator.language,
            langs: globalThis.window.navigator.languages,
            matchMedia: globalThis.window.matchMedia,
        }))()"""
    )

private fun jsSetWindowEnv(dpr: Double, dark: Boolean, lang: String): Unit =
    js(
        """{
            globalThis.window.devicePixelRatio = dpr;
            globalThis.window.navigator.language = lang;
            globalThis.window.navigator.languages = [lang];
            globalThis.window.matchMedia = (q) => ({
                matches: dark, media: q,
                addListener: () => {}, removeListener: () => {},
                addEventListener: () => {}, removeEventListener: () => {},
            });
        }"""
    )

private fun jsRestoreWindowEnvMock(saved: JsAny): Unit =
    js(
        """{
            globalThis.window.devicePixelRatio = saved.dpr;
            globalThis.window.navigator.language = saved.lang;
            globalThis.window.navigator.languages = saved.langs;
            globalThis.window.matchMedia = saved.matchMedia;
        }"""
    )

private fun jsInstallFetchSpyMock(): JsAny =
    js(
        """(() => {
            const state = {
                prevFetch: globalThis.fetch,
                prevWindowFetch: globalThis.window ? globalThis.window.fetch : undefined,
                calls: 0,
            };
            const spy = () => {
                state.calls += 1;
                return Promise.resolve(new globalThis.Response(new Uint8Array(0), { status: 404 }));
            };
            globalThis.fetch = spy;
            if (globalThis.window) globalThis.window.fetch = spy;
            return state;
        })()"""
    )

private fun jsFetchCallCount(state: JsAny): Int = js("state.calls | 0")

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

private fun jsPerformanceNow(): Double =
    js(
        "typeof performance !== 'undefined' && typeof performance.now === 'function' ? " +
            "performance.now() : Date.now()"
    )

private fun jsInstallStaticPayloadFetchMock(size: Int): JsAny =
    js(
        """(() => {
            const buf = new ArrayBuffer(size);
            const view = new Uint8Array(buf);
            for (let i = 0; i < size; i++) {
                view[i] = (i * 31 + 17) & 0xFF;
            }
            const state = {
                prevFetch: globalThis.fetch,
                prevWindowFetch: globalThis.window ? globalThis.window.fetch : undefined,
            };
            const mockFetch = () => Promise.resolve({
                ok: true,
                status: 200,
                arrayBuffer: () => Promise.resolve(buf),
            });
            globalThis.fetch = mockFetch;
            if (globalThis.window) globalThis.window.fetch = mockFetch;
            return state;
        })()"""
    )

private fun jsSaveUint8ArrayConstructor(): JsAny = js("globalThis.Uint8Array")

private fun jsRestoreUint8ArrayConstructor(orig: JsAny): Unit =
    js("{ globalThis.Uint8Array = orig; }")

private fun jsInstallUint8ArrayCountingWrapper(): JsAny =
    js(
        """(() => {
            const Orig = globalThis.Uint8Array;
            const counts = {
                newFromBufferCalls: 0,
                lengthReads: 0,
                indexReads: 0,
                subarrayCalls: 0,
            };
            const wrap = (raw) => new Proxy(raw, {
                get(target, prop) {
                    if (prop === 'length') {
                        counts.lengthReads += 1;
                        return target.length;
                    }
                    if (prop === 'subarray') {
                        counts.subarrayCalls += 1;
                        return (s, e) => target.subarray(s, e);
                    }
                    if (typeof prop === 'string' && /^(0|[1-9][0-9]*)$/.test(prop)) {
                        counts.indexReads += 1;
                    }
                    const v = Reflect.get(target, prop, target);
                    return typeof v === 'function' ? v.bind(target) : v;
                },
            });
            globalThis.Uint8Array = function(...args) {
                if (args.length === 1 && args[0] instanceof ArrayBuffer) {
                    counts.newFromBufferCalls += 1;
                    return wrap(new Orig(args[0]));
                }
                return new Orig(...args);
            };
            globalThis.Uint8Array.prototype = Orig.prototype;
            return counts;
        })()"""
    )

private fun jsResetUint8ArrayCounters(counter: JsAny): Unit =
    js(
        """{
            counter.newFromBufferCalls = 0;
            counter.lengthReads = 0;
            counter.indexReads = 0;
            counter.subarrayCalls = 0;
        }"""
    )

private fun jsReadCounterInt(counter: JsAny, prop: String): Int = js("counter[prop] | 0")

private fun jsBuildDeterministicArrayBuffer(size: Int): JsAny =
    js(
        """(() => {
            const buf = new ArrayBuffer(size);
            const view = new Uint8Array(buf);
            for (let i = 0; i < size; i++) {
                view[i] = (i * 31 + 17) & 0xFF;
            }
            return buf;
        })()"""
    )

private fun jsBuildArrayBufferFromByteArray(bytes: ByteArray): JsAny {
    val arr = jsNewTestUint8Array(bytes.size)
    for (i in bytes.indices) {
        jsSetTestUint8ArrayByte(arr, i, bytes[i].toInt() and 0xFF)
    }
    return jsUint8ArrayBuffer(arr)
}

private fun jsNewTestUint8Array(length: Int): JsAny = js("new Uint8Array(length)")

private fun jsSetTestUint8ArrayByte(arr: JsAny, index: Int, value: Int): Unit =
    js("{ arr[index] = value; }")

private fun jsUint8ArrayBuffer(arr: JsAny): JsAny = js("arr.buffer")

private fun jsCreateMemoryWithoutBuffer(): JsAny = js("({})")

private fun jsCreateMemoryWithThrowingBufferGetter(): JsAny =
    js("({ get buffer() { throw new Error('Simulated buffer access error'); } })")

private fun jsCreateMemoryWithDetachedBuffer(): JsAny = js("({ buffer: new ArrayBuffer(0) })")

private fun jsCreateFailAfterFirstReadMemory(realMemory: JsAny): JsAny =
    js(
        """{
            let reads = 0;
            return {
                get buffer() {
                    reads += 1;
                    return reads === 1 ? realMemory.buffer : null;
                }
            };
        }"""
    )

private fun jsReadMemoryBuffer(memory: JsAny): JsAny = js("memory.buffer")

private fun jsGrowWasmMemory(memory: JsAny, pages: Int): Int = js("memory.grow(pages) | 0")

private fun jsArrayBufferByteLength(buffer: JsAny): Int = js("buffer.byteLength | 0")

private fun jsInstallRejectingFetchMock(kind: String, rejectOnArrayBuffer: Boolean): JsAny =
    js(
        """(() => {
            const makeReason = () => {
                switch (kind) {
                    case 'nullProtoEmpty':
                        return Object.create(null);
                    case 'nullProtoWithMessage':
                        return Object.assign(Object.create(null), { message: 'null-proto error' });
                    case 'symbol':
                        return Symbol('boom-symbol');
                    case 'throwingMessageGetter':
                        return {
                            get message() { throw new Error('Hostile message getter'); },
                            toString() { throw new Error('Hostile toString'); },
                        };
                    case 'throwingToString':
                        return {
                            toString() { throw new Error('Hostile toString'); },
                        };
                    case 'throwingMessageObjectToString':
                        return {
                            message: {
                                toString() { throw new Error('Hostile message.toString'); },
                            },
                        };
                    case 'throwingProxy':
                        return new Proxy({}, {
                            get() { throw new Error('Hostile proxy get trap'); },
                        });
                    case 'nullValue':
                        return null;
                    case 'undefinedValue':
                        return undefined;
                    case 'stringValue':
                        return 'string-rejection-error';
                    default:
                        return new Error('standard-js-error');
                }
            };
            const state = {
                prevFetch: globalThis.fetch,
                prevWindowFetch: globalThis.window ? globalThis.window.fetch : undefined,
            };
            const mockFetch = () => {
                if (!rejectOnArrayBuffer) {
                    return Promise.reject(makeReason());
                }
                return Promise.resolve({
                    ok: true,
                    status: 200,
                    arrayBuffer: () => Promise.reject(makeReason()),
                });
            };
            globalThis.fetch = mockFetch;
            if (globalThis.window) globalThis.window.fetch = mockFetch;
            return state;
        })()"""
    )

private fun jsInstallNonThenableFetchMock(kind: String): JsAny =
    js(
        """(() => {
            const state = {
                prevFetch: globalThis.fetch,
                prevWindowFetch: globalThis.window ? globalThis.window.fetch : undefined,
            };
            const mockFetch = () => {
                if (kind === 'throwingThenGetter') {
                    return {
                        get then() { throw new Error('Hostile then getter'); },
                    };
                }
                return {};
            };
            globalThis.fetch = mockFetch;
            if (globalThis.window) globalThis.window.fetch = mockFetch;
            return state;
        })()"""
    )

private fun jsCreateDoubleRejectThenable(): JsAny =
    js(
        """({
            then(_onFulfilled, onRejected) {
                onRejected(Object.create(null));
                onRejected(new Error('second rejection'));
            }
        })"""
    )

private fun jsCreateFulfillThenRejectThenable(): JsAny =
    js(
        """({
            then(onFulfilled, onRejected) {
                onFulfilled({ ok: true });
                onRejected(Object.create(null));
            }
        })"""
    )

private fun jsCreateRejectThenThrowThenable(): JsAny =
    js(
        """({
            then(_onFulfilled, onRejected) {
                onRejected(Symbol('first-reject'));
                throw new Error('sync throw after reject');
            }
        })"""
    )

private fun jsCreateDeferredRejectPromise(): JsAny =
    js(
        """(() => {
            const box = { promise: null, reject: null };
            box.promise = new Promise((_resolve, reject) => {
                box.reject = reject;
            });
            return box;
        })()"""
    )

private fun jsDeferredPromise(box: JsAny): JsAny = js("box.promise")

private fun jsTriggerDeferredRejectNullProto(box: JsAny): Unit =
    js("{ box.reject(Object.create(null)); }")
