package com.bumptech.glide.core.load.engine

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

private object JvmMainFrameScheduler : MainFrameScheduler {
    private val executor: ExecutorService =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "glide-main-frame-scheduler").apply { isDaemon = true }
        }

    override fun scheduleNextFrame(action: () -> Unit) {
        executor.execute(action)
    }
}

public actual fun createDefaultMainFrameScheduler(): MainFrameScheduler = JvmMainFrameScheduler
