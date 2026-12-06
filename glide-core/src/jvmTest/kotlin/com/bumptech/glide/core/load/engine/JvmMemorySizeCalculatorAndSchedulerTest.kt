package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.load.engine.cache.JvmMemorySizeCalculator
import java.awt.GraphicsEnvironment
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class JvmMemorySizeCalculatorAndSchedulerTest {
    @Test
    fun memorySizeCalculatorBoundsSmallTypicalAndLargeServerHeaps() {
        // Small 16 MiB heap clamps safely to lower bounds.
        val small = JvmMemorySizeCalculator(maxHeapBytes = SMALL_HEAP_BYTES)
        assertEquals(JvmMemorySizeCalculator.DEFAULT_MIN_MEMORY_CACHE_BYTES, small.memoryCacheSize)
        assertEquals(JvmMemorySizeCalculator.DEFAULT_MIN_ARRAY_POOL_BYTES, small.arrayPoolSize)

        // Typical 512 MiB heap scales proportionally within bounds.
        val typical = JvmMemorySizeCalculator(maxHeapBytes = TYPICAL_HEAP_BYTES)
        assertTrue(
            typical.memoryCacheSize in
                (JvmMemorySizeCalculator.DEFAULT_MIN_MEMORY_CACHE_BYTES + 1) until
                    JvmMemorySizeCalculator.DEFAULT_MAX_MEMORY_CACHE_BYTES
        )
        assertTrue(
            typical.arrayPoolSize in
                (JvmMemorySizeCalculator.DEFAULT_MIN_ARRAY_POOL_BYTES + 1) until
                    JvmMemorySizeCalculator.DEFAULT_MAX_ARRAY_POOL_BYTES
        )

        // Large 64 GiB server heap is capped to upper bounds.
        val server = JvmMemorySizeCalculator(maxHeapBytes = LARGE_SERVER_HEAP_BYTES)
        assertEquals(JvmMemorySizeCalculator.DEFAULT_MAX_MEMORY_CACHE_BYTES, server.memoryCacheSize)
        assertEquals(JvmMemorySizeCalculator.DEFAULT_MAX_ARRAY_POOL_BYTES, server.arrayPoolSize)

        // Unbounded JVM maxMemory (Long.MAX_VALUE) caps cleanly without overflow.
        val unbounded = JvmMemorySizeCalculator(maxHeapBytes = Long.MAX_VALUE)
        assertEquals(
            JvmMemorySizeCalculator.DEFAULT_MAX_MEMORY_CACHE_BYTES,
            unbounded.memoryCacheSize,
        )
        assertEquals(JvmMemorySizeCalculator.DEFAULT_MAX_ARRAY_POOL_BYTES, unbounded.arrayPoolSize)

        // Non-positive heap falls back safely.
        val invalidHeap = JvmMemorySizeCalculator(maxHeapBytes = 0L)
        assertTrue(
            invalidHeap.memoryCacheSize >= JvmMemorySizeCalculator.DEFAULT_MIN_MEMORY_CACHE_BYTES
        )
        assertTrue(
            invalidHeap.arrayPoolSize >= JvmMemorySizeCalculator.DEFAULT_MIN_ARRAY_POOL_BYTES
        )
    }

    @Test
    fun memorySizeCalculatorValidatesBounds() {
        assertFailsWith<IllegalArgumentException> {
            JvmMemorySizeCalculator(memoryCacheFraction = 0f)
        }
        assertFailsWith<IllegalArgumentException> {
            JvmMemorySizeCalculator(arrayPoolFraction = 1.5f)
        }
        assertFailsWith<IllegalArgumentException> {
            JvmMemorySizeCalculator(
                minMemoryCacheBytes = JvmMemorySizeCalculator.DEFAULT_MAX_MEMORY_CACHE_BYTES + 1,
                maxMemoryCacheBytes = JvmMemorySizeCalculator.DEFAULT_MAX_MEMORY_CACHE_BYTES,
            )
        }
    }

    @Test
    fun defaultJvmMainFrameSchedulerRunsAsynchronouslyOnDaemonThreadInHeadlessMode() {
        assertTrue(GraphicsEnvironment.isHeadless(), "Expected headless JVM test environment")

        val scheduler = createDefaultMainFrameScheduler()
        assertTrue(scheduler is JvmMainFrameScheduler)

        val callerThread = Thread.currentThread()
        val releaseBlock = CountDownLatch(1)
        val ranSynchronously = AtomicBoolean(false)
        val executedThread = AtomicReference<Thread?>(null)
        val order = Collections.synchronizedList(ArrayList<String>())
        val allDone = CountDownLatch(SCHEDULED_COUNT)

        // First task waits until caller checks it did not run inline.
        scheduler.scheduleNextFrame {
            releaseBlock.await(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            executedThread.set(Thread.currentThread())
            order.add("first")
            allDone.countDown()
        }
        scheduler.scheduleNextFrame {
            order.add("second")
            allDone.countDown()
        }
        scheduler.scheduleNextFrame {
            order.add("third")
            allDone.countDown()
        }

        if (order.isNotEmpty()) {
            ranSynchronously.set(true)
        }
        releaseBlock.countDown()

        assertTrue(allDone.await(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        assertFalse(ranSynchronously.get(), "Scheduler must not execute inline on caller thread")
        val worker = executedThread.get()
        assertNotEquals(callerThread, worker)
        assertTrue(worker != null && worker.isDaemon, "Scheduler thread must be a daemon thread")
        assertEquals(listOf("first", "second", "third"), order)
    }

    @Test
    fun jvmMainFrameSchedulerSupportsPluggableUiDelegate() {
        val queued = ArrayList<() -> Unit>()
        val scheduler = JvmMainFrameScheduler(delegate = { action -> queued.add(action) })

        var invoked = false
        scheduler.scheduleNextFrame { invoked = true }

        assertFalse(invoked)
        assertEquals(1, queued.size)
        queued.single().invoke()
        assertTrue(invoked)
    }

    @Test
    fun jvmMainHasZeroForbiddenAwtSwingAndroidOkHttpOrSkikoReferences() {
        // Verify Android SDK and Skiko classes are absent from the JVM classpath.
        assertFailsWith<ClassNotFoundException> { Class.forName("android.graphics.Bitmap") }
        assertFailsWith<ClassNotFoundException> { Class.forName("org.jetbrains.skia.Image") }

        val jvmMainDir = locateJvmMainDirectory()
        val kotlinFiles =
            jvmMainDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(kotlinFiles.isNotEmpty(), "Expected jvmMain Kotlin source files")

        val forbiddenTokens =
            listOf(
                "java.awt.EventQueue",
                "javax.swing.SwingUtilities",
                "java.awt.Toolkit",
                "import android.",
                "import okhttp3.",
                "import org.jetbrains.skiko",
                "import org.jetbrains.skia",
            )
        for (file in kotlinFiles) {
            val content = file.readText()
            for (token in forbiddenTokens) {
                assertFalse(
                    content.contains(token),
                    "Forbidden reference '$token' found in ${file.path}",
                )
            }
        }
    }

    private fun locateJvmMainDirectory(): File {
        var dir: File? = File(".").canonicalFile
        while (dir != null) {
            val candidate = File(dir, "glide-core/src/jvmMain/kotlin")
            if (candidate.isDirectory) {
                return candidate
            }
            dir = dir.parentFile
        }
        error("Could not locate glide-core/src/jvmMain/kotlin from ${File(".").canonicalPath}")
    }

    private companion object {
        private const val SMALL_HEAP_BYTES = 16L * 1024L * 1024L
        private const val TYPICAL_HEAP_BYTES = 512L * 1024L * 1024L
        private const val LARGE_SERVER_HEAP_BYTES = 64L * 1024L * 1024L * 1024L
        private const val SCHEDULED_COUNT = 3
        private const val WAIT_TIMEOUT_SECONDS = 5L
    }
}
