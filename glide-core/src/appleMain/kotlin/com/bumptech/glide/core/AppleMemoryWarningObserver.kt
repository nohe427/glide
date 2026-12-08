package com.bumptech.glide.core

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNotificationName
import platform.darwin.NSObjectProtocol

/**
 * Apple memory-pressure observer translating OS memory-warning and background lifecycle signals
 * into [GlideCore.clearMemory] and [GlideCore.trimMemory], preserving Glide's strict `#687` cleanup
 * order (`memoryCache` before pools and array pool).
 * - On iOS, defaults subscribe via [NSNotificationCenter] to:
 *     - `UIApplicationDidReceiveMemoryWarningNotification` -> [GlideCore.clearMemory]
 *     - `UIApplicationDidEnterBackgroundNotification` ->
 *       `GlideCore.trimMemory(MemoryPressure.UI_HIDDEN)`
 * - On macOS, subscribes via GCD `DISPATCH_SOURCE_TYPE_MEMORYPRESSURE`
 *   (`DISPATCH_MEMORYPRESSURE_WARN` -> `GlideCore.trimMemory(MemoryPressure.RUNNING_CRITICAL)` and
 *   `DISPATCH_MEMORYPRESSURE_CRITICAL` -> [GlideCore.clearMemory]), while still supporting explicit
 *   [NSNotificationCenter] notification names when supplied.
 *
 * Both [register] and [unregister] are thread-safe and idempotent.
 */
public class AppleMemoryWarningObserver
private constructor(
    private val notificationCenter: NSNotificationCenter,
    private val memoryWarningNotificationName: NSNotificationName,
    private val enterBackgroundNotificationName: NSNotificationName,
    private val onMemoryWarning: () -> Unit,
    private val onEnterBackground: () -> Unit,
    onRunningCritical: () -> Unit,
) {
    /** Creates an [AppleMemoryWarningObserver] forwarding signals to custom callbacks. */
    public constructor(
        notificationCenter: NSNotificationCenter = NSNotificationCenter.defaultCenter,
        memoryWarningNotificationName: NSNotificationName = defaultMemoryWarningNotificationName(),
        enterBackgroundNotificationName: NSNotificationName =
            defaultEnterBackgroundNotificationName(),
        onMemoryWarning: () -> Unit,
        onEnterBackground: () -> Unit,
    ) : this(
        notificationCenter = notificationCenter,
        memoryWarningNotificationName = memoryWarningNotificationName,
        enterBackgroundNotificationName = enterBackgroundNotificationName,
        onMemoryWarning = onMemoryWarning,
        onEnterBackground = onEnterBackground,
        onRunningCritical = onMemoryWarning,
    )

    /** Creates an [AppleMemoryWarningObserver] forwarding notifications directly to [glideCore]. */
    public constructor(
        glideCore: GlideCore,
        notificationCenter: NSNotificationCenter = NSNotificationCenter.defaultCenter,
        memoryWarningNotificationName: NSNotificationName = defaultMemoryWarningNotificationName(),
        enterBackgroundNotificationName: NSNotificationName =
            defaultEnterBackgroundNotificationName(),
    ) : this(
        notificationCenter = notificationCenter,
        memoryWarningNotificationName = memoryWarningNotificationName,
        enterBackgroundNotificationName = enterBackgroundNotificationName,
        onMemoryWarning = { glideCore.clearMemory() },
        onEnterBackground = { glideCore.trimMemory(MemoryPressure.UI_HIDDEN) },
        onRunningCritical = { glideCore.trimMemory(MemoryPressure.RUNNING_CRITICAL) },
    )

    private val registrationLock = ReentrantLock()
    private val observerTokens = ArrayList<NSObjectProtocol>()
    private val platformObserver: PlatformMemoryPressureObserver? =
        createPlatformMemoryPressureObserver(
            onMemoryWarning = onMemoryWarning,
            onRunningCritical = onRunningCritical,
        )
    private var registered: Boolean = false

    /** Returns `true` if this observer is currently registered with [NSNotificationCenter]. */
    public val isRegistered: Boolean
        get() = registrationLock.withLock { registered }

    /**
     * Registers notification observers on [NSNotificationCenter].
     *
     * Idempotent: repeated calls while already registered are safe no-ops.
     */
    public fun register() {
        registrationLock.withLock {
            if (registered) {
                return
            }
            registered = true
            memoryWarningNotificationName?.let { name ->
                val token =
                    notificationCenter.addObserverForName(
                        name = name,
                        `object` = null,
                        queue = null,
                    ) { _ ->
                        onMemoryWarning()
                    }
                observerTokens.add(token)
            }
            enterBackgroundNotificationName?.let { name ->
                val token =
                    notificationCenter.addObserverForName(
                        name = name,
                        `object` = null,
                        queue = null,
                    ) { _ ->
                        onEnterBackground()
                    }
                observerTokens.add(token)
            }
            platformObserver?.register()
        }
    }

    /**
     * Unregisters all active notification observers from [NSNotificationCenter].
     *
     * Safe and idempotent: repeated calls or calls before [register] are no-ops.
     */
    public fun unregister() {
        val tokensToRemove =
            registrationLock.withLock {
                if (!registered) {
                    return
                }
                registered = false
                val snapshot = ArrayList(observerTokens)
                observerTokens.clear()
                snapshot
            }
        platformObserver?.unregister()
        for (token in tokensToRemove) {
            notificationCenter.removeObserver(token)
        }
    }

    public companion object {
        /**
         * Creates an [AppleMemoryWarningObserver] for [glideCore] and registers it immediately on
         * [notificationCenter].
         */
        public fun attach(
            glideCore: GlideCore,
            notificationCenter: NSNotificationCenter = NSNotificationCenter.defaultCenter,
        ): AppleMemoryWarningObserver =
            AppleMemoryWarningObserver(
                    glideCore = glideCore,
                    notificationCenter = notificationCenter,
                )
                .apply { register() }
    }
}

internal interface PlatformMemoryPressureObserver {
    fun register()

    fun unregister()
}

internal expect fun defaultMemoryWarningNotificationName(): NSNotificationName

internal expect fun defaultEnterBackgroundNotificationName(): NSNotificationName

internal expect fun createPlatformMemoryPressureObserver(
    onMemoryWarning: () -> Unit,
    onRunningCritical: () -> Unit,
): PlatformMemoryPressureObserver?
