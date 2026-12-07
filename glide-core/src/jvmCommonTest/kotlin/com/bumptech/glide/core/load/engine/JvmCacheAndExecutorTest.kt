package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.load.engine.cache.CoreDiskLruCacheWrapper
import com.bumptech.glide.core.load.engine.cache.CoreSafeKeyGenerator
import com.bumptech.glide.core.load.engine.cache.OkioDiskLruCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.engine.executor.fromExecutors
import com.bumptech.glide.core.signature.CoreObjectKey
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import okio.FileSystem
import okio.Path.Companion.toOkioPath

class JvmCacheAndExecutorTest {
    @Test
    fun okioDiskLruCacheReadsAndWritesExactGlideV1JournalOnJvmFileSystem() = runBlocking {
        val tempDir = Files.createTempDirectory("glide-okio-disk-cache").toFile()
        try {
            val key = CoreObjectKey("https://example.com/photo.jpg")
            val safeKey = CoreSafeKeyGenerator().getSafeKey(key)
            val payload = "legacy-glide-bytes".toByteArray(Charsets.UTF_8)

            // Seed a directory with an exact libcore.io.DiskLruCache v1 journal & clean file.
            File(tempDir, "$safeKey.0").writeBytes(payload)
            val seededJournal =
                listOf(
                        "libcore.io.DiskLruCache",
                        "1",
                        "1",
                        "1",
                        "",
                        "CLEAN $safeKey ${payload.size}",
                    )
                    .joinToString(separator = "\n", postfix = "\n")
            File(tempDir, "journal").writeText(seededJournal, Charsets.US_ASCII)

            val wrapper =
                CoreDiskLruCacheWrapper(
                    fileSystem = FileSystem.SYSTEM,
                    directory = tempDir.toOkioPath(),
                    maxSize = 1024L * 1024L,
                    dispatcher = Dispatchers.IO,
                )

            // Verify zero-copy filePath fast path and exact content read.
            val snap = assertNotNull(wrapper.get(key))
            snap.use {
                assertEquals(File(tempDir, "$safeKey.0").toOkioPath(), it.filePath)
                assertEquals("legacy-glide-bytes", it.openSource().readUtf8())
            }

            // Write a fresh cache entry using OkioDiskLruCache directly and verify exact v1 bytes.
            val freshDir = File(tempDir, "fresh")
            val cache =
                OkioDiskLruCache.open(
                    fileSystem = FileSystem.SYSTEM,
                    directory = freshDir.toOkioPath(),
                    maxSize = 1024L * 1024L,
                    dispatcher = Dispatchers.IO,
                    appVersion = 1,
                )
            val editor = assertNotNull(cache.edit(safeKey))
            editor.newSink(0).use { it.writeUtf8("hello") }
            editor.commit()
            cache.close()

            val expectedJournal =
                listOf(
                        "libcore.io.DiskLruCache",
                        "1",
                        "1",
                        "1",
                        "",
                        "DIRTY $safeKey",
                        "CLEAN $safeKey 5",
                    )
                    .joinToString(separator = "\n", postfix = "\n")
            assertEquals(expectedJournal, File(freshDir, "journal").readText(Charsets.US_ASCII))
            assertEquals("hello", File(freshDir, "$safeKey.0").readText(Charsets.UTF_8))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun glideDispatchersFromExecutorsRunsOnProvidedExecutorPools() = runBlocking {
        val diskPool = Executors.newSingleThreadExecutor { Thread(it, "test-disk-pool") }
        val sourcePool = Executors.newSingleThreadExecutor { Thread(it, "test-source-pool") }
        val unlimitedPool = Executors.newSingleThreadExecutor { Thread(it, "test-unlimited-pool") }
        val animPool = Executors.newSingleThreadExecutor { Thread(it, "test-anim-pool") }

        try {
            val dispatchers =
                GlideDispatchers.fromExecutors(
                    disk = diskPool,
                    source = sourcePool,
                    sourceUnlimited = unlimitedPool,
                    animation = animPool,
                )

            val diskThread = dispatchers.withDisk(CorePriority.HIGH) { Thread.currentThread().name }
            val sourceThread =
                dispatchers.withSource(CorePriority.IMMEDIATE) { Thread.currentThread().name }
            val unlimitedThread = dispatchers.withUnlimitedSource { Thread.currentThread().name }
            val animThread =
                dispatchers.withAnimation(CorePriority.NORMAL) { Thread.currentThread().name }

            assertTrue(diskThread.startsWith("test-disk-pool"), "Got $diskThread")
            assertTrue(sourceThread.startsWith("test-source-pool"), "Got $sourceThread")
            assertTrue(unlimitedThread.startsWith("test-unlimited-pool"), "Got $unlimitedThread")
            assertTrue(animThread.startsWith("test-anim-pool"), "Got $animThread")
        } finally {
            diskPool.shutdown()
            sourcePool.shutdown()
            unlimitedPool.shutdown()
            animPool.shutdown()
        }
    }

    @Test
    fun wrapperClearRacesWithConcurrentGetPutDeleteOnSystemFileSystemWithoutExceptions() =
        runBlocking {
            val tempDir = Files.createTempDirectory("glide-wrapper-clear-race").toFile()
            try {
                val wrapper =
                    CoreDiskLruCacheWrapper(
                        fileSystem = FileSystem.SYSTEM,
                        directory = tempDir.toOkioPath(),
                        maxSize = 256L * 1024L,
                        dispatcher = Dispatchers.IO,
                    )
                val keys = (0 until 8).map { CoreObjectKey("https://example.com/race-$it.jpg") }

                val jobs =
                    (0 until 12).map { worker ->
                        launch(Dispatchers.Default) {
                            repeat(40) { step ->
                                val key = keys[(worker + step) % keys.size]
                                when ((worker + step) % 5) {
                                    0,
                                    1 ->
                                        wrapper.put(key) { sink ->
                                            sink.writeUtf8("value-$worker-$step")
                                            if (step % 4 == 0) {
                                                yield()
                                            }
                                            true
                                        }
                                    2 -> wrapper.get(key)?.close()
                                    3 -> wrapper.delete(key)
                                    else -> wrapper.clear()
                                }
                            }
                        }
                    }

                jobs.forEach { it.join() }

                wrapper.clear()
                val postClearReads = keys.map { async { wrapper.get(it) } }.awaitAll()
                postClearReads.forEach { snap ->
                    snap?.close()
                    assertNull(snap)
                }

                val recoveryKey = CoreObjectKey("https://example.com/post-stress.jpg")
                wrapper.put(recoveryKey) { sink ->
                    sink.writeUtf8("recovered-after-stress")
                    true
                }
                val recovered = assertNotNull(wrapper.get(recoveryKey))
                recovered.use { assertEquals("recovered-after-stress", it.openSource().readUtf8()) }
            } finally {
                tempDir.deleteRecursively()
            }
        }
}
