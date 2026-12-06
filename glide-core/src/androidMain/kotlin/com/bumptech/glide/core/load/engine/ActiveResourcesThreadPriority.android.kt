package com.bumptech.glide.core.load.engine

import android.os.Process

internal actual fun configureActiveResourcesThreadPriority() {
    try {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
    } catch (_: RuntimeException) {
        // Safe fallback on unmocked android.jar host stubs or restricted environments.
    } catch (_: LinkageError) {
        // Safe fallback when Android native Process bridge is unavailable.
    }
}
