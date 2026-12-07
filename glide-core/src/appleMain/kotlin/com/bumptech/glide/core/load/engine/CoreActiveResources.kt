package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreKey
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.WeakReference

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
public actual class CoreActiveResources
actual constructor(
    private val isActiveResourceRetentionAllowed: Boolean,
    private val listener: CoreEngineResource.ResourceListener,
) {
    private val lock = ReentrantLock()
    private val activeEngineResources = HashMap<CoreKey, ActiveEntry>()
    private val inFlightReclaims = HashMap<CoreKey, ReclaimTicket>()

    public actual fun activate(key: CoreKey, resource: CoreEngineResource<*>) {
        val released =
            lock.withLock {
                val entry = ActiveEntry(key, resource, isActiveResourceRetentionAllowed)
                activateActiveEntry(
                    key = key,
                    resource = resource,
                    newEntry = entry,
                    activeEngineResources = activeEngineResources,
                    inFlightReclaims = inFlightReclaims,
                    getEntryResource = { it.get() },
                    onDeactivatePrevious = { it.markDeactivated() },
                    onSupersedePrevious = { it.markSuperseded() },
                )
                collectClearedEntriesLocked()
            }
        notifyReleased(released)
    }

    public actual fun deactivate(key: CoreKey) {
        val released =
            lock.withLock {
                deactivateActiveEntry(
                    key = key,
                    activeEngineResources = activeEngineResources,
                    inFlightReclaims = inFlightReclaims,
                    onDeactivate = { it.markDeactivated() },
                )
                collectClearedEntriesLocked()
            }
        notifyReleased(released)
    }

    internal actual fun deactivateIfCurrent(
        key: CoreKey,
        resource: CoreEngineResource<*>,
    ): ActiveDeactivationOutcome =
        lock.withLock {
            deactivateIfCurrentEntry(
                key = key,
                resource = resource,
                activeEngineResources = activeEngineResources,
                inFlightReclaims = inFlightReclaims,
                onDeactivate = { it.markDeactivated() },
            )
        }

    public actual fun get(key: CoreKey): CoreEngineResource<*>? {
        var found: CoreEngineResource<*>? = null
        val released =
            lock.withLock {
                val entry = activeEngineResources[key]
                if (entry != null) {
                    found = entry.get()
                }
                collectClearedEntriesLocked()
            }
        notifyReleased(released)
        return found
    }

    public actual fun shutdown() {
        lock.withLock {
            clearAllActiveEntries(
                activeEngineResources = activeEngineResources,
                inFlightReclaims = inFlightReclaims,
                onDeactivate = { it.markDeactivated() },
            )
        }
    }

    private fun collectClearedEntriesLocked(): List<ReclaimedEntry> {
        var released: MutableList<ReclaimedEntry>? = null
        val iterator = activeEngineResources.entries.iterator()
        while (iterator.hasNext()) {
            val mapEntry = iterator.next()
            val entry = mapEntry.value
            if (entry.get() == null) {
                iterator.remove()
                val retained = if (entry.isCacheable) entry.resource else null
                entry.reset()
                if (retained != null) {
                    val ticket = ReclaimTicket()
                    inFlightReclaims[entry.key] = ticket
                    if (released == null) {
                        released = ArrayList()
                    }
                    released.add(ReclaimedEntry(entry.key, retained, ticket))
                }
            }
        }
        return released ?: emptyList()
    }

    private fun notifyReleased(released: List<ReclaimedEntry>) {
        if (released.isEmpty()) {
            return
        }
        try {
            for (item in released) {
                val newResource =
                    CoreEngineResource(
                        resource = item.retained,
                        isMemoryCacheable = true,
                        isRecyclable = false,
                        key = item.key,
                        listener = listener,
                    )
                newResource.activeResourceToken = item.ticket
                listener.onResourceReleased(item.key, newResource)
            }
        } finally {
            lock.withLock {
                for (item in released) {
                    if (inFlightReclaims[item.key] === item.ticket) {
                        inFlightReclaims.remove(item.key)
                    }
                }
            }
        }
    }

    private class ReclaimedEntry(
        val key: CoreKey,
        val retained: CoreResource<*>,
        val ticket: ReclaimTicket,
    )

    @OptIn(ExperimentalNativeApi::class)
    private class ActiveEntry(
        val key: CoreKey,
        referent: CoreEngineResource<*>,
        isActiveResourceRetentionAllowed: Boolean,
    ) : ActiveResourceEntry {
        private val weakRef = WeakReference(referent)
        override var state: ActiveEntryState = ActiveEntryState.ACTIVE
        val isCacheable: Boolean = referent.isMemoryCacheable
        var resource: CoreResource<*>? =
            if (referent.isMemoryCacheable && isActiveResourceRetentionAllowed) {
                referent.resource
            } else {
                null
            }

        fun get(): CoreEngineResource<*>? = weakRef.get()

        fun markDeactivated() {
            state = ActiveEntryState.DEACTIVATED
            reset()
        }

        fun markSuperseded() {
            state = ActiveEntryState.SUPERSEDED
            reset()
        }

        fun reset() {
            resource = null
            weakRef.clear()
        }
    }
}
