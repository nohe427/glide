@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.awaitJsPromise
import com.bumptech.glide.core.jsArrayBufferToByteArray
import com.bumptech.glide.core.jsCacheDelete
import com.bumptech.glide.core.jsCacheMatch
import com.bumptech.glide.core.jsCachePut
import com.bumptech.glide.core.jsCachesDelete
import com.bumptech.glide.core.jsCachesOpen
import com.bumptech.glide.core.jsCreateBinaryResponse
import com.bumptech.glide.core.jsHasCacheStorage
import com.bumptech.glide.core.jsHasResponseConstructor
import com.bumptech.glide.core.jsResponseArrayBuffer
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.toJsUint8Array
import com.bumptech.glide.core.util.CoreLogger
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import okio.Path

/** Default CacheStorage bucket name used by [CacheStorageDiskCache] and [createWasmDiskCache]. */
public const val DEFAULT_WASM_DISK_CACHE_NAME: String = "glide-core-v1"

/**
 * Returns `true` if browser `CacheStorage` (`globalThis.caches.open`) and `Response` are available
 * in the current WebAssembly runtime.
 *
 * Returns `false` in headless Node.js, insecure HTTP origins, and restricted browser iframes where
 * `window.caches` is undefined, unavailable, or throws a `SecurityError` when accessed.
 */
public fun isCacheStorageAvailable(): Boolean = jsHasCacheStorage() && jsHasResponseConstructor()

/**
 * Creates the default WebAssembly [CoreDiskCache]:
 * - Returns [CacheStorageDiskCache] backed by `globalThis.caches.open(cacheName)` when browser
 *   `CacheStorage` is available.
 * - Automatically falls back to [NoOpDiskCache] when `CacheStorage` is unavailable (Node.js,
 *   insecure origins, private browsing restrictions).
 *
 * Never touches `okio.FileSystem.SYSTEM`.
 */
public fun createWasmDiskCache(cacheName: String = DEFAULT_WASM_DISK_CACHE_NAME): CoreDiskCache =
    if (isCacheStorageAvailable()) {
        CacheStorageDiskCache(cacheName)
    } else {
        NoOpDiskCache()
    }

/**
 * Asynchronous [CoreDiskCache] backed by the browser `CacheStorage` API (`globalThis.caches`).
 *
 * Maps each [CoreKey] via [CoreSafeKeyGenerator] (synchronous pure-Kotlin FIPS 180-4 SHA-256) to a
 * synthetic HTTPS cache URL (`https://glide-core.cache/<safeKey>`), serializes concurrent writes
 * for the same key via [CoreDiskCacheWriteLocker] (`kotlinx.coroutines.sync.Mutex`), synchronizes
 * cache handle open/clear transitions with an internal `Mutex`, degrades gracefully on storage
 * rejections (`SecurityError`, `QuotaExceededError`), and always returns
 * [CoreDiskCache.Snapshot.filePath] `== null`.
 */
public class CacheStorageDiskCache(
    /** Name of the `CacheStorage` bucket opened via `caches.open(cacheName)`. */
    public val cacheName: String = DEFAULT_WASM_DISK_CACHE_NAME
) : CoreDiskCache {
    private val safeKeyGenerator = CoreSafeKeyGenerator()
    private val writeLocker = CoreDiskCacheWriteLocker()
    private val cacheMutex = Mutex()
    private val clearGate = WasmClearGate()
    private var cachedBucket: JsAny? = null
    private var cacheEpoch: Long = 0L

    init {
        require(cacheName.isNotBlank()) { "cacheName must not be blank" }
    }

    @Suppress("TooGenericExceptionCaught")
    override suspend fun get(key: CoreKey): CoreDiskCache.Snapshot? =
        if (!isCacheStorageAvailable()) {
            null
        } else {
            val safeKey = safeKeyGenerator.getSafeKey(key)
            clearGate.withOperationAccess {
                try {
                    val cache = getOrOpenCache()
                    val response =
                        if (cache != null) {
                            awaitJsPromise(jsCacheMatch(cache, cacheUrlFor(safeKey)))
                        } else {
                            null
                        }
                    val arrayBuffer =
                        if (response != null) awaitJsPromise(jsResponseArrayBuffer(response))
                        else null
                    arrayBuffer?.let { ByteArraySnapshot(jsArrayBufferToByteArray(it)) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    resetCachedBucket()
                    logStorageFailure("get", e)
                    null
                }
            }
        }

    @Suppress("TooGenericExceptionCaught")
    override suspend fun put(key: CoreKey, writer: suspend (BufferedSink) -> Boolean) {
        if (!isCacheStorageAvailable()) {
            return
        }
        val safeKey = safeKeyGenerator.getSafeKey(key)
        writeLocker.withWriteLock(safeKey) {
            val putEpoch = clearGate.withOperationAccess { cacheEpoch }
            val stagingBuffer = Buffer()
            val shouldCommit = writer(stagingBuffer)
            if (shouldCommit) {
                val bytes = stagingBuffer.readByteArray()
                clearGate.withOperationAccess {
                    if (cacheEpoch == putEpoch) {
                        commitBytes(safeKey, bytes)
                    }
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun commitBytes(safeKey: String, bytes: ByteArray) {
        try {
            val cache = getOrOpenCache()
            if (cache != null) {
                val response = jsCreateBinaryResponse(bytes.toJsUint8Array())
                awaitJsPromise(jsCachePut(cache, cacheUrlFor(safeKey), response))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            resetCachedBucket()
            logStorageFailure("put", e)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    override suspend fun delete(key: CoreKey) {
        if (!isCacheStorageAvailable()) {
            return
        }
        val safeKey = safeKeyGenerator.getSafeKey(key)
        writeLocker.withWriteLock(safeKey) {
            clearGate.withOperationAccess {
                try {
                    val cache = getOrOpenCache()
                    if (cache != null) {
                        awaitJsPromise(jsCacheDelete(cache, cacheUrlFor(safeKey)))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    resetCachedBucket()
                    logStorageFailure("delete", e)
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    override suspend fun clear() {
        if (!isCacheStorageAvailable()) {
            resetCachedBucket()
            return
        }
        clearGate.withClearAccess {
            cacheEpoch++
            try {
                cacheMutex.withLock {
                    try {
                        awaitJsPromise(jsCachesDelete(cacheName))
                    } finally {
                        cachedBucket = null
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                resetCachedBucket()
                logStorageFailure("clear", e)
            }
        }
    }

    private suspend fun getOrOpenCache(): JsAny? =
        cacheMutex.withLock {
            cachedBucket ?: awaitJsPromise(jsCachesOpen(cacheName))?.also { cachedBucket = it }
        }

    private suspend fun resetCachedBucket() {
        cacheMutex.withLock { cachedBucket = null }
    }

    private fun logStorageFailure(operation: String, error: Throwable) {
        if (CoreLogger.isLoggable(TAG, CoreLogger.WARN)) {
            CoreLogger.w(
                TAG,
                "CacheStorageDiskCache.$operation failed for bucket '$cacheName'",
                error,
            )
        }
    }

    private fun cacheUrlFor(safeKey: String): String = "$CACHE_URL_PREFIX$safeKey"

    private class ByteArraySnapshot(private val bytes: ByteArray) : CoreDiskCache.Snapshot {
        override val filePath: Path? = null

        override fun openSource(): BufferedSource = Buffer().write(bytes)

        override fun close() {
            // In-memory byte snapshot; no OS file handle to close.
        }
    }

    /**
     * Single-threaded coroutine clear gate coordinating [clear] with concurrent [get], [put], and
     * [delete] calls without blocking external `writer` callbacks.
     */
    private class WasmClearGate {
        private var activeOps: Int = 0
        private var pendingClears: Int = 0
        private var activeClear: Boolean = false
        private var clearFinishedSignal: CompletableDeferred<Unit>? = null
        private var opsDrainedSignal: CompletableDeferred<Unit>? = null

        suspend inline fun <T> withOperationAccess(block: () -> T): T {
            acquireOperation()
            try {
                return block()
            } finally {
                releaseOperation()
            }
        }

        suspend inline fun <T> withClearAccess(block: () -> T): T {
            acquireClear()
            try {
                return block()
            } finally {
                releaseClear()
            }
        }

        suspend fun acquireOperation() {
            while (pendingClears > 0 || activeClear) {
                getOrCreateClearFinishedSignal().await()
            }
            activeOps++
        }

        fun releaseOperation() {
            check(activeOps > 0) { "activeOps underflow: $activeOps" }
            activeOps--
            if (activeOps == 0) {
                opsDrainedSignal?.also {
                    opsDrainedSignal = null
                    it.complete(Unit)
                }
            }
        }

        suspend fun acquireClear() {
            currentCoroutineContext().ensureActive()
            var acquired = false
            var registered = false
            try {
                while (!acquired) {
                    if (!registered) {
                        pendingClears++
                        registered = true
                    }
                    val signal = nextClearWaitSignal()
                    if (signal == null) {
                        pendingClears--
                        activeClear = true
                        acquired = true
                    } else {
                        signal.await()
                    }
                }
            } finally {
                if (registered && !acquired) {
                    rollbackPendingClear()
                }
            }
        }

        fun releaseClear() {
            check(activeClear) { "releaseClear called without active clear" }
            activeClear = false
            completeClearFinishedSignal()
        }

        private fun nextClearWaitSignal(): CompletableDeferred<Unit>? =
            when {
                activeClear -> getOrCreateClearFinishedSignal()
                activeOps > 0 -> getOrCreateOpsDrainedSignal()
                else -> null
            }

        private fun rollbackPendingClear() {
            pendingClears--
            if (pendingClears == 0 && !activeClear) {
                completeClearFinishedSignal()
            }
        }

        private fun completeClearFinishedSignal() {
            clearFinishedSignal?.also {
                clearFinishedSignal = null
                it.complete(Unit)
            }
        }

        private fun getOrCreateClearFinishedSignal(): CompletableDeferred<Unit> =
            clearFinishedSignal ?: CompletableDeferred<Unit>().also { clearFinishedSignal = it }

        private fun getOrCreateOpsDrainedSignal(): CompletableDeferred<Unit> =
            opsDrainedSignal ?: CompletableDeferred<Unit>().also { opsDrainedSignal = it }
    }

    private companion object {
        private const val TAG = "CacheStorageDiskCache"
        private const val CACHE_URL_PREFIX = "https://glide-core.cache/"
    }
}
