package com.bumptech.glide.core.load.engine

import android.os.Handler
import android.os.Looper
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

private object AndroidFallbackMainFrameScheduler : MainFrameScheduler {
    private val executor: ExecutorService =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "glide-main-frame-fallback").apply { isDaemon = true }
        }

    override fun scheduleNextFrame(action: () -> Unit) {
        executor.execute(action)
    }
}

public actual fun createDefaultMainFrameScheduler(): MainFrameScheduler {
    val handler =
        try {
            val mainLooper = Looper.getMainLooper()
            if (mainLooper != null) Handler(mainLooper) else null
        } catch (_: RuntimeException) {
            null
        } ?: return AndroidFallbackMainFrameScheduler
    return MainFrameScheduler { action ->
        if (!handler.post(action)) {
            AndroidFallbackMainFrameScheduler.scheduleNextFrame(action)
        }
    }
}
