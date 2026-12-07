@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.compose

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class WasmGlideLifecycleStateTest {
    @Test
    fun nodeEnvironmentSafeFallbackDoesNotCrashAndTracksCompositionLifecycle() {
        val observer = WasmVisibilityLifecycleObserver()
        assertTrue(observer.state.isStarted)
        assertTrue(observer.state.isClearScopeStarted)
        assertTrue(observer.state.isAnimationStarted)

        observer.onRemembered()
        assertTrue(observer.state.isStarted)

        observer.onForgotten()
        assertFalse(observer.state.isStarted)
        assertFalse(observer.state.isClearScopeStarted)
        assertFalse(observer.state.isAnimationStarted)

        observer.onRemembered()
        assertTrue(observer.state.isStarted)

        observer.onAbandoned()
        assertFalse(observer.state.isStarted)

        val recomposer = Recomposer(EmptyCoroutineContext)
        val composition = Composition(UnitApplier, recomposer)
        var composedState: GlideLifecycleState? = null
        try {
            composition.setContent { composedState = rememberGlideLifecycleState() }
            val state = assertNotNull(composedState)
            assertTrue(state.isStarted)
            composition.dispose()
            assertFalse(state.isStarted)
        } finally {
            composition.dispose()
            recomposer.cancel()
        }
    }

    @Test
    fun browserVisibilityTogglesOnVisibilityChangeAndRemovesStableListenerOnCleanup() {
        val fakeDoc = jsCreateFakeDocument("hidden")
        val observer = WasmVisibilityLifecycleObserver(document = fakeDoc)
        assertFalse(observer.state.isStarted)
        assertEquals(0, jsListenerCount(fakeDoc))

        observer.onRemembered()
        assertEquals(1, jsListenerCount(fakeDoc))
        assertFalse(observer.state.isStarted)

        // Calling onRemembered again must not register duplicate listeners.
        observer.onRemembered()
        assertEquals(1, jsListenerCount(fakeDoc))

        jsSetVisibilityAndDispatch(fakeDoc, "visible")
        assertTrue(observer.state.isStarted)
        assertTrue(observer.state.isStartedFlow.value)
        assertTrue(observer.state.isClearScopeStarted)
        assertTrue(observer.state.isAnimationStarted)

        jsSetVisibilityAndDispatch(fakeDoc, "hidden")
        assertFalse(observer.state.isStarted)
        assertFalse(observer.state.isStartedFlow.value)
        assertFalse(observer.state.isClearScopeStarted)
        assertFalse(observer.state.isAnimationStarted)

        jsSetVisibilityAndDispatch(fakeDoc, "visible")
        assertTrue(observer.state.isStarted)

        observer.onForgotten()
        assertEquals(0, jsListenerCount(fakeDoc))
        assertEquals(1, jsRemoveCount(fakeDoc))
        assertFalse(observer.state.isStarted)

        // Subsequent events after removal must not mutate state.
        jsSetVisibilityAndDispatch(fakeDoc, "visible")
        assertFalse(observer.state.isStarted)

        // Re-remembering attaches a fresh listener, and onAbandoned removes it deterministically.
        observer.onRemembered()
        assertEquals(1, jsListenerCount(fakeDoc))
        assertTrue(observer.state.isStarted)

        observer.onAbandoned()
        assertEquals(0, jsListenerCount(fakeDoc))
        assertEquals(2, jsRemoveCount(fakeDoc))
        assertFalse(observer.state.isStarted)
    }

    @Test
    fun compositionAbandonmentStopsStateSafelyInNodeEnvironment() {
        val recomposer = Recomposer(EmptyCoroutineContext)
        val composition = Composition(UnitApplier, recomposer)
        var captured: GlideLifecycleState? = null
        try {
            assertFailsWith<IllegalStateException> {
                composition.setContent {
                    captured = rememberGlideLifecycleState()
                    error("Simulated abandon")
                }
            }
            val state = assertNotNull(captured)
            assertFalse(state.isStarted)
        } finally {
            composition.dispose()
            recomposer.cancel()
        }
    }

    private object UnitApplier : AbstractApplier<Unit>(Unit) {
        override fun onClear() = Unit

        override fun insertBottomUp(index: Int, instance: Unit) = Unit

        override fun insertTopDown(index: Int, instance: Unit) = Unit

        override fun move(from: Int, to: Int, count: Int) = Unit

        override fun remove(index: Int, count: Int) = Unit
    }
}

private fun jsCreateFakeDocument(initialVisibility: String): JsAny =
    js(
        """({
            visibilityState: initialVisibility,
            _listeners: [],
            _removeCount: 0,
            addEventListener(type, listener) {
                if (type === 'visibilitychange' && !this._listeners.includes(listener)) {
                    this._listeners.push(listener);
                }
            },
            removeEventListener(type, listener) {
                if (type === 'visibilitychange') {
                    const idx = this._listeners.indexOf(listener);
                    if (idx >= 0) {
                        this._listeners.splice(idx, 1);
                        this._removeCount += 1;
                    }
                }
            },
            dispatchVisibilityChange() {
                for (const fn of [...this._listeners]) {
                    fn({ type: 'visibilitychange' });
                }
            }
        })"""
    )

private fun jsListenerCount(doc: JsAny): Int = js("doc._listeners.length | 0")

private fun jsRemoveCount(doc: JsAny): Int = js("doc._removeCount | 0")

private fun jsSetVisibilityAndDispatch(doc: JsAny, newState: String): Unit =
    js("{ doc.visibilityState = newState; doc.dispatchVisibilityChange(); }")
