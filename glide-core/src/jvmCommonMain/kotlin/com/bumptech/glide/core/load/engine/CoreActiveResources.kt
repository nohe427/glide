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
        lock.withLock { activeEngineResources.put(key, toPut)?.reset() }
    }

    public actual fun deactivate(key: CoreKey) {
        lock.withLock { activeEngineResources.remove(key)?.reset() }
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
            for (ref in activeEngineResources.values) {
                ref.reset()
            }
            activeEngineResources.clear()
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
        val retained: CoreResource<*> =
            lock.withLock {
                if (activeEngineResources[ref.key] === ref) {
                    activeEngineResources.remove(ref.key)
                }
                val candidate = if (ref.isCacheable) ref.resource else null
                ref.resource = null
                candidate ?: return
            }

        val newResource =
            CoreEngineResource(
                resource = retained,
                isMemoryCacheable = true,
                isRecyclable = false,
                key = ref.key,
                listener = listener,
            )
        listener.onResourceReleased(ref.key, newResource)
    }

    private class ResourceWeakReference(
        val key: CoreKey,
        referent: CoreEngineResource<*>,
        queue: ReferenceQueue<CoreEngineResource<*>>,
        isActiveResourceRetentionAllowed: Boolean,
    ) : WeakReference<CoreEngineResource<*>>(referent, queue) {
        val isCacheable: Boolean = referent.isMemoryCacheable

        @Volatile
        var resource: CoreResource<*>? =
            if (referent.isMemoryCacheable && isActiveResourceRetentionAllowed) {
                referent.resource
            } else {
                null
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
