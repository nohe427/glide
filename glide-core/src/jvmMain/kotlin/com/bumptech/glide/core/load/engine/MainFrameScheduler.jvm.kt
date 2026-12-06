@file:Suppress("MatchingDeclarationName")

package com.bumptech.glide.core.load.engine

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Headless-safe JVM [MainFrameScheduler] implementation that never touches AWT or Swing toolkits.
 *
 * By default (`delegate == null`), schedules deferred work asynchronously on a dedicated
 * single-thread daemon executor preserving FIFO ordering without ever executing inline on the
 * caller thread (`b/145519760`).
 *
 * Desktop UI integrations (Compose Desktop, Swing, JavaFX) may pass a custom asynchronous
 * [delegate] hook when constructing a [JvmMainFrameScheduler].
 */
public class JvmMainFrameScheduler(private val delegate: ((() -> Unit) -> Unit)? = null) :
    MainFrameScheduler {
    override fun scheduleNextFrame(action: () -> Unit) {
        val customDelegate = delegate
        if (customDelegate != null) {
            customDelegate(action)
        } else {
            defaultExecutor.execute(action)
        }
    }

    public companion object {
        private val defaultExecutor: ExecutorService =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "glide-main-frame-scheduler").apply { isDaemon = true }
            }

        /** Shared default headless-safe [JvmMainFrameScheduler] backed by a daemon executor. */
        public val DEFAULT: JvmMainFrameScheduler = JvmMainFrameScheduler()
    }
}

public actual fun createDefaultMainFrameScheduler(): MainFrameScheduler =
    JvmMainFrameScheduler.DEFAULT
