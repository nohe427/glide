@file:OptIn(ExperimentalForeignApi::class)

package com.bumptech.glide.core

import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSNotificationName
import platform.darwin.DISPATCH_MEMORYPRESSURE_CRITICAL
import platform.darwin.DISPATCH_MEMORYPRESSURE_WARN
import platform.darwin.DISPATCH_QUEUE_PRIORITY_DEFAULT
import platform.darwin.DISPATCH_SOURCE_TYPE_MEMORYPRESSURE
import platform.darwin.NSObject
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_resume
import platform.darwin.dispatch_source_cancel
import platform.darwin.dispatch_source_create
import platform.darwin.dispatch_source_get_data
import platform.darwin.dispatch_source_set_event_handler

internal actual fun defaultMemoryWarningNotificationName(): NSNotificationName = null

internal actual fun defaultEnterBackgroundNotificationName(): NSNotificationName = null

internal actual fun createPlatformMemoryPressureObserver(
    onMemoryWarning: () -> Unit,
    onRunningCritical: () -> Unit,
): PlatformMemoryPressureObserver? =
    MacosDispatchMemoryPressureObserver(
        onMemoryWarning = onMemoryWarning,
        onRunningCritical = onRunningCritical,
    )

internal enum class MacosMemoryPressureAction {
    CLEAR_MEMORY,
    TRIM_RUNNING_CRITICAL,
}

internal fun mapDispatchMemoryPressureAction(flags: ULong): MacosMemoryPressureAction? {
    val criticalFlag = DISPATCH_MEMORYPRESSURE_CRITICAL.toULong()
    val warnFlag = DISPATCH_MEMORYPRESSURE_WARN.toULong()
    return when {
        (flags and criticalFlag) != 0uL -> MacosMemoryPressureAction.CLEAR_MEMORY
        (flags and warnFlag) != 0uL -> MacosMemoryPressureAction.TRIM_RUNNING_CRITICAL
        else -> null
    }
}

private class MacosDispatchMemoryPressureObserver(
    private val onMemoryWarning: () -> Unit,
    private val onRunningCritical: () -> Unit,
) : PlatformMemoryPressureObserver {
    private val lock = ReentrantLock()
    private var source: NSObject? = null
    private var activeFlag: AtomicBoolean? = null

    override fun register() {
        lock.withLock {
            if (source == null) {
                val sourceType = DISPATCH_SOURCE_TYPE_MEMORYPRESSURE
                val queue = dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT.toLong(), 0uL)
                val created =
                    if (sourceType != null && queue != null) {
                        dispatch_source_create(sourceType, 0uL, MEMORY_PRESSURE_MASK, queue)
                    } else {
                        null
                    }
                if (created != null) {
                    val active = AtomicBoolean(true)
                    source = created
                    activeFlag = active
                    dispatch_source_set_event_handler(created) {
                        if (active.value) {
                            val flags = dispatch_source_get_data(created)
                            when (mapDispatchMemoryPressureAction(flags)) {
                                MacosMemoryPressureAction.CLEAR_MEMORY -> onMemoryWarning()
                                MacosMemoryPressureAction.TRIM_RUNNING_CRITICAL ->
                                    onRunningCritical()
                                null -> Unit
                            }
                        }
                    }
                    dispatch_resume(created)
                }
            }
        }
    }

    override fun unregister() {
        val (toCancel, flag) =
            lock.withLock {
                val previousSource = source
                val previousFlag = activeFlag
                source = null
                activeFlag = null
                previousSource to previousFlag
            }
        flag?.value = false
        if (toCancel != null) {
            dispatch_source_cancel(toCancel)
        }
    }

    private companion object {
        val MEMORY_PRESSURE_MASK: ULong =
            DISPATCH_MEMORYPRESSURE_WARN.toULong() or DISPATCH_MEMORYPRESSURE_CRITICAL.toULong()
    }
}
