package com.bumptech.glide.compose

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNotificationName

internal data class AppleLifecycleNotificationSpecs(
    val startNotifications: List<NSNotificationName>,
    val stopNotifications: List<NSNotificationName>,
)

internal expect fun platformLifecycleNotificationSpecs(): AppleLifecycleNotificationSpecs

class AppleGlideLifecycleStateTest {
    @Test
    fun appleLifecycleObserverReactsToNotificationsAndRemovesTokensOnForgotten() {
        val center = NSNotificationCenter()
        val specs = platformLifecycleNotificationSpecs()
        val observer = AppleGlideLifecycleObserver(notificationCenter = center)
        assertTrue(observer.state.isStarted)

        observer.onRemembered()
        assertTrue(observer.state.isStarted)

        for (stopName in specs.stopNotifications) {
            center.postNotificationName(stopName, `object` = null)
            assertFalse(observer.state.isStarted)
            assertFalse(observer.state.isClearScopeStarted)
            assertFalse(observer.state.isAnimationStarted)
            assertFalse(observer.state.isStartedFlow.value)

            for (startName in specs.startNotifications) {
                center.postNotificationName(stopName, `object` = null)
                assertFalse(observer.state.isStarted)

                center.postNotificationName(startName, `object` = null)
                assertTrue(observer.state.isStarted)
                assertTrue(observer.state.isClearScopeStarted)
                assertTrue(observer.state.isAnimationStarted)
                assertTrue(observer.state.isStartedFlow.value)
            }
        }

        observer.onForgotten()
        assertFalse(observer.state.isStarted)
        assertFalse(observer.state.isClearScopeStarted)
        assertFalse(observer.state.isAnimationStarted)

        // Idempotent second call must be safe.
        observer.onForgotten()

        // After onForgotten(), tokens must be removed so notifications no longer mutate state.
        for (startName in specs.startNotifications) {
            center.postNotificationName(startName, `object` = null)
            assertFalse(observer.state.isStarted)
        }
    }

    @Test
    fun appleLifecycleObserverRemovesTokensOnAbandonedAndTracksComposition() {
        val center = NSNotificationCenter()
        val specs = platformLifecycleNotificationSpecs()
        val observer = AppleGlideLifecycleObserver(notificationCenter = center)

        observer.onRemembered()
        assertTrue(observer.state.isStarted)

        observer.onAbandoned()
        assertFalse(observer.state.isStarted)

        for (startName in specs.startNotifications) {
            center.postNotificationName(startName, `object` = null)
            assertFalse(observer.state.isStarted)
        }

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

        val abandonedRecomposer = Recomposer(EmptyCoroutineContext)
        val abandonedComposition = Composition(UnitApplier, abandonedRecomposer)
        var abandonedState: GlideLifecycleState? = null
        try {
            assertFailsWith<IllegalStateException> {
                abandonedComposition.setContent {
                    abandonedState = rememberGlideLifecycleState()
                    error("Simulated abandon")
                }
            }
            assertFalse(assertNotNull(abandonedState).isStarted)
        } finally {
            abandonedComposition.dispose()
            abandonedRecomposer.cancel()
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
