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

    public actual fun activate(key: CoreKey, resource: CoreEngineResource<*>) {
        val released =
            lock.withLock {
                val entry = ActiveEntry(key, resource, isActiveResourceRetentionAllowed)
                activeEngineResources.put(key, entry)?.reset()
                collectClearedEntriesLocked()
            }
        notifyReleased(released)
    }

    public actual fun deactivate(key: CoreKey) {
        val released =
            lock.withLock {
                activeEngineResources.remove(key)?.reset()
                collectClearedEntriesLocked()
            }
        notifyReleased(released)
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
            for (entry in activeEngineResources.values) {
                entry.reset()
            }
            activeEngineResources.clear()
        }
    }

    private fun collectClearedEntriesLocked(): List<Pair<CoreKey, CoreResource<*>>> {
        var released: MutableList<Pair<CoreKey, CoreResource<*>>>? = null
        val iterator = activeEngineResources.entries.iterator()
        while (iterator.hasNext()) {
            val mapEntry = iterator.next()
            val entry = mapEntry.value
            if (entry.get() == null) {
                iterator.remove()
                val retained = if (entry.isCacheable) entry.resource else null
                entry.resource = null
                if (retained != null) {
                    if (released == null) {
                        released = ArrayList()
                    }
                    released.add(entry.key to retained)
                }
            }
        }
        return released ?: emptyList()
    }

    private fun notifyReleased(released: List<Pair<CoreKey, CoreResource<*>>>) {
        for ((key, retained) in released) {
            val newResource =
                CoreEngineResource(
                    resource = retained,
                    isMemoryCacheable = true,
                    isRecyclable = false,
                    key = key,
                    listener = listener,
                )
            listener.onResourceReleased(key, newResource)
        }
    }

    @OptIn(ExperimentalNativeApi::class)
    private class ActiveEntry(
        val key: CoreKey,
        referent: CoreEngineResource<*>,
        isActiveResourceRetentionAllowed: Boolean,
    ) {
        private val weakRef = WeakReference(referent)
        val isCacheable: Boolean = referent.isMemoryCacheable
        var resource: CoreResource<*>? =
            if (referent.isMemoryCacheable && isActiveResourceRetentionAllowed) {
                referent.resource
            } else {
                null
            }

        fun get(): CoreEngineResource<*>? = weakRef.get()

        fun reset() {
            resource = null
            weakRef.clear()
        }
    }
}
