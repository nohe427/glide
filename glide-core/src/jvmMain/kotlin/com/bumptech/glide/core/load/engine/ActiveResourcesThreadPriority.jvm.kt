package com.bumptech.glide.core.load.engine

internal actual fun configureActiveResourcesThreadPriority() {
    // Pure JVM has no Android Process.THREAD_PRIORITY_BACKGROUND equivalent.
}
