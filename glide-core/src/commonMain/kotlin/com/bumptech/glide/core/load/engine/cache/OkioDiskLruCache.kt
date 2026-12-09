package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.concurrent.AtomicRef
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.util.CoreLogger
import kotlin.concurrent.Volatile
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.BufferedSink
import okio.BufferedSource
import okio.Closeable
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.buffer
import okio.use

/**
 * Multiplatform filesystem-backed LRU disk cache built over Okio's [FileSystem] that preserves full
 * on-disk compatibility with Glide's `libcore.io.DiskLruCache` v1 journal format.
 *
 * The journal header uses the exact 5-line v1 layout (`libcore.io.DiskLruCache`, `1`, [appVersion],
 * [valueCount], blank line) followed by `CLEAN`, `DIRTY`, `REMOVE`, and `READ` records, with
 * `journal.bkp` and `journal.tmp` crash recovery and orphan `DIRTY` file cleanup on open.
 *
 * All filesystem operations execute on [dispatcher] and are serialized via a suspending [Mutex],
 * making this class safe across Android, JVM, Apple, and WasmJs (with an injected [FileSystem]).
 *
 * @param fileSystem The Okio [FileSystem] used for all I/O.
 * @param directory Exclusive cache directory path.
 * @param maxSize Maximum number of bytes of cached entry data retained before LRU eviction.
 * @param dispatcher [CoroutineDispatcher] on which filesystem operations execute.
 * @param appVersion Application cache version written into the journal header.
 * @param valueCount Number of files stored per cache entry (defaults to `1`, matching Glide).
 */
@Suppress("TooManyFunctions", "LargeClass")
public class OkioDiskLruCache(
    private val fileSystem: FileSystem,
    public val directory: Path,
    maxSize: Long,
    private val dispatcher: CoroutineDispatcher,
    public val appVersion: Int = DEFAULT_APP_VERSION,
    public val valueCount: Int = DEFAULT_VALUE_COUNT,
) {
    init {
        require(maxSize > 0L) { "maxSize <= 0" }
        require(valueCount > 0) { "valueCount <= 0" }
    }

    private val journalFile: Path = directory / JOURNAL_FILE
    private val journalFileTmp: Path = directory / JOURNAL_FILE_TEMP
    private val journalFileBackup: Path = directory / JOURNAL_FILE_BACKUP

    private val mutex = Mutex()
    private val entries = HashMap<String, Entry>()
    private val head = Entry(key = "", valueCount = 0)
    private val tail = Entry(key = "", valueCount = 0)

    @Volatile private var maxSizeValue: Long = maxSize
    @Volatile private var closed: Boolean = false
    @Volatile private var closeRequested: Boolean = false
    private var initialized: Boolean = false
    private var currentSize: Long = 0L
    private var journalWriter: BufferedSink? = null
    private var redundantOpCount: Int = 0
    private var nextSequenceNumber: Long = 0L

    init {
        head.next = tail
        tail.prev = head
    }

    /** Returns the current maximum byte capacity of this cache. */
    public val maxSize: Long
        get() = maxSizeValue

    /** Returns `true` if this cache has been closed. */
    public val isClosed: Boolean
        get() = closed

    /** Initializes or recovers the cache journal on disk if not yet initialized. */
    public suspend fun initialize() {
        withCacheLock { ensureInitializedLocked() }
    }

    /**
     * Updates the maximum number of bytes this cache may retain and evicts least-recently-used
     * entries immediately if [currentSize] exceeds the new limit.
     */
    public suspend fun setMaxSize(maxSize: Long) {
        require(maxSize > 0L) { "maxSize <= 0" }
        withCacheLock {
            ensureInitializedLocked()
            maxSizeValue = maxSize
            trimToSizeLocked()
        }
    }

    /** Returns the total number of bytes currently stored in this cache. */
    public suspend fun size(): Long = withCacheLock {
        ensureInitializedLocked()
        currentSize
    }

    /**
     * Returns a [Snapshot] for [key], or `null` if [key] is not present, is not yet readable, or
     * its backing file has been removed externally.
     */
    public suspend fun get(key: String): Snapshot? {
        validateKey(key)
        return withCacheLock {
            ensureInitializedLocked()
            val entry = entries[key]
            if (entry == null || !entry.readable || !allCleanFilesExist(entry)) {
                null
            } else {
                moveToMru(entry)
                redundantOpCount++
                val writer = requireJournalWriter()
                writer.writeJournalLine(READ, key)
                if (journalRebuildRequired()) {
                    rebuildJournalLocked()
                    redundantOpCount = 0
                }
                Snapshot(key, entry.sequenceNumber, entry.lengths.copyOf())
            }
        }
    }

    /**
     * Begins editing the entry for [key], returning an [Editor] or `null` if another edit for [key]
     * is already in progress.
     */
    public suspend fun edit(key: String): Editor? = edit(key, ANY_SEQUENCE_NUMBER)

    internal suspend fun edit(key: String, expectedSequenceNumber: Long): Editor? {
        validateKey(key)
        return withCacheLock {
            ensureInitializedLocked()
            editLocked(key, expectedSequenceNumber)
        }
    }

    private fun editLocked(key: String, expectedSequenceNumber: Long): Editor? {
        val existing = entries[key]
        val isStale =
            expectedSequenceNumber != ANY_SEQUENCE_NUMBER &&
                (existing == null || existing.sequenceNumber != expectedSequenceNumber)
        if (isStale || existing?.currentEditor != null) {
            return null
        }

        val writer = requireJournalWriter()
        if (writer.buffer.size > 0L) {
            writer.emit()
        }
        try {
            writer.buffer.writeUtf8(DIRTY).writeByte(' '.code).writeUtf8(key).writeByte('\n'.code)
            writer.flush()
        } catch (e: IOException) {
            writer.buffer.clear()
            throw e
        }

        val entry =
            if (existing == null) {
                val created = Entry(key, valueCount)
                entries[key] = created
                insertAtMru(created)
                created
            } else {
                moveToMru(existing)
                existing
            }

        val editor = Editor(entry)
        entry.currentEditor = editor
        return editor
    }

    /**
     * Removes the entry for [key] if it exists and is not actively being edited.
     *
     * @return `true` if an entry was removed.
     */
    public suspend fun remove(key: String): Boolean {
        validateKey(key)
        return withCacheLock {
            ensureInitializedLocked()
            removeLocked(key)
        }
    }

    private fun removeLocked(key: String): Boolean {
        val entry = entries[key]
        if (entry == null || entry.currentEditor != null) {
            return false
        }

        for (i in 0 until valueCount) {
            deleteIfExists(cleanFile(key, i))
            currentSize -= entry.lengths[i]
            entry.lengths[i] = 0L
        }

        redundantOpCount++
        val writer = requireJournalWriter()
        writer.writeJournalLine(REMOVE, key)

        removeEntryLocked(entry)

        if (journalRebuildRequired()) {
            rebuildJournalLocked()
            redundantOpCount = 0
        }
        return true
    }

    /** Flushes buffered journal entries to disk and evicts excess entries if needed. */
    public suspend fun flush() {
        withCacheLock {
            ensureInitializedLocked()
            trimToSizeLocked()
            requireJournalWriter().flush()
        }
    }

    /** Closes this cache, aborting any in-progress edits while leaving committed values on disk. */
    public suspend fun close() {
        withCacheLock { closeLocked() }
    }

    /**
     * Closes this cache synchronously when [mutex] is uncontended, or flags [closeRequested] so the
     * active holder closes it immediately before releasing [mutex].
     */
    internal fun closeNowOrSchedule() {
        closeRequested = true
        if (closed) {
            return
        }
        if (mutex.tryLock()) {
            try {
                closeIfRequestedLocked()
            } finally {
                mutex.unlock()
            }
        }
    }

    /**
     * Closes this cache and deletes all files inside [directory], including files not created by
     * this cache.
     */
    public suspend fun delete() {
        withCacheLock {
            var firstFailure: IOException? = null
            try {
                closeLocked()
            } catch (e: IOException) {
                firstFailure = e
            }
            try {
                deleteDirectoryContents()
            } catch (e: IOException) {
                if (firstFailure == null) {
                    firstFailure = e
                }
            }
            if (firstFailure != null) {
                throw firstFailure
            }
        }
    }

    private fun closeLocked() {
        if (closed) {
            return
        }
        try {
            if (initialized && journalWriter != null) {
                val firstFailure = abortActiveEditorsLocked()
                if (!closed && journalWriter != null) {
                    trimToSizeLocked()
                }
                if (firstFailure != null) {
                    throw firstFailure
                }
            }
        } finally {
            closeQuietly(journalWriter)
            journalWriter = null
            closed = true
        }
    }

    private fun closeIfRequestedLocked() {
        if (closeRequested && !closed) {
            try {
                closeLocked()
            } catch (e: IOException) {
                if (CoreLogger.isLoggable(TAG, CoreLogger.WARN)) {
                    CoreLogger.w(TAG, "Unable to close disk cache cleanly", e)
                }
            }
        }
    }

    private suspend inline fun <T> withCacheLock(
        context: CoroutineContext = dispatcher,
        crossinline block: () -> T,
    ): T =
        withContext(context) {
            try {
                mutex.withLock {
                    try {
                        block()
                    } finally {
                        closeIfRequestedLocked()
                    }
                }
            } finally {
                drainCloseRequestAfterUnlock()
            }
        }

    private fun drainCloseRequestAfterUnlock() {
        // Re-check after unlocking in case closeRequested was set between
        // closeIfRequestedLocked() and mutex.unlock().
        if (closeRequested && !closed && mutex.tryLock()) {
            try {
                closeIfRequestedLocked()
            } finally {
                mutex.unlock()
            }
        }
    }

    private fun abortActiveEditorsLocked(): IOException? {
        var firstFailure: IOException? = null
        val activeEntries = entries.values.toList()
        for (entry in activeEntries) {
            val editor = entry.currentEditor ?: continue
            try {
                if (closed || journalWriter == null) {
                    applyEditFilesLocked(entry, success = false)
                    entry.currentEditor = null
                    editor.finished = true
                } else {
                    completeEditLocked(editor, success = false)
                }
            } catch (e: IOException) {
                entry.currentEditor = null
                editor.finished = true
                if (firstFailure == null) {
                    firstFailure = e
                }
            }
        }
        return firstFailure
    }

    private fun ensureInitializedLocked() {
        if (closed) {
            throw IllegalStateException("cache is closed")
        }
        if (initialized) {
            return
        }

        recoverBackupJournal()

        if (fileSystem.exists(journalFile)) {
            try {
                readJournalLocked()
                processJournalLocked()
                initialized = true
                return
            } catch (journalIsCorrupt: IOException) {
                if (CoreLogger.isLoggable(TAG, CoreLogger.WARN)) {
                    CoreLogger.w(
                        TAG,
                        "DiskLruCache $directory is corrupt: ${journalIsCorrupt.message}, removing",
                        journalIsCorrupt,
                    )
                }
                resetCorruptCacheLocked()
            }
        }

        fileSystem.createDirectories(directory)
        rebuildJournalLocked()
        initialized = true
    }

    private fun recoverBackupJournal() {
        if (!fileSystem.exists(journalFileBackup)) {
            return
        }
        if (fileSystem.exists(journalFile)) {
            deleteIfExists(journalFileBackup)
        } else {
            renameTo(journalFileBackup, journalFile, deleteDestination = false)
        }
    }

    private fun resetCorruptCacheLocked() {
        closeQuietly(journalWriter)
        journalWriter = null
        entries.clear()
        head.next = tail
        tail.prev = head
        currentSize = 0L
        redundantOpCount = 0
        nextSequenceNumber = 0L
        deleteDirectoryContents()
    }

    private fun readJournalLocked() {
        val readResult = fileSystem.source(journalFile).buffer().use { readStrictJournalLines(it) }
        val lines = readResult.lines
        validateJournalHeader(lines)

        var lineCount = 0
        for (i in HEADER_LINE_COUNT until lines.size) {
            readJournalLineLocked(lines[i])
            lineCount++
        }
        redundantOpCount = lineCount - entries.size

        if (readResult.hasUnterminatedLine) {
            rebuildJournalLocked()
        } else {
            journalWriter = fileSystem.appendingSink(journalFile).buffer()
        }
    }

    private fun validateJournalHeader(lines: List<String>) {
        if (lines.size < HEADER_LINE_COUNT) {
            throw IOException("unexpected journal header: too few lines (${lines.size})")
        }
        val actualHeader = lines.subList(0, HEADER_LINE_COUNT)
        val expectedHeader =
            listOf(MAGIC, VERSION_1, appVersion.toString(), valueCount.toString(), "")
        if (actualHeader != expectedHeader) {
            throw IOException("unexpected journal header: $actualHeader")
        }
    }

    private fun readJournalLineLocked(line: String) {
        val firstSpace = line.indexOf(' ')
        if (firstSpace == -1) {
            throw IOException("unexpected journal line: $line")
        }

        val keyBegin = firstSpace + 1
        val secondSpace = line.indexOf(' ', keyBegin)
        if (secondSpace == -1) {
            val key = line.substring(keyBegin)
            if (isVerb(line, firstSpace, REMOVE)) {
                entries[key]?.let { removeEntryLocked(it) }
                return
            }
            applySimpleRecordLocked(key, line, firstSpace)
        } else {
            val key = line.substring(keyBegin, secondSpace)
            if (!isVerb(line, firstSpace, CLEAN)) {
                throw IOException("unexpected journal line: $line")
            }
            val entry = getOrCreateJournalEntry(key)
            entry.readable = true
            entry.currentEditor = null
            entry.setLengths(line.substring(secondSpace + 1))
        }
    }

    private fun applySimpleRecordLocked(key: String, line: String, firstSpace: Int) {
        val entry = getOrCreateJournalEntry(key)
        when {
            isVerb(line, firstSpace, DIRTY) -> entry.currentEditor = Editor(entry)
            isVerb(line, firstSpace, READ) -> Unit
            else -> throw IOException("unexpected journal line: $line")
        }
    }

    private fun isVerb(line: String, firstSpace: Int, verb: String): Boolean =
        firstSpace == verb.length && line.startsWith(verb)

    private fun getOrCreateJournalEntry(key: String): Entry {
        val existing = entries[key]
        if (existing != null) {
            moveToMru(existing)
            return existing
        }
        val created = Entry(key, valueCount)
        entries[key] = created
        insertAtMru(created)
        return created
    }

    private fun processJournalLocked() {
        deleteIfExists(journalFileTmp)
        var node = head.next
        while (node != null && node !== tail) {
            val next = node.next
            if (node.currentEditor == null) {
                for (i in 0 until valueCount) {
                    currentSize += node.lengths[i]
                }
            } else {
                node.currentEditor = null
                for (i in 0 until valueCount) {
                    deleteIfExists(cleanFile(node.key, i))
                    deleteIfExists(dirtyFile(node.key, i))
                }
                removeEntryLocked(node)
            }
            node = next
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun rebuildJournalLocked() {
        fileSystem.createDirectories(directory)
        try {
            writeCompactedJournalFile(
                fileSystem = fileSystem,
                journalFileTmp = journalFileTmp,
                appVersion = appVersion,
                valueCount = valueCount,
                head = head,
                tail = tail,
            )
        } catch (t: Throwable) {
            deleteFileQuietly(fileSystem, journalFileTmp)
            throw t
        }

        // Close the active writer only after journal.tmp is completely written and flushed. If the
        // swap or writer reopen fails on an initialized cache, mark it closed so callers discard
        // the instance rather than retaining journalWriter == null with isClosed == false.
        closeQuietly(journalWriter)
        journalWriter = null
        try {
            if (fileSystem.exists(journalFile)) {
                renameTo(journalFile, journalFileBackup, deleteDestination = true)
            }
            renameTo(journalFileTmp, journalFile, deleteDestination = false)
            deleteIfExists(journalFileBackup)

            journalWriter = fileSystem.appendingSink(journalFile).buffer()
        } catch (t: Throwable) {
            closeQuietly(journalWriter)
            journalWriter = null
            if (initialized) {
                closed = true
            }
            throw t
        }
    }

    private fun completeEditLocked(editor: Editor, success: Boolean) {
        val entry = editor.entry
        check(entry.currentEditor === editor) { "Editor is no longer active for key: ${entry.key}" }

        if (success && !entry.readable) {
            if (!validateNewEntryFilesLocked(editor, entry)) {
                return
            }
        }

        applyEditFilesLocked(entry, success)

        redundantOpCount++
        entry.currentEditor = null
        editor.finished = true
        val writer = requireJournalWriter()
        val buf = writer.buffer
        if (entry.readable || success) {
            entry.readable = true
            buf.writeUtf8(CLEAN).writeByte(' '.code).writeUtf8(entry.key)
            entry.writeLengthsTo(buf)
            buf.writeByte('\n'.code)
            if (success) {
                entry.sequenceNumber = nextSequenceNumber++
                moveToMru(entry)
            }
        } else {
            removeEntryLocked(entry)
            buf.writeUtf8(REMOVE).writeByte(' '.code).writeUtf8(entry.key)
            buf.writeByte('\n'.code)
        }
        writer.flush()

        if (currentSize > maxSizeValue) {
            trimToSizeLocked()
        }
        if (journalRebuildRequired()) {
            rebuildJournalLocked()
            redundantOpCount = 0
        }
    }

    private fun validateNewEntryFilesLocked(editor: Editor, entry: Entry): Boolean {
        for (i in 0 until valueCount) {
            if (!editor.written[i]) {
                completeEditLocked(editor, success = false)
                throw IllegalStateException("Newly created entry didn't create value for index $i")
            }
            if (!fileSystem.exists(dirtyFile(entry.key, i))) {
                completeEditLocked(editor, success = false)
                return false
            }
        }
        return true
    }

    private fun applyEditFilesLocked(entry: Entry, success: Boolean) {
        for (i in 0 until valueCount) {
            val dirty = dirtyFile(entry.key, i)
            if (success) {
                if (fileSystem.exists(dirty)) {
                    val clean = cleanFile(entry.key, i)
                    renameTo(dirty, clean, deleteDestination = true)
                    val oldLength = entry.lengths[i]
                    val newLength = fileSystem.metadata(clean).size ?: 0L
                    entry.lengths[i] = newLength
                    currentSize = currentSize - oldLength + newLength
                }
            } else {
                deleteIfExists(dirty)
            }
        }
    }

    private fun trimToSizeLocked() {
        while (currentSize > maxSizeValue) {
            var candidate = head.next
            var evicted = false
            while (candidate != null && candidate !== tail) {
                if (candidate.currentEditor == null) {
                    removeLocked(candidate.key)
                    evicted = true
                    break
                }
                candidate = candidate.next
            }
            if (!evicted) {
                break
            }
        }
    }

    private fun journalRebuildRequired(): Boolean =
        redundantOpCount >= REDUNDANT_OP_COMPACT_THRESHOLD && redundantOpCount >= entries.size

    private fun allCleanFilesExist(entry: Entry): Boolean {
        for (i in 0 until valueCount) {
            if (!fileSystem.exists(cleanFile(entry.key, i))) {
                return false
            }
        }
        return true
    }

    private fun cleanFile(key: String, index: Int): Path = directory / "$key.$index"

    private fun dirtyFile(key: String, index: Int): Path = directory / "$key.$index.tmp"

    private fun checkIndex(index: Int) {
        require(index in 0 until valueCount) {
            "Index $index out of bounds for valueCount $valueCount"
        }
    }

    private fun deleteIfExists(path: Path) {
        if (fileSystem.exists(path)) {
            fileSystem.delete(path)
        }
    }

    private fun renameTo(from: Path, to: Path, deleteDestination: Boolean) {
        if (deleteDestination) {
            deleteIfExists(to)
        }
        fileSystem.atomicMove(from, to)
    }

    private fun deleteDirectoryContents() {
        if (!fileSystem.exists(directory)) {
            return
        }
        var firstFailure: IOException? = null
        for (child in fileSystem.list(directory)) {
            try {
                fileSystem.deleteRecursively(child)
            } catch (e: IOException) {
                if (firstFailure == null) {
                    firstFailure = e
                }
            }
        }
        if (firstFailure != null) {
            throw firstFailure
        }
    }

    private fun requireJournalWriter(): BufferedSink =
        journalWriter ?: throw IllegalStateException("cache is closed")

    private fun insertAtMru(entry: Entry) {
        val last = tail.prev
        entry.prev = last
        entry.next = tail
        last?.next = entry
        tail.prev = entry
    }

    private fun unlink(entry: Entry) {
        val prevNode = entry.prev
        val nextNode = entry.next
        prevNode?.next = nextNode
        nextNode?.prev = prevNode
        entry.prev = null
        entry.next = null
    }

    private fun moveToMru(entry: Entry) {
        if (tail.prev === entry) return
        unlink(entry)
        insertAtMru(entry)
    }

    private fun removeEntryLocked(entry: Entry) {
        unlink(entry)
        entries.remove(entry.key)
    }

    /** A point-in-time snapshot of a cached entry. */
    public inner class Snapshot
    internal constructor(
        /** The cache key associated with this snapshot. */
        public val key: String,
        private val sequenceNumber: Long,
        private val lengths: LongArray,
    ) : CoreDiskCache.Snapshot {
        private val sourcesLock = ReentrantLock()
        private val openSources = ArrayList<BufferedSource>()

        override val filePath: Path
            get() = filePath(0)

        /** Returns the clean file [Path] for [index]. */
        public fun filePath(index: Int = 0): Path {
            checkIndex(index)
            return cleanFile(key, index)
        }

        override fun openSource(): BufferedSource = openSource(0)

        /** Opens a [BufferedSource] for the cached file at [index]. */
        public fun openSource(index: Int = 0): BufferedSource {
            val source = fileSystem.source(filePath(index)).buffer()
            sourcesLock.withLock { openSources.add(source) }
            return source
        }

        /** Returns the byte length of the cached value at [index]. */
        public fun getLength(index: Int = 0): Long {
            checkIndex(index)
            return lengths[index]
        }

        /**
         * Returns an [Editor] for this snapshot's entry, or `null` if the entry was modified since
         * this snapshot was created or another edit is currently in progress.
         */
        public suspend fun edit(): Editor? = this@OkioDiskLruCache.edit(key, sequenceNumber)

        override fun close() {
            val toClose =
                sourcesLock.withLock {
                    val copy = openSources.toList()
                    openSources.clear()
                    copy
                }
            for (source in toClose) {
                closeQuietly(source)
            }
        }
    }

    /** Edits the value(s) of a single entry in this [OkioDiskLruCache]. */
    public inner class Editor internal constructor(internal val entry: Entry) {
        internal val written: BooleanArray = BooleanArray(valueCount)
        @Volatile internal var finished: Boolean = false
        @Volatile private var committed: Boolean = false

        /**
         * Opens a [BufferedSource] to read the last committed value at [index], or returns `null`
         * if no value has been committed yet or the file is missing.
         */
        public suspend fun newSource(index: Int = 0): BufferedSource? =
            openEditorHandle(index) {
                if (!entry.readable) {
                    null
                } else {
                    val clean = cleanFile(entry.key, index)
                    if (fileSystem.exists(clean)) {
                        fileSystem.source(clean).buffer()
                    } else {
                        null
                    }
                }
            }

        /**
         * Opens a [BufferedSink] to write a new staging value at [index]. Callers must flush and
         * close the returned sink before calling [commit].
         */
        public suspend fun newSink(index: Int = 0): BufferedSink =
            openEditorHandle(index) {
                if (!entry.readable) {
                    written[index] = true
                }
                fileSystem.createDirectories(directory)
                fileSystem.sink(dirtyFile(entry.key, index)).buffer()
            }

        @Suppress("TooGenericExceptionCaught")
        private suspend inline fun <T : Closeable?> openEditorHandle(
            index: Int,
            crossinline openLocked: () -> T,
        ): T {
            checkIndex(index)
            val openedHandle = AtomicRef<T?>(null)
            return try {
                withCacheLock {
                    check(entry.currentEditor === this@Editor) {
                        "Editor is no longer active for key: ${entry.key}"
                    }
                    openLocked().also { openedHandle.value = it }
                }
            } catch (t: Throwable) {
                closeOnFailure(openedHandle.getAndSet(null), t)
                throw t
            }
        }

        /** Commits this edit atomically so the new value(s) become visible to readers. */
        public suspend fun commit() {
            withCacheLock {
                completeEditLocked(this@Editor, success = true)
                committed = true
            }
        }

        /** Aborts this edit and deletes any staged dirty files. */
        public suspend fun abort() {
            withCacheLock(NonCancellable + dispatcher) {
                completeEditLocked(this@Editor, success = false)
            }
        }

        /**
         * Aborts this edit if neither [commit] nor [abort] has completed, ignoring I/O errors.
         *
         * Runs under [NonCancellable] so cleanup completes even when invoked from a `finally` block
         * of a cancelled coroutine, and checks editor/cache state under the internal lock so
         * concurrent [close] or [delete] calls cannot cause an [IllegalStateException].
         */
        public suspend fun abortUnlessCommitted() {
            if (committed || finished) {
                return
            }
            withCacheLock(NonCancellable + dispatcher) {
                val isOpenEditor = !committed && !finished && !closed
                if (isOpenEditor && entry.currentEditor === this@Editor) {
                    try {
                        completeEditLocked(this@Editor, success = false)
                    } catch (e: IOException) {
                        if (CoreLogger.isLoggable(TAG, CoreLogger.WARN)) {
                            CoreLogger.w(TAG, "Unable to abort disk cache edit for ${entry.key}", e)
                        }
                    }
                }
            }
        }
    }

    internal class Entry(val key: String, valueCount: Int) {
        val lengths: LongArray = LongArray(valueCount)
        var readable: Boolean = false
        var currentEditor: Editor? = null
        var sequenceNumber: Long = 0L
        var prev: Entry? = null
        var next: Entry? = null

        fun writeLengthsTo(writer: BufferedSink) {
            for (i in lengths.indices) {
                writer.writeByte(' '.code).writeDecimalLong(lengths[i])
            }
        }

        fun setLengths(lengthsPart: String) {
            val parts = lengthsPart.split(' ')
            if (parts.size != lengths.size) {
                throw invalidLength(lengthsPart)
            }
            for (i in parts.indices) {
                val parsed = parts[i].toLongOrNull()?.takeIf { it >= 0L }
                if (parsed == null) {
                    throw invalidLength(lengthsPart)
                }
                lengths[i] = parsed
            }
        }

        private fun invalidLength(lengthsPart: String): IOException =
            IOException("unexpected journal line: $lengthsPart")
    }

    public companion object {
        private const val TAG = "OkioDiskLruCache"

        /** Primary journal file name (`journal`). */
        public const val JOURNAL_FILE: String = "journal"

        /** Temporary compaction journal file name (`journal.tmp`). */
        public const val JOURNAL_FILE_TEMP: String = "journal.tmp"

        /** Backup journal file name (`journal.bkp`). */
        public const val JOURNAL_FILE_BACKUP: String = "journal.bkp"

        /** Exact `libcore.io.DiskLruCache` header magic string. */
        public const val MAGIC: String = "libcore.io.DiskLruCache"

        /** Exact v1 journal format version string. */
        public const val VERSION_1: String = "1"

        private const val DEFAULT_APP_VERSION = 1
        private const val DEFAULT_VALUE_COUNT = 1
        private const val ANY_SEQUENCE_NUMBER = -1L
        private const val CLEAN = "CLEAN"
        private const val DIRTY = "DIRTY"
        private const val REMOVE = "REMOVE"
        private const val READ = "READ"
        private const val REDUNDANT_OP_COMPACT_THRESHOLD = 2000
        private const val HEADER_LINE_COUNT = 5

        private val LEGAL_KEY_PATTERN = Regex("[a-z0-9_-]{1,120}")

        /**
         * Opens (and initializes or recovers) an [OkioDiskLruCache] in [directory] on [fileSystem].
         */
        @Suppress("TooGenericExceptionCaught")
        public suspend fun open(
            fileSystem: FileSystem,
            directory: Path,
            maxSize: Long,
            dispatcher: CoroutineDispatcher,
            appVersion: Int = DEFAULT_APP_VERSION,
            valueCount: Int = DEFAULT_VALUE_COUNT,
        ): OkioDiskLruCache {
            val cache =
                OkioDiskLruCache(
                    fileSystem = fileSystem,
                    directory = directory,
                    maxSize = maxSize,
                    dispatcher = dispatcher,
                    appVersion = appVersion,
                    valueCount = valueCount,
                )
            try {
                cache.initialize()
            } catch (t: Throwable) {
                cache.closeNowOrSchedule()
                throw t
            }
            return cache
        }

        private fun validateKey(key: String) {
            require(LEGAL_KEY_PATTERN.matches(key)) {
                "keys must match regex [a-z0-9_-]{1,120}: \"$key\""
            }
        }

        private fun closeQuietly(closeable: Closeable?) {
            if (closeable == null) return
            try {
                closeable.close()
            } catch (e: IOException) {
                if (CoreLogger.isLoggable(TAG, CoreLogger.WARN)) {
                    CoreLogger.w(TAG, "Error closing disk cache stream", e)
                }
            }
        }

        @Suppress("TooGenericExceptionCaught")
        private fun closeOnFailure(closeable: Closeable?, failure: Throwable) {
            if (closeable == null) {
                return
            }
            try {
                closeable.close()
            } catch (closeFailure: Throwable) {
                if (closeFailure !== failure) {
                    failure.addSuppressed(closeFailure)
                }
            }
        }
    }
}

private const val JOURNAL_CLEAN = "CLEAN"
private const val JOURNAL_DIRTY = "DIRTY"

private class JournalReadResult(val lines: List<String>, val hasUnterminatedLine: Boolean)

private fun readStrictJournalLines(source: BufferedSource): JournalReadResult {
    val lines = ArrayList<String>()
    var hasUnterminatedLine = false
    while (!source.exhausted()) {
        val newlineIndex = source.indexOf('\n'.code.toByte())
        if (newlineIndex == -1L) {
            hasUnterminatedLine = true
            break
        }
        var line = source.readUtf8(newlineIndex)
        source.readByte()
        if (line.endsWith('\r')) {
            line = line.substring(0, line.length - 1)
        }
        lines.add(line)
    }
    return JournalReadResult(lines, hasUnterminatedLine)
}

private fun deleteFileQuietly(fileSystem: FileSystem, path: Path) {
    try {
        if (fileSystem.exists(path)) {
            fileSystem.delete(path)
        }
    } catch (_: IOException) {
        // Best-effort cleanup of a failed temporary journal file.
    }
}

private fun BufferedSink.writeJournalLine(verb: String, key: String) {
    buffer.writeUtf8(verb).writeByte(' '.code).writeUtf8(key).writeByte('\n'.code)
    emitCompleteSegments()
}

@Suppress("LongParameterList")
private fun writeCompactedJournalFile(
    fileSystem: FileSystem,
    journalFileTmp: Path,
    appVersion: Int,
    valueCount: Int,
    head: OkioDiskLruCache.Entry,
    tail: OkioDiskLruCache.Entry,
) {
    fileSystem.sink(journalFileTmp).buffer().use { writer ->
        val buf = writer.buffer
        buf.writeUtf8(OkioDiskLruCache.MAGIC).writeByte('\n'.code)
        buf.writeUtf8(OkioDiskLruCache.VERSION_1).writeByte('\n'.code)
        buf.writeDecimalLong(appVersion.toLong()).writeByte('\n'.code)
        buf.writeDecimalLong(valueCount.toLong()).writeByte('\n'.code)
        buf.writeByte('\n'.code)

        var node = head.next
        while (node != null && node !== tail) {
            if (node.currentEditor != null) {
                buf.writeUtf8(JOURNAL_DIRTY).writeByte(' '.code).writeUtf8(node.key)
                buf.writeByte('\n'.code)
            } else {
                buf.writeUtf8(JOURNAL_CLEAN).writeByte(' '.code).writeUtf8(node.key)
                node.writeLengthsTo(buf)
                buf.writeByte('\n'.code)
            }
            node = node.next
            writer.emitCompleteSegments()
        }
        writer.flush()
    }
}
