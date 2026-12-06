package com.bumptech.glide.core.load.engine

import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows

@RunWith(RobolectricTestRunner::class)
class AndroidMainFrameSchedulerTest {
    @Test
    fun scheduleNextFrameNeverRunsInlineEvenWhenCalledOnMainThread() {
        assertEquals(Looper.getMainLooper(), Looper.myLooper())

        val scheduler = createDefaultMainFrameScheduler()
        var executed = false
        var executedOnMainLooper = false

        scheduler.scheduleNextFrame {
            executed = true
            executedOnMainLooper = Looper.myLooper() == Looper.getMainLooper()
        }

        // Strict b/145519760 contract: must be posted asynchronously, never invoked inline.
        assertFalse(
            "MainFrameScheduler must not execute inline on the main thread (b/145519760)",
            executed,
        )

        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertTrue(executed)
        assertTrue(executedOnMainLooper)
    }

    @Test
    fun scheduleNextFramePreservesFifoOrderAcrossQueuedCallbacks() {
        val scheduler = createDefaultMainFrameScheduler()
        val order = ArrayList<String>()

        scheduler.scheduleNextFrame { order.add("first") }
        scheduler.scheduleNextFrame { order.add("second") }
        scheduler.scheduleNextFrame { order.add("third") }

        assertTrue(order.isEmpty())
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("first", "second", "third"), order)
    }
}
