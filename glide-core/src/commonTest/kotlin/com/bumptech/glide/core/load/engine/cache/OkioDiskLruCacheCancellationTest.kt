@file:OptIn(ExperimentalCoroutinesApi::class)

package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.concurrent.AtomicInt
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import okio.Source
import okio.fakefilesystem.FakeFileSystem
import okio.use

class OkioDiskLruCacheCancellationTest {
    private val cacheDir = "/cache-cancel-test".toPath()

    private suspend fun openCache(
        fs: FileSystem,
        dispatcher: CoroutineDispatcher,
    ): OkioDiskLruCache =
        OkioDiskLruCache.open(
            fileSystem = fs,
            directory = cacheDir,
            maxSize = 1024L * 1024L,
            dispatcher = dispatcher,
            appVersion = 1,
            valueCount = 1,
        )

    @Test
    fun editorNewSinkCancellationDuringReturnDispatchClosesSinkAndAllowsAbort() = runTest {
        val delegate = FakeFileSystem()
        val key = "sink_cancel_key"
        val dirtyPath = cacheDir / "$key.0.tmp"
        val openedSinks = AtomicInt(0)
        val closedSinks = AtomicInt(0)
        val trackedFs =
            object : ForwardingFileSystem(delegate) {
                override fun sink(file: Path, mustCreate: Boolean): Sink {
                    val target = super.sink(file, mustCreate)
                    if (file != dirtyPath) {
                        return target
                    }
                    openedSinks.incrementAndGet()
                    return object : Sink by target {
                        override fun close() {
                            closedSinks.incrementAndGet()
                            target.close()
                        }
                    }
                }
            }

        val baseDispatcher = StandardTestDispatcher(testScheduler)
        val ioPausedDispatcher = PausedDispatcher(baseDispatcher)
        val callerPausedDispatcher = PausedDispatcher(baseDispatcher)

        val cache = openCache(trackedFs, ioPausedDispatcher)
        val editor = assertNotNull(cache.edit(key))

        ioPausedDispatcher.paused = true
        val sinkDeferred = async(callerPausedDispatcher) { editor.newSink(0) }
        try {
            runCurrent()

            // Let newSink(0) open the dirty sink on ioPausedDispatcher, then hold the return
            // dispatch onto callerPausedDispatcher and cancel the caller before it resumes.
            callerPausedDispatcher.paused = true
            ioPausedDispatcher.resumeAll()
            runCurrent()

            assertEquals(1, openedSinks.value)
            assertEquals(0, closedSinks.value)
            assertTrue(delegate.exists(dirtyPath))

            sinkDeferred.cancel()
        } finally {
            sinkDeferred.cancel()
            ioPausedDispatcher.resumeAll()
            callerPausedDispatcher.resumeAll()
        }
        advanceUntilIdle()

        assertTrue(sinkDeferred.isCancelled)
        assertEquals(1, closedSinks.value)

        // Because the opened BufferedSink was closed, abort() deletes the dirty file cleanly
        // even on FakeFileSystem (allowDeletingOpenFiles = false).
        editor.abort()
        assertFalse(delegate.exists(dirtyPath))
        cache.close()
        delegate.checkNoOpenFiles()
    }

    @Test
    fun editorNewSourceCancellationDuringReturnDispatchClosesSource() = runTest {
        val delegate = FakeFileSystem()
        val key = "source_cancel_key"
        val cleanPath = cacheDir / "$key.0"
        val openedSources = AtomicInt(0)
        val closedSources = AtomicInt(0)
        val trackedFs =
            object : ForwardingFileSystem(delegate) {
                override fun source(file: Path): Source {
                    val target = super.source(file)
                    if (file != cleanPath) {
                        return target
                    }
                    openedSources.incrementAndGet()
                    return object : Source by target {
                        override fun close() {
                            closedSources.incrementAndGet()
                            target.close()
                        }
                    }
                }
            }

        val baseDispatcher = StandardTestDispatcher(testScheduler)
        val ioPausedDispatcher = PausedDispatcher(baseDispatcher)
        val callerPausedDispatcher = PausedDispatcher(baseDispatcher)

        val cache = openCache(trackedFs, ioPausedDispatcher)
        val initialEditor = assertNotNull(cache.edit(key))
        initialEditor.newSink(0).use { it.writeUtf8("persisted-bytes") }
        initialEditor.commit()

        val editForRead = assertNotNull(cache.edit(key))
        ioPausedDispatcher.paused = true
        val sourceDeferred = async(callerPausedDispatcher) { editForRead.newSource(0) }
        try {
            runCurrent()

            // Let newSource(0) open the clean source on ioPausedDispatcher, then hold the return
            // dispatch onto callerPausedDispatcher and cancel before it resumes.
            callerPausedDispatcher.paused = true
            ioPausedDispatcher.resumeAll()
            runCurrent()

            assertEquals(1, openedSources.value)
            assertEquals(0, closedSources.value)

            sourceDeferred.cancel()
        } finally {
            sourceDeferred.cancel()
            ioPausedDispatcher.resumeAll()
            callerPausedDispatcher.resumeAll()
        }
        advanceUntilIdle()

        assertTrue(sourceDeferred.isCancelled)
        assertEquals(1, closedSources.value)

        editForRead.abort()
        cache.close()
        delegate.checkNoOpenFiles()
    }

    @Test
    fun wrapperPutCancellationDuringNewSinkReturnDispatchClosesSinkAndCleansDirtyFile() = runTest {
        val delegate = FakeFileSystem()
        val baseDispatcher = StandardTestDispatcher(testScheduler)
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val callerPausedDispatcher = PausedDispatcher(baseDispatcher)
        val safeKeyGenerator = CoreSafeKeyGenerator()
        val targetKey = CoreObjectKey("wrapper-newsink-return-cancel")
        val targetSafeKey = safeKeyGenerator.getSafeKey(targetKey)
        val dirtyPath = cacheDir / "$targetSafeKey.0.tmp"

        val openedSinks = AtomicInt(0)
        val closedSinks = AtomicInt(0)
        val trackedFs =
            object : ForwardingFileSystem(delegate) {
                override fun sink(file: Path, mustCreate: Boolean): Sink {
                    val target = super.sink(file, mustCreate)
                    if (file != dirtyPath) {
                        return target
                    }
                    openedSinks.incrementAndGet()
                    // Hold the return dispatch from withCacheLock onto callerPausedDispatcher
                    // as soon as Editor.newSink(0) opens the dirty sink.
                    callerPausedDispatcher.paused = true
                    return object : Sink by target {
                        override fun close() {
                            closedSinks.incrementAndGet()
                            target.close()
                        }
                    }
                }
            }

        val wrapper =
            CoreDiskLruCacheWrapper(
                fileSystem = trackedFs,
                directory = cacheDir,
                maxSize = 1024L * 1024L,
                dispatcher = ioDispatcher,
                safeKeyGenerator = safeKeyGenerator,
            )

        // Warm up the cache so put() on targetKey reaches Editor.newSink(0) cleanly.
        wrapper.get(CoreObjectKey("warmup"))

        val putJob =
            launch(callerPausedDispatcher) {
                wrapper.put(targetKey) { sink ->
                    sink.writeUtf8("never-written")
                    true
                }
            }
        try {
            runCurrent()

            assertEquals(1, openedSinks.value)
            assertEquals(0, closedSinks.value)
            assertTrue(delegate.exists(dirtyPath))

            putJob.cancel()
        } finally {
            putJob.cancel()
            callerPausedDispatcher.resumeAll()
        }
        advanceUntilIdle()

        assertTrue(putJob.isCancelled)
        assertEquals(1, closedSinks.value)
        assertFalse(delegate.exists(dirtyPath))

        wrapper.close()
        delegate.checkNoOpenFiles()
    }

    @Test
    fun editorNewSinkAttachesCloseExceptionAsSuppressedOnCancellation() = runTest {
        val delegate = FakeFileSystem()
        val sinkDirtyPath = cacheDir / "sink_close_fail.0.tmp"
        val flakyFs =
            object : ForwardingFileSystem(delegate) {
                override fun sink(file: Path, mustCreate: Boolean): Sink {
                    val target = super.sink(file, mustCreate)
                    if (file != sinkDirtyPath) {
                        return target
                    }
                    return object : Sink by target {
                        override fun close() {
                            target.close()
                            throw IOException("simulated sink close failure")
                        }
                    }
                }
            }

        val baseDispatcher = StandardTestDispatcher(testScheduler)
        val ioPausedDispatcher = PausedDispatcher(baseDispatcher)
        val callerPausedDispatcher = PausedDispatcher(baseDispatcher)
        val cache = openCache(flakyFs, ioPausedDispatcher)

        val sinkEditor = assertNotNull(cache.edit("sink_close_fail"))
        val failure =
            runAndCancelDuringReturnDispatch(
                ioPausedDispatcher = ioPausedDispatcher,
                callerPausedDispatcher = callerPausedDispatcher,
                runCurrent = { runCurrent() },
                advanceUntilIdle = { advanceUntilIdle() },
            ) {
                sinkEditor.newSink(0)
            }
        assertTrue(
            failure.suppressedExceptions.any {
                it is IOException && it.message == "simulated sink close failure"
            }
        )
        sinkEditor.abort()
        cache.close()
        delegate.checkNoOpenFiles()
    }

    @Test
    fun editorNewSourceAttachesCloseExceptionAsSuppressedOnCancellation() = runTest {
        val delegate = FakeFileSystem()
        val sourceCleanPath = cacheDir / "source_close_fail.0"
        val flakyFs =
            object : ForwardingFileSystem(delegate) {
                override fun source(file: Path): Source {
                    val target = super.source(file)
                    if (file != sourceCleanPath) {
                        return target
                    }
                    return object : Source by target {
                        override fun close() {
                            target.close()
                            throw IOException("simulated source close failure")
                        }
                    }
                }
            }

        val baseDispatcher = StandardTestDispatcher(testScheduler)
        val ioPausedDispatcher = PausedDispatcher(baseDispatcher)
        val callerPausedDispatcher = PausedDispatcher(baseDispatcher)
        val cache = openCache(flakyFs, ioPausedDispatcher)

        val prepEditor = assertNotNull(cache.edit("source_close_fail"))
        prepEditor.newSink(0).use { it.writeUtf8("seed") }
        prepEditor.commit()

        val sourceEditor = assertNotNull(cache.edit("source_close_fail"))
        val failure =
            runAndCancelDuringReturnDispatch(
                ioPausedDispatcher = ioPausedDispatcher,
                callerPausedDispatcher = callerPausedDispatcher,
                runCurrent = { runCurrent() },
                advanceUntilIdle = { advanceUntilIdle() },
            ) {
                sourceEditor.newSource(0)
            }
        assertTrue(
            failure.suppressedExceptions.any {
                it is IOException && it.message == "simulated source close failure"
            }
        )
        sourceEditor.abort()
        cache.close()
        delegate.checkNoOpenFiles()
    }

    private suspend fun CoroutineScope.runAndCancelDuringReturnDispatch(
        ioPausedDispatcher: PausedDispatcher,
        callerPausedDispatcher: PausedDispatcher,
        runCurrent: () -> Unit,
        advanceUntilIdle: () -> Unit,
        operation: suspend () -> Any?,
    ): CancellationException {
        var caught: CancellationException? = null
        ioPausedDispatcher.paused = true
        val job =
            launch(callerPausedDispatcher) {
                try {
                    operation()
                } catch (e: CancellationException) {
                    caught = e
                    throw e
                }
            }
        try {
            runCurrent()
            callerPausedDispatcher.paused = true
            ioPausedDispatcher.resumeAll()
            runCurrent()
            job.cancel()
        } finally {
            job.cancel()
            ioPausedDispatcher.resumeAll()
            callerPausedDispatcher.resumeAll()
        }
        advanceUntilIdle()
        assertTrue(job.isCancelled)
        return assertIs(caught)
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
