@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.core

import com.bumptech.glide.core.load.engine.cache.CacheStorageDiskCache
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import okio.use

private fun saveGlobals(): JsAny =
    js("({ caches: globalThis.caches, Response: globalThis.Response })")

private fun restoreGlobals(saved: JsAny): Unit =
    js(
        """{
            Object.defineProperty(globalThis, 'caches', {
                value: saved.caches,
                writable: true,
                configurable: true,
                enumerable: true,
            });
            globalThis.Response = saved.Response;
        }"""
    )

private fun ensureMockResponseClass(): Unit =
    js(
        """{
            if (typeof globalThis.Response !== 'function') {
                globalThis.Response = class MockResponse {
                    constructor(body) {
                        this._bytes = body instanceof Uint8Array ? new Uint8Array(body) : new Uint8Array(0);
                    }
                    arrayBuffer() {
                        return Promise.resolve(this._bytes.buffer.slice(
                            this._bytes.byteOffset,
                            this._bytes.byteOffset + this._bytes.byteLength
                        ));
                    }
                };
            }
        }"""
    )

private fun installClearGateCacheStorageMock(): JsAny =
    js(
        """{
            const buckets = new Map();
            const state = {
                putCount: 0,
                putStarted: false,
                resolvePut: null,
                events: [],
                deferPut: false,
            };
            globalThis.caches = {
                open: (name) => {
                    let entries = buckets.get(name);
                    if (!entries) {
                        entries = new Map();
                        buckets.set(name, entries);
                    }
                    return Promise.resolve({
                        match: (url) => {
                            const stored = entries.get(String(url));
                            if (!stored) return Promise.resolve(undefined);
                            return Promise.resolve(new globalThis.Response(new Uint8Array(stored)));
                        },
                        put: (url, response) => {
                            state.putCount += 1;
                            state.events.push('put-start');
                            state.putStarted = true;
                            const finish = () => response.arrayBuffer().then((buf) => {
                                entries.set(String(url), new Uint8Array(buf));
                                state.events.push('put-done');
                            });
                            if (!state.deferPut) return finish();
                            return new Promise((resolve) => {
                                state.resolvePut = () => finish().then(resolve);
                            });
                        },
                        delete: (url) => Promise.resolve(entries.delete(String(url))),
                    });
                },
                delete: (name) => {
                    state.events.push('delete-bucket');
                    return Promise.resolve(buckets.delete(name));
                },
            };
            return state;
        }"""
    )

private fun statePutCount(state: JsAny): Int = js("state.putCount | 0")

private fun stateEnableDeferredPut(state: JsAny): Unit = js("{ state.deferPut = true; }")

private fun statePutStarted(state: JsAny): Boolean = js("Boolean(state.putStarted)")

private fun stateResolvePut(state: JsAny): Unit =
    js("{ if (typeof state.resolvePut === 'function') { state.resolvePut(); } }")

private fun stateEvents(state: JsAny): String = js("state.events.join(',')")

public class CacheStorageDiskCacheClearGateTest {
    @Test
    public fun clearWhilePutSuspendedInWriterDiscardsStaleCommitAndAllowsReentrantClear() =
        runTest {
            val saved = saveGlobals()
            try {
                ensureMockResponseClass()
                val state = installClearGateCacheStorageMock()
                val diskCache = CacheStorageDiskCache("glide-epoch-test")
                val existingKey = CoreObjectKey("existing-pre-clear")
                val inFlightKey = CoreObjectKey("in-flight-pre-clear")

                diskCache.put(existingKey) { sink ->
                    sink.writeUtf8("stale")
                    true
                }
                assertNotNull(diskCache.get(existingKey)).close()
                val baselinePutCount = statePutCount(state)

                val writerStarted = CompletableDeferred<Unit>()
                val allowWriterReturn = CompletableDeferred<Unit>()
                val putJob = launch {
                    diskCache.put(inFlightKey) { sink ->
                        sink.writeUtf8("pre-clear-")
                        writerStarted.complete(Unit)
                        allowWriterReturn.await()
                        sink.writeUtf8("payload")
                        true
                    }
                }

                writerStarted.await()
                diskCache.clear()
                assertNull(diskCache.get(existingKey))

                allowWriterReturn.complete(Unit)
                putJob.join()

                // Stale pre-clear put must not reopen bucket or write pre-clear bytes.
                assertEquals(baselinePutCount, statePutCount(state))
                assertNull(diskCache.get(inFlightKey))

                // Reentrant get + clear inside writer must not deadlock and must discard stale
                // write.
                diskCache.put(existingKey) { sink ->
                    sink.writeUtf8("fresh-before-reentrant")
                    true
                }
                diskCache.put(inFlightKey) { sink ->
                    assertNotNull(diskCache.get(existingKey)).close()
                    diskCache.clear()
                    sink.writeUtf8("stale-reentrant")
                    true
                }
                assertNull(diskCache.get(existingKey))
                assertNull(diskCache.get(inFlightKey))

                // Post-clear writes succeed normally.
                diskCache.put(inFlightKey) { sink ->
                    sink.writeUtf8("post-clear")
                    true
                }
                val snap = assertNotNull(diskCache.get(inFlightKey))
                assertEquals("post-clear", snap.use { it.openSource().readUtf8() })
            } finally {
                restoreGlobals(saved)
            }
        }

    @Test
    public fun clearWaitsForInFlightCachePutPromiseBeforeDeletingBucket() = runTest {
        val saved = saveGlobals()
        try {
            ensureMockResponseClass()
            val state = installClearGateCacheStorageMock()
            stateEnableDeferredPut(state)
            val diskCache = CacheStorageDiskCache("glide-clear-gate-test")
            val key = CoreObjectKey("in-flight-commit")

            val putJob = launch {
                diskCache.put(key) { sink ->
                    sink.writeUtf8("committed-before-clear")
                    true
                }
            }
            while (!statePutStarted(state)) {
                yield()
            }

            val clearJob = launch { diskCache.clear() }
            yield()
            assertEquals("put-start", stateEvents(state))

            stateResolvePut(state)
            putJob.join()
            clearJob.join()

            assertEquals("put-start,put-done,delete-bucket", stateEvents(state))
            assertNull(diskCache.get(key))
        } finally {
            restoreGlobals(saved)
        }
    }
}
