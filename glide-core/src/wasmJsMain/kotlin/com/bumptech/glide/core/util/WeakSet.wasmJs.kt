@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.core.util

import com.bumptech.glide.core.request.CoreErrorRequestCoordinator
import com.bumptech.glide.core.request.CoreSingleRequest
import com.bumptech.glide.core.request.CoreThumbnailRequestCoordinator
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.JsReference
import kotlin.js.get
import kotlin.js.js
import kotlin.js.toJsReference
import kotlin.js.unsafeCast

private fun jsCreateWeakRef(target: JsAny): JsAny = js("new WeakRef(target)")

private fun jsDerefWeakRef(weakRef: JsAny): JsAny? = js("weakRef.deref() ?? null")

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
public actual class WeakSet<T : Any> actual constructor() {
    private val entries = ArrayList<JsAny>()

    public actual fun add(element: T): Boolean {
        var alreadyPresent = false
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val value = deref(iterator.next())
            if (value == null) {
                iterator.remove()
            } else if (value == element) {
                alreadyPresent = true
            }
        }
        if (alreadyPresent) {
            return false
        }
        entries.add(jsCreateWeakRef(anchorJsReference(element)))
        return true
    }

    public actual fun remove(element: T): Boolean {
        var removed = false
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val value = deref(iterator.next())
            if (value == null) {
                iterator.remove()
            } else if (value == element) {
                iterator.remove()
                removed = true
            }
        }
        return removed
    }

    public actual fun contains(element: T): Boolean {
        var found = false
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val value = deref(iterator.next())
            if (value == null) {
                iterator.remove()
            } else if (value == element) {
                found = true
            }
        }
        return found
    }

    public actual fun clear() {
        entries.clear()
    }

    public actual fun snapshot(): List<T> {
        val result = ArrayList<T>(entries.size)
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val value = deref(iterator.next())
            if (value == null) {
                iterator.remove()
            } else {
                result.add(value)
            }
        }
        return result
    }

    public actual val size: Int
        get() {
            compact()
            return entries.size
        }

    public actual fun isEmpty(): Boolean {
        compact()
        return entries.isEmpty()
    }

    private fun compact() {
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            if (deref(iterator.next()) == null) {
                iterator.remove()
            }
        }
    }

    private fun deref(weakRef: JsAny): T? {
        val raw = jsDerefWeakRef(weakRef) ?: return null
        return raw.unsafeCast<JsReference<T>>().get()
    }

    @Suppress("UNCHECKED_CAST")
    private fun anchorJsReference(element: T): JsReference<T> =
        when (element) {
            is CoreSingleRequest<*, *> -> {
                val existing = element.platformWeakRefAnchor as? JsWeakAnchor<T>
                existing?.jsRef
                    ?: element.toJsReference().also {
                        element.platformWeakRefAnchor = JsWeakAnchor(it)
                    }
            }
            is CoreErrorRequestCoordinator -> {
                val existing = element.platformWeakRefAnchor as? JsWeakAnchor<T>
                existing?.jsRef
                    ?: element.toJsReference().also {
                        element.platformWeakRefAnchor = JsWeakAnchor(it)
                    }
            }
            is CoreThumbnailRequestCoordinator -> {
                val existing = element.platformWeakRefAnchor as? JsWeakAnchor<T>
                existing?.jsRef
                    ?: element.toJsReference().also {
                        element.platformWeakRefAnchor = JsWeakAnchor(it)
                    }
            }
            else -> element.toJsReference()
        }

    private class JsWeakAnchor<T : Any>(val jsRef: JsReference<T>)
}
