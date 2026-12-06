package com.bumptech.glide.core.util

import kotlin.reflect.KClass

public actual fun KClass<*>.stableTypeCacheKey(): String = StableTypeKeyStore.resolve(this)

public actual fun registerStableTypeKey(kClass: KClass<*>, stableKey: String) {
    StableTypeKeyStore.register(kClass, stableKey)
}
