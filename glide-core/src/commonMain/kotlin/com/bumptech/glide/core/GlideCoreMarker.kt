package com.bumptech.glide.core

/**
 * Smoke marker for the `:glide-core` Kotlin Multiplatform module.
 *
 * Establishes the initial public API surface and verifies multiplatform target wiring across
 * Android, JVM, Apple, and WasmJs before Phase 2 core engine components are extracted.
 */
public object GlideCoreMarker {
    /** Returns the platform identifier for the current `:glide-core` runtime target. */
    public fun platformName(): String = glideCorePlatformName()
}

internal expect fun glideCorePlatformName(): String
