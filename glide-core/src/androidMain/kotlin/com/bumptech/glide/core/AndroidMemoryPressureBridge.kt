package com.bumptech.glide.core

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock

/**
 * Android [ComponentCallbacks2] bridge translating OS memory pressure callbacks (`onTrimMemory` and
 * `onLowMemory`) into [GlideCore.trimMemory] and [GlideCore.clearMemory], preserving Glide's strict
 * `#687` cleanup order (`memoryCache` before pools and array pool).
 */
public class AndroidMemoryPressureBridge(
    private val onTrimMemoryPressure: (MemoryPressure) -> Unit,
    private val onLowMemoryCallback: () -> Unit,
) : ComponentCallbacks2 {
    public constructor(
        glideCore: GlideCore
    ) : this(
        onTrimMemoryPressure = { pressure -> glideCore.trimMemory(pressure) },
        onLowMemoryCallback = { glideCore.clearMemory() },
    )

    private val registrationLock = ReentrantLock()
    private var registeredContext: Context? = null

    /** Returns `true` if this bridge is currently registered with an Android [Context]. */
    public val isRegistered: Boolean
        get() = registrationLock.withLock { registeredContext != null }

    /**
     * Registers this bridge with `(context.applicationContext ?: context)`.
     *
     * Idempotent: repeated calls while already registered are safe no-ops.
     */
    public fun register(context: Context) {
        val appContext = context.applicationContext ?: context
        val shouldRegister =
            registrationLock.withLock {
                if (registeredContext != null) {
                    false
                } else {
                    registeredContext = appContext
                    true
                }
            }
        if (shouldRegister) {
            appContext.registerComponentCallbacks(this)
        }
    }

    /**
     * Unregisters this bridge from the previously registered [Context] (or [context] if supplied).
     *
     * Safe and idempotent: repeated calls or calls before [register] are no-ops.
     */
    public fun unregister(context: Context? = null) {
        val targetContext =
            registrationLock.withLock {
                val previous = registeredContext ?: return
                registeredContext = null
                previous
            }
        val unregisterFrom = context?.let { it.applicationContext ?: it } ?: targetContext
        unregisterFrom.unregisterComponentCallbacks(this)
    }

    override fun onTrimMemory(level: Int) {
        val pressure = mapTrimMemoryLevel(level) ?: return
        onTrimMemoryPressure(pressure)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onLowMemory() {
        onLowMemoryCallback()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        // No-op: GlideCore does not depend on configuration state.
    }

    public companion object {
        /**
         * Maps an Android [ComponentCallbacks2] trim level to a multiplatform [MemoryPressure], or
         * `null` for lower foreground advisory levels that do not trigger cache trimming.
         *
         * Matches Glide's `LruResourceCache.trimMemory` thresholds:
         * - `level >= TRIM_MEMORY_BACKGROUND` (`40`, including `MODERATE` and `COMPLETE`) ->
         *   [MemoryPressure.BACKGROUND]
         * - `level >= TRIM_MEMORY_UI_HIDDEN` (`20`) -> [MemoryPressure.UI_HIDDEN]
         * - `level == TRIM_MEMORY_RUNNING_CRITICAL` (`15`) -> [MemoryPressure.RUNNING_CRITICAL]
         */
        @Suppress("DEPRECATION")
        public fun mapTrimMemoryLevel(level: Int): MemoryPressure? =
            when {
                level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> MemoryPressure.BACKGROUND
                level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> MemoryPressure.UI_HIDDEN
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ->
                    MemoryPressure.RUNNING_CRITICAL
                else -> null
            }

        /**
         * Creates an [AndroidMemoryPressureBridge] for [glideCore] and registers it on [context].
         */
        public fun attach(context: Context, glideCore: GlideCore): AndroidMemoryPressureBridge =
            AndroidMemoryPressureBridge(glideCore).apply { register(context) }
    }
}
