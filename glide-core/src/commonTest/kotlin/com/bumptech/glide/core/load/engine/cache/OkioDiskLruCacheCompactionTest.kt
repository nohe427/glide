@file:OptIn(ExperimentalCoroutinesApi::class)

package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import okio.fakefilesystem.FakeFileSystem
import okio.use

class OkioDiskLruCacheCompactionTest {
    private val cacheDir = "/compaction-cache".toPath()
    private val journalPath = cacheDir / OkioDiskLruCache.JOURNAL_FILE
    private val journalTmpPath = cacheDir / OkioDiskLruCache.JOURNAL_FILE_TEMP

    @Test
    fun compactionTempWriteFailureKeepsJournalWriterIntactAndCacheHealthy() = runTest {
        val delegate = FakeFileSystem()
        var failTmpWrite = false
        val flakyFs =
            object : ForwardingFileSystem(delegate) {
                override fun sink(file: Path, mustCreate: Boolean): Sink {
                    if (failTmpWrite && file == journalTmpPath) {
                        throw IOException("simulated ENOSPC writing journal.tmp for #295")
                    }
                    return super.sink(file, mustCreate)
                }
            }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val wrapper =
            CoreDiskLruCacheWrapper(
                fileSystem = flakyFs,
                directory = cacheDir,
                maxSize = CACHE_MAX_BYTES,
                dispatcher = dispatcher,
            )

        val key1 = CoreObjectKey("compaction-tmp-key-1")
        val key2 = CoreObjectKey("compaction-tmp-key-2")
        wrapper.put(key1) { sink ->
            sink.writeUtf8("value-1")
            true
        }

        // Reach redundantOpCount == 1999 so the next get() triggers rebuildJournalLocked().
        repeat(PRE_COMPACT_GETS) { assertNotNull(wrapper.get(key1)).close() }

        failTmpWrite = true
        assertNull(wrapper.get(key1))
        assertFalse(delegate.exists(journalTmpPath))

        // Recover once disk space returns: no IllegalStateException("cache is closed") and existing
        // entries + subsequent writes remain healthy.
        failTmpWrite = false
        assertNotNull(wrapper.get(key1)).use { assertEquals("value-1", it.openSource().readUtf8()) }
        wrapper.put(key2) { sink ->
            sink.writeUtf8("value-2")
            true
        }
        assertNotNull(wrapper.get(key2)).use { assertEquals("value-2", it.openSource().readUtf8()) }
        wrapper.close()

        // Also verify direct OkioDiskLruCache keeps isClosed == false when journal.tmp write fails.
        val directDir = "/direct-compaction-tmp".toPath()
        val directCache =
            OkioDiskLruCache.open(
                fileSystem =
                    object : ForwardingFileSystem(delegate) {
                        override fun sink(file: Path, mustCreate: Boolean): Sink {
                            if (
                                failTmpWrite &&
                                    file == directDir / OkioDiskLruCache.JOURNAL_FILE_TEMP
                            ) {
                                throw IOException("simulated ENOSPC on direct cache")
                            }
                            return super.sink(file, mustCreate)
                        }
                    },
                directory = directDir,
                maxSize = CACHE_MAX_BYTES,
                dispatcher = dispatcher,
            )
        val editor = assertNotNull(directCache.edit("k1"))
        editor.newSink(0).use { it.writeUtf8("v1") }
        editor.commit()

        repeat(PRE_COMPACT_GETS) { assertNotNull(directCache.get("k1")).close() }
        failTmpWrite = true
        assertFailsWith<IOException> { directCache.get("k1") }
        assertFalse(directCache.isClosed)
        failTmpWrite = false
        assertNotNull(directCache.get("k1")).use { assertEquals("v1", it.openSource().readUtf8()) }
        directCache.close()
        delegate.checkNoOpenFiles()
    }

    @Test
    fun compactionSwapFailureMarksCacheClosedSoWrapperReopensCleanly() = runTest {
        val delegate = FakeFileSystem()
        var failSwapMove = false
        val flakyFs =
            object : ForwardingFileSystem(delegate) {
                override fun atomicMove(source: Path, target: Path) {
                    if (failSwapMove && source == journalTmpPath && target == journalPath) {
                        throw IOException("simulated rename failure during compaction for #295")
                    }
                    super.atomicMove(source, target)
                }
            }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val wrapper =
            CoreDiskLruCacheWrapper(
                fileSystem = flakyFs,
                directory = cacheDir,
                maxSize = CACHE_MAX_BYTES,
                dispatcher = dispatcher,
            )

        val key1 = CoreObjectKey("compaction-swap-key-1")
        val key2 = CoreObjectKey("compaction-swap-key-2")
        wrapper.put(key1) { sink ->
            sink.writeUtf8("persisted-before-swap-failure")
            true
        }

        repeat(PRE_COMPACT_GETS) { assertNotNull(wrapper.get(key1)).close() }

        failSwapMove = true
        // Compaction fails after journalWriter was closed -> OkioDiskLruCache marks closed = true
        // rather than poisoning the wrapper with journalWriter == null and isClosed == false.
        assertNull(wrapper.get(key1))

        // Subsequent operations reopen a fresh cache from journal.bkp without
        // IllegalStateException.
        failSwapMove = false
        assertNotNull(wrapper.get(key1)).use {
            assertEquals("persisted-before-swap-failure", it.openSource().readUtf8())
        }
        wrapper.put(key2) { sink ->
            sink.writeUtf8("after-reopen")
            true
        }
        assertNotNull(wrapper.get(key2)).use {
            assertEquals("after-reopen", it.openSource().readUtf8())
        }
        wrapper.close()
        delegate.checkNoOpenFiles()
    }

    private companion object {
        private const val CACHE_MAX_BYTES = 1024L * 1024L
        private const val PRE_COMPACT_GETS = 1998
    }
}
