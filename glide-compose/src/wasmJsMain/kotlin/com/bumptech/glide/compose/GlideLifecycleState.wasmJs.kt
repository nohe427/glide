@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.remember
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js

@Composable
public actual fun rememberGlideLifecycleState(): GlideLifecycleState =
    remember { WasmVisibilityLifecycleObserver() }.state

internal class WasmVisibilityLifecycleObserver(
    private val document: JsAny? = jsDefaultDocument(),
    val state: GlideLifecycleState = GlideLifecycleState(readDocumentVisibilityStatus(document)),
) : RememberObserver {
    private var listenerToken: JsAny? = null

    override fun onRemembered() {
        val targetDocument = document
        if (targetDocument == null) {
            state.start()
            return
        }
        state.setStatus(readDocumentVisibilityStatus(targetDocument))
        if (listenerToken == null) {
            val token = jsCreateVisibilityChangeListener {
                state.setStatus(readDocumentVisibilityStatus(targetDocument))
            }
            jsAddVisibilityChangeListener(targetDocument, token)
            listenerToken = token
        }
    }

    override fun onForgotten() {
        unregisterListener()
        state.stop()
    }

    override fun onAbandoned() {
        unregisterListener()
        state.stop()
    }

    private fun unregisterListener() {
        val targetDocument = document ?: return
        val token = listenerToken ?: return
        listenerToken = null
        jsRemoveVisibilityChangeListener(targetDocument, token)
    }
}

private fun readDocumentVisibilityStatus(document: JsAny?): GlideLifecycleStatus =
    if (document == null || jsIsDocumentVisible(document)) {
        GlideLifecycleStatus.STARTED
    } else {
        GlideLifecycleStatus.STOPPED
    }

private fun jsDefaultDocument(): JsAny? =
    js(
        """{
            try {
                const doc = typeof document !== 'undefined'
                    ? document
                    : (typeof globalThis !== 'undefined' ? globalThis.document : undefined);
                if (doc !== undefined &&
                    doc !== null &&
                    typeof doc.addEventListener === 'function' &&
                    typeof doc.removeEventListener === 'function') {
                    return doc;
                }
                return null;
            } catch (_e) {
                return null;
            }
        }"""
    )

private fun jsIsDocumentVisible(document: JsAny): Boolean =
    js(
        """{
            try {
                const state = document.visibilityState;
                return state === undefined || state === null || String(state) === 'visible';
            } catch (_e) {
                return true;
            }
        }"""
    )

private fun jsCreateVisibilityChangeListener(onVisibilityChange: () -> Unit): JsAny =
    js("() => { onVisibilityChange(); }")

private fun jsAddVisibilityChangeListener(document: JsAny, listener: JsAny): Unit =
    js("{ document.addEventListener('visibilitychange', listener); }")

private fun jsRemoveVisibilityChangeListener(document: JsAny, listener: JsAny): Unit =
    js("{ document.removeEventListener('visibilitychange', listener); }")
