package com.bumptech.glide.core.registry

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.load.CoreImageHeaderParser
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.CoreResourceEncoder
import com.bumptech.glide.core.load.CoreSuspendResourceDecoder
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.engine.CoreDataCacheKey
import com.bumptech.glide.core.load.engine.CoreEngineKey
import com.bumptech.glide.core.load.engine.CoreResourceCacheKey
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
import com.bumptech.glide.core.load.engine.cache.OkioDiskLruCache
import com.bumptech.glide.core.load.model.CoreGlideUrl
import com.bumptech.glide.core.load.model.CoreHeaders
import com.bumptech.glide.core.load.model.CoreLazyHeaders
import com.bumptech.glide.core.load.resource.CoreUnitTransformation
import com.bumptech.glide.core.load.resource.bitmap.CoreDefaultImageHeaderParser
import com.bumptech.glide.core.load.resource.transcode.CoreResourceTranscoder
import com.bumptech.glide.core.load.resource.transcode.CoreUnitTranscoder
import com.bumptech.glide.core.signature.CoreEmptySignature
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.concurrent.Volatile
import kotlin.reflect.KClass
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import okio.Sink
import okio.Source
import okio.buffer

/**
 * Thread-safe [MutableTypeHierarchy] backed by a directed acyclic graph of subtype edges with a
 * memoized transitive reachability lookup table for `O(1)` hot-path queries.
 *
 * [Any] is treated as the universal supertype of every [KClass]. Any mutation via [registerSubtype]
 * validates acyclicity and invalidates the memoized reachability table.
 *
 * @param seedBuiltins When `true` (default), seeds Kotlin standard library, Okio, and Glide core
 *   built-in subtype edges.
 */
public class DagTypeHierarchy(seedBuiltins: Boolean = true) : MutableTypeHierarchy {
    private val lock = ReentrantLock()
    private val directSupertypes = HashMap<KClass<*>, MutableSet<KClass<*>>>()
    private val reachableSupertypesCache = HashMap<KClass<*>, Set<KClass<*>>>()
    @Volatile private var publishedReachability: Map<KClass<*>, Set<KClass<*>>> = emptyMap()

    init {
        if (seedBuiltins) {
            seedBuiltInHierarchy()
        }
    }

    override fun isAssignableFrom(superType: KClass<*>, subType: KClass<*>): Boolean =
        when {
            superType == subType || superType == Any::class -> true
            else -> {
                val cached = publishedReachability[subType]
                if (cached != null) {
                    superType in cached
                } else {
                    lock.withLock {
                        val reachable = getReachableSupertypesUnlocked(subType)
                        publishedReachability = HashMap(reachableSupertypesCache)
                        superType in reachable
                    }
                }
            }
        }

    override fun registerSubtype(subType: KClass<*>, superType: KClass<*>) {
        lock.withLock {
            require(subType != superType) { "Cannot register $subType as a subtype of itself." }
            require(subType != Any::class) { "Cannot register Any as a subtype of $superType." }
            if (superType == Any::class) {
                return
            }
            if (subType in getReachableSupertypesUnlocked(superType)) {
                throw IllegalArgumentException(
                    "Registering $subType as a subtype of $superType would create a cycle."
                )
            }
            val parents = directSupertypes.getOrPut(subType) { HashSet() }
            if (parents.add(superType)) {
                reachableSupertypesCache.clear()
                publishedReachability = emptyMap()
            }
        }
    }

    private fun getReachableSupertypesUnlocked(subType: KClass<*>): Set<KClass<*>> {
        var result = reachableSupertypesCache[subType]
        if (result == null) {
            val directParents = directSupertypes[subType]
            result =
                if (directParents.isNullOrEmpty()) {
                    emptySet()
                } else {
                    computeReachableSupertypes(directParents)
                }
            reachableSupertypesCache[subType] = result
        }
        return result
    }

    private fun computeReachableSupertypes(directParents: Set<KClass<*>>): Set<KClass<*>> {
        val visited = HashSet<KClass<*>>()
        val queue = ArrayDeque<KClass<*>>()
        for (parent in directParents) {
            if (visited.add(parent)) {
                queue.addLast(parent)
            }
        }
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            val grandParents = directSupertypes[current] ?: continue
            for (grandParent in grandParents) {
                if (visited.add(grandParent)) {
                    queue.addLast(grandParent)
                }
            }
        }
        return visited
    }

    private fun registerBuiltInSubtype(subType: KClass<*>, superType: KClass<*>) {
        if (subType != superType) {
            registerSubtype(subType, superType)
        }
    }

    private fun seedBuiltInHierarchy() {
        // Kotlin stdlib text & numeric types
        registerBuiltInSubtype(String::class, CharSequence::class)
        registerBuiltInSubtype(StringBuilder::class, CharSequence::class)
        registerBuiltInSubtype(Int::class, Number::class)
        registerBuiltInSubtype(Long::class, Number::class)
        registerBuiltInSubtype(Float::class, Number::class)
        registerBuiltInSubtype(Double::class, Number::class)
        registerBuiltInSubtype(Short::class, Number::class)
        registerBuiltInSubtype(Byte::class, Number::class)

        // Kotlin stdlib collections (mutable/read-only KClasses alias on JVM, distinct on
        // Native/Wasm)
        registerBuiltInSubtype(Collection::class, Iterable::class)
        registerBuiltInSubtype(MutableIterable::class, Iterable::class)
        registerBuiltInSubtype(MutableCollection::class, Collection::class)
        registerBuiltInSubtype(MutableCollection::class, MutableIterable::class)
        registerBuiltInSubtype(List::class, Collection::class)
        registerBuiltInSubtype(MutableList::class, List::class)
        registerBuiltInSubtype(MutableList::class, MutableCollection::class)
        registerBuiltInSubtype(Set::class, Collection::class)
        registerBuiltInSubtype(MutableSet::class, Set::class)
        registerBuiltInSubtype(MutableSet::class, MutableCollection::class)
        registerBuiltInSubtype(MutableMap::class, Map::class)

        // Okio I/O types
        registerBuiltInSubtype(BufferedSource::class, Source::class)
        registerBuiltInSubtype(BufferedSink::class, Sink::class)
        registerBuiltInSubtype(Buffer::class, BufferedSource::class)
        registerBuiltInSubtype(Buffer::class, BufferedSink::class)
        registerBuiltInSubtype(REAL_BUFFERED_SOURCE_CLASS, BufferedSource::class)
        registerBuiltInSubtype(REAL_BUFFERED_SINK_CLASS, BufferedSink::class)

        // Glide core built-in hierarchy
        registerBuiltInSubtype(CoreGlideUrl::class, CoreKey::class)
        registerBuiltInSubtype(CoreOptions::class, CoreKey::class)
        registerBuiltInSubtype(CoreEmptySignature::class, CoreKey::class)
        registerBuiltInSubtype(CoreObjectKey::class, CoreKey::class)
        registerBuiltInSubtype(CoreDataCacheKey::class, CoreKey::class)
        registerBuiltInSubtype(CoreResourceCacheKey::class, CoreKey::class)
        registerBuiltInSubtype(CoreEngineKey::class, CoreKey::class)
        registerBuiltInSubtype(CoreTransformation::class, CoreKey::class)
        registerBuiltInSubtype(CoreUnitTransformation::class, CoreTransformation::class)
        registerBuiltInSubtype(CoreResourceEncoder::class, CoreEncoder::class)
        registerBuiltInSubtype(CoreSuspendResourceDecoder::class, CoreResourceDecoder::class)
        registerBuiltInSubtype(CoreUnitTranscoder::class, CoreResourceTranscoder::class)
        registerBuiltInSubtype(CoreDefaultImageHeaderParser::class, CoreImageHeaderParser::class)
        registerBuiltInSubtype(CoreLazyHeaders::class, CoreHeaders::class)
        registerBuiltInSubtype(OkioDiskLruCache.Snapshot::class, CoreDiskCache.Snapshot::class)
    }

    private companion object {
        // RealBufferedSource and RealBufferedSink are internal in Okio; resolve their runtime
        // KClasses via Source.buffer() / Sink.buffer() on an in-memory Buffer without allocating
        // OS handles.
        private val REAL_BUFFERED_SOURCE_CLASS: KClass<*> = (Buffer() as Source).buffer()::class
        private val REAL_BUFFERED_SINK_CLASS: KClass<*> = (Buffer() as Sink).buffer()::class
    }
}
