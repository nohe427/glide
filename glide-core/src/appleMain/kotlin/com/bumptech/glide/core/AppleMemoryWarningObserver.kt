package com.bumptech.glide.core

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNotificationName
import platform.darwin.NSObjectProtocol

/**
 * Apple [NSNotificationCenter] observer translating OS memory-warning and background lifecycle
 * notifications into [GlideCore.clearMemory] and [GlideCore.trimMemory], preserving Glide's strict
 * `#687` cleanup order (`memoryCache` before pools and array pool).
 *
 * On iOS, defaults subscribe to:
 * - `UIApplicationDidReceiveMemoryWarningNotification` -> [GlideCore.clearMemory]
 * - `UIApplicationDidEnterBackgroundNotification` ->
 *   `GlideCore.trimMemory(MemoryPressure.UI_HIDDEN)`
 *
 * Both [register] and [unregister] are thread-safe and idempotent.
 */
public class AppleMemoryWarningObserver(
    private val notificationCenter: NSNotificationCenter = NSNotificationCenter.defaultCenter,
    private val memoryWarningNotificationName: NSNotificationName =
        defaultMemoryWarningNotificationName(),
    private val enterBackgroundNotificationName: NSNotificationName =
        defaultEnterBackgroundNotificationName(),
    private val onMemoryWarning: () -> Unit,
    private val onEnterBackground: () -> Unit,
) {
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
    )

    private val registrationLock = ReentrantLock()
    private val observerTokens = ArrayList<NSObjectProtocol>()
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

internal expect fun defaultMemoryWarningNotificationName(): NSNotificationName

internal expect fun defaultEnterBackgroundNotificationName(): NSNotificationName
