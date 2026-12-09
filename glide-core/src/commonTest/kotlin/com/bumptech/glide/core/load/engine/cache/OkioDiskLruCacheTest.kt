package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import okio.buffer
import okio.fakefilesystem.FakeFileSystem
import okio.use

@Suppress("TooManyFunctions")
class OkioDiskLruCacheTest {
    private val appVersion = 100
    private val cacheDir = "/cache".toPath()
    private val journalPath = cacheDir / OkioDiskLruCache.JOURNAL_FILE
    private val journalTmpPath = cacheDir / OkioDiskLruCache.JOURNAL_FILE_TEMP
    private val journalBkpPath = cacheDir / OkioDiskLruCache.JOURNAL_FILE_BACKUP

    private suspend fun openCache(
        fs: FileSystem,
        maxSize: Long = Int.MAX_VALUE.toLong(),
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        valueCount: Int = 1,
    ): OkioDiskLruCache =
        OkioDiskLruCache.open(
            fileSystem = fs,
            directory = cacheDir,
            maxSize = maxSize,
            dispatcher = dispatcher,
            appVersion = appVersion,
            valueCount = valueCount,
        )

    private suspend fun OkioDiskLruCache.set(key: String, value: String) {
        val editor = assertNotNull(edit(key))
        editor.newSink(0).use { it.writeUtf8(value) }
        editor.commit()
    }

    private suspend fun OkioDiskLruCache.readString(key: String): String? {
        val snapshot = get(key) ?: return null
        return snapshot.use { snap -> snap.openSource().use { it.readUtf8() } }
    }

    private fun readJournalLines(fs: FileSystem): List<String> =
        fs.source(journalPath).buffer().use { source ->
            buildList {
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    add(line)
                }
            }
        }

    private fun assertJournalEquals(fs: FileSystem, vararg expectedBodyLines: String) {
        val expected =
            listOf(
                OkioDiskLruCache.MAGIC,
                OkioDiskLruCache.VERSION_1,
                appVersion.toString(),
                "1",
                "",
            ) + expectedBodyLines.toList()
        assertEquals(expected, readJournalLines(fs))
    }

    private fun writeJournal(
        fs: FileSystem,
        magic: String = OkioDiskLruCache.MAGIC,
        version: String = OkioDiskLruCache.VERSION_1,
        appVer: String = appVersion.toString(),
        valueCount: String = "1",
        blank: String = "",
        bodyLines: List<String> = emptyList(),
    ) {
        fs.createDirectories(cacheDir)
        val header = listOf(magic, version, appVer, valueCount, blank)
        fs.sink(journalPath).buffer().use { sink ->
            for (line in header + bodyLines) {
                sink.writeUtf8(line).writeByte('\n'.code)
            }
        }
    }

    private fun writeFile(fs: FileSystem, path: Path, content: String) {
        fs.createDirectories(path.parent!!)
        fs.sink(path).buffer().use { it.writeUtf8(content) }
    }

    @Test
    fun emptyCacheWritesExactV1JournalHeader() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = openCache(fs, dispatcher = dispatcher)
        cache.close()

        assertJournalEquals(fs)
    }

    @Test
    fun writeReadAndReloadAcrossOpenAndClose() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        var cache = openCache(fs, dispatcher = dispatcher)

        val headerLength = fs.metadata(journalPath).size ?: 0L
        val editor = assertNotNull(cache.edit("k1"))
        // DIRTY record must be flushed to the journal immediately.
        assertEquals(headerLength + "DIRTY k1\n".length, fs.metadata(journalPath).size)
        assertNull(editor.newSource(0))
        editor.newSink(0).use { it.writeUtf8("ABC") }
        editor.commit()

        val snap = assertNotNull(cache.get("k1"))
        snap.use {
            assertEquals(cacheDir / "k1.0", it.filePath)
            assertEquals(3L, it.getLength())
            assertEquals("ABC", it.openSource().readUtf8())
        }
        cache.close()
        assertJournalEquals(fs, "DIRTY k1", "CLEAN k1 3", "READ k1")

        cache = openCache(fs, dispatcher = dispatcher)
        assertEquals(3L, cache.size())
        assertEquals("ABC", cache.readString("k1"))
        cache.close()
    }

    @Test
    fun abortAndUnterminatedEditRecordRemoveAndCleanDirtyFile() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = openCache(fs, dispatcher = dispatcher)

        val editor = assertNotNull(cache.edit("k1"))
        editor.newSink(0).use { it.writeUtf8("AB") }
        assertTrue(fs.exists(cacheDir / "k1.0.tmp"))
        editor.abort()

        assertFalse(fs.exists(cacheDir / "k1.0.tmp"))
        assertFalse(fs.exists(cacheDir / "k1.0"))
        assertNull(cache.get("k1"))

        assertNotNull(cache.edit("k2"))
        cache.close()

        assertJournalEquals(fs, "DIRTY k1", "REMOVE k1", "DIRTY k2", "REMOVE k2")
    }

    @Test
    fun concurrentEditReturnsNullAndCompletedEditorIsInoperable() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = openCache(fs, dispatcher = dispatcher)

        val first = assertNotNull(cache.edit("k1"))
        assertNull(cache.edit("k1"))
        assertNull(cache.get("k1"))
        first.newSink(0).use { it.writeUtf8("hello") }
        first.commit()

        assertFailsWith<IllegalStateException> { first.newSink(0) }
        assertFailsWith<IllegalStateException> { first.newSource(0) }
        assertFailsWith<IllegalStateException> { first.commit() }
        assertFailsWith<IllegalStateException> { first.abort() }
        cache.close()
    }

    @Test
    fun snapshotEditRespectsSequenceNumber() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = openCache(fs, dispatcher = dispatcher)

        cache.set("a", "v1")
        val snap = assertNotNull(cache.get("a"))

        // Aborted edit keeps sequence number valid.
        val aborted = assertNotNull(snap.edit())
        assertEquals("v1", aborted.newSource(0)?.use { it.readUtf8() })
        aborted.newSink(0).use { it.writeUtf8("v2") }
        aborted.abort()

        val committed = assertNotNull(snap.edit())
        committed.newSink(0).use { it.writeUtf8("v3") }
        committed.commit()

        // Snapshot is now stale.
        assertNull(snap.edit())
        assertEquals("v3", cache.readString("a"))
        snap.close()
        cache.close()
    }

    @Test
    fun backupJournalRecoveryWhenPrimaryMissingAndPreferredWhenPresent() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        var cache = openCache(fs, dispatcher = dispatcher)
        cache.set("k1", "ABC")
        cache.close()

        // Case 1: Only journal.bkp exists -> promoted to journal.
        fs.atomicMove(journalPath, journalBkpPath)
        assertFalse(fs.exists(journalPath))

        cache = openCache(fs, dispatcher = dispatcher)
        assertEquals("ABC", cache.readString("k1"))
        assertFalse(fs.exists(journalBkpPath))
        assertTrue(fs.exists(journalPath))

        // Case 2: Both journal and journal.bkp exist -> primary preferred, .bkp deleted.
        cache.close()
        fs.copy(journalPath, journalBkpPath)
        cache = openCache(fs, dispatcher = dispatcher)
        // Re-create backup copy before writing k2 so both files exist on reopen.
        cache.set("k2", "Z")
        cache.close()
        val bkpContent =
            listOf(
                    OkioDiskLruCache.MAGIC,
                    OkioDiskLruCache.VERSION_1,
                    appVersion.toString(),
                    "1",
                    "",
                    "CLEAN k1 3",
                )
                .joinToString(separator = "\n", postfix = "\n")
        fs.sink(journalBkpPath).buffer().use { sink -> sink.writeUtf8(bkpContent) }
        assertTrue(fs.exists(journalBkpPath))

        cache = openCache(fs, dispatcher = dispatcher)
        assertEquals("ABC", cache.readString("k1"))
        assertEquals("Z", cache.readString("k2"))
        assertFalse(fs.exists(journalBkpPath))
        cache.close()
    }

    @Test
    fun orphanDirtyAndTmpFilesCleanedOnOpen() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        writeFile(fs, cacheDir / "k1.0", "A")
        writeFile(fs, cacheDir / "k1.0.tmp", "B")
        writeFile(fs, cacheDir / "k2.0", "OK")
        writeFile(fs, journalTmpPath, "leftover tmp")
        writeJournal(fs, bodyLines = listOf("CLEAN k1 1", "DIRTY k1", "CLEAN k2 2"))

        val cache = openCache(fs, dispatcher = dispatcher)
        assertFalse(fs.exists(journalTmpPath))
        assertFalse(fs.exists(cacheDir / "k1.0"))
        assertFalse(fs.exists(cacheDir / "k1.0.tmp"))
        assertNull(cache.get("k1"))
        assertEquals("OK", cache.readString("k2"))
        assertEquals(2L, cache.size())
        cache.close()
    }

    @Test
    fun corruptJournalClearsDirectoryAndRebuilds() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val corruptCases =
            listOf(
                { writeJournal(fs, magic = "bad.magic") },
                { writeJournal(fs, version = "2") },
                { writeJournal(fs, appVer = "999") },
                { writeJournal(fs, valueCount = "2") },
                { writeJournal(fs, blank = "not-blank") },
                { writeJournal(fs, bodyLines = listOf("CLEAN k1 1", "BOGUS")) },
                { writeJournal(fs, bodyLines = listOf("CLEAN k1 notanumber")) },
                { writeJournal(fs, bodyLines = listOf("CLEAN k1 1 2")) },
            )

        for (setupCorrupt in corruptCases) {
            writeFile(fs, cacheDir / "g1.0", "garbage")
            writeFile(fs, cacheDir / "subdir" / "nested", "nested")
            setupCorrupt()

            val cache = openCache(fs, dispatcher = dispatcher)
            assertFalse(fs.exists(cacheDir / "g1.0"))
            assertFalse(fs.exists(cacheDir / "subdir"))
            assertEquals(0L, cache.size())
            cache.set("fresh", "ok")
            assertEquals("ok", cache.readString("fresh"))
            cache.close()
        }
    }

    @Test
    fun truncatedFinalLineDiscardedAndJournalRemainsUsable() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        writeFile(fs, cacheDir / "k1.0", "A")
        fs.createDirectories(cacheDir)
        val truncatedJournal =
            listOf(
                    OkioDiskLruCache.MAGIC,
                    OkioDiskLruCache.VERSION_1,
                    appVersion.toString(),
                    "1",
                    "",
                    "CLEAN k1 1",
                )
                .joinToString(separator = "\n")
        fs.sink(journalPath).buffer().use { sink ->
            // No trailing newline on CLEAN line -> truncated line must be discarded.
            sink.writeUtf8(truncatedJournal)
        }

        var cache = openCache(fs, dispatcher = dispatcher)
        assertNull(cache.get("k1"))
        cache.set("k1", "C")
        cache.close()

        cache = openCache(fs, dispatcher = dispatcher)
        assertEquals("C", cache.readString("k1"))
        cache.close()
    }

    @Test
    fun lruEvictionHonorsAccessOrderWithinAndAcrossSessions() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        var cache = openCache(fs, maxSize = 10L, dispatcher = dispatcher)

        cache.set("a", "aa")
        cache.set("b", "bb")
        cache.set("c", "cc")
        cache.set("d", "dd")
        cache.set("e", "ee")
        // Touch 'b' so it becomes MRU.
        assertEquals("bb", cache.readString("b"))

        // Adding 'f' (2) evicts 'a'; adding 'g' (2) evicts 'c'.
        cache.set("f", "ff")
        cache.set("g", "gg")

        assertEquals(10L, cache.size())
        assertNull(cache.get("a"))
        assertNull(cache.get("c"))
        assertEquals("bb", cache.readString("b"))
        assertEquals("dd", cache.readString("d"))
        assertEquals("ee", cache.readString("e"))
        assertEquals("ff", cache.readString("f"))
        assertEquals("gg", cache.readString("g"))

        // Shrink maxSize via setMaxSize.
        cache.setMaxSize(6L)
        assertEquals(6L, cache.size())
        assertNull(cache.get("b"))
        assertNull(cache.get("d"))
        assertEquals("ee", cache.readString("e"))
        cache.close()

        // Reopen with same maxSize and verify persisted LRU order.
        cache = openCache(fs, maxSize = 6L, dispatcher = dispatcher)
        cache.set("h", "hh") // evicts 'f' (since 'e' was touched above)
        assertNull(cache.get("f"))
        assertEquals("ee", cache.readString("e"))
        assertEquals("gg", cache.readString("g"))
        assertEquals("hh", cache.readString("h"))
        cache.close()
    }

    @Test
    fun entryLargerThanMaxSizeIsEvictedAfterCommit() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = openCache(fs, maxSize = 5L, dispatcher = dispatcher)

        cache.set("big", "123456")
        assertNull(cache.get("big"))
        assertEquals(0L, cache.size())
        assertFalse(fs.exists(cacheDir / "big.0"))
        cache.close()
    }

    @Test
    fun journalCompactsAtThreshold() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = openCache(fs, dispatcher = dispatcher)

        cache.set("a", "a")
        cache.set("b", "b")

        var compacted = false
        var lastLength = 0L
        for (i in 0 until 1500) {
            cache.flush()
            val len = fs.metadata(journalPath).size ?: 0L
            if (len < lastLength) {
                compacted = true
                break
            }
            lastLength = len
            assertEquals("a", cache.readString("a"))
            assertEquals("b", cache.readString("b"))
        }
        assertTrue(compacted, "Expected journal to compact once redundantOpCount >= 2000")
        assertEquals("a", cache.readString("a"))
        assertEquals("b", cache.readString("b"))
        cache.close()
    }

    @Test
    fun invalidKeysAndInvalidSizesRejected() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        assertFailsWith<IllegalArgumentException> {
            openCache(fs, maxSize = 0L, dispatcher = dispatcher)
        }
        assertFailsWith<IllegalArgumentException> {
            openCache(fs, maxSize = -1L, dispatcher = dispatcher)
        }

        val cache = openCache(fs, dispatcher = dispatcher)
        for (badKey in listOf("", "UPPER", "has space", "a/b", "k".repeat(121))) {
            assertFailsWith<IllegalArgumentException> { cache.get(badKey) }
            assertFailsWith<IllegalArgumentException> { cache.edit(badKey) }
            assertFailsWith<IllegalArgumentException> { cache.remove(badKey) }
        }
        cache.close()
    }

    @Test
    fun externalFileDeleteReturnsNullAndRemoveSucceeds() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = openCache(fs, dispatcher = dispatcher)

        cache.set("a", "hello")
        fs.delete(cacheDir / "a.0")
        assertNull(cache.get("a"))
        assertTrue(cache.remove("a"))
        assertFalse(cache.remove("a"))
        cache.close()
    }

    @Test
    fun multiValueCountEntrySupport() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        var cache = openCache(fs, dispatcher = dispatcher, valueCount = 2)

        val editor = assertNotNull(cache.edit("pair"))
        editor.newSink(0).use { it.writeUtf8("meta") }
        editor.newSink(1).use { it.writeUtf8("payload") }
        editor.commit()
        cache.close()

        cache = openCache(fs, dispatcher = dispatcher, valueCount = 2)
        val snap = assertNotNull(cache.get("pair"))
        snap.use {
            assertEquals("meta", it.openSource(0).readUtf8())
            assertEquals("payload", it.openSource(1).readUtf8())
            assertEquals(4L, it.getLength(0))
            assertEquals(7L, it.getLength(1))
            assertEquals(cacheDir / "pair.0", it.filePath(0))
            assertEquals(cacheDir / "pair.1", it.filePath(1))
        }
        cache.close()
    }

    @Test
    fun wrapperRoundTripShortCircuitDeleteAndNoOp() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val wrapper =
            CoreDiskLruCacheWrapper(
                fileSystem = fs,
                directory = cacheDir,
                maxSize = 1024L * 1024L,
                dispatcher = dispatcher,
            )

        val key = CoreObjectKey("https://example.com/image.png")
        assertNull(wrapper.get(key))

        // Writer returning false aborts without publishing.
        wrapper.put(key) { sink ->
            sink.writeUtf8("discarded")
            false
        }
        assertNull(wrapper.get(key))

        // Concurrent puts for the same key serialize and short-circuit the second writer.
        val firstEntered = CompletableDeferred<Unit>()
        val allowFirstFinish = CompletableDeferred<Unit>()
        var secondWriterCalled = false

        val firstJob = async {
            wrapper.put(key) { sink ->
                firstEntered.complete(Unit)
                allowFirstFinish.await()
                sink.writeUtf8("image-bytes")
                true
            }
        }
        firstEntered.await()

        val secondJob = async {
            wrapper.put(key) { sink ->
                secondWriterCalled = true
                sink.writeUtf8("should-not-run")
                true
            }
        }
        allowFirstFinish.complete(Unit)
        firstJob.await()
        secondJob.await()

        assertFalse(secondWriterCalled, "Second writer should short-circuit once key is written")

        val snap = assertNotNull(wrapper.get(key))
        snap.use {
            assertNotNull(it.filePath)
            assertEquals("image-bytes", it.openSource().readUtf8())
        }

        wrapper.delete(key)
        assertNull(wrapper.get(key))

        // NoOpDiskCache always misses and ignores writes.
        val noOp = NoOpDiskCache()
        noOp.put(key) {
            it.writeUtf8("ignored")
            true
        }
        assertNull(noOp.get(key))
        noOp.delete(key)
        noOp.clear()
    }

    @Test
    fun wrapperClearResetsCacheHandleEvenWhenDeleteThrows() = runTest {
        val delegate = FakeFileSystem()
        var failDelete = false
        val flakyFs =
            object : ForwardingFileSystem(delegate) {
                override fun delete(path: Path, mustExist: Boolean) {
                    if (failDelete) {
                        throw IOException("simulated delete failure for #2465")
                    }
                    super.delete(path, mustExist)
                }
            }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val wrapper =
            CoreDiskLruCacheWrapper(
                fileSystem = flakyFs,
                directory = cacheDir,
                maxSize = 1024L * 1024L,
                dispatcher = dispatcher,
            )

        val key1 = CoreObjectKey("before-clear")
        val key2 = CoreObjectKey("after-clear")
        wrapper.put(key1) { sink ->
            sink.writeUtf8("v1")
            true
        }
        assertNotNull(wrapper.get(key1)).close()

        // Simulate #2465: delete() closes the internal OkioDiskLruCache then throws IOException.
        failDelete = true
        wrapper.clear()
        failDelete = false

        // Subsequent operations must reopen a fresh cache cleanly instead of throwing
        // IllegalStateException("cache is closed").
        wrapper.put(key2) { sink ->
            sink.writeUtf8("v2")
            true
        }
        val snap = assertNotNull(wrapper.get(key2))
        snap.use { assertEquals("v2", it.openSource().readUtf8()) }
    }

    @Test
    fun wrapperPutCancellationAbortsEditAndDoesNotWedgeKey() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val safeKeyGenerator = CoreSafeKeyGenerator()
        val wrapper =
            CoreDiskLruCacheWrapper(
                fileSystem = fs,
                directory = cacheDir,
                maxSize = 1024L * 1024L,
                dispatcher = dispatcher,
                safeKeyGenerator = safeKeyGenerator,
            )

        val key = CoreObjectKey("https://example.com/cancellable.jpg")
        val safeKey = safeKeyGenerator.getSafeKey(key)
        val writerEntered = CompletableDeferred<Unit>()
        val neverComplete = CompletableDeferred<Unit>()

        val cancelledPut = launch {
            wrapper.put(key) { sink ->
                sink.writeUtf8("partial-data")
                sink.flush()
                writerEntered.complete(Unit)
                neverComplete.await()
                true
            }
        }

        writerEntered.await()
        assertTrue(fs.exists(cacheDir / "$safeKey.0.tmp"))

        cancelledPut.cancel()
        cancelledPut.join()

        // Dirty file and unpublished entry must be completely cleaned up on cancellation.
        assertFalse(fs.exists(cacheDir / "$safeKey.0.tmp"))
        assertFalse(fs.exists(cacheDir / "$safeKey.0"))
        assertNull(wrapper.get(key))

        // Subsequent put for the exact same key must succeed cleanly without wedging.
        wrapper.put(key) { sink ->
            sink.writeUtf8("complete-data")
            true
        }
        val snap = assertNotNull(wrapper.get(key))
        snap.use { assertEquals("complete-data", it.openSource().readUtf8()) }
    }

    @Test
    fun abortUnlessCommittedIsSafeAfterConcurrentCloseOrClear() = runTest {
        val fs = FakeFileSystem()
        val dispatcher = StandardTestDispatcher(testScheduler)

        // Direct OkioDiskLruCache.close() racing with an active Editor.
        val cache = openCache(fs, dispatcher = dispatcher)
        val editor = assertNotNull(cache.edit("k1"))
        editor.newSink(0).use { it.writeUtf8("partial") }
        cache.close()
        // Must not throw IllegalStateException even though close() already aborted the editor.
        editor.abortUnlessCommitted()

        // Wrapper clear() running while a put() is suspended inside writer (and returns false).
        val wrapper =
            CoreDiskLruCacheWrapper(
                fileSystem = fs,
                directory = cacheDir / "wrapper",
                maxSize = 1024L * 1024L,
                dispatcher = dispatcher,
            )
        val key = CoreObjectKey("concurrent-clear-key")
        val writerStarted = CompletableDeferred<Unit>()
        val allowWriterReturn = CompletableDeferred<Unit>()

        val putJob = launch {
            wrapper.put(key) { sink ->
                sink.writeUtf8("staged")
                writerStarted.complete(Unit)
                allowWriterReturn.await()
                false
            }
        }
        writerStarted.await()
        wrapper.clear()
        allowWriterReturn.complete(Unit)
        putJob.join()

        // Subsequent write after concurrent clear recovers cleanly.
        wrapper.put(key) { sink ->
            sink.writeUtf8("recovered")
            true
        }
        val snap = assertNotNull(wrapper.get(key))
        snap.use { assertEquals("recovered", it.openSource().readUtf8()) }
    }

    @Test
    fun editJournalDirtyFlushFailureDoesNotWedgeNewOrExistingEntry() = runTest {
        val delegate = FakeFileSystem()
        var failNextJournalFlush = false
        var failNextJournalWrite = false
        var skipJournalWrites = 0
        val flakyFs =
            object : ForwardingFileSystem(delegate) {
                override fun appendingSink(file: Path, mustExist: Boolean): Sink {
                    val target = super.appendingSink(file, mustExist)
                    if (file != journalPath) {
                        return target
                    }
                    return object : Sink by target {
                        override fun write(source: Buffer, byteCount: Long) {
                            if (skipJournalWrites > 0) {
                                skipJournalWrites--
                            } else if (failNextJournalWrite) {
                                failNextJournalWrite = false
                                throw IOException("simulated ENOSPC on journal write for #337")
                            }
                            target.write(source, byteCount)
                        }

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
        var cache = openCache(flakyFs, dispatcher = dispatcher)

        // Case 1: Fresh key failing DIRTY flush must not wedge key or block retry/remove.
        failNextJournalFlush = true
        assertFailsWith<IOException> { cache.edit("fresh") }
        assertFalse(cache.remove("fresh"))
        val freshEditor = assertNotNull(cache.edit("fresh"))
        freshEditor.newSink(0).use { it.writeUtf8("fresh-ok") }
        freshEditor.commit()
        assertEquals("fresh-ok", cache.readString("fresh"))

        // Case 2: Existing committed key failing DIRTY flush can still be edited and removed.
        cache.set("existing", "v1")
        failNextJournalFlush = true
        assertFailsWith<IOException> { cache.edit("existing") }
        val existingEditor = assertNotNull(cache.edit("existing"))
        existingEditor.newSink(0).use { it.writeUtf8("v2") }
        existingEditor.commit()
        assertEquals("v2", cache.readString("existing"))

        // Case 3: Existing committed key with a buffered READ failing DIRTY write before buffer
        // drain must emit the prior READ and clear the failed DIRTY line so close() does not flush
        // a stray DIRTY line that would discard the committed entry on reopen.
        cache.set("preserved", "keep-me")
        assertEquals("keep-me", cache.readString("preserved"))
        skipJournalWrites = 1
        failNextJournalWrite = true
        assertFailsWith<IOException> { cache.edit("preserved") }
        cache.close()

        cache = openCache(flakyFs, dispatcher = dispatcher)
        assertEquals("keep-me", cache.readString("preserved"))
        assertEquals("v2", cache.readString("existing"))
        cache.close()
        delegate.checkNoOpenFiles()
    }
}
