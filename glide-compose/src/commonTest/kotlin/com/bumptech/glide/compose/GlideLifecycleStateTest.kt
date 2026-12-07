package com.bumptech.glide.compose

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

class GlideLifecycleStateTest {
    @Test
    fun initialState_defaultsToStartedAndCanStartStopped() {
        val started = GlideLifecycleState()
        assertEquals(GlideLifecycleStatus.STARTED, started.status)
        assertTrue(started.isStarted)
        assertTrue(started.isStartedFlow.value)
        assertTrue(started.isClearScopeStarted)
        assertTrue(started.isClearScopeStartedFlow.value)
        assertTrue(started.isAnimationStarted)
        assertTrue(started.isAnimationStartedFlow.value)

        val stopped = GlideLifecycleState(GlideLifecycleStatus.STOPPED)
        assertEquals(GlideLifecycleStatus.STOPPED, stopped.status)
        assertFalse(stopped.isStarted)
        assertFalse(stopped.isStartedFlow.value)
        assertFalse(stopped.isClearScopeStarted)
        assertFalse(stopped.isClearScopeStartedFlow.value)
        assertFalse(stopped.isAnimationStarted)
        assertFalse(stopped.isAnimationStartedFlow.value)
    }

    @Test
    fun transitions_updateStatusIsStartedAndFlowSynchronously() {
        val state = GlideLifecycleState(GlideLifecycleStatus.STOPPED)
        state.start()
        assertEquals(GlideLifecycleStatus.STARTED, state.status)
        assertTrue(state.isStarted)
        assertTrue(state.isStartedFlow.value)
        assertTrue(state.isClearScopeStarted)
        assertTrue(state.isClearScopeStartedFlow.value)
        assertTrue(state.isAnimationStarted)
        assertTrue(state.isAnimationStartedFlow.value)

        state.stop()
        assertEquals(GlideLifecycleStatus.STOPPED, state.status)
        assertFalse(state.isStarted)
        assertFalse(state.isStartedFlow.value)
        assertFalse(state.isClearScopeStarted)
        assertFalse(state.isClearScopeStartedFlow.value)
        assertFalse(state.isAnimationStarted)
        assertFalse(state.isAnimationStartedFlow.value)

        state.setStatus(GlideLifecycleStatus.STARTED)
        assertTrue(state.isStarted)
        assertTrue(state.isStartedFlow.value)
        assertTrue(state.isClearScopeStarted)
        assertTrue(state.isAnimationStarted)
    }

    @Test
    fun independentSignals_updateClearScopeAndAnimationSeparately() = runTest {
        val state = GlideLifecycleState(GlideLifecycleStatus.STARTED)
        val clearScopeEmissions = mutableListOf<Boolean>()
        val animationEmissions = mutableListOf<Boolean>()
        val clearJob =
            launch(start = CoroutineStart.UNDISPATCHED) {
                state.isClearScopeStartedFlow
                    .take(EXPECTED_FLOW_EMISSION_COUNT)
                    .toList(clearScopeEmissions)
            }
        val animJob =
            launch(start = CoroutineStart.UNDISPATCHED) {
                state.isAnimationStartedFlow
                    .take(EXPECTED_FLOW_EMISSION_COUNT)
                    .toList(animationEmissions)
            }
        assertEquals(listOf(true), clearScopeEmissions)
        assertEquals(listOf(true), animationEmissions)

        state.setAnimationStatus(GlideLifecycleStatus.STOPPED)
        testScheduler.runCurrent()
        assertTrue(state.isClearScopeStarted)
        assertTrue(state.isClearScopeStartedFlow.value)
        assertFalse(state.isAnimationStarted)
        assertFalse(state.isAnimationStartedFlow.value)
        assertFalse(state.isStarted)
        assertFalse(state.isStartedFlow.value)
        assertEquals(GlideLifecycleStatus.STOPPED, state.status)

        state.setAnimationStatus(GlideLifecycleStatus.STARTED)
        testScheduler.runCurrent()
        assertTrue(state.isAnimationStarted)
        assertTrue(state.isStarted)

        state.setClearScopeStatus(GlideLifecycleStatus.STOPPED)
        testScheduler.runCurrent()
        assertFalse(state.isClearScopeStarted)
        assertFalse(state.isClearScopeStartedFlow.value)
        assertTrue(state.isAnimationStarted)
        assertTrue(state.isStarted)

        state.setClearScopeStatus(GlideLifecycleStatus.STARTED)
        testScheduler.runCurrent()
        assertTrue(state.isClearScopeStarted)

        clearJob.join()
        animJob.join()
        assertEquals(listOf(true, false, true), clearScopeEmissions)
        assertEquals(listOf(true, false, true), animationEmissions)
    }

    @Test
    fun compositionLifecycleObserver_tracksRememberedForgottenAndAbandoned() {
        val observer =
            CompositionGlideLifecycleObserver(GlideLifecycleState(GlideLifecycleStatus.STOPPED))
        assertFalse(observer.state.isStarted)
        assertFalse(observer.state.isClearScopeStarted)
        assertFalse(observer.state.isAnimationStarted)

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

    private companion object {
        private const val EXPECTED_FLOW_EMISSION_COUNT = 3
    }
}
