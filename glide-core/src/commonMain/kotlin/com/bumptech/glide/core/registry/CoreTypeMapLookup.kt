package com.bumptech.glide.core.registry

import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.resource.CoreUnitTransformation
import kotlin.reflect.KClass

/**
 * Multiplatform type-keyed map lookup helpers routing supertype assignability queries through
 * [TypeHierarchy].
 *
 * Replaces `Class.isAssignableFrom` loops in Glide's `GlideContext.getDefaultTransitionOptions` and
 * `DecodeHelper.getTransformation`.
 */
public object CoreTypeMapLookup {
    /**
     * Looks up [targetClass] in [entries] by exact key first, then returns the **first** entry
     * whose key is a supertype of [targetClass] according to [typeHierarchy], or `null` if none
     * matches.
     *
     * Mirrors `DecodeHelper.getTransformation`.
     */
    public fun <V : Any> findFirstAssignable(
        entries: Map<KClass<*>, V>,
        targetClass: KClass<*>,
        typeHierarchy: TypeHierarchy,
    ): V? =
        entries[targetClass]
            ?: entries.entries
                .firstOrNull { (registeredClass, _) ->
                    typeHierarchy.isAssignableFrom(registeredClass, targetClass)
                }
                ?.value

    /**
     * Looks up [targetClass] in [entries] by exact key first, then scans all entries keeping the
     * **last** entry whose key is a supertype of [targetClass] according to [typeHierarchy], or
     * `null` if none matches.
     *
     * Mirrors `GlideContext.getDefaultTransitionOptions`.
     */
    public fun <V : Any> findLastAssignable(
        entries: Map<KClass<*>, V>,
        targetClass: KClass<*>,
        typeHierarchy: TypeHierarchy,
    ): V? {
        entries[targetClass]?.let {
            return it
        }
        var result: V? = null
        for ((registeredClass, value) in entries) {
            if (typeHierarchy.isAssignableFrom(registeredClass, targetClass)) {
                result = value
            }
        }
        return result
    }

    /**
     * Resolves the [CoreTransformation] for [resourceClass] from [transformations] using
     * [typeHierarchy].
     *
     * Mirrors `DecodeHelper.getTransformation`: checks exact match, then first assignable
     * supertype, throws [IllegalArgumentException] when [transformations] is empty and
     * [isTransformationRequired] is `true`, and otherwise returns [CoreUnitTransformation.get].
     */
    @Suppress("UNCHECKED_CAST")
    public fun <Z : Any> getTransformation(
        transformations: Map<KClass<*>, CoreTransformation<*>>,
        resourceClass: KClass<Z>,
        isTransformationRequired: Boolean,
        typeHierarchy: TypeHierarchy,
    ): CoreTransformation<Z> {
        val result = findFirstAssignable(transformations, resourceClass, typeHierarchy)
        if (result != null) {
            return result as CoreTransformation<Z>
        }
        if (transformations.isEmpty() && isTransformationRequired) {
            throw IllegalArgumentException(
                "Missing transformation for $resourceClass. If you wish to ignore unknown " +
                    "resource types, use the optional transformation methods."
            )
        }
        return CoreUnitTransformation.get()
    }
}
