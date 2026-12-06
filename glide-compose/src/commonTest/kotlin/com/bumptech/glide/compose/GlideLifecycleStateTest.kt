package com.bumptech.glide.compose

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GlideLifecycleStateTest {
    @Test
    fun initialState_defaultsToStartedAndCanStartStopped() {
        val started = GlideLifecycleState()
        assertEquals(GlideLifecycleStatus.STARTED, started.status)
        assertTrue(started.isStarted)
        assertTrue(started.isStartedFlow.value)

        val stopped = GlideLifecycleState(GlideLifecycleStatus.STOPPED)
        assertEquals(GlideLifecycleStatus.STOPPED, stopped.status)
        assertFalse(stopped.isStarted)
        assertFalse(stopped.isStartedFlow.value)
    }

    @Test
    fun transitions_updateStatusIsStartedAndFlowSynchronously() {
        val state = GlideLifecycleState(GlideLifecycleStatus.STOPPED)
        state.start()
        assertEquals(GlideLifecycleStatus.STARTED, state.status)
        assertTrue(state.isStarted)
        assertTrue(state.isStartedFlow.value)

        state.stop()
        assertEquals(GlideLifecycleStatus.STOPPED, state.status)
        assertFalse(state.isStarted)
        assertFalse(state.isStartedFlow.value)

        state.setStatus(GlideLifecycleStatus.STARTED)
        assertTrue(state.isStarted)
        assertTrue(state.isStartedFlow.value)
    }

    @Test
    fun compositionLifecycleObserver_tracksRememberedForgottenAndAbandoned() {
        val observer =
            CompositionGlideLifecycleObserver(GlideLifecycleState(GlideLifecycleStatus.STOPPED))
        assertFalse(observer.state.isStarted)

        observer.onRemembered()
        assertTrue(observer.state.isStarted)

        observer.onForgotten()
        assertFalse(observer.state.isStarted)

        observer.onRemembered()
        assertTrue(observer.state.isStarted)

        observer.onAbandoned()
        assertFalse(observer.state.isStarted)
    }
}
