package com.bumptech.glide.core.util

import kotlin.reflect.KClass

public actual fun KClass<*>.stableTypeCacheKey(): String = this.java.name

public actual fun registerStableTypeKey(kClass: KClass<*>, stableKey: String) {
    require(stableKey.isNotEmpty()) { "Stable type key must not be empty" }
    // Intentionally a no-op on JVM/Android so stableTypeCacheKey() always returns
    // Class.getName() for 100% disk-cache parity with Glide 5.0.10.
}
