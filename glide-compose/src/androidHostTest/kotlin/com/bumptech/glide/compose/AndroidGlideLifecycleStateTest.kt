package com.bumptech.glide.compose

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.testing.TestLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidGlideLifecycleStateTest {
    private val appContext: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun findActivityLifecycleOwnerUnwrapsWrappersAndGuardsAgainstCycles() {
        val activityOwner = TestLifecycleOwner(Lifecycle.State.RESUMED, Dispatchers.Unconfined)
        val activity = LifecycleOwnerActivity(appContext, activityOwner)
        val wrapped = ContextWrapper(ContextWrapper(activity))
        assertSame(activity, wrapped.findActivityLifecycleOwner())

        val selfReferential = SelfReferentialContextWrapper(appContext)
        assertNull(selfReferential.findActivityLifecycleOwner())

        val hopC = MutableBaseContextWrapper(appContext)
        val hopB = MutableBaseContextWrapper(hopC)
        val hopA = MutableBaseContextWrapper(hopB)
        hopC.delegateBase = hopA
        assertNull(hopA.findActivityLifecycleOwner())

        val infiniteAllocating = InfiniteAllocatingContextWrapper(appContext)
        assertNull(infiniteAllocating.findActivityLifecycleOwner())
    }

    @Test
    fun rememberGlideLifecycleStateTracksActivityClearScopeIndependentlyFromChildAnimation() {
        val activityOwner = TestLifecycleOwner(Lifecycle.State.RESUMED, Dispatchers.Unconfined)
        val childOwner = TestLifecycleOwner(Lifecycle.State.CREATED, Dispatchers.Unconfined)
        val wrappedActivity = ContextWrapper(LifecycleOwnerActivity(appContext, activityOwner))

        var capturedState: GlideLifecycleState? = null
        val mounted = mountComposition {
            CompositionLocalProvider(
                LocalContext provides wrappedActivity,
                LocalLifecycleOwner provides childOwner,
            ) {
                capturedState = rememberGlideLifecycleState()
            }
        }
        try {
            val state = assertNotNull(capturedState)
            // Activity is RESUMED while child starts in CREATED: clearScope is STARTED,
            // animation is STOPPED (matching commit 6abfd41).
            assertTrue(state.isClearScopeStarted)
            assertTrue(state.isClearScopeStartedFlow.value)
            assertFalse(state.isAnimationStarted)
            assertFalse(state.isAnimationStartedFlow.value)
            assertFalse(state.isStarted)
            assertEquals(GlideLifecycleStatus.STOPPED, state.status)

            // Child starts -> animation starts too.
            childOwner.handleLifecycleEvent(Lifecycle.Event.ON_START)
            assertTrue(state.isClearScopeStarted)
            assertTrue(state.isAnimationStarted)
            assertTrue(state.isStarted)

            // Child stops while Activity stays RESUMED -> animation pauses, clearScope stays
            // STARTED.
            childOwner.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            assertTrue(state.isClearScopeStarted)
            assertTrue(state.isClearScopeStartedFlow.value)
            assertFalse(state.isAnimationStarted)
            assertFalse(state.isStarted)

            // Child starts again -> animation resumes.
            childOwner.handleLifecycleEvent(Lifecycle.Event.ON_START)
            assertTrue(state.isAnimationStarted)
            assertTrue(state.isStarted)

            // Enclosing Activity stops while child remains STARTED -> clearScope stops,
            // animation remains STARTED.
            activityOwner.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            assertFalse(state.isClearScopeStarted)
            assertFalse(state.isClearScopeStartedFlow.value)
            assertTrue(state.isAnimationStarted)
            assertTrue(state.isStarted)

            // Enclosing Activity restarts -> clearScope restarts.
            activityOwner.handleLifecycleEvent(Lifecycle.Event.ON_START)
            assertTrue(state.isClearScopeStarted)
            assertTrue(state.isClearScopeStartedFlow.value)
        } finally {
            mounted.dispose()
        }
    }

    @Test
    fun selfReferentialWrapperFallsBackToChildAndRemovesObserversOnDispose() {
        val childOwner = TestLifecycleOwner(Lifecycle.State.STARTED, Dispatchers.Unconfined)
        val selfReferential = SelfReferentialContextWrapper(appContext)
        val activityOwner = TestLifecycleOwner(Lifecycle.State.RESUMED, Dispatchers.Unconfined)
        val activityContext = LifecycleOwnerActivity(appContext, activityOwner)

        var fallbackState: GlideLifecycleState? = null
        val fallbackMounted = mountComposition {
            CompositionLocalProvider(
                LocalContext provides selfReferential,
                LocalLifecycleOwner provides childOwner,
            ) {
                fallbackState = rememberGlideLifecycleState()
            }
        }
        val state = assertNotNull(fallbackState)
        assertTrue(state.isClearScopeStarted)
        assertTrue(state.isAnimationStarted)
        assertEquals(2, childOwner.lifecycle.observerCount)

        childOwner.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        assertFalse(state.isClearScopeStarted)
        assertFalse(state.isAnimationStarted)

        fallbackMounted.dispose()
        assertEquals(0, childOwner.lifecycle.observerCount)

        // Verify distinct Activity + child observers are both removed on dispose and ignore events.
        val distinctChild = TestLifecycleOwner(Lifecycle.State.RESUMED, Dispatchers.Unconfined)
        var distinctState: GlideLifecycleState? = null
        val distinctMounted = mountComposition {
            CompositionLocalProvider(
                LocalContext provides activityContext,
                LocalLifecycleOwner provides distinctChild,
            ) {
                distinctState = rememberGlideLifecycleState()
            }
        }
        val activeState = assertNotNull(distinctState)
        assertEquals(1, activityOwner.lifecycle.observerCount)
        assertEquals(1, distinctChild.lifecycle.observerCount)

        distinctMounted.dispose()
        assertEquals(0, activityOwner.lifecycle.observerCount)
        assertEquals(0, distinctChild.lifecycle.observerCount)
        assertFalse(activeState.isClearScopeStarted)
        assertFalse(activeState.isAnimationStarted)

        activityOwner.handleLifecycleEvent(Lifecycle.Event.ON_START)
        distinctChild.handleLifecycleEvent(Lifecycle.Event.ON_START)
        assertFalse(activeState.isClearScopeStarted)
        assertFalse(activeState.isAnimationStarted)
    }

    @Test
    fun androidLifecycleObserverAbandonedCompositionDetachesAndStops() {
        val activityOwner = TestLifecycleOwner(Lifecycle.State.RESUMED, Dispatchers.Unconfined)
        val childOwner = TestLifecycleOwner(Lifecycle.State.RESUMED, Dispatchers.Unconfined)
        val activityContext = LifecycleOwnerActivity(appContext, activityOwner)

        var abandonedState: GlideLifecycleState? = null
        assertFailsWith<IllegalStateException> {
            mountComposition {
                CompositionLocalProvider(
                    LocalContext provides activityContext,
                    LocalLifecycleOwner provides childOwner,
                ) {
                    abandonedState = rememberGlideLifecycleState()
                    error("Simulated composition failure")
                }
            }
        }
        val state = assertNotNull(abandonedState)
        assertFalse(state.isClearScopeStarted)
        assertFalse(state.isAnimationStarted)
        assertEquals(0, activityOwner.lifecycle.observerCount)
        assertEquals(0, childOwner.lifecycle.observerCount)

        val directObserver =
            AndroidGlideLifecycleObserver(activityOwner.lifecycle, childOwner.lifecycle)
        directObserver.onRemembered()
        assertEquals(1, activityOwner.lifecycle.observerCount)
        assertEquals(1, childOwner.lifecycle.observerCount)

        directObserver.onAbandoned()
        assertEquals(0, activityOwner.lifecycle.observerCount)
        assertEquals(0, childOwner.lifecycle.observerCount)
        assertFalse(directObserver.state.isClearScopeStarted)
        assertFalse(directObserver.state.isAnimationStarted)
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

    private class SelfReferentialContextWrapper(base: Context) : ContextWrapper(base) {
        override fun getBaseContext(): Context = this
    }

    private class MutableBaseContextWrapper(base: Context) : ContextWrapper(base) {
        var delegateBase: Context = base

        override fun getBaseContext(): Context = delegateBase
    }

    private class InfiniteAllocatingContextWrapper(base: Context) : ContextWrapper(base) {
        override fun getBaseContext(): Context = InfiniteAllocatingContextWrapper(this)
    }

    private class LifecycleOwnerActivity(base: Context, delegate: LifecycleOwner) :
        Activity(), LifecycleOwner by delegate {
        init {
            attachBaseContext(base)
        }
    }
}
