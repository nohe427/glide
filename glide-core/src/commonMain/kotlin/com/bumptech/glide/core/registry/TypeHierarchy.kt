package com.bumptech.glide.core.registry

import kotlin.reflect.KClass

/**
 * Multiplatform abstraction for class-to-class assignability queries, replacing JVM-only
 * `Class.isAssignableFrom(Class)` across `:glide-core` registries.
 */
public interface TypeHierarchy {
    /**
     * Returns `true` if a value of type [subType] is assignable to a reference of type [superType]
     * (i.e. [superType] is the same type as, or a supertype of, [subType]).
     */
    public fun isAssignableFrom(superType: KClass<*>, subType: KClass<*>): Boolean
}

/**
 * Extensible [TypeHierarchy] supporting explicit registration of subtype relationships on non-JVM
 * targets (Apple and WasmJs) where runtime reflection cannot inspect class hierarchies.
 */
public interface MutableTypeHierarchy : TypeHierarchy {
    /**
     * Records that [subType] is a direct subtype of [superType].
     *
     * @throws IllegalArgumentException if [subType] equals [superType], [subType] is [Any], or
     *   adding the edge would introduce a cycle in the hierarchy graph.
     */
    public fun registerSubtype(subType: KClass<*>, superType: KClass<*>)
}

/**
 * Creates the default platform [TypeHierarchy]:
 * - On JVM and Android, returns a `JvmTypeHierarchy` backed by open-world JVM reflection.
 * - On Apple and WasmJs, returns a [DagTypeHierarchy] pre-seeded with Glide's built-in type graph.
 */
public expect fun createDefaultTypeHierarchy(): TypeHierarchy
