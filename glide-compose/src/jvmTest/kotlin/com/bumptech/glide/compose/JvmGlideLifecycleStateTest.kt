package com.bumptech.glide.compose

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers

class JvmGlideLifecycleStateTest {
    @Test
    fun headlessFallbackHandlesNullAwtWindowAndNullWindowInfoSafely() {
        if (isJvmHeadless()) {
            assertNull(resolveActiveAwtWindowIfHeadlessSafe())
        }

        val observer = JvmGlideLifecycleObserver(windowInfo = null, awtWindow = null)
        assertTrue(observer.state.isStarted)
        assertTrue(observer.state.isClearScopeStarted)
        assertTrue(observer.state.isAnimationStarted)

        observer.onRemembered()
        assertTrue(observer.state.isStarted)
        assertTrue(observer.state.isClearScopeStarted)
        assertTrue(observer.state.isAnimationStarted)

        observer.onForgotten()
        assertFalse(observer.state.isStarted)
        assertFalse(observer.state.isClearScopeStarted)
        assertFalse(observer.state.isAnimationStarted)

        observer.onRemembered()
        assertTrue(observer.state.isStarted)

        observer.onAbandoned()
        assertFalse(observer.state.isStarted)
        assertFalse(observer.state.isClearScopeStarted)
        assertFalse(observer.state.isAnimationStarted)
    }

    @Test
    fun rememberGlideLifecycleStateObservesWindowFocusChangesAndCleansUpOnDispose() {
        val windowInfo = FakeWindowInfo(initialFocused = true)
        var capturedState: GlideLifecycleState? = null
        val mounted = mountComposition {
            CompositionLocalProvider(LocalWindowInfo provides windowInfo) {
                capturedState = rememberGlideLifecycleState()
            }
        }
        val state = assertNotNull(capturedState)
        try {
            assertEquals(GlideLifecycleStatus.STARTED, state.status)
            assertTrue(state.isStarted)
            assertTrue(state.isStartedFlow.value)
            assertTrue(state.isClearScopeStarted)
            assertTrue(state.isAnimationStarted)

            Snapshot.withMutableSnapshot { windowInfo.focused = false }
            assertFalse(state.isStarted)
            assertFalse(state.isStartedFlow.value)
            assertFalse(state.isClearScopeStarted)
            assertFalse(state.isAnimationStarted)

            Snapshot.withMutableSnapshot { windowInfo.focused = true }
            assertTrue(state.isStarted)
            assertTrue(state.isStartedFlow.value)
            assertTrue(state.isClearScopeStarted)
            assertTrue(state.isAnimationStarted)
        } finally {
            mounted.dispose()
        }

        // After disposal, observer must be detached and state must remain STOPPED.
        assertFalse(state.isStarted)
        assertFalse(state.isClearScopeStarted)
        assertFalse(state.isAnimationStarted)

        Snapshot.withMutableSnapshot { windowInfo.focused = false }
        Snapshot.withMutableSnapshot { windowInfo.focused = true }
        assertFalse(state.isStarted)
        assertFalse(state.isClearScopeStarted)
        assertFalse(state.isAnimationStarted)
    }

    @Test
    fun rememberGlideLifecycleStateUnfocusedInitialWindowAndAbandonedCleanup() {
        val unfocusedWindow = FakeWindowInfo(initialFocused = false)
        var initialUnfocusedState: GlideLifecycleState? = null
        val mounted = mountComposition {
            CompositionLocalProvider(LocalWindowInfo provides unfocusedWindow) {
                initialUnfocusedState = rememberGlideLifecycleState()
            }
        }
        try {
            val state = assertNotNull(initialUnfocusedState)
            assertFalse(state.isStarted)
            assertFalse(state.isClearScopeStarted)
            assertFalse(state.isAnimationStarted)

            Snapshot.withMutableSnapshot { unfocusedWindow.focused = true }
            assertTrue(state.isStarted)
        } finally {
            mounted.dispose()
        }

        val abandonedWindow = FakeWindowInfo(initialFocused = true)
        var abandonedState: GlideLifecycleState? = null
        assertFailsWith<IllegalStateException> {
            mountComposition {
                CompositionLocalProvider(LocalWindowInfo provides abandonedWindow) {
                    abandonedState = rememberGlideLifecycleState()
                    error("Simulated abandon")
                }
            }
        }
        val stopped = assertNotNull(abandonedState)
        assertFalse(stopped.isStarted)
        assertFalse(stopped.isClearScopeStarted)
        assertFalse(stopped.isAnimationStarted)

        Snapshot.withMutableSnapshot { abandonedWindow.focused = false }
        Snapshot.withMutableSnapshot { abandonedWindow.focused = true }
        assertFalse(stopped.isStarted)
    }

    private class FakeWindowInfo(initialFocused: Boolean) : WindowInfo {
        var focused: Boolean by mutableStateOf(initialFocused)

        override val isWindowFocused: Boolean
            get() = focused
    }

    private fun mountComposition(content: @Composable () -> Unit): MountedComposition {
        val recomposer = Recomposer(Dispatchers.Unconfined)
        val composition = Composition(UnitApplier, recomposer)
        var succeeded = false
        try {
            composition.setContent(content)
            succeeded = true
        } finally {
            if (!succeeded) {
                composition.dispose()
                recomposer.cancel()
            }
        }
        return MountedComposition(composition, recomposer)
    }

    private class MountedComposition(
        private val composition: Composition,
        private val recomposer: Recomposer,
    ) {
        fun dispose() {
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
