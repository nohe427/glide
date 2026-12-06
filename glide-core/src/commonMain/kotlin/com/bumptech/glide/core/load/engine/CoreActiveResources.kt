package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.load.CoreKey

/**
 * Weakly tracks actively-in-use [CoreEngineResource] instances so memory-cache lookups can reuse
 * live resources and reclaim garbage-collected cacheable resources back into the memory cache when
 * [isActiveResourceRetentionAllowed] is `true`.
 *
 * Platform implementations:
 * - JVM / Android: `java.lang.ref.WeakReference` + `ReferenceQueue` + daemon reaper thread
 *   (`glide-active-resources`).
 * - Apple: `kotlin.native.ref.WeakReference` + lazy sweep on map operations.
 * - WasmJs: JS `WeakRef` + `FinalizationRegistry` (when available) + lazy sweep fallback.
 */
@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
public expect class CoreActiveResources(
    isActiveResourceRetentionAllowed: Boolean,
    listener: CoreEngineResource.ResourceListener,
) {
    /** Registers [resource] as actively in use under [key]. */
    public fun activate(key: CoreKey, resource: CoreEngineResource<*>)

    /** Stops tracking any active resource under [key] without triggering reclamation. */
    public fun deactivate(key: CoreKey)

    /**
     * Returns the currently active [CoreEngineResource] for [key], or `null` if none is active or
     * if the tracked weak reference has been cleared.
     */
    public fun get(key: CoreKey): CoreEngineResource<*>?

    /** Stops any background reclamation worker and clears tracked references. */
    public fun shutdown()
}
