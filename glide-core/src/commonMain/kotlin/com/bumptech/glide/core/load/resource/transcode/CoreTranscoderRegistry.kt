package com.bumptech.glide.core.load.resource.transcode

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.registry.TypeHierarchy
import com.bumptech.glide.core.registry.createDefaultTypeHierarchy
import kotlin.reflect.KClass

/**
 * Thread-safe registry of [CoreResourceTranscoder]s converting between decoded and transcoded
 * resource types.
 *
 * Short-circuits with [CoreUnitTranscoder] whenever `transcodeClass` is assignable from
 * `resourceClass`, and matches registered pairs contravariantly in `fromClass` and covariantly in
 * `toClass` via [typeHierarchy].
 */
public class CoreTranscoderRegistry(
    private val typeHierarchy: TypeHierarchy = createDefaultTypeHierarchy()
) {
    private val lock = ReentrantLock()
    private val transcoders = ArrayList<Entry<*, *>>()

    /** Registers [transcoder] to convert from [decodedClass] to [transcodedClass]. */
    public fun <Z : Any, R : Any> register(
        decodedClass: KClass<Z>,
        transcodedClass: KClass<R>,
        transcoder: CoreResourceTranscoder<Z, R>,
    ) {
        lock.withLock { transcoders.add(Entry(decodedClass, transcodedClass, transcoder)) }
    }

    /**
     * Returns a [CoreResourceTranscoder] capable of converting [resourceClass] to
     * [transcodedClass].
     *
     * Short-circuits to [CoreUnitTranscoder.get] if [transcodedClass] is assignable from
     * [resourceClass].
     *
     * @throws IllegalArgumentException if no matching transcoder is registered.
     */
    @Suppress("UNCHECKED_CAST")
    public fun <Z : Any, R : Any> get(
        resourceClass: KClass<Z>,
        transcodedClass: KClass<R>,
    ): CoreResourceTranscoder<Z, R> =
        lock.withLock {
            if (typeHierarchy.isAssignableFrom(transcodedClass, resourceClass)) {
                return@withLock CoreUnitTranscoder.get<Z>() as CoreResourceTranscoder<Z, R>
            }
            for (i in transcoders.indices) {
                val entry = transcoders[i]
                if (entry.handles(resourceClass, transcodedClass, typeHierarchy)) {
                    return@withLock entry.transcoder as CoreResourceTranscoder<Z, R>
                }
            }
            throw IllegalArgumentException(
                "No transcoder registered to transcode from $resourceClass to $transcodedClass"
            )
        }

    /**
     * Returns distinct registered transcode target classes reachable from [resourceClass] and
     * assignable to [transcodeClass].
     *
     * Short-circuits to `listOf(transcodeClass)` when [transcodeClass] is assignable from
     * [resourceClass].
     */
    @Suppress("UNCHECKED_CAST")
    public fun <R : Any> getTranscodeClasses(
        resourceClass: KClass<*>,
        transcodeClass: KClass<R>,
    ): List<KClass<R>> =
        lock.withLock {
            val transcodeClasses = ArrayList<KClass<R>>()
            if (typeHierarchy.isAssignableFrom(transcodeClass, resourceClass)) {
                transcodeClasses.add(transcodeClass)
                return@withLock transcodeClasses
            }
            for (i in transcoders.indices) {
                val entry = transcoders[i]
                val candidate = entry.toClass as KClass<R>
                if (
                    entry.handles(resourceClass, transcodeClass, typeHierarchy) &&
                        candidate !in transcodeClasses
                ) {
                    transcodeClasses.add(candidate)
                }
            }
            transcodeClasses
        }

    private class Entry<Z : Any, R : Any>(
        val fromClass: KClass<Z>,
        val toClass: KClass<R>,
        val transcoder: CoreResourceTranscoder<Z, R>,
    ) {
        fun handles(
            requestedFromClass: KClass<*>,
            requestedToClass: KClass<*>,
            typeHierarchy: TypeHierarchy,
        ): Boolean =
            typeHierarchy.isAssignableFrom(fromClass, requestedFromClass) &&
                typeHierarchy.isAssignableFrom(requestedToClass, toClass)
    }
}
