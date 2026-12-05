package com.bumptech.glide.benchmark.kmp

import com.bumptech.glide.disklrucache.BenchmarkDiskLruCacheSupport
import com.bumptech.glide.disklrucache.DiskLruCache
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.BenchmarkMode
import kotlinx.benchmark.Blackhole
import kotlinx.benchmark.Mode
import kotlinx.benchmark.OutputTimeUnit
import kotlinx.benchmark.Scope
import kotlinx.benchmark.State
import org.openjdk.jmh.annotations.Level
import org.openjdk.jmh.annotations.Setup
import org.openjdk.jmh.annotations.TearDown

/** Benchmarks [DiskLruCache] lookup, 64KB commit, and 1,000-entry journal open throughput. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
open class DiskLruCacheBenchmark {
    private lateinit var getDir: File
    private lateinit var getCache: DiskLruCache
    private lateinit var hitKeys: Array<String>
    private var hitIndex = 0

    private lateinit var putDir: File
    private lateinit var putCache: DiskLruCache
    private lateinit var putKeys: Array<String>
    private lateinit var payload64Kb: ByteArray
    private var putIndex = 0

    private lateinit var journalDir: File

    @Setup(Level.Trial)
    open fun setUp() {
        payload64Kb = ByteArray(PAYLOAD_SIZE_BYTES) { i -> (i and 0xFF).toByte() }

        getDir = createBenchmarkTempDir("glide-bench-disk-get-")
        getCache = DiskLruCache.open(getDir, APP_VERSION, CACHE_MAX_BYTES)
        hitKeys = Array(ENTRY_RING_SIZE) { i -> "hit_entry_$i" }
        for (key in hitKeys) {
            val editor = getCache.edit(key)
            FileOutputStream(editor.file).use { it.write(payload64Kb) }
            editor.commit()
        }
        getCache.flush()
        hitIndex = 0

        putDir = createBenchmarkTempDir("glide-bench-disk-put-")
        putCache = DiskLruCache.open(putDir, APP_VERSION, CACHE_MAX_BYTES)
        putKeys = Array(ENTRY_RING_SIZE) { i -> "put_entry_$i" }
        putIndex = 0

        journalDir = createBenchmarkTempDir("glide-bench-disk-journal-")
        val seedJournalCache = DiskLruCache.open(journalDir, APP_VERSION, JOURNAL_CACHE_MAX_BYTES)
        val tinyPayload = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        for (i in 0 until JOURNAL_ENTRY_COUNT) {
            val editor = seedJournalCache.edit("journal_entry_$i")
            FileOutputStream(editor.file).use { it.write(tinyPayload) }
            editor.commit()
        }
        seedJournalCache.flush()
        BenchmarkDiskLruCacheSupport.closeAndShutdown(seedJournalCache)
    }

    @TearDown(Level.Trial)
    open fun tearDown() {
        BenchmarkDiskLruCacheSupport.closeAndShutdown(getCache)
        BenchmarkDiskLruCacheSupport.closeAndShutdown(putCache)
        getDir.deleteRecursively()
        putDir.deleteRecursively()
        journalDir.deleteRecursively()
    }

    @Benchmark
    open fun diskCacheGet_hit(bh: Blackhole) {
        val idx = hitIndex
        hitIndex = (idx + 1) and (ENTRY_RING_SIZE - 1)
        bh.consume(getCache.get(hitKeys[idx]))
    }

    @Benchmark
    open fun diskCachePutAndCommit_64KB(bh: Blackhole) {
        val idx = putIndex
        putIndex = (idx + 1) and (ENTRY_RING_SIZE - 1)
        val editor = putCache.edit(putKeys[idx])!!
        val dirtyFile = editor.file
        FileOutputStream(dirtyFile).use { it.write(payload64Kb) }
        editor.commit()
        bh.consume(dirtyFile)
    }

    @Benchmark
    open fun journalOpen_1000Entries(bh: Blackhole) {
        val reopened = DiskLruCache.open(journalDir, APP_VERSION, JOURNAL_CACHE_MAX_BYTES)
        bh.consume(reopened)
        BenchmarkDiskLruCacheSupport.closeAndShutdown(reopened)
    }

    private companion object {
        const val APP_VERSION = 1
        const val PAYLOAD_SIZE_BYTES = 64 * 1024
        const val ENTRY_RING_SIZE = 64
        const val CACHE_MAX_BYTES = 16L * 1024L * 1024L
        const val JOURNAL_ENTRY_COUNT = 1000
        const val JOURNAL_CACHE_MAX_BYTES = 64L * 1024L * 1024L

        fun createBenchmarkTempDir(prefix: String): File {
            val shmDir = File("/dev/shm")
            if (shmDir.isDirectory && shmDir.canWrite()) {
                return Files.createTempDirectory(shmDir.toPath(), prefix).toFile()
            }
            return Files.createTempDirectory(prefix).toFile()
        }
    }
}
