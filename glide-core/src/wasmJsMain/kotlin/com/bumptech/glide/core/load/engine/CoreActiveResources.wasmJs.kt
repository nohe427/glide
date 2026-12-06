@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.load.CoreKey
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.JsReference
import kotlin.js.get
import kotlin.js.js
import kotlin.js.toJsReference
import kotlin.js.unsafeCast

private fun jsCreateWeakRef(target: JsAny): JsAny = js("new WeakRef(target)")

private fun jsDerefWeakRef(weakRef: JsAny): JsAny? = js("weakRef.deref() ?? null")

private fun jsHasFinalizationRegistry(): Boolean = js("typeof FinalizationRegistry !== 'undefined'")

private fun jsCreateFinalizationRegistry(callback: (Int) -> Unit): JsAny =
    js("new FinalizationRegistry((tokenId) => callback(tokenId))")

private fun jsRegisterFinalizer(
    registry: JsAny,
    target: JsAny,
    tokenId: Int,
    unregisterToken: JsAny,
): Unit = js("registry.register(target, tokenId, unregisterToken)")

private fun jsUnregisterFinalizer(registry: JsAny, unregisterToken: JsAny): Unit =
    js("registry.unregister(unregisterToken)")

private fun jsCreateUnregisterToken(): JsAny = js("({})")

private class JsWeakAnchor(val jsRef: JsReference<CoreEngineResource<*>>)

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
public actual class CoreActiveResources
actual constructor(
    private val isActiveResourceRetentionAllowed: Boolean,
    private val listener: CoreEngineResource.ResourceListener,
) {
    private val activeEngineResources = HashMap<CoreKey, ActiveEntry>()
    private val entriesByToken = HashMap<Int, ActiveEntry>()
    private var nextTokenId: Int = 1
    private var isShutdown: Boolean = false

    private val finalizationRegistry: JsAny? =
        if (jsHasFinalizationRegistry()) {
            jsCreateFinalizationRegistry(::onFinalized)
        } else {
            null
        }

    public actual fun activate(key: CoreKey, resource: CoreEngineResource<*>) {
        val existing = activeEngineResources.remove(key)
        if (existing != null) {
            resetEntry(existing)
        }

        val anchor =
            (resource.platformWeakRefAnchor as? JsWeakAnchor)
                ?: JsWeakAnchor(resource.toJsReference()).also {
                    resource.platformWeakRefAnchor = it
                }
        val tokenId = nextTokenId++
        val unregisterToken = jsCreateUnregisterToken()
        val entry =
            ActiveEntry(
                key = key,
                tokenId = tokenId,
                weakRef = jsCreateWeakRef(anchor.jsRef),
                unregisterToken = unregisterToken,
                isCacheable = resource.isMemoryCacheable,
                resource =
                    if (resource.isMemoryCacheable && isActiveResourceRetentionAllowed) {
                        resource.resource
                    } else {
                        null
                    },
            )
        activeEngineResources[key] = entry
        entriesByToken[tokenId] = entry
        finalizationRegistry?.let { registry ->
            jsRegisterFinalizer(registry, anchor.jsRef, tokenId, unregisterToken)
        }

        val cleared = collectClearedEntries()
        notifyReleased(cleared)
    }

    public actual fun deactivate(key: CoreKey) {
        val removed = activeEngineResources.remove(key)
        if (removed != null) {
            resetEntry(removed)
        }
        val cleared = collectClearedEntries()
        notifyReleased(cleared)
    }

    public actual fun get(key: CoreKey): CoreEngineResource<*>? {
        val entry = activeEngineResources[key]
        val found = entry?.deref()
        val cleared = collectClearedEntries()
        notifyReleased(cleared)
        return found
    }

    public actual fun shutdown() {
        isShutdown = true
        val allEntries = activeEngineResources.values.toList()
        activeEngineResources.clear()
        entriesByToken.clear()
        for (entry in allEntries) {
            resetEntry(entry)
        }
    }

    private fun onFinalized(tokenId: Int) {
        if (isShutdown) {
            return
        }
        val entry = entriesByToken.remove(tokenId) ?: return
        if (activeEngineResources[entry.key] === entry) {
            activeEngineResources.remove(entry.key)
        }
        val retained = if (entry.isCacheable) entry.resource else null
        entry.resource = null
        if (retained != null) {
            notifySingleReleased(entry.key, retained)
        }
    }

    private fun collectClearedEntries(): List<Pair<CoreKey, CoreResource<*>>> {
        var released: MutableList<Pair<CoreKey, CoreResource<*>>>? = null
        val iterator = activeEngineResources.entries.iterator()
        while (iterator.hasNext()) {
            val mapEntry = iterator.next()
            val entry = mapEntry.value
            if (entry.deref() == null) {
                iterator.remove()
                entriesByToken.remove(entry.tokenId)
                finalizationRegistry?.let { jsUnregisterFinalizer(it, entry.unregisterToken) }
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

    private fun resetEntry(entry: ActiveEntry) {
        entriesByToken.remove(entry.tokenId)
        finalizationRegistry?.let { jsUnregisterFinalizer(it, entry.unregisterToken) }
        entry.resource = null
    }

    private fun notifyReleased(released: List<Pair<CoreKey, CoreResource<*>>>) {
        for ((key, retained) in released) {
            notifySingleReleased(key, retained)
        }
    }

    private fun notifySingleReleased(key: CoreKey, retained: CoreResource<*>) {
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

    private class ActiveEntry(
        val key: CoreKey,
        val tokenId: Int,
        val weakRef: JsAny,
        val unregisterToken: JsAny,
        val isCacheable: Boolean,
        var resource: CoreResource<*>?,
    ) {
        fun deref(): CoreEngineResource<*>? {
            val raw = jsDerefWeakRef(weakRef) ?: return null
            return raw.unsafeCast<JsReference<CoreEngineResource<*>>>().get()
        }
    }
}
