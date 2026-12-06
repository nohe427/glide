package com.bumptech.glide.core.util

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import kotlin.reflect.KClass

/**
 * Returns a stable string identifier for this [KClass] suitable for hashing into persistent disk
 * cache keys.
 * - On JVM and Android, this always returns the canonical JVM binary class name to preserve 100%
 *   disk-cache key parity with Glide 5.0.10.
 * - On Apple and WasmJs, this resolves from keys registered via [registerStableTypeKey] or falls
 *   back to [KClass.simpleName] with collision disambiguation, without accessing `KClass` qualified
 *   names (which throw `UnsupportedOperationException` on Kotlin/WasmJs).
 */
public expect fun KClass<*>.stableTypeCacheKey(): String

/**
 * Registers an explicit cross-platform [stableKey] for [kClass] used by [stableTypeCacheKey] on
 * non-JVM targets (Apple and WasmJs).
 *
 * On JVM and Android, [stableKey] is validated to be non-empty and ignored so that
 * [stableTypeCacheKey] always returns the canonical JVM binary class name for Glide 5.0.10
 * disk-cache compatibility.
 */
public expect fun registerStableTypeKey(kClass: KClass<*>, stableKey: String)

/**
 * Thread-safe backing store for non-JVM [stableTypeCacheKey] resolution and collision
 * disambiguation.
 */
internal object StableTypeKeyStore {
    private val lock = ReentrantLock()
    private val registeredKeys = HashMap<KClass<*>, String>()
    private val fallbackKeys = HashMap<KClass<*>, String>()
    private val claimedSimpleNames = HashMap<String, KClass<*>>()
    private var nextCollisionId = 1

    fun register(kClass: KClass<*>, stableKey: String) {
        require(stableKey.isNotEmpty()) { "Stable type key must not be empty" }
        lock.withLock { registeredKeys[kClass] = stableKey }
    }

    fun resolve(kClass: KClass<*>): String =
        lock.withLock {
            registeredKeys[kClass]?.let {
                return@withLock it
            }
            fallbackKeys[kClass]?.let {
                return@withLock it
            }
            val baseName = kClass.simpleName ?: ANONYMOUS_TYPE_NAME
            val existingOwner = claimedSimpleNames[baseName]
            val assigned =
                if (existingOwner == null) {
                    claimedSimpleNames[baseName] = kClass
                    baseName
                } else {
                    "$baseName#${nextCollisionId++}"
                }
            fallbackKeys[kClass] = assigned
            assigned
        }

    internal fun clearForTesting() {
        lock.withLock {
            registeredKeys.clear()
            fallbackKeys.clear()
            claimedSimpleNames.clear()
            nextCollisionId = 1
        }
    }

    private const val ANONYMOUS_TYPE_NAME = "anonymous"
}
