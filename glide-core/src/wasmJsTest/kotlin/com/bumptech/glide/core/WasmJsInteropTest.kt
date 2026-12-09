@file:OptIn(ExperimentalWasmJsInterop::class)
@file:Suppress("MagicNumber", "TooManyFunctions")

package com.bumptech.glide.core

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

class WasmJsInteropTest {
    @Test
    fun roundTripCoversEmptySingleChunkBoundariesAndLargePayloads() {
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
            val jsUint8 = expected.toJsUint8Array()
            assertEquals(size, jsUint8ArrayLength(jsUint8))
            assertContentEquals(
                expected,
                jsUint8ArrayToByteArray(jsUint8),
                "Uint8Array mismatch for size=$size",
            )
            val arrayBuffer = jsUint8ArrayToNewArrayBuffer(jsUint8)
            assertContentEquals(
                expected,
                jsArrayBufferToByteArray(arrayBuffer),
                "ArrayBuffer mismatch for size=$size",
            )
        }
    }

    @Test
    fun roundTripPreservesFullByteRangeAcrossEveryLaneAndTailLength() {
        val allBytes = ByteArray(256) { it.toByte() }
        for (tail in 0..7) {
            val input =
                ByteArray(allBytes.size + tail) { idx ->
                    if (idx < allBytes.size) allBytes[idx] else (0xFF - idx).toByte()
                }
            val jsUint8 = input.toJsUint8Array()
            assertEquals(input.size, jsUint8ArrayLength(jsUint8))
            for (i in input.indices) {
                assertEquals(
                    input[i].toInt() and 0xFF,
                    jsUint8ArrayGet(jsUint8, i),
                    "JS unsigned byte mismatch at index=$i tail=$tail",
                )
            }
            assertContentEquals(input, jsUint8ArrayToByteArray(jsUint8))
            assertContentEquals(
                input,
                jsArrayBufferToByteArray(jsUint8ArrayToNewArrayBuffer(jsUint8)),
            )
        }
    }

    @Test
    fun uint8ArraySubarrayAndOffsetViewsRespectNonZeroByteOffset() {
        val totalBacking = 150_000
        val backing = buildDeterministicBytes(totalBacking)
        val jsBacking = backing.toJsUint8Array()
        val cases =
            listOf(1 to 0, 1 to 1, 7 to 13, 17 to 65_536, 65_535 to 65_537, 65_537 to 70_000)
        for ((offset, length) in cases) {
            val expected = backing.copyOfRange(offset, offset + length)
            val subarrayView = jsUint8Subarray(jsBacking, offset, offset + length)
            assertEquals(offset, jsByteOffset(subarrayView))
            assertEquals(length, jsUint8ArrayLength(subarrayView))
            assertContentEquals(
                expected,
                jsUint8ArrayToByteArray(subarrayView),
                "subarray mismatch offset=$offset len=$length",
            )

            val explicitView = jsUint8ViewOnBuffer(jsBacking, offset, length)
            assertEquals(offset, jsByteOffset(explicitView))
            assertContentEquals(
                expected,
                jsUint8ArrayToByteArray(explicitView),
                "explicit buffer view mismatch offset=$offset len=$length",
            )

            val copiedSlice = jsUint8Slice(jsBacking, offset, offset + length)
            assertEquals(0, jsByteOffset(copiedSlice))
            assertContentEquals(
                expected,
                jsUint8ArrayToByteArray(copiedSlice),
                "slice mismatch offset=$offset len=$length",
            )
        }
    }

    @Test
    fun chunkedBulkCopyUsesZeroPerBytePropertyAccesses() {
        val savedUint8Array = jsSaveUint8ArrayConstructor()
        try {
            val counter = jsInstallUint8ArrayCountingWrapper()
            val cases = listOf(0 to 0, 1 to 1, 65_537 to 2, 262_144 to 4, 1_048_576 to 16)
            for ((size, expectedChunks) in cases) {
                val input = buildDeterministicBytes(size)

                jsResetCounters(counter)
                val jsUint8 = input.toJsUint8Array()
                assertEquals(size, jsUint8ArrayLength(jsUint8))
                assertEquals(0, jsReadCounterInt(counter, "indexWrites"))
                assertEquals(expectedChunks, jsReadCounterInt(counter, "setCalls"))

                val rawUint8 = jsBuildRawUint8Array(jsUint8, counter)
                val proxyUint8 = jsWrapUint8ArrayWithCounter(rawUint8, counter)
                jsResetCounters(counter)
                val decodedUint8 = jsUint8ArrayToByteArray(proxyUint8)
                assertContentEquals(input, decodedUint8)
                assertEquals(0, jsReadCounterInt(counter, "indexReads"))
                assertEquals(expectedChunks, jsReadCounterInt(counter, "subarrayCalls"))

                jsResetCounters(counter)
                val rawAb = jsUint8ArrayToNewArrayBuffer(rawUint8)
                val decodedAb = jsArrayBufferToByteArray(rawAb)
                assertContentEquals(input, decodedAb)
                assertEquals(0, jsReadCounterInt(counter, "indexReads"))
                assertEquals(expectedChunks, jsReadCounterInt(counter, "subarrayCalls"))
            }
        } finally {
            jsRestoreUint8ArrayConstructor(savedUint8Array)
        }
    }

    @Test
    fun plainArrayFallbackCopiesWhenSubarrayIsUnavailable() {
        for (size in listOf(0, 1, 17, 70_000)) {
            val expected = buildDeterministicBytes(size)
            val plainArray = jsUint8ArrayToPlainArray(expected.toJsUint8Array())
            assertContentEquals(expected, jsUint8ArrayToByteArray(plainArray))
        }
    }

    @Test
    fun fallbackPathWorksWhenLinearMemoryHelperIsUnavailableThrowsOrMidChunkFails() {
        val originalProvider = wasmLinearMemoryProvider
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
                wasmLinearMemoryProvider = provider
                for (size in testSizes) {
                    val expected = buildDeterministicBytes(size)
                    val jsUint8 = expected.toJsUint8Array()
                    assertContentEquals(expected, jsUint8ArrayToByteArray(jsUint8))
                    assertContentEquals(
                        expected,
                        jsArrayBufferToByteArray(jsUint8ArrayToNewArrayBuffer(jsUint8)),
                    )
                }
            }
        } finally {
            wasmLinearMemoryProvider = originalProvider
        }
    }

    @Test
    fun handlesWasmMemoryGrowthAndDetachedBufferAcrossCalls() {
        val memory = wasmLinearMemoryProvider()!!
        val preGrowBytes = buildDeterministicBytes(131_073)
        val preGrowJs = preGrowBytes.toJsUint8Array()
        assertContentEquals(preGrowBytes, jsUint8ArrayToByteArray(preGrowJs))

        val prevBuffer = jsReadMemoryBuffer(memory)
        val grewPages = jsGrowWasmMemory(memory, 1)
        assertTrue(grewPages >= 0, "Expected WebAssembly.Memory.grow(1) to succeed")
        assertEquals(0, jsArrayBufferByteLength(prevBuffer))

        val postGrowBytes = buildDeterministicBytes(131_073)
        val postGrowJs = postGrowBytes.toJsUint8Array()
        assertContentEquals(postGrowBytes, jsUint8ArrayToByteArray(postGrowJs))
        assertContentEquals(
            postGrowBytes,
            jsArrayBufferToByteArray(jsUint8ArrayToNewArrayBuffer(postGrowJs)),
        )
    }

    @Test
    fun interopThroughputSmokeLogsTimingsDeterministically() {
        val sizes = listOf(256 * 1024, 1024 * 1024)
        for (size in sizes) {
            val bytes = buildDeterministicBytes(size)
            val iters = if (size >= 1024 * 1024) 10 else 20

            repeat(3) {
                val u = bytes.toJsUint8Array()
                val b1 = jsUint8ArrayToByteArray(u)
                val ab = jsUint8ArrayToNewArrayBuffer(u)
                val b2 = jsArrayBufferToByteArray(ab)
                assertEquals(size, b1.size)
                assertEquals(size, b2.size)
            }

            val toJsPerfStart = jsPerformanceNow()
            val toJsMonoStart = TimeSource.Monotonic.markNow()
            var lastUint8: JsAny? = null
            repeat(iters) { lastUint8 = bytes.toJsUint8Array() }
            val toJsPerfMs = (jsPerformanceNow() - toJsPerfStart) / iters
            val toJsMonoMs = toJsMonoStart.elapsedNow().inWholeMicroseconds / 1000.0 / iters
            assertEquals(size, jsUint8ArrayLength(lastUint8!!))

            val jsUint8 = bytes.toJsUint8Array()
            val fromJsPerfStart = jsPerformanceNow()
            val fromJsMonoStart = TimeSource.Monotonic.markNow()
            var lastFromJs = ByteArray(0)
            repeat(iters) { lastFromJs = jsUint8ArrayToByteArray(jsUint8) }
            val fromJsPerfMs = (jsPerformanceNow() - fromJsPerfStart) / iters
            val fromJsMonoMs = fromJsMonoStart.elapsedNow().inWholeMicroseconds / 1000.0 / iters
            assertContentEquals(bytes, lastFromJs)

            val ab = jsUint8ArrayToNewArrayBuffer(jsUint8)
            val fromAbPerfStart = jsPerformanceNow()
            val fromAbMonoStart = TimeSource.Monotonic.markNow()
            var lastFromAb = ByteArray(0)
            repeat(iters) { lastFromAb = jsArrayBufferToByteArray(ab) }
            val fromAbPerfMs = (jsPerformanceNow() - fromAbPerfStart) / iters
            val fromAbMonoMs = fromAbMonoStart.elapsedNow().inWholeMicroseconds / 1000.0 / iters
            assertContentEquals(bytes, lastFromAb)

            println(
                "BENCH_TIMING size=$size iters=$iters " +
                    "toJsPerfMs=$toJsPerfMs toJsMonoMs=$toJsMonoMs " +
                    "fromUint8PerfMs=$fromJsPerfMs fromUint8MonoMs=$fromJsMonoMs " +
                    "fromAbPerfMs=$fromAbPerfMs fromAbMonoMs=$fromAbMonoMs"
            )
        }
    }

    private fun buildDeterministicBytes(size: Int): ByteArray =
        ByteArray(size) { index -> ((index * 31 + 17) and 0xFF).toByte() }
}

private fun jsPerformanceNow(): Double =
    js(
        "typeof performance !== 'undefined' && typeof performance.now === 'function' ? " +
            "performance.now() : Date.now()"
    )

private fun jsUint8ArrayToNewArrayBuffer(arr: JsAny): JsAny =
    js("arr.buffer.slice(arr.byteOffset, arr.byteOffset + arr.byteLength)")

private fun jsUint8Subarray(arr: JsAny, start: Int, end: Int): JsAny =
    js("arr.subarray(start, end)")

private fun jsUint8Slice(arr: JsAny, start: Int, end: Int): JsAny = js("arr.slice(start, end)")

private fun jsUint8ViewOnBuffer(arr: JsAny, offset: Int, length: Int): JsAny =
    js("new Uint8Array(arr.buffer, arr.byteOffset + offset, length)")

private fun jsByteOffset(arr: JsAny): Int = js("arr.byteOffset | 0")

private fun jsUint8ArrayToPlainArray(arr: JsAny): JsAny = js("Array.from(arr)")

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

private fun jsSaveUint8ArrayConstructor(): JsAny = js("globalThis.Uint8Array")

private fun jsRestoreUint8ArrayConstructor(orig: JsAny): Unit =
    js("{ globalThis.Uint8Array = orig; }")

private fun jsInstallUint8ArrayCountingWrapper(): JsAny =
    js(
        """{
            const Orig = globalThis.Uint8Array;
            const counts = {
                newAllocCalls: 0,
                indexReads: 0,
                indexWrites: 0,
                setCalls: 0,
                subarrayCalls: 0,
            };
            const wrap = (raw) => new Proxy(raw, {
                get(target, prop) {
                    if (prop === 'set') {
                        counts.setCalls += 1;
                        return (src, offset) => target.set(src, offset);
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
                set(target, prop, value) {
                    if (typeof prop === 'string' && /^(0|[1-9][0-9]*)$/.test(prop)) {
                        counts.indexWrites += 1;
                    }
                    return Reflect.set(target, prop, value);
                }
            });
            globalThis.Uint8Array = function(...args) {
                if (args.length === 1 &&
                    (typeof args[0] === 'number' || args[0] instanceof ArrayBuffer)) {
                    counts.newAllocCalls += 1;
                    return wrap(new Orig(args[0]));
                }
                return new Orig(...args);
            };
            globalThis.Uint8Array.prototype = Orig.prototype;
            counts._Orig = Orig;
            counts._wrap = wrap;
            return counts;
        }"""
    )

private fun jsResetCounters(counter: JsAny): Unit =
    js(
        """{
            counter.newAllocCalls = 0;
            counter.indexReads = 0;
            counter.indexWrites = 0;
            counter.setCalls = 0;
            counter.subarrayCalls = 0;
        }"""
    )

private fun jsBuildRawUint8Array(arr: JsAny, counter: JsAny): JsAny =
    js(
        """{
            const out = new counter._Orig(arr.length);
            out.set(arr);
            return out;
        }"""
    )

private fun jsWrapUint8ArrayWithCounter(raw: JsAny, counter: JsAny): JsAny =
    js("counter._wrap(raw)")

private fun jsReadCounterInt(counter: JsAny, prop: String): Int = js("counter[prop] | 0")
