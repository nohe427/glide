package com.bumptech.glide.core.load.engine

/**
 * Configures OS-level background priority for the `glide-active-resources` reference-queue reaper
 * thread on platforms that support thread nice levels (e.g., Android
 * `Process.THREAD_PRIORITY_BACKGROUND`).
 */
internal expect fun configureActiveResourcesThreadPriority()
