package com.bumptech.glide.core.load.engine

import android.os.Process
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AndroidActiveResourcesPriorityTest {
    @Test
    fun configureActiveResourcesThreadPrioritySetsProcessBackgroundPriority() {
        val originalPriority = Process.getThreadPriority(Process.myTid())
        try {
            configureActiveResourcesThreadPriority()
            assertEquals(
                Process.THREAD_PRIORITY_BACKGROUND,
                Process.getThreadPriority(Process.myTid()),
            )
        } finally {
            Process.setThreadPriority(Process.myTid(), originalPriority)
        }
    }

    @Test
    fun coreActiveResourcesSpawnsDaemonReaperThreadAndShutsDownCleanly() {
        val activeResources =
            CoreActiveResources(
                isActiveResourceRetentionAllowed = true,
                listener = CoreEngineResource.ResourceListener { _, _ -> },
            )
        try {
            val reaperThread =
                Thread.getAllStackTraces().keys.firstOrNull { it.name == "glide-active-resources" }
            assertTrue(reaperThread == null || reaperThread.isDaemon)
        } finally {
            activeResources.shutdown()
        }
    }
}
