@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.core.util

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.JsReference
import kotlin.js.get
import kotlin.js.js
import kotlin.js.toJsReference
import kotlin.js.unsafeCast

private fun jsCreateWeakRef(target: JsAny): JsAny = js("new WeakRef(target)")

private fun jsDerefWeakRef(weakRef: JsAny): JsAny? = js("weakRef.deref() ?? null")

private fun jsCanHoldWeakly(target: JsAny): Boolean =
    js("(typeof target === 'object' && target !== null) || typeof target === 'function'")

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
public actual class WeakSet<T : Any> actual constructor() {
    // Kotlin/Wasm `toJsReference()` compiles to `extern.convert_any`, exposing the underlying
    // WasmGC heap reference directly as an identity-preserving `externref` (`JsReference<T>`)
    // without allocating an intermediate JS wrapper object. Storing `WeakRef(jsRef)` therefore
    // tracks every `T : Any` uniformly (targets, custom requests, coordinators, and arbitrary
    // objects) until the WasmGC/JS unified collector reclaims the element itself.
    private val entries = ArrayList<JsAny>()

    // Defensive fallback if any future Kotlin/Wasm representation yields a non-object `externref`
    // (such as an unboxed JS primitive) that JS `WeakRef` rejects.
    private var strongFallbackEntries: ArrayList<T>? = null

    public actual fun add(element: T): Boolean {
        var alreadyPresent = false
        forEachLiveWeakEntry { value, _ ->
            if (value == element) {
                alreadyPresent = true
            }
        }
        if (strongFallbackEntries?.any { it == element } == true) {
            alreadyPresent = true
        }
        if (alreadyPresent) {
            return false
        }
        val jsRef = element.toJsReference()
        if (jsCanHoldWeakly(jsRef)) {
            entries.add(jsCreateWeakRef(jsRef))
        } else {
            val fallback =
                strongFallbackEntries ?: ArrayList<T>().also { strongFallbackEntries = it }
            fallback.add(element)
        }
        return true
    }

    public actual fun remove(element: T): Boolean {
        var removed = false
        forEachLiveWeakEntry { value, iterator ->
            if (value == element) {
                iterator.remove()
                removed = true
            }
        }
        val fallback = strongFallbackEntries
        if (fallback != null) {
            val fallbackIterator = fallback.iterator()
            while (fallbackIterator.hasNext()) {
                if (fallbackIterator.next() == element) {
                    fallbackIterator.remove()
                    removed = true
                }
            }
            if (fallback.isEmpty()) {
                strongFallbackEntries = null
            }
        }
        return removed
    }

    public actual fun contains(element: T): Boolean {
        var found = false
        forEachLiveWeakEntry { value, _ ->
            if (value == element) {
                found = true
            }
        }
        return found || strongFallbackEntries?.any { it == element } == true
    }

    public actual fun clear() {
        entries.clear()
        strongFallbackEntries = null
    }

    public actual fun snapshot(): List<T> {
        val fallback = strongFallbackEntries
        val result = ArrayList<T>(entries.size + (fallback?.size ?: 0))
        forEachLiveWeakEntry { value, _ -> result.add(value) }
        if (fallback != null) {
            result.addAll(fallback)
        }
        return result
    }

    public actual val size: Int
        get() {
            compact()
            return entries.size + (strongFallbackEntries?.size ?: 0)
        }

    public actual fun isEmpty(): Boolean {
        compact()
        return entries.isEmpty() && strongFallbackEntries.isNullOrEmpty()
    }

    private fun compact() {
        forEachLiveWeakEntry { _, _ -> }
    }

    private inline fun forEachLiveWeakEntry(onLive: (T, MutableIterator<JsAny>) -> Unit) {
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val value = deref(iterator.next())
            if (value == null) {
                iterator.remove()
            } else {
                onLive(value, iterator)
            }
        }
    }

    private fun deref(weakRef: JsAny): T? {
        val raw = jsDerefWeakRef(weakRef) ?: return null
        return raw.unsafeCast<JsReference<T>>().get()
    }
}
