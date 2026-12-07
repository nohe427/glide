package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreKey
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
public actual class CoreActiveResources
actual constructor(
    private val isActiveResourceRetentionAllowed: Boolean,
    private val listener: CoreEngineResource.ResourceListener,
) {
    private val lock = ReentrantLock()
    private val activeEngineResources = HashMap<CoreKey, ResourceWeakReference>()
    private val inFlightReclaims = HashMap<CoreKey, ReclaimTicket>()
    private val resourceReferenceQueue = ReferenceQueue<CoreEngineResource<*>>()
    private val isShutdown = AtomicBoolean(false)

    private val reaperThread: Thread =
        Thread(::cleanReferenceQueue, REAPER_THREAD_NAME).apply {
            isDaemon = true
            start()
        }

    public actual fun activate(key: CoreKey, resource: CoreEngineResource<*>) {
        val toPut =
            ResourceWeakReference(
                key = key,
                referent = resource,
                queue = resourceReferenceQueue,
                isActiveResourceRetentionAllowed = isActiveResourceRetentionAllowed,
            )
        lock.withLock {
            activateActiveEntry(
                key = key,
                resource = resource,
                newEntry = toPut,
                activeEngineResources = activeEngineResources,
                inFlightReclaims = inFlightReclaims,
                getEntryResource = { it.get() },
                onDeactivatePrevious = { it.markDeactivated() },
                onSupersedePrevious = { it.markSuperseded() },
            )
        }
    }

    public actual fun deactivate(key: CoreKey) {
        lock.withLock {
            deactivateActiveEntry(
                key = key,
                activeEngineResources = activeEngineResources,
                inFlightReclaims = inFlightReclaims,
                onDeactivate = { it.markDeactivated() },
            )
        }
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
        var active: CoreEngineResource<*>? = null
        var clearedRef: ResourceWeakReference? = null
        lock.withLock {
            val activeRef = activeEngineResources[key]
            if (activeRef != null) {
                active = activeRef.get()
                if (active == null) {
                    clearedRef = activeRef
                }
            }
        }
        clearedRef?.let(::cleanupActiveReference)
        return active
    }

    public actual fun shutdown() {
        if (!isShutdown.compareAndSet(false, true)) {
            return
        }
        reaperThread.interrupt()
        lock.withLock {
            clearAllActiveEntries(
                activeEngineResources = activeEngineResources,
                inFlightReclaims = inFlightReclaims,
                onDeactivate = { it.markDeactivated() },
            )
        }
    }

    private fun cleanReferenceQueue() {
        configureActiveResourcesThreadPriority()
        while (!isShutdown.value) {
            try {
                val ref = resourceReferenceQueue.remove() as? ResourceWeakReference ?: continue
                cleanupActiveReference(ref)
            } catch (_: InterruptedException) {
                if (isShutdown.value) {
                    return
                }
                Thread.currentThread().interrupt()
            }
        }
    }

    private fun cleanupActiveReference(ref: ResourceWeakReference) {
        var retained: CoreResource<*>? = null
        var ticket: ReclaimTicket? = null
        lock.withLock {
            if (activeEngineResources[ref.key] === ref) {
                activeEngineResources.remove(ref.key)
            }
            val candidate = if (ref.isCacheable && !isShutdown.value) ref.resource else null
            ref.reset()
            if (candidate != null) {
                val createdTicket = ReclaimTicket()
                inFlightReclaims[ref.key] = createdTicket
                retained = candidate
                ticket = createdTicket
            }
        }

        val retainedResource = retained ?: return
        val reclaimTicket = checkNotNull(ticket)
        val newResource =
            CoreEngineResource(
                resource = retainedResource,
                isMemoryCacheable = true,
                isRecyclable = false,
                key = ref.key,
                listener = listener,
            )
        newResource.activeResourceToken = reclaimTicket
        try {
            listener.onResourceReleased(ref.key, newResource)
        } finally {
            lock.withLock {
                if (inFlightReclaims[ref.key] === reclaimTicket) {
                    inFlightReclaims.remove(ref.key)
                }
            }
        }
    }

    private class ResourceWeakReference(
        val key: CoreKey,
        referent: CoreEngineResource<*>,
        queue: ReferenceQueue<CoreEngineResource<*>>,
        isActiveResourceRetentionAllowed: Boolean,
    ) : WeakReference<CoreEngineResource<*>>(referent, queue), ActiveResourceEntry {
        override var state: ActiveEntryState = ActiveEntryState.ACTIVE
        val isCacheable: Boolean = referent.isMemoryCacheable

        @Volatile
        var resource: CoreResource<*>? =
            if (referent.isMemoryCacheable && isActiveResourceRetentionAllowed) {
                referent.resource
            } else {
                null
            }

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
            clear()
        }
    }

    private companion object {
        private const val REAPER_THREAD_NAME = "glide-active-resources"
    }
}
