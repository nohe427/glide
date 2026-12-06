package com.bumptech.glide.core.registry

import kotlin.reflect.KClass

/**
 * JVM and Android [TypeHierarchy] delegating directly to `Class.isAssignableFrom` to preserve 100%
 * open-world Java class and interface inheritance matching.
 */
public class JvmTypeHierarchy : TypeHierarchy {
    override fun isAssignableFrom(superType: KClass<*>, subType: KClass<*>): Boolean =
        superType.java.isAssignableFrom(subType.java)

    public companion object {
        /** Shared stateless [JvmTypeHierarchy] instance. */
        public val INSTANCE: JvmTypeHierarchy = JvmTypeHierarchy()
    }
}

public actual fun createDefaultTypeHierarchy(): TypeHierarchy = JvmTypeHierarchy.INSTANCE
