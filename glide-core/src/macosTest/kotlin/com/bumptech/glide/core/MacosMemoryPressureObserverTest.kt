package com.bumptech.glide.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import platform.darwin.DISPATCH_MEMORYPRESSURE_CRITICAL
import platform.darwin.DISPATCH_MEMORYPRESSURE_NORMAL
import platform.darwin.DISPATCH_MEMORYPRESSURE_WARN

class MacosMemoryPressureObserverTest {
    @Test
    fun mapsDispatchMemoryPressureFlagsCorrectly() {
        assertNull(mapDispatchMemoryPressureAction(DISPATCH_MEMORYPRESSURE_NORMAL.toULong()))
        assertEquals(
            MacosMemoryPressureAction.TRIM_RUNNING_CRITICAL,
            mapDispatchMemoryPressureAction(DISPATCH_MEMORYPRESSURE_WARN.toULong()),
        )
        assertEquals(
            MacosMemoryPressureAction.CLEAR_MEMORY,
            mapDispatchMemoryPressureAction(DISPATCH_MEMORYPRESSURE_CRITICAL.toULong()),
        )
        assertEquals(
            MacosMemoryPressureAction.CLEAR_MEMORY,
            mapDispatchMemoryPressureAction(
                DISPATCH_MEMORYPRESSURE_WARN.toULong() or DISPATCH_MEMORYPRESSURE_CRITICAL.toULong()
            ),
        )
    }

    @Test
    fun registersAndUnregistersDispatchMemoryPressureObserverIdempotently() {
        val core = GlideCore.Builder().build()
        val observer = AppleMemoryWarningObserver(core)
        try {
            assertFalse(observer.isRegistered)
            observer.register()
            assertTrue(observer.isRegistered)
            observer.register()
            assertTrue(observer.isRegistered)

            observer.unregister()
            assertFalse(observer.isRegistered)
            observer.unregister()
            assertFalse(observer.isRegistered)
        } finally {
            observer.unregister()
            core.shutdown()
        }

        val defaultsCore =
            GlideCore.Builder().withAppleDefaults(registerMemoryWarningObserver = true).build()
        defaultsCore.shutdown()
    }
}
