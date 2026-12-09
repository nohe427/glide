package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.concurrent.AtomicLong
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.util.CoreLogger
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.BufferedSink
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.use

/**
 * Default filesystem-backed [CoreDiskCache] implementation wrapping [OkioDiskLruCache],
 * [CoreSafeKeyGenerator], and [CoreDiskCacheWriteLocker].
 *
 * Preserves Glide's write-lock short-circuiting when another writer populated the same key first
 * and Glide issue `#2465` reset-on-clear semantics so that subsequent requests recover cleanly even
 * if clearing the cache directory throws an [IOException].
 *
 * Coordinates [clear] with concurrent [get], [put], and [delete] calls via an epoch-tracked clear
 * gate without holding locks across external `writer` invocations.
 *
 * @param fileSystem The Okio [FileSystem] backing the cache.
 * @param directory Exclusive directory where cache files and the v1 journal are stored.
 * @param maxSize Maximum byte size of cached values before LRU eviction.
 * @param dispatcher [CoroutineDispatcher] used for disk I/O.
 * @param appVersion Application cache version written into the journal header.
 * @param safeKeyGenerator Generator used to hash [CoreKey] instances into safe disk cache keys.
 */
public class CoreDiskLruCacheWrapper(
    private val fileSystem: FileSystem,
    private val directory: Path,
    private val maxSize: Long,
    private val dispatcher: CoroutineDispatcher,
    private val appVersion: Int = DEFAULT_APP_VERSION,
    private val safeKeyGenerator: CoreSafeKeyGenerator = CoreSafeKeyGenerator(),
) : CoreDiskCache {
    private val writeLocker = CoreDiskCacheWriteLocker()
    private val cacheMutex = Mutex()
    private val clearGate = ClearGate()
    @Volatile private var diskLruCache: OkioDiskLruCache? = null
    private val cacheEpoch = AtomicLong(0L)
    private val closedFlag = AtomicBoolean(false)

    private suspend fun getDiskCacheLocked(): OkioDiskLruCache? {
        if (closedFlag.value) {
            return null
        }
        var cache: OkioDiskLruCache? = null
        try {
            cache =
                cacheMutex.withLock {
                    if (closedFlag.value) {
                        closeCurrentCacheLocked()
                        null
                    } else {
                        val existing = diskLruCache
                        if (existing != null && !existing.isClosed) {
                            existing
                        } else {
                            openFreshCacheLocked()
                        }
                    }
                }
        } finally {
            if (closedFlag.value && (cache != null || diskLruCache != null)) {
                cache = null
                withContext(NonCancellable) { cacheMutex.withLock { closeCurrentCacheLocked() } }
            }
        }
        return if (closedFlag.value) null else cache
    }

    private suspend fun openFreshCacheLocked(): OkioDiskLruCache? {
        val created =
            OkioDiskLruCache.open(
                fileSystem = fileSystem,
                directory = directory,
                maxSize = maxSize,
                dispatcher = dispatcher,
                appVersion = appVersion,
            )
        return if (closedFlag.value) {
            diskLruCache = null
            closeQuietlyOnTeardown(created, "Unable to close disk cache on shutdown")
            null
        } else {
            diskLruCache = created
            created
        }
    }

    override suspend fun get(key: CoreKey): CoreDiskCache.Snapshot? {
        if (closedFlag.value) {
            return null
        }
        val safeKey = safeKeyGenerator.getSafeKey(key)
        if (CoreLogger.isLoggable(TAG, CoreLogger.VERBOSE)) {
            CoreLogger.v(TAG, "Get: Obtained: $safeKey for Key: $key")
        }
        return try {
            clearGate.withOperationAccess {
                if (closedFlag.value) {
                    null
                } else {
                    getDiskCacheLocked()?.get(safeKey)
                }
            }
        } catch (e: IllegalStateException) {
            if (!closedFlag.value) {
                throw e
            }
            null
        } catch (e: IOException) {
            if (CoreLogger.isLoggable(TAG, CoreLogger.WARN)) {
                CoreLogger.w(TAG, "Unable to get from disk cache", e)
            }
            null
        }
    }

    @Suppress("ReturnCount")
    override suspend fun put(key: CoreKey, writer: suspend (BufferedSink) -> Boolean) {
        if (closedFlag.value) {
            return
        }
        val safeKey = safeKeyGenerator.getSafeKey(key)
        writeLocker.withWriteLock(safeKey) {
            if (closedFlag.value) {
                return@withWriteLock
            }
            if (CoreLogger.isLoggable(TAG, CoreLogger.VERBOSE)) {
                CoreLogger.v(TAG, "Put: Obtained: $safeKey for Key: $key")
            }
            try {
                val session = beginEdit(safeKey)
                if (session != null) {
                    finishEdit(safeKey, session, writer)
                }
            } catch (e: IllegalStateException) {
                if (!closedFlag.value) {
                    throw e
                }
            } catch (e: IOException) {
                if (CoreLogger.isLoggable(TAG, CoreLogger.WARN)) {
                    CoreLogger.w(TAG, "Unable to put to disk cache", e)
                }
            }
        }
    }

    private suspend fun beginEdit(safeKey: String): EditSession? =
        clearGate.withOperationAccess {
            val diskCache = getDiskCacheLocked()
            if (diskCache == null) {
                null
            } else {
                val epoch = cacheEpoch.value
                val current = diskCache.get(safeKey)
                if (current != null) {
                    current.close()
                    null
                } else {
                    val editor =
                        diskCache.edit(safeKey)
                            ?: throw IllegalStateException(
                                "Had two simultaneous puts for: $safeKey"
                            )
                    var sink: BufferedSink? = null
                    try {
                        sink = editor.newSink(0)
                    } finally {
                        if (sink == null) {
                            withContext(NonCancellable) { editor.abortUnlessCommitted() }
                        }
                    }
                    EditSession(diskCache, epoch, editor, sink)
                }
            }
        }

    private suspend fun finishEdit(
        safeKey: String,
        session: EditSession,
        writer: suspend (BufferedSink) -> Boolean,
    ) {
        var committed = false
        try {
            val wrote =
                session.sink.use { sink ->
                    val result = writer(sink)
                    if (result) {
                        sink.flush()
                    }
                    result
                }
            if (wrote) {
                clearGate.withOperationAccess {
                    if (session.isActive(closedFlag.value, cacheEpoch.value)) {
                        session.editor.commit()
                        committed = true
                    }
                }
            }
        } finally {
            if (!committed) {
                withContext(NonCancellable) {
                    clearGate.withOperationAccess {
                        if (session.isActive(closedFlag.value, cacheEpoch.value)) {
                            session.editor.abortUnlessCommitted()
                        } else {
                            // Clear or close ran while sink was open; delete any leftover staging
                            // file (e.g. on filesystems that reject deleting open files).
                            deleteOrphanDirtyFileQuietly(safeKey)
                        }
                    }
                }
            }
        }
    }

    private suspend fun deleteOrphanDirtyFileQuietly(safeKey: String) {
        val dirtyPath = directory / "$safeKey.0.tmp"
        withContext(dispatcher) {
            try {
                if (fileSystem.exists(dirtyPath)) {
                    fileSystem.delete(dirtyPath)
                }
            } catch (e: IOException) {
                if (CoreLogger.isLoggable(TAG, CoreLogger.VERBOSE)) {
                    CoreLogger.v(TAG, "Unable to delete orphan staging file: $dirtyPath", e)
                }
            }
        }
    }

    override suspend fun delete(key: CoreKey) {
        if (closedFlag.value) {
            return
        }
        val safeKey = safeKeyGenerator.getSafeKey(key)
        try {
            clearGate.withOperationAccess {
                if (!closedFlag.value) {
                    getDiskCacheLocked()?.remove(safeKey)
                }
            }
        } catch (e: IllegalStateException) {
            if (!closedFlag.value) {
                throw e
            }
        } catch (e: IOException) {
            if (CoreLogger.isLoggable(TAG, CoreLogger.WARN)) {
                CoreLogger.w(TAG, "Unable to delete from disk cache", e)
            }
        }
    }

    override suspend fun clear() {
        if (closedFlag.value) {
            return
        }
        clearGate.withClearAccess {
            if (closedFlag.value) {
                return@withClearAccess
            }
            cacheEpoch.incrementAndGet()
            var cacheToClose: OkioDiskLruCache? = null
            try {
                val cache =
                    diskLruCache
                        ?: OkioDiskLruCache.open(
                            fileSystem = fileSystem,
                            directory = directory,
                            maxSize = maxSize,
                            dispatcher = dispatcher,
                            appVersion = appVersion,
                        )
                diskLruCache = cache
                cacheToClose = cache
                cache.delete()
            } catch (e: IOException) {
                if (CoreLogger.isLoggable(TAG, CoreLogger.WARN)) {
                    CoreLogger.w(
                        TAG,
                        "Unable to clear disk cache or disk cache cleared externally",
                        e,
                    )
                }
            } finally {
                // Delete can close the cache and still throw. Resetting the handle ensures
                // subsequent requests reopen a fresh cache instead of using a closed instance.
                // See Glide issue #2465.
                val remainingOpenCache = cacheToClose
                if (remainingOpenCache != null && !remainingOpenCache.isClosed) {
                    closeQuietlyOnTeardown(
                        remainingOpenCache,
                        "Unable to close disk cache on cancel",
                    )
                }
                diskLruCache = null
            }
        }
    }

    /**
     * Closes the underlying [OkioDiskLruCache] idempotently so file handles and journal writers are
     * released cleanly on engine teardown without altering the public [CoreDiskCache] ABI.
     */
    internal fun close() {
        if (!closedFlag.compareAndSet(expected = false, newValue = true)) {
            return
        }
        cacheEpoch.incrementAndGet()
        if (cacheMutex.tryLock()) {
            val cache =
                try {
                    diskLruCache.also { diskLruCache = null }
                } finally {
                    cacheMutex.unlock()
                }
            cache?.closeNowOrSchedule()
        }
    }

    private suspend fun closeCurrentCacheLocked() {
        val stale = diskLruCache.also { diskLruCache = null }
        if (stale != null && !stale.isClosed) {
            closeQuietlyOnTeardown(stale, "Unable to close disk cache on shutdown")
        }
    }

    private class EditSession(
        val diskCache: OkioDiskLruCache,
        val epoch: Long,
        val editor: OkioDiskLruCache.Editor,
        val sink: BufferedSink,
    ) {
        fun isActive(closed: Boolean, currentEpoch: Long): Boolean =
            !closed && currentEpoch == epoch && !diskCache.isClosed
    }

    private class ClearGate {
        private val lock = ReentrantLock()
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
            while (true) {
                val waitSignal =
                    lock.withLock {
                        if (pendingClears == 0 && !activeClear) {
                            activeOps++
                            null
                        } else {
                            getOrCreateClearFinishedSignal()
                        }
                    } ?: return
                waitSignal.await()
            }
        }

        fun releaseOperation() {
            val toComplete =
                lock.withLock {
                    check(activeOps > 0) { "activeOps underflow: $activeOps" }
                    activeOps--
                    if (activeOps == 0) {
                        opsDrainedSignal.also { opsDrainedSignal = null }
                    } else {
                        null
                    }
                }
            toComplete?.complete(Unit)
        }

        suspend fun acquireClear() {
            currentCoroutineContext().ensureActive()
            var acquired = false
            var registered = false
            try {
                while (!acquired) {
                    val waitSignal =
                        lock.withLock {
                            if (!registered) {
                                pendingClears++
                                registered = true
                            }
                            when {
                                activeClear -> getOrCreateClearFinishedSignal()
                                activeOps > 0 -> getOrCreateOpsDrainedSignal()
                                else -> {
                                    pendingClears--
                                    activeClear = true
                                    acquired = true
                                    null
                                }
                            }
                        }
                    waitSignal?.await()
                }
            } finally {
                if (registered && !acquired) {
                    rollbackPendingClear()
                }
            }
        }

        fun releaseClear() {
            val toWake =
                lock.withLock {
                    check(activeClear) { "releaseClear called without active clear" }
                    activeClear = false
                    clearFinishedSignal.also { clearFinishedSignal = null }
                }
            toWake?.complete(Unit)
        }

        private fun rollbackPendingClear() {
            val toWake =
                lock.withLock {
                    pendingClears--
                    if (pendingClears == 0 && !activeClear) {
                        clearFinishedSignal.also { clearFinishedSignal = null }
                    } else {
                        null
                    }
                }
            toWake?.complete(Unit)
        }

        private fun getOrCreateClearFinishedSignal(): CompletableDeferred<Unit> =
            clearFinishedSignal ?: CompletableDeferred<Unit>().also { clearFinishedSignal = it }

        private fun getOrCreateOpsDrainedSignal(): CompletableDeferred<Unit> =
            opsDrainedSignal ?: CompletableDeferred<Unit>().also { opsDrainedSignal = it }
    }

    private companion object {
        private const val TAG = "CoreDiskLruCacheWrapper"
        private const val DEFAULT_APP_VERSION = 1

        private suspend fun closeQuietlyOnTeardown(
            cache: OkioDiskLruCache,
            failureMessage: String,
        ) {
            withContext(NonCancellable) {
                try {
                    cache.close()
                } catch (e: IOException) {
                    if (CoreLogger.isLoggable(TAG, CoreLogger.VERBOSE)) {
                        CoreLogger.v(TAG, failureMessage, e)
                    }
                }
            }
        }
    }
}
