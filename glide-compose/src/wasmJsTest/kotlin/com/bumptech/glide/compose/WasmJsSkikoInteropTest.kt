@file:OptIn(ExperimentalWasmJsInterop::class)
@file:Suppress("MagicNumber", "TooManyFunctions")

package com.bumptech.glide.compose

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.TimeSource

class WasmJsSkikoInteropTest {
    @Test
    fun extractRgbaPreservesAllByteValuesAcrossOddAndMultiChunkDimensions() {
        releaseWasmScratchCanvas()
        val saved = jsSaveGlobals()
        try {
            jsInstallPatternMockOffscreenCanvas()
            val dimensions =
                listOf(
                    1 to 1,
                    3 to 1,
                    1 to 5,
                    5 to 3,
                    7 to 5,
                    17 to 13,
                    65 to 17,
                    128 to 128,
                    129 to 129,
                    256 to 128,
                    257 to 193,
                )
            for ((width, height) in dimensions) {
                val expected = buildDeterministicRgbaBytes(width, height)
                val bitmap = jsCreatePatternMockImageBitmap(width, height)
                val actual = assertNotNull(extractRgbaFromJsImageBitmap(bitmap, width, height))
                assertContentEquals(expected, actual, "Mismatch for ${width}x$height")
            }
        } finally {
            releaseWasmScratchCanvas()
            jsRestoreGlobals(saved)
        }
    }

    @Test
    fun extractRgbaRejectsZeroNegativeOverflowAndShortBuffers() {
        releaseWasmScratchCanvas()
        val saved = jsSaveGlobals()
        try {
            jsInstallPatternMockOffscreenCanvas()
            val bitmap = jsCreatePatternMockImageBitmap(4, 4)
            assertNull(extractRgbaFromJsImageBitmap(bitmap, 0, 4))
            assertNull(extractRgbaFromJsImageBitmap(bitmap, 4, 0))
            assertNull(extractRgbaFromJsImageBitmap(bitmap, -1, 4))
            assertNull(extractRgbaFromJsImageBitmap(bitmap, 4, -1))
            assertNull(extractRgbaFromJsImageBitmap(bitmap, -2, -2))
            assertNull(extractRgbaFromJsImageBitmap(bitmap, 32768, 32768))
            assertNull(extractRgbaFromJsImageBitmap(bitmap, Int.MAX_VALUE, 2))

            jsInstallShortBufferMockOffscreenCanvas(shortage = 1)
            assertNull(extractRgbaFromJsImageBitmap(bitmap, 4, 4))
        } finally {
            releaseWasmScratchCanvas()
            jsRestoreGlobals(saved)
        }
    }

    @Test
    fun extractRgbaSupportsPlainArrayFallbackAcrossChunksAndReturnsNullWithoutCanvas() {
        releaseWasmScratchCanvas()
        val saved = jsSaveGlobals()
        try {
            jsInstallPlainArrayMockOffscreenCanvas()
            for ((width, height) in listOf(5 to 3, 129 to 129)) {
                val expected = buildDeterministicRgbaBytes(width, height)
                val bitmap = jsCreatePatternMockImageBitmap(width, height)
                val actual = assertNotNull(extractRgbaFromJsImageBitmap(bitmap, width, height))
                assertContentEquals(expected, actual, "Plain array mismatch for ${width}x$height")
            }

            releaseWasmScratchCanvas()
            jsClearCanvasGlobals()
            val bitmap = jsCreatePatternMockImageBitmap(5, 3)
            assertNull(extractRgbaFromJsImageBitmap(bitmap, 5, 3))
        } finally {
            releaseWasmScratchCanvas()
            jsRestoreGlobals(saved)
        }
    }

    @Test
    fun extractRgbaRecoversCleanlyAfterMidCopyException() {
        releaseWasmScratchCanvas()
        val saved = jsSaveGlobals()
        try {
            jsInstallThrowingProxyMockOffscreenCanvas(failAfterSubarrays = 1)
            val failingBitmap = jsCreatePatternMockImageBitmap(129, 129)
            assertFailsWith<Throwable> { extractRgbaFromJsImageBitmap(failingBitmap, 129, 129) }

            jsInstallPatternMockOffscreenCanvas()
            val expected = buildDeterministicRgbaBytes(129, 129)
            val validBitmap = jsCreatePatternMockImageBitmap(129, 129)
            val recovered = assertNotNull(extractRgbaFromJsImageBitmap(validBitmap, 129, 129))
            assertContentEquals(expected, recovered)
        } finally {
            releaseWasmScratchCanvas()
            jsRestoreGlobals(saved)
        }
    }

    @Test
    fun extractRgbaUsesChunkedBulkCopyWithZeroPerBytePropertyLookups() {
        releaseWasmScratchCanvas()
        val saved = jsSaveGlobals()
        try {
            val counterState = jsInstallCountingProxyMockOffscreenCanvas()
            val cases = listOf(Triple(64, 64, 1), Triple(129, 129, 2), Triple(257, 193, 4))
            for ((width, height, expectedChunks) in cases) {
                jsResetCounterState(counterState)
                val bitmap = jsCreatePatternMockImageBitmap(width, height)
                val bytes = assertNotNull(extractRgbaFromJsImageBitmap(bitmap, width, height))
                assertEquals(width * height * 4, bytes.size)
                assertEquals(0, jsReadCounterInt(counterState, "indexReads"))
                assertEquals(expectedChunks, jsReadCounterInt(counterState, "subarrayCalls"))
            }
        } finally {
            releaseWasmScratchCanvas()
            jsRestoreGlobals(saved)
        }
    }

    @Test
    fun rgbaBytesToComposeImageBitmapRoundTripsAndDoesNotMutateCallerArray() {
        val width = 5
        val height = 3
        val source = buildDeterministicRgbaBytes(width, height)
        val snapshot = source.copyOf()

        val alphaBitmap =
            assertNotNull(
                rgbaBytesToComposeImageBitmap(
                    rgbaBytes = source,
                    width = width,
                    height = height,
                    hasAlpha = true,
                )
            )
        try {
            assertContentEquals(snapshot, source)
            val readAlpha = IntArray(width * height)
            alphaBitmap.readPixels(readAlpha)
            assertUnpremulRgbaMatchesArgbPixels(source, readAlpha, forceOpaque = false)
        } finally {
            closeComposeImageBitmapSafely(alphaBitmap)
        }

        val opaqueBitmap =
            assertNotNull(
                rgbaBytesToComposeImageBitmap(
                    rgbaBytes = source,
                    width = width,
                    height = height,
                    hasAlpha = false,
                )
            )
        try {
            assertContentEquals(snapshot, source)
            val readOpaque = IntArray(width * height)
            opaqueBitmap.readPixels(readOpaque)
            assertUnpremulRgbaMatchesArgbPixels(source, readOpaque, forceOpaque = true)
        } finally {
            closeComposeImageBitmapSafely(opaqueBitmap)
        }
    }

    @Test
    fun extractRgbaMatchesRealBrowserImageBitmapAcrossOddAndMultiChunkDimensions() {
        if (!jsHasRealBrowserOffscreenCanvas()) {
            return
        }
        releaseWasmScratchCanvas()
        try {
            val dimensions = listOf(1 to 1, 3 to 5, 17 to 13, 128 to 128, 129 to 129, 257 to 193)
            for ((width, height) in dimensions) {
                val expected = buildPremulSafeRgbaBytes(width, height)
                val jsExpected = jsNewUint8ClampedArray(expected.size)
                for (i in expected.indices) {
                    jsSetTypedArrayByte(jsExpected, i, expected[i].toInt() and 0xFF)
                }
                val realBitmap =
                    assertNotNull(jsCreateRealPatternImageBitmap(jsExpected, width, height))
                try {
                    val actual =
                        assertNotNull(extractRgbaFromJsImageBitmap(realBitmap, width, height))
                    assertContentEquals(
                        expected,
                        actual,
                        "Browser parity failed for ${width}x$height",
                    )
                } finally {
                    jsCloseImageBitmap(realBitmap)
                }
            }
        } finally {
            releaseWasmScratchCanvas()
        }
    }

    @Test
    fun extractRgbaThroughputSmokeLogsTimingsDeterministically() {
        measureMockThroughput(listOf(256 to 256, 512 to 512, 1024 to 1024, 1920 to 1080))
        if (jsHasRealBrowserOffscreenCanvas()) {
            measureRealBrowserThroughput(listOf(256 to 256, 512 to 512, 1024 to 1024, 1920 to 1080))
        }
    }

    private fun measureMockThroughput(sizes: List<Pair<Int, Int>>) {
        releaseWasmScratchCanvas()
        val saved = jsSaveGlobals()
        try {
            jsInstallPatternMockOffscreenCanvas()
            for ((w, h) in sizes) {
                val bmp = jsCreatePatternMockImageBitmap(w, h)
                assertNotNull(extractRgbaFromJsImageBitmap(bmp, w, h))
                val iters = if (w >= 1024) 3 else 5
                var perfTotalMs = 0.0
                val monoStart = TimeSource.Monotonic.markNow()
                repeat(iters) {
                    val t0 = jsPerformanceNow()
                    val rgba = assertNotNull(extractRgbaFromJsImageBitmap(bmp, w, h))
                    val t1 = jsPerformanceNow()
                    assertEquals(w * h * 4, rgba.size)
                    perfTotalMs += (t1 - t0)
                }
                val monoAvgMs = monoStart.elapsedNow().inWholeMicroseconds / 1000.0 / iters
                println(
                    "BENCH_NODE_MOCK ${w}x$h bytes=${w * h * 4} " +
                        "perfAvgMs=${perfTotalMs / iters} monoAvgMs=$monoAvgMs"
                )
            }
        } finally {
            releaseWasmScratchCanvas()
            jsRestoreGlobals(saved)
        }
    }

    private fun measureRealBrowserThroughput(sizes: List<Pair<Int, Int>>) {
        releaseWasmScratchCanvas()
        try {
            for ((w, h) in sizes) {
                val bmp = assertNotNull(jsCreateRealSolidPatternBitmap(w, h))
                try {
                    assertNotNull(extractRgbaFromJsImageBitmap(bmp, w, h))
                    val iters = if (w >= 1024) 3 else 5
                    var perfTotalMs = 0.0
                    val monoStart = TimeSource.Monotonic.markNow()
                    repeat(iters) {
                        val t0 = jsPerformanceNow()
                        val rgba = assertNotNull(extractRgbaFromJsImageBitmap(bmp, w, h))
                        val t1 = jsPerformanceNow()
                        assertEquals(w * h * 4, rgba.size)
                        perfTotalMs += (t1 - t0)
                    }
                    val monoAvgMs = monoStart.elapsedNow().inWholeMicroseconds / 1000.0 / iters
                    println(
                        "BENCH_BROWSER_REAL ${w}x$h bytes=${w * h * 4} " +
                            "perfAvgMs=${perfTotalMs / iters} monoAvgMs=$monoAvgMs"
                    )
                } finally {
                    jsCloseImageBitmap(bmp)
                }
            }
        } finally {
            releaseWasmScratchCanvas()
        }
    }

    private fun buildDeterministicRgbaBytes(width: Int, height: Int): ByteArray {
        val total = width * height * 4
        val out = ByteArray(total)
        var offset = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val idx = y * width + x
                val alpha =
                    when (idx % 6) {
                        0 -> 0xFF
                        1 -> 0x80
                        2 -> 0xFE
                        3 -> 0x7F
                        4 -> 0x00
                        else -> ((idx * 37 + 19) and 0xFF)
                    }
                out[offset] = ((x * 73 + y * 17 + 11) and 0xFF).toByte()
                out[offset + 1] = ((x * 29 + y * 97 + 203) and 0xFF).toByte()
                out[offset + 2] = ((x * 131 + y * 43 + 128) and 0xFF).toByte()
                out[offset + 3] = alpha.toByte()
                offset += 4
            }
        }
        return out
    }

    private fun buildPremulSafeRgbaBytes(width: Int, height: Int): ByteArray {
        val total = width * height * 4
        val out = ByteArray(total)
        var offset = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val idx = y * width + x
                when (idx % 5) {
                    0 -> {
                        out[offset] = 0x00.toByte()
                        out[offset + 1] = 0x00.toByte()
                        out[offset + 2] = 0x00.toByte()
                        out[offset + 3] = 0x00.toByte()
                    }
                    1 -> {
                        out[offset] = 0x00.toByte()
                        out[offset + 1] = 0x00.toByte()
                        out[offset + 2] = 0x00.toByte()
                        out[offset + 3] = 0x80.toByte()
                    }
                    else -> {
                        out[offset] = ((x * 73 + y * 17 + 11) and 0xFF).toByte()
                        out[offset + 1] = ((x * 29 + y * 97 + 203) and 0xFF).toByte()
                        out[offset + 2] = ((x * 131 + y * 43 + 128) and 0xFF).toByte()
                        out[offset + 3] = 0xFF.toByte()
                    }
                }
                offset += 4
            }
        }
        return out
    }

    private fun assertUnpremulRgbaMatchesArgbPixels(
        rgba: ByteArray,
        argbPixels: IntArray,
        forceOpaque: Boolean,
    ) {
        for (i in argbPixels.indices) {
            val o = i * 4
            val r = rgba[o].toInt() and 0xFF
            val g = rgba[o + 1].toInt() and 0xFF
            val b = rgba[o + 2].toInt() and 0xFF
            val a = if (forceOpaque) 0xFF else (rgba[o + 3].toInt() and 0xFF)
            val expectedArgb = (a shl 24) or (r shl 16) or (g shl 8) or b
            assertEquals(expectedArgb, argbPixels[i], "Pixel $i mismatch")
        }
    }
}

private fun jsPerformanceNow(): Double =
    js(
        "typeof performance !== 'undefined' && typeof performance.now === 'function' ? " +
            "performance.now() : Date.now()"
    )

private fun jsNewUint8ClampedArray(length: Int): JsAny = js("new Uint8ClampedArray(length)")

private fun jsSetTypedArrayByte(arr: JsAny, index: Int, value: Int): Unit =
    js("{ arr[index] = value; }")

private fun jsReadCounterInt(obj: JsAny, prop: String): Int = js("obj[prop] | 0")

private fun jsResetCounterState(obj: JsAny): Unit =
    js("{ obj.indexReads = 0; obj.subarrayCalls = 0; }")

private fun jsCloseImageBitmap(bitmap: JsAny): Unit =
    js("{ if (bitmap && typeof bitmap.close === 'function') bitmap.close(); }")

private fun jsHasRealBrowserOffscreenCanvas(): Boolean =
    js(
        "typeof globalThis.OffscreenCanvas === 'function' && " +
            "typeof globalThis.ImageData === 'function' && " +
            "typeof globalThis.document !== 'undefined'"
    )

private fun jsCreateRealPatternImageBitmap(rgbaBytes: JsAny, width: Int, height: Int): JsAny? =
    js(
        """{
            try {
                const c = new globalThis.OffscreenCanvas(width, height);
                const ctx = c.getContext('2d');
                if (!ctx) return null;
                const imgData = new globalThis.ImageData(rgbaBytes, width, height);
                ctx.putImageData(imgData, 0, 0);
                return typeof c.transferToImageBitmap === 'function'
                    ? c.transferToImageBitmap() : null;
            } catch (_e) {
                return null;
            }
        }"""
    )

private fun jsCreateRealSolidPatternBitmap(width: Int, height: Int): JsAny? =
    js(
        """{
            try {
                const c = new globalThis.OffscreenCanvas(width, height);
                const ctx = c.getContext('2d');
                if (!ctx) return null;
                ctx.fillStyle = '#3380cc';
                ctx.fillRect(0, 0, width, height);
                return typeof c.transferToImageBitmap === 'function'
                    ? c.transferToImageBitmap() : null;
            } catch (_e) {
                return null;
            }
        }"""
    )

private fun jsSaveGlobals(): JsAny =
    js(
        """{
            const desc = Object.getOwnPropertyDescriptor(globalThis, 'document');
            const docWritable = !desc || (desc.writable === true || typeof desc.set === 'function');
            const doc = globalThis.document;
            return {
                OffscreenCanvas: globalThis.OffscreenCanvas,
                document: doc,
                documentWritable: docWritable,
                createElement: doc != null ? doc.createElement : undefined,
            };
        }"""
    )

private fun jsRestoreGlobals(saved: JsAny): Unit =
    js(
        """{
            globalThis.OffscreenCanvas = saved.OffscreenCanvas;
            if (saved.documentWritable) {
                globalThis.document = saved.document;
            } else if (globalThis.document != null && saved.createElement !== undefined) {
                globalThis.document.createElement = saved.createElement;
            }
        }"""
    )

private fun jsClearCanvasGlobals(): Unit =
    js(
        """{
            globalThis.OffscreenCanvas = undefined;
            const desc = Object.getOwnPropertyDescriptor(globalThis, 'document');
            const docWritable = !desc || (desc.writable === true || typeof desc.set === 'function');
            if (docWritable) {
                globalThis.document = undefined;
            } else if (globalThis.document != null) {
                globalThis.document.createElement = undefined;
            }
        }"""
    )

private fun jsCreatePatternMockImageBitmap(width: Int, height: Int): JsAny =
    js(
        """{
            const data = new Uint8ClampedArray(width * height * 4);
            const alphas = [0xFF, 0x80, 0xFE, 0x7F, 0x00];
            let offset = 0;
            for (let py = 0; py < height; py++) {
                for (let px = 0; px < width; px++) {
                    const idx = py * width + px;
                    const mod = idx % 6;
                    const alpha = mod < 5 ? alphas[mod] : ((idx * 37 + 19) & 0xFF);
                    data[offset] = (px * 73 + py * 17 + 11) & 0xFF;
                    data[offset + 1] = (px * 29 + py * 97 + 203) & 0xFF;
                    data[offset + 2] = (px * 131 + py * 43 + 128) & 0xFF;
                    data[offset + 3] = alpha;
                    offset += 4;
                }
            }
            return { width: width, height: height, _data: data };
        }"""
    )

private fun jsInstallPatternMockOffscreenCanvas(): Unit =
    js(
        """{
            globalThis.OffscreenCanvas = class MockPatternOffscreenCanvas {
                constructor(width, height) {
                    this.width = width;
                    this.height = height;
                }
                getContext(type) {
                    if (type !== '2d') return null;
                    return {
                        _bmp: null,
                        clearRect() {},
                        drawImage(bmp) { this._bmp = bmp; },
                        getImageData() {
                            return { data: this._bmp._data };
                        }
                    };
                }
            };
        }"""
    )

private fun jsInstallShortBufferMockOffscreenCanvas(shortage: Int): Unit =
    js(
        """{
            globalThis.OffscreenCanvas = class MockShortOffscreenCanvas {
                constructor(width, height) {
                    this.width = width;
                    this.height = height;
                }
                getContext(type) {
                    if (type !== '2d') return null;
                    return {
                        clearRect() {},
                        drawImage() {},
                        getImageData(x, y, w, h) {
                            const len = Math.max(0, w * h * 4 - shortage);
                            return { data: new Uint8ClampedArray(len) };
                        }
                    };
                }
            };
        }"""
    )

private fun jsInstallPlainArrayMockOffscreenCanvas(): Unit =
    js(
        """{
            globalThis.OffscreenCanvas = class MockPlainArrayOffscreenCanvas {
                constructor(width, height) {
                    this.width = width;
                    this.height = height;
                }
                getContext(type) {
                    if (type !== '2d') return null;
                    return {
                        _bmp: null,
                        clearRect() {},
                        drawImage(bmp) { this._bmp = bmp; },
                        getImageData() {
                            return { data: Array.from(this._bmp._data) };
                        }
                    };
                }
            };
        }"""
    )

private fun jsInstallCountingProxyMockOffscreenCanvas(): JsAny =
    js(
        """{
            const counts = { indexReads: 0, subarrayCalls: 0 };
            globalThis.OffscreenCanvas = class MockProxyOffscreenCanvas {
                constructor(width, height) {
                    this.width = width;
                    this.height = height;
                }
                getContext(type) {
                    if (type !== '2d') return null;
                    return {
                        _bmp: null,
                        clearRect() {},
                        drawImage(bmp) { this._bmp = bmp; },
                        getImageData() {
                            const raw = this._bmp._data;
                            const proxy = new Proxy(raw, {
                                get(target, prop) {
                                    if (prop === 'subarray') {
                                        counts.subarrayCalls += 1;
                                        return (s, e) => target.subarray(s, e);
                                    }
                                    if (typeof prop === 'string' && /^(0|[1-9][0-9]*)$/.test(prop)) {
                                        counts.indexReads += 1;
                                    }
                                    const v = Reflect.get(target, prop, target);
                                    return typeof v === 'function' ? v.bind(target) : v;
                                }
                            });
                            return { data: proxy };
                        }
                    };
                }
            };
            return counts;
        }"""
    )

private fun jsInstallThrowingProxyMockOffscreenCanvas(failAfterSubarrays: Int): Unit =
    js(
        """{
            let calls = 0;
            globalThis.OffscreenCanvas = class MockThrowingProxyOffscreenCanvas {
                constructor(width, height) {
                    this.width = width;
                    this.height = height;
                }
                getContext(type) {
                    if (type !== '2d') return null;
                    return {
                        _bmp: null,
                        clearRect() {},
                        drawImage(bmp) { this._bmp = bmp; },
                        getImageData() {
                            const raw = this._bmp._data;
                            const proxy = new Proxy(raw, {
                                get(target, prop) {
                                    if (prop === 'subarray') {
                                        calls += 1;
                                        if (calls > failAfterSubarrays) {
                                            throw new Error('Simulated mid-copy failure');
                                        }
                                        return (s, e) => target.subarray(s, e);
                                    }
                                    if (calls > failAfterSubarrays &&
                                        typeof prop === 'string' &&
                                        /^(0|[1-9][0-9]*)$/.test(prop)) {
                                        throw new Error('Simulated mid-copy index failure');
                                    }
                                    const v = Reflect.get(target, prop, target);
                                    return typeof v === 'function' ? v.bind(target) : v;
                                }
                            });
                            return { data: proxy };
                        }
                    };
                }
            };
        }"""
    )
