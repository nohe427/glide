package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.load.CoreKey

internal enum class ActiveDeactivationOutcome {
    DEACTIVATED,
    SUPERSEDED,
}

internal enum class ActiveEntryState {
    ACTIVE,
    DEACTIVATED,
    SUPERSEDED,
}

internal class ReclaimTicket {
    var isSuperseded: Boolean = false
}

internal interface ActiveResourceEntry {
    val state: ActiveEntryState
}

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
     * Deactivates [resource] under [key] only when [resource] is still the current active entry (or
     * current in-flight reaper reclaim), returning [ActiveDeactivationOutcome.SUPERSEDED] when a
     * newer activation has replaced it.
     */
    internal fun deactivateIfCurrent(
        key: CoreKey,
        resource: CoreEngineResource<*>,
    ): ActiveDeactivationOutcome

    /**
     * Returns the currently active [CoreEngineResource] for [key], or `null` if none is active or
     * if the tracked weak reference has been cleared.
     */
    public fun get(key: CoreKey): CoreEngineResource<*>?

    /** Stops any background reclamation worker and clears tracked references. */
    public fun shutdown()
}

@Suppress("LongParameterList")
internal fun <E : ActiveResourceEntry> activateActiveEntry(
    key: CoreKey,
    resource: CoreEngineResource<*>,
    newEntry: E,
    activeEngineResources: MutableMap<CoreKey, E>,
    inFlightReclaims: MutableMap<CoreKey, ReclaimTicket>,
    getEntryResource: (E) -> CoreEngineResource<*>?,
    onDeactivatePrevious: (E) -> Unit,
    onSupersedePrevious: (E) -> Unit,
) {
    val pendingTicket = inFlightReclaims.remove(key)
    if (pendingTicket != null) {
        pendingTicket.isSuperseded = true
    }
    val previous = activeEngineResources.put(key, newEntry)
    if (previous != null) {
        if (getEntryResource(previous) === resource) {
            onDeactivatePrevious(previous)
        } else {
            onSupersedePrevious(previous)
        }
    }
    resource.activeResourceToken = newEntry
}

internal fun <E : ActiveResourceEntry> deactivateActiveEntry(
    key: CoreKey,
    activeEngineResources: MutableMap<CoreKey, E>,
    inFlightReclaims: MutableMap<CoreKey, ReclaimTicket>,
    onDeactivate: (E) -> Unit,
) {
    val pendingTicket = inFlightReclaims.remove(key)
    if (pendingTicket != null) {
        pendingTicket.isSuperseded = true
    }
    val removed = activeEngineResources.remove(key)
    if (removed != null) {
        onDeactivate(removed)
    }
}

internal fun <E : ActiveResourceEntry> deactivateIfCurrentEntry(
    key: CoreKey,
    resource: CoreEngineResource<*>,
    activeEngineResources: MutableMap<CoreKey, E>,
    inFlightReclaims: MutableMap<CoreKey, ReclaimTicket>,
    onDeactivate: (E) -> Unit,
): ActiveDeactivationOutcome {
    val token = resource.activeResourceToken
    resource.activeResourceToken = null
    val currentEntry = activeEngineResources[key]

    return when {
        token is ReclaimTicket -> {
            val isCurrentReclaim =
                inFlightReclaims[key] === token && !token.isSuperseded && currentEntry == null
            if (isCurrentReclaim) {
                inFlightReclaims.remove(key)
                ActiveDeactivationOutcome.DEACTIVATED
            } else {
                ActiveDeactivationOutcome.SUPERSEDED
            }
        }
        token != null && currentEntry === token -> {
            activeEngineResources.remove(key)
            onDeactivate(currentEntry)
            ActiveDeactivationOutcome.DEACTIVATED
        }
        token != null -> {
            val wasSuperseded =
                (token as? ActiveResourceEntry)?.state == ActiveEntryState.SUPERSEDED
            if (wasSuperseded || currentEntry != null) {
                ActiveDeactivationOutcome.SUPERSEDED
            } else {
                ActiveDeactivationOutcome.DEACTIVATED
            }
        }
        currentEntry != null -> ActiveDeactivationOutcome.SUPERSEDED
        else -> ActiveDeactivationOutcome.DEACTIVATED
    }
}

internal fun <E : ActiveResourceEntry> clearAllActiveEntries(
    activeEngineResources: MutableMap<CoreKey, E>,
    inFlightReclaims: MutableMap<CoreKey, ReclaimTicket>,
    onDeactivate: (E) -> Unit,
) {
    for (entry in activeEngineResources.values) {
        onDeactivate(entry)
    }
    activeEngineResources.clear()
    for (ticket in inFlightReclaims.values) {
        ticket.isSuperseded = true
    }
    inFlightReclaims.clear()
}
