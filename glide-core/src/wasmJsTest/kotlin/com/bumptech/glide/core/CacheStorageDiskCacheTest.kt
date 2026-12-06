@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.core

import com.bumptech.glide.core.load.engine.cache.CacheStorageDiskCache
import com.bumptech.glide.core.load.engine.cache.DEFAULT_WASM_DISK_CACHE_NAME
import com.bumptech.glide.core.load.engine.cache.NoOpDiskCache
import com.bumptech.glide.core.load.engine.cache.createWasmDiskCache
import com.bumptech.glide.core.load.engine.cache.isCacheStorageAvailable
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import okio.use

private fun saveCacheStorageGlobals(): JsAny =
    js("({ caches: globalThis.caches, Response: globalThis.Response })")

private fun restoreCacheStorageGlobals(saved: JsAny): Unit =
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

private fun clearCachesGlobal(): Unit = js("{ globalThis.caches = undefined; }")

private fun installThrowingCachesGetter(): Unit =
    js(
        """{
            Object.defineProperty(globalThis, 'caches', {
                get() {
                    const err = new Error('Access to CacheStorage denied');
                    err.name = 'SecurityError';
                    throw err;
                },
                configurable: true,
            });
        }"""
    )

private fun installRejectingCacheStorageMock(rejectOpen: Boolean, rejectPut: Boolean): Unit =
    js(
        """{
            if (typeof globalThis.Response !== 'function') {
                globalThis.Response = class MockResponse {
                    constructor(body) { this._bytes = body; }
                    arrayBuffer() { return Promise.resolve(new ArrayBuffer(0)); }
                };
            }
            globalThis.caches = {
                open: () => {
                    if (rejectOpen) {
                        const err = new Error('SecurityError: CacheStorage blocked');
                        err.name = 'SecurityError';
                        return Promise.reject(err);
                    }
                    return Promise.resolve({
                        match: () => Promise.resolve(undefined),
                        put: () => {
                            if (rejectPut) {
                                const err = new Error('QuotaExceededError: Storage full');
                                err.name = 'QuotaExceededError';
                                return Promise.reject(err);
                            }
                            return Promise.resolve();
                        },
                        delete: () => Promise.resolve(false),
                    });
                },
                delete: () => Promise.reject(new Error('SecurityError: delete blocked')),
            };
        }"""
    )

private fun installInMemoryCacheStorageMock(): JsAny =
    js(
        """{
            const buckets = new Map();
            const stats = { openCount: 0, deleteBucketCount: 0, putCount: 0, lastPutUrl: '' };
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
            globalThis.caches = {
                open: (name) => {
                    stats.openCount += 1;
                    let entries = buckets.get(name);
                    if (!entries) {
                        entries = new Map();
                        buckets.set(name, entries);
                    }
                    return Promise.resolve({
                        match: (url) => {
                            const stored = entries.get(String(url));
                            if (!stored) {
                                return Promise.resolve(undefined);
                            }
                            const copy = new Uint8Array(stored);
                            return Promise.resolve(new globalThis.Response(copy));
                        },
                        put: (url, response) => {
                            stats.putCount += 1;
                            stats.lastPutUrl = String(url);
                            return response.arrayBuffer().then((buf) => {
                                entries.set(String(url), new Uint8Array(buf));
                            });
                        },
                        delete: (url) => Promise.resolve(entries.delete(String(url))),
                    });
                },
                delete: (name) => {
                    stats.deleteBucketCount += 1;
                    return Promise.resolve(buckets.delete(name));
                },
            };
            return stats;
        }"""
    )

private fun cacheMockDeleteBucketCount(stats: JsAny): Int = js("stats.deleteBucketCount | 0")

private fun cacheMockPutCount(stats: JsAny): Int = js("stats.putCount | 0")

private fun cacheMockLastPutUrl(stats: JsAny): String = js("stats.lastPutUrl || ''")

public class CacheStorageDiskCacheTest {
    @Test
    public fun createWasmDiskCacheFallsBackToNoOpWhenCachesUndefined() = runTest {
        val saved = saveCacheStorageGlobals()
        try {
            clearCachesGlobal()
            assertFalse(isCacheStorageAvailable())
            val diskCache = createWasmDiskCache()
            assertIs<NoOpDiskCache>(diskCache)

            val key = CoreObjectKey("no-op-key")
            diskCache.put(key) { sink ->
                sink.writeUtf8("ignored")
                true
            }
            assertNull(diskCache.get(key))
            diskCache.delete(key)
            diskCache.clear()
        } finally {
            restoreCacheStorageGlobals(saved)
        }
    }

    @Test
    public fun cacheStorageDiskCachePutGetDeleteClearRoundtrip() = runTest {
        val saved = saveCacheStorageGlobals()
        try {
            val stats = installInMemoryCacheStorageMock()
            assertTrue(isCacheStorageAvailable())

            val diskCache = createWasmDiskCache(DEFAULT_WASM_DISK_CACHE_NAME)
            val cacheStorage = assertIs<CacheStorageDiskCache>(diskCache)
            assertEquals(DEFAULT_WASM_DISK_CACHE_NAME, cacheStorage.cacheName)

            val keyA = CoreObjectKey("https://cdn.example.com/a.png")
            val keyB = CoreObjectKey("https://cdn.example.com/b.png")
            val payloadA = byteArrayOf(10, 20, 30, 40, 50)
            val payloadB = byteArrayOf(99, 98, 97)

            // Uncommitted write (writer returns false) must not persist.
            diskCache.put(keyA) { sink ->
                sink.write(payloadA)
                false
            }
            assertNull(diskCache.get(keyA))
            assertEquals(0, cacheMockPutCount(stats))

            // Committed write persists and returns Snapshot with filePath == null.
            diskCache.put(keyA) { sink ->
                sink.write(payloadA)
                true
            }
            diskCache.put(keyB) { sink ->
                sink.write(payloadB)
                true
            }
            assertEquals(2, cacheMockPutCount(stats))
            assertTrue(cacheMockLastPutUrl(stats).startsWith("https://glide-core.cache/"))

            val snapshotA = assertNotNull(diskCache.get(keyA))
            assertNull(snapshotA.filePath)
            val readA = snapshotA.use { it.openSource().readByteArray() }
            assertContentEquals(payloadA, readA)

            // Delete removes only keyA.
            diskCache.delete(keyA)
            assertNull(diskCache.get(keyA))
            val snapshotB = assertNotNull(diskCache.get(keyB))
            val readB = snapshotB.use { it.openSource().readByteArray() }
            assertContentEquals(payloadB, readB)

            // Clear deletes the entire CacheStorage bucket and allows subsequent re-open.
            diskCache.clear()
            assertEquals(1, cacheMockDeleteBucketCount(stats))
            assertNull(diskCache.get(keyB))

            diskCache.put(keyA) { sink ->
                sink.write(payloadA)
                true
            }
            val reopened = assertNotNull(diskCache.get(keyA))
            assertContentEquals(payloadA, reopened.use { it.openSource().readByteArray() })
        } finally {
            restoreCacheStorageGlobals(saved)
        }
    }

    @Test
    public fun securityErrorOnCachesGetterFallsBackToNoOpDiskCache() {
        val saved = saveCacheStorageGlobals()
        try {
            installThrowingCachesGetter()
            assertFalse(isCacheStorageAvailable())
            assertIs<NoOpDiskCache>(createWasmDiskCache())
        } finally {
            restoreCacheStorageGlobals(saved)
        }
    }

    @Test
    public fun rejectedOpenAndQuotaExceededPutDegradeGracefullyWithoutThrowing() = runTest {
        val saved = saveCacheStorageGlobals()
        try {
            val key = CoreObjectKey("https://cdn.example.com/restricted.png")

            // 1. caches.open rejects with SecurityError
            installRejectingCacheStorageMock(rejectOpen = true, rejectPut = false)
            val securityCache = CacheStorageDiskCache("glide-security-test")
            assertNull(securityCache.get(key))
            securityCache.put(key) { sink ->
                sink.writeUtf8("payload")
                true
            }
            securityCache.delete(key)
            securityCache.clear()

            // 2. cache.put rejects with QuotaExceededError
            installRejectingCacheStorageMock(rejectOpen = false, rejectPut = true)
            val quotaCache = CacheStorageDiskCache("glide-quota-test")
            quotaCache.put(key) { sink ->
                sink.writeUtf8("large-payload")
                true
            }
            assertNull(quotaCache.get(key))
        } finally {
            restoreCacheStorageGlobals(saved)
        }
    }
}
