@file:OptIn(ExperimentalCoroutinesApi::class)

package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.concurrent.AtomicInt
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import okio.fakefilesystem.FakeFileSystem
import okio.use

@Suppress("TooManyFunctions")
class CoreDiskLruCacheWrapperTest {
    private val cacheDir = "/wrapper-cache".toPath()

    private fun createWrapper(
        fs: FileSystem,
        dispatcher: CoroutineDispatcher,
        maxSize: Long = 1024L * 1024L,
        safeKeyGenerator: CoreSafeKeyGenerator = CoreSafeKeyGenerator(),
    ): CoreDiskLruCacheWrapper =
        CoreDiskLruCacheWrapper(
            fileSystem = fs,
            directory = cacheDir,
            maxSize = maxSize,
            dispatcher = dispatcher,
            safeKeyGenerator = safeKeyGenerator,
        )

    private suspend fun CoreDiskLruCacheWrapper.putString(key: CoreKey, value: String) {
        put(key) { sink ->
            sink.writeUtf8(value)
            true
        }
    }

    private suspend fun CoreDiskLruCacheWrapper.getString(key: CoreKey): String? {
        val snapshot = get(key) ?: return null
        return snapshot.use { snap -> snap.openSource().use { it.readUtf8() } }
    }

    @Test
    fun clearWhilePutSuspendedInWriterReturningTrueDoesNotThrowOrLeakStaleEntry() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val safeKeyGenerator = CoreSafeKeyGenerator()
        val wrapper = createWrapper(fs, dispatcher, safeKeyGenerator = safeKeyGenerator)

        val existingKey = CoreObjectKey("existing-pre-clear")
        val inFlightKey = CoreObjectKey("in-flight-pre-clear")
        val inFlightSafeKey = safeKeyGenerator.getSafeKey(inFlightKey)

        wrapper.putString(existingKey, "stale-pre-clear")
        assertEquals("stale-pre-clear", wrapper.getString(existingKey))

        val writerStarted = CompletableDeferred<Unit>()
        val allowWriterReturn = CompletableDeferred<Unit>()

        val putJob = launch {
            wrapper.put(inFlightKey) { sink ->
                sink.writeUtf8("pre-clear-")
                writerStarted.complete(Unit)
                allowWriterReturn.await()
                sink.writeUtf8("data")
                true
            }
        }

        writerStarted.await()
        assertTrue(fs.exists(cacheDir / "$inFlightSafeKey.0.tmp"))

        // clear() must complete without waiting on external writer(sink), and must purge existing
        // committed entries even while an unrelated staging file is open.
        wrapper.clear()
        assertNull(wrapper.getString(existingKey))
        assertNull(wrapper.getString(inFlightKey))

        allowWriterReturn.complete(Unit)
        putJob.join()

        // Pre-clear put must not throw IllegalStateException or commit stale data after clear().
        assertNull(wrapper.getString(existingKey))
        assertNull(wrapper.getString(inFlightKey))
        assertFalse(fs.exists(cacheDir / "$inFlightSafeKey.0.tmp"))
        assertFalse(fs.exists(cacheDir / "$inFlightSafeKey.0"))

        // Subsequent operations reopen a fresh cache cleanly.
        wrapper.putString(inFlightKey, "post-clear")
        assertEquals("post-clear", wrapper.getString(inFlightKey))
        wrapper.clear()
        fs.checkNoOpenFiles()
    }

    @Test
    fun clearAndReadsInsideWriterCallbackDoNotDeadlockOrThrow() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val wrapper = createWrapper(fs, dispatcher)

        val existingKey = CoreObjectKey("existing")
        val targetKey = CoreObjectKey("reentrant-target")
        wrapper.putString(existingKey, "before-clear")

        wrapper.put(targetKey) { sink ->
            sink.writeUtf8("first-half")
            assertEquals("before-clear", wrapper.getString(existingKey))
            wrapper.clear()
            sink.writeUtf8("-second-half")
            true
        }

        assertNull(wrapper.getString(existingKey))
        assertNull(wrapper.getString(targetKey))

        wrapper.putString(targetKey, "fresh-after-reentrant-clear")
        assertEquals("fresh-after-reentrant-clear", wrapper.getString(targetKey))
        wrapper.clear()
        fs.checkNoOpenFiles()
    }

    @Test
    fun clearWhileGetDeleteAndPutAwaitDispatcherNeverThrowsIllegalStateException() = runTest {
        val fs = FakeFileSystem()
        val baseDispatcher = StandardTestDispatcher(testScheduler)
        val pausedDispatcher = PausedDispatcher(baseDispatcher)
        val wrapper = createWrapper(fs, pausedDispatcher)

        val key1 = CoreObjectKey("k1")
        val key2 = CoreObjectKey("k2")
        val key3 = CoreObjectKey("k3")
        val key4 = CoreObjectKey("k4")
        wrapper.putString(key1, "v1")
        wrapper.putString(key2, "v2")
        wrapper.putString(key3, "v3")

        pausedDispatcher.paused = true

        val getDeferred = async { wrapper.getString(key1) }
        val deleteJob = launch { wrapper.delete(key2) }
        val putBeforeWriterJob = launch { wrapper.putString(key4, "v4") }
        runCurrent()

        val clearJob = launch { wrapper.clear() }
        runCurrent()

        val postClearGet = async { wrapper.getString(key1) }
        val postClearPut = launch { wrapper.putString(key3, "v3-post-clear") }
        runCurrent()

        pausedDispatcher.resumeAll()
        advanceUntilIdle()

        // In-flight operations before clear complete without IllegalStateException.
        assertEquals("v1", getDeferred.await())
        deleteJob.join()
        putBeforeWriterJob.join()
        clearJob.join()

        // Post-clear operations see the cleared cache and reopen cleanly.
        assertNull(postClearGet.await())
        postClearPut.join()
        assertNull(wrapper.getString(key4))
        assertEquals("v3-post-clear", wrapper.getString(key3))
        wrapper.clear()
        fs.checkNoOpenFiles()
    }

    @Test
    fun cancelledClearWhileOperationsInFlightDoesNotStarveSubsequentOps() = runTest {
        val fs = FakeFileSystem()
        val baseDispatcher = StandardTestDispatcher(testScheduler)
        val pausedDispatcher = PausedDispatcher(baseDispatcher)
        val wrapper = createWrapper(fs, pausedDispatcher)

        val key = CoreObjectKey("shared-key")
        wrapper.putString(key, "retained")

        pausedDispatcher.paused = true
        val inFlightGet = async { wrapper.getString(key) }
        runCurrent()

        val cancelledClear = launch { wrapper.clear() }
        runCurrent()

        val queuedGet = async { wrapper.getString(key) }
        runCurrent()

        cancelledClear.cancel()
        cancelledClear.join()

        pausedDispatcher.resumeAll()
        advanceUntilIdle()

        assertEquals("retained", inFlightGet.await())
        assertEquals("retained", queuedGet.await())
        wrapper.clear()
        fs.checkNoOpenFiles()
    }

    @Test
    fun writerExceptionAndCancellationAcrossConcurrentClearCleanUpCleanly() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val safeKeyGenerator = CoreSafeKeyGenerator()
        val wrapper = createWrapper(fs, dispatcher, safeKeyGenerator = safeKeyGenerator)

        val throwingKey = CoreObjectKey("throwing-key")
        val throwingSafeKey = safeKeyGenerator.getSafeKey(throwingKey)
        val throwEntered = CompletableDeferred<Unit>()
        val allowThrow = CompletableDeferred<Unit>()

        val throwingJob = launch {
            assertFailsWith<IllegalArgumentException> {
                wrapper.put(throwingKey) { sink ->
                    sink.writeUtf8("partial")
                    throwEntered.complete(Unit)
                    allowThrow.await()
                    throw IllegalArgumentException("simulated writer failure")
                }
            }
        }
        throwEntered.await()
        wrapper.clear()
        allowThrow.complete(Unit)
        throwingJob.join()
        assertFalse(fs.exists(cacheDir / "$throwingSafeKey.0.tmp"))
        assertNull(wrapper.getString(throwingKey))

        val cancelledKey = CoreObjectKey("cancelled-key")
        val cancelledSafeKey = safeKeyGenerator.getSafeKey(cancelledKey)
        val cancelEntered = CompletableDeferred<Unit>()
        val neverComplete = CompletableDeferred<Unit>()
        val cancelledJob = launch {
            wrapper.put(cancelledKey) { sink ->
                sink.writeUtf8("partial-cancel")
                cancelEntered.complete(Unit)
                neverComplete.await()
                true
            }
        }
        cancelEntered.await()
        wrapper.clear()
        cancelledJob.cancel()
        cancelledJob.join()

        assertFalse(fs.exists(cacheDir / "$cancelledSafeKey.0.tmp"))
        wrapper.putString(cancelledKey, "after-cancel-and-clear")
        assertEquals("after-cancel-and-clear", wrapper.getString(cancelledKey))
        wrapper.clear()
        fs.checkNoOpenFiles()
    }

    @Test
    fun okioDiskLruCacheDeletePurgesCommittedEntriesEvenWhenOpenDirtyFileThrows() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache =
            OkioDiskLruCache.open(
                fileSystem = fs,
                directory = cacheDir,
                maxSize = 1024L * 1024L,
                dispatcher = dispatcher,
            )

        val editor0 = assertNotNull(cache.edit("k0"))
        editor0.newSink(0).use { it.writeUtf8("committed") }
        editor0.commit()

        val editor1 = assertNotNull(cache.edit("k1"))
        val openSink = editor1.newSink(0)
        openSink.writeUtf8("open-dirty")

        // On FakeFileSystem (allowDeletingOpenFiles = false), deleting open k1.0.tmp throws
        // IOException, yet journal and k0.0 must still be deleted.
        assertFailsWith<IOException> { cache.delete() }
        assertTrue(cache.isClosed)
        assertFalse(fs.exists(cacheDir / OkioDiskLruCache.JOURNAL_FILE))
        assertFalse(fs.exists(cacheDir / "k0.0"))

        openSink.close()
        fs.delete(cacheDir / "k1.0.tmp")

        val reopened =
            OkioDiskLruCache.open(
                fileSystem = fs,
                directory = cacheDir,
                maxSize = 1024L * 1024L,
                dispatcher = dispatcher,
            )
        assertNull(reopened.get("k0"))
        assertNull(reopened.get("k1"))
        reopened.close()
        fs.checkNoOpenFiles()
    }

    @Test
    fun concurrentGetPutDeleteClearInterleavingsNeverThrowIllegalStateException() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val wrapper = createWrapper(fs, dispatcher, maxSize = 64L * 1024L)
        val keys = (0 until 6).map { CoreObjectKey("concurrent-key-$it") }

        val workers =
            (0 until 16).map { workerIndex ->
                launch {
                    repeat(20) { iteration ->
                        val key = keys[(workerIndex + iteration) % keys.size]
                        when ((workerIndex + iteration) % 4) {
                            0 ->
                                wrapper.put(key) { sink ->
                                    sink.writeUtf8("payload-$workerIndex-$iteration")
                                    if (iteration % 3 == 0) {
                                        yield()
                                    }
                                    iteration % 5 != 0
                                }
                            1 -> wrapper.get(key)?.close()
                            2 -> wrapper.delete(key)
                            else -> wrapper.clear()
                        }
                    }
                }
            }

        workers.forEach { it.join() }

        wrapper.clear()
        keys.map { async { wrapper.getString(it) } }.awaitAll().forEach { assertNull(it) }

        val finalKey = CoreObjectKey("final-post-stress")
        wrapper.putString(finalKey, "healthy")
        assertEquals("healthy", wrapper.getString(finalKey))
        wrapper.clear()
        fs.checkNoOpenFiles()
    }

    @Test
    fun closeReleasesJournalHandlesIdempotentlyAndPreservesCommittedEntries() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val wrapper = createWrapper(fs, dispatcher)
        val key = CoreObjectKey("persisted-across-close")

        wrapper.putString(key, "saved-bytes")
        assertEquals("saved-bytes", wrapper.getString(key))

        // Close via internal lifecycle extension (used by CoreEngine.shutdown()) and verify
        // idempotency + zero open file handles immediately on return.
        (wrapper as CoreDiskCache).closeIfCloseable()
        wrapper.close()
        fs.checkNoOpenFiles()

        // Operations on a closed wrapper fail safe without reopening files.
        assertNull(wrapper.getString(key))
        wrapper.putString(CoreObjectKey("ignored-after-close"), "should-not-write")
        wrapper.delete(key)
        wrapper.clear()
        fs.checkNoOpenFiles()

        // Opening a fresh wrapper on the same directory sees the preserved entry intact.
        val reopened = createWrapper(fs, dispatcher)
        assertEquals("saved-bytes", reopened.getString(key))
        reopened.close()
        fs.checkNoOpenFiles()
    }

    @Test
    fun closeWhilePutSuspendedInWriterCleansUpWithoutError() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val safeKeyGenerator = CoreSafeKeyGenerator()
        val wrapper = createWrapper(fs, dispatcher, safeKeyGenerator = safeKeyGenerator)
        val key = CoreObjectKey("close-during-writer")
        val safeKey = safeKeyGenerator.getSafeKey(key)

        val writerStarted = CompletableDeferred<Unit>()
        val allowWriterReturn = CompletableDeferred<Unit>()

        val putJob = launch {
            wrapper.put(key) { sink ->
                sink.writeUtf8("partial")
                writerStarted.complete(Unit)
                allowWriterReturn.await()
                sink.writeUtf8("-end")
                true
            }
        }

        writerStarted.await()
        wrapper.close()

        allowWriterReturn.complete(Unit)
        putJob.join()

        assertFalse(fs.exists(cacheDir / "$safeKey.0.tmp"))
        assertFalse(fs.exists(cacheDir / "$safeKey.0"))
        fs.checkNoOpenFiles()
    }

    @Test
    fun closeWhileOkioOperationQueuedCompletesDeferredCloseWhenLockReleased() = runTest {
        val fs = FakeFileSystem()
        val baseDispatcher = StandardTestDispatcher(testScheduler)
        val pausedDispatcher = PausedDispatcher(baseDispatcher)
        val wrapper = createWrapper(fs, pausedDispatcher)
        val key = CoreObjectKey("deferred-close")
        wrapper.putString(key, "value")

        pausedDispatcher.paused = true
        val inFlightGet = async { wrapper.getString(key) }
        runCurrent()

        wrapper.close()
        pausedDispatcher.resumeAll()
        advanceUntilIdle()

        assertNull(inFlightGet.await())
        fs.checkNoOpenFiles()
    }

    @Test
    fun closeIfCloseableDispatchesToCloseableCoreDiskCacheAndIgnoresNoOp() {
        val closeCalls = AtomicInt(0)
        val fakeCloseable =
            object : CoreDiskCache, CloseableCoreDiskCache {
                override suspend fun get(key: CoreKey): CoreDiskCache.Snapshot? = null

                override suspend fun put(
                    key: CoreKey,
                    writer: suspend (okio.BufferedSink) -> Boolean,
                ) = Unit

                override suspend fun delete(key: CoreKey) = Unit

                override suspend fun clear() = Unit

                override fun close() {
                    closeCalls.incrementAndGet()
                }
            }

        (fakeCloseable as CoreDiskCache).closeIfCloseable()
        assertEquals(1, closeCalls.value)

        NoOpDiskCache().closeIfCloseable()
    }

    @Test
    fun closeRacingWithMutexHandoffOnColdStartReleasesJournalHandle() = runTest {
        val fs = FakeFileSystem()
        val baseDispatcher = StandardTestDispatcher(testScheduler)
        val ioPausedDispatcher = PausedDispatcher(baseDispatcher)
        val waiterPausedDispatcher = PausedDispatcher(baseDispatcher)
        val wrapper = createWrapper(fs, ioPausedDispatcher)
        val key1 = CoreObjectKey("handoff-race-1")
        val key2 = CoreObjectKey("handoff-race-2")

        // Coroutine A acquires cacheMutex on cold start and suspends in OkioDiskLruCache.open().
        ioPausedDispatcher.paused = true
        val getA = async { wrapper.getString(key1) }
        runCurrent()

        // Coroutine B enters cacheMutex.withLock and queues behind A on cacheMutex.
        val getB = async(waiterPausedDispatcher) { wrapper.getString(key2) }
        runCurrent()

        // Pause B's dispatcher so once A unlocks cacheMutex (handing ownership directly to B),
        // B stays suspended with the handoff lock token while close() runs.
        waiterPausedDispatcher.paused = true
        ioPausedDispatcher.resumeAll()
        runCurrent()

        // Close runs while B owns cacheMutex via handoff (tryLock() returns false).
        wrapper.close()

        waiterPausedDispatcher.resumeAll()
        advanceUntilIdle()

        assertNull(getA.await())
        assertNull(getB.await())
        fs.checkNoOpenFiles()
    }

    @Test
    fun closeRacingWithCancelledMutexHandoffWaiterReleasesJournalHandle() = runTest {
        val fs = FakeFileSystem()
        val baseDispatcher = StandardTestDispatcher(testScheduler)
        val ioPausedDispatcher = PausedDispatcher(baseDispatcher)
        val waiterPausedDispatcher = PausedDispatcher(baseDispatcher)
        val wrapper = createWrapper(fs, ioPausedDispatcher)
        val key1 = CoreObjectKey("cancelled-handoff-1")
        val key2 = CoreObjectKey("cancelled-handoff-2")

        ioPausedDispatcher.paused = true
        val getA = async { wrapper.getString(key1) }
        runCurrent()

        val getB = async(waiterPausedDispatcher) { wrapper.getString(key2) }
        runCurrent()

        waiterPausedDispatcher.paused = true
        ioPausedDispatcher.resumeAll()
        runCurrent()

        wrapper.close()
        getB.cancel()

        waiterPausedDispatcher.resumeAll()
        advanceUntilIdle()

        assertNull(getA.await())
        assertTrue(getB.isCancelled)
        fs.checkNoOpenFiles()
    }

    @Test
    fun okioDiskLruCacheOpenCancellationAfterJournalCreationClosesJournalWriter() = runTest {
        val fs = FakeFileSystem()
        val baseDispatcher = StandardTestDispatcher(testScheduler)
        val ioPausedDispatcher = PausedDispatcher(baseDispatcher)
        val callerPausedDispatcher = PausedDispatcher(baseDispatcher)

        ioPausedDispatcher.paused = true
        val openJob =
            async(callerPausedDispatcher) {
                OkioDiskLruCache.open(
                    fileSystem = fs,
                    directory = cacheDir,
                    maxSize = 1024L * 1024L,
                    dispatcher = ioPausedDispatcher,
                )
            }
        runCurrent()

        // Let initialize() create the journal and open journalWriter on ioPausedDispatcher, then
        // hold the return hop on callerPausedDispatcher and cancel open() before it returns.
        callerPausedDispatcher.paused = true
        ioPausedDispatcher.resumeAll()
        runCurrent()
        assertTrue(fs.exists(cacheDir / OkioDiskLruCache.JOURNAL_FILE))

        openJob.cancel()
        callerPausedDispatcher.resumeAll()
        advanceUntilIdle()

        assertTrue(openJob.isCancelled)
        fs.checkNoOpenFiles()
    }

    @Test
    fun wrapperPutRecoversCleanlyAfterJournalDirtyFlushFailure() = runTest {
        val delegate = FakeFileSystem()
        val journalPath = cacheDir / OkioDiskLruCache.JOURNAL_FILE
        var failNextJournalFlush = false
        val flakyFs =
            object : ForwardingFileSystem(delegate) {
                override fun appendingSink(file: Path, mustExist: Boolean): Sink {
                    val target = super.appendingSink(file, mustExist)
                    if (file != journalPath) {
                        return target
                    }
                    return object : Sink by target {
                        override fun flush() {
                            if (failNextJournalFlush) {
                                failNextJournalFlush = false
                                throw IOException("simulated ENOSPC on journal flush for #337")
                            }
                            target.flush()
                        }
                    }
                }
            }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val wrapper = createWrapper(flakyFs, dispatcher)
        val key = CoreObjectKey("enospc-retry-key")

        // Warm open so journalWriter is already active before triggering ENOSPC on edit().
        assertNull(wrapper.getString(CoreObjectKey("warmup-key")))

        failNextJournalFlush = true
        wrapper.putString(key, "should-fail-on-dirty-flush")
        assertNull(wrapper.getString(key))

        // Retry must not throw IllegalStateException("Had two simultaneous puts for: ...").
        wrapper.putString(key, "recovered-after-enospc")
        assertEquals("recovered-after-enospc", wrapper.getString(key))
        wrapper.close()
        delegate.checkNoOpenFiles()
    }

    private class PausedDispatcher(private val delegate: CoroutineDispatcher) :
        CoroutineDispatcher() {
        private val pending = ArrayDeque<Pair<CoroutineContext, Runnable>>()
        var paused: Boolean = false

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (paused) {
                pending.addLast(context to block)
            } else {
                delegate.dispatch(context, block)
            }
        }

        fun resumeAll() {
            paused = false
            while (pending.isNotEmpty()) {
                val (ctx, blk) = pending.removeFirst()
                delegate.dispatch(ctx, blk)
            }
        }
    }
}
