package com.bumptech.glide.core

import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.load.CoreImageHeaderParser
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.CoreResourceEncoder
import com.bumptech.glide.core.load.data.CoreDataRewinder
import com.bumptech.glide.core.load.data.CoreDataRewinderRegistry
import com.bumptech.glide.core.load.engine.CoreDecodePath
import com.bumptech.glide.core.load.engine.CoreLoadPath
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreModelLoaderRegistry
import com.bumptech.glide.core.load.resource.transcode.CoreResourceTranscoder
import com.bumptech.glide.core.load.resource.transcode.CoreTranscoderRegistry
import com.bumptech.glide.core.provider.CoreEncoderRegistry
import com.bumptech.glide.core.provider.CoreImageHeaderParserRegistry
import com.bumptech.glide.core.provider.CoreLoadPathCache
import com.bumptech.glide.core.provider.CoreModelToResourceClassCache
import com.bumptech.glide.core.provider.CoreResourceDecoderRegistry
import com.bumptech.glide.core.provider.CoreResourceEncoderRegistry
import com.bumptech.glide.core.registry.MutableTypeHierarchy
import com.bumptech.glide.core.registry.TypeHierarchy
import com.bumptech.glide.core.registry.createDefaultTypeHierarchy
import kotlin.concurrent.Volatile
import kotlin.reflect.KClass

/**
 * Multiplatform component registry managing model loaders, encoders, decoders, transcoders, data
 * rewinders, and image header parsers across JVM, Android, Apple, and WasmJs.
 *
 * All class-to-class subtype queries route through [typeHierarchy] and all runtime instance checks
 * use [KClass.isInstance].
 */
@Suppress("TooManyFunctions")
public class CoreRegistry(public val typeHierarchy: TypeHierarchy = createDefaultTypeHierarchy()) {
    private val modelLoaderRegistry = CoreModelLoaderRegistry(typeHierarchy)
    private val encoderRegistry = CoreEncoderRegistry(typeHierarchy)
    private val decoderRegistry = CoreResourceDecoderRegistry(typeHierarchy)
    private val resourceEncoderRegistry = CoreResourceEncoderRegistry(typeHierarchy)
    private val dataRewinderRegistry = CoreDataRewinderRegistry()
    private val transcoderRegistry = CoreTranscoderRegistry(typeHierarchy)
    private val imageHeaderParserRegistry = CoreImageHeaderParserRegistry()

    private val modelToResourceClassCache = CoreModelToResourceClassCache()
    @Volatile private var loadPathCache = CoreLoadPathCache()
    private val sourceEncoderFallback = FallbackComponentList<CoreEncoder<*>>()
    private val resourceEncoderFallback = FallbackComponentList<CoreResourceEncoder<*>>()
    private val modelSubtypeLearner = SubtypeLearner()
    private val dataSubtypeLearner = SubtypeLearner()

    init {
        setResourceDecoderBucketPriorityList(
            listOf(BUCKET_ANIMATION, BUCKET_BITMAP, BUCKET_BITMAP_DRAWABLE)
        )
    }

    /** Appends [encoder] for [dataClass] after previously registered source encoders. */
    public fun <Data : Any> append(
        dataClass: KClass<Data>,
        encoder: CoreEncoder<Data>,
    ): CoreRegistry {
        encoderRegistry.append(dataClass, encoder)
        sourceEncoderFallback.append(dataClass, encoder)
        return this
    }

    /** Prepends [encoder] for [dataClass] ahead of previously registered source encoders. */
    public fun <Data : Any> prepend(
        dataClass: KClass<Data>,
        encoder: CoreEncoder<Data>,
    ): CoreRegistry {
        encoderRegistry.prepend(dataClass, encoder)
        sourceEncoderFallback.prepend(dataClass, encoder)
        return this
    }

    /**
     * Appends [decoder] for [dataClass] -> [resourceClass] to the lowest-priority append bucket.
     */
    public fun <Data : Any, TResource : Any> append(
        dataClass: KClass<Data>,
        resourceClass: KClass<TResource>,
        decoder: CoreResourceDecoder<Data, TResource>,
    ): CoreRegistry = append(BUCKET_APPEND_ALL, dataClass, resourceClass, decoder)

    /** Appends [decoder] for [dataClass] -> [resourceClass] within [bucket]. */
    public fun <Data : Any, TResource : Any> append(
        bucket: String,
        dataClass: KClass<Data>,
        resourceClass: KClass<TResource>,
        decoder: CoreResourceDecoder<Data, TResource>,
    ): CoreRegistry {
        decoderRegistry.append(bucket, decoder, dataClass, resourceClass)
        dataSubtypeLearner.recordRegistered(dataClass)
        return this
    }

    /**
     * Prepends [decoder] for [dataClass] -> [resourceClass] to the highest-priority prepend bucket.
     */
    public fun <Data : Any, TResource : Any> prepend(
        dataClass: KClass<Data>,
        resourceClass: KClass<TResource>,
        decoder: CoreResourceDecoder<Data, TResource>,
    ): CoreRegistry = prepend(BUCKET_PREPEND_ALL, dataClass, resourceClass, decoder)

    /** Prepends [decoder] for [dataClass] -> [resourceClass] within [bucket]. */
    public fun <Data : Any, TResource : Any> prepend(
        bucket: String,
        dataClass: KClass<Data>,
        resourceClass: KClass<TResource>,
        decoder: CoreResourceDecoder<Data, TResource>,
    ): CoreRegistry {
        decoderRegistry.prepend(bucket, decoder, dataClass, resourceClass)
        dataSubtypeLearner.recordRegistered(dataClass)
        return this
    }

    /**
     * Overrides the evaluation priority of resource decoder buckets, always keeping the internal
     * prepend-all bucket first and append-all bucket last.
     */
    public fun setResourceDecoderBucketPriorityList(buckets: List<String>): CoreRegistry {
        val modifiedBuckets = ArrayList<String>(buckets.size + 2)
        modifiedBuckets.add(BUCKET_PREPEND_ALL)
        for (bucket in buckets) {
            modifiedBuckets.add(bucket)
        }
        modifiedBuckets.add(BUCKET_APPEND_ALL)
        decoderRegistry.setBucketPriorityList(modifiedBuckets)
        return this
    }

    /** Appends [encoder] for [resourceClass] after previously registered resource encoders. */
    public fun <TResource : Any> append(
        resourceClass: KClass<TResource>,
        encoder: CoreResourceEncoder<TResource>,
    ): CoreRegistry {
        resourceEncoderRegistry.append(resourceClass, encoder)
        resourceEncoderFallback.append(resourceClass, encoder)
        return this
    }

    /** Prepends [encoder] for [resourceClass] ahead of previously registered resource encoders. */
    public fun <TResource : Any> prepend(
        resourceClass: KClass<TResource>,
        encoder: CoreResourceEncoder<TResource>,
    ): CoreRegistry {
        resourceEncoderRegistry.prepend(resourceClass, encoder)
        resourceEncoderFallback.prepend(resourceClass, encoder)
        return this
    }

    /** Registers [factory] for rewinding data instances matching its data class. */
    public fun register(factory: CoreDataRewinder.Factory<*>): CoreRegistry {
        dataRewinderRegistry.register(factory)
        return this
    }

    /** Registers [transcoder] to convert [resourceClass] resources into [transcodeClass]. */
    public fun <TResource : Any, Transcode : Any> register(
        resourceClass: KClass<TResource>,
        transcodeClass: KClass<Transcode>,
        transcoder: CoreResourceTranscoder<TResource, Transcode>,
    ): CoreRegistry {
        transcoderRegistry.register(resourceClass, transcodeClass, transcoder)
        return this
    }

    /** Registers an [CoreImageHeaderParser] for image format and orientation sniffing. */
    public fun register(parser: CoreImageHeaderParser): CoreRegistry {
        imageHeaderParserRegistry.add(parser)
        return this
    }

    /** Appends [factory] for ([modelClass], [dataClass]) after previously registered loaders. */
    public fun <Model : Any, Data : Any> append(
        modelClass: KClass<Model>,
        dataClass: KClass<Data>,
        factory: CoreModelLoaderFactory<Model, Data>,
    ): CoreRegistry {
        modelLoaderRegistry.append(modelClass, dataClass, factory)
        recordRegisteredModelClass(modelClass)
        return this
    }

    /**
     * Prepends [factory] for ([modelClass], [dataClass]) ahead of previously registered loaders.
     */
    public fun <Model : Any, Data : Any> prepend(
        modelClass: KClass<Model>,
        dataClass: KClass<Data>,
        factory: CoreModelLoaderFactory<Model, Data>,
    ): CoreRegistry {
        modelLoaderRegistry.prepend(modelClass, dataClass, factory)
        recordRegisteredModelClass(modelClass)
        return this
    }

    /** Replaces all factories matching ([modelClass], [dataClass]) with [factory]. */
    public fun <Model : Any, Data : Any> replace(
        modelClass: KClass<Model>,
        dataClass: KClass<Data>,
        factory: CoreModelLoaderFactory<out Model, out Data>,
    ): CoreRegistry {
        modelLoaderRegistry.replace(modelClass, dataClass, factory)
        recordRegisteredModelClass(modelClass)
        return this
    }

    /**
     * Resolves and caches a [CoreLoadPath] from [dataClass] through [resourceClass] to
     * [transcodeClass], or returns `null` if no decode/transcode path exists.
     */
    public fun <Data : Any, TResource : Any, Transcode : Any> getLoadPath(
        dataClass: KClass<Data>,
        resourceClass: KClass<TResource>,
        transcodeClass: KClass<Transcode>,
    ): CoreLoadPath<Data, TResource, Transcode>? {
        val cache = loadPathCache
        var result = cache.get(dataClass, resourceClass, transcodeClass)
        if (cache.isEmptyLoadPath(result)) {
            return null
        } else if (result == null) {
            val decodePaths = getDecodePaths(dataClass, resourceClass, transcodeClass)
            result =
                if (decodePaths.isEmpty()) {
                    null
                } else {
                    CoreLoadPath(dataClass, resourceClass, transcodeClass, decodePaths)
                }
            cache.put(dataClass, resourceClass, transcodeClass, result)
        }
        return result
    }

    private fun <Data : Any, TResource : Any, Transcode : Any> getDecodePaths(
        dataClass: KClass<Data>,
        resourceClass: KClass<TResource>,
        transcodeClass: KClass<Transcode>,
    ): List<CoreDecodePath<Data, TResource, Transcode>> {
        val decodePaths = ArrayList<CoreDecodePath<Data, TResource, Transcode>>()
        val registeredResourceClasses = decoderRegistry.getResourceClasses(dataClass, resourceClass)
        for (registeredResourceClass in registeredResourceClasses) {
            val registeredTranscodeClasses =
                transcoderRegistry.getTranscodeClasses(registeredResourceClass, transcodeClass)
            for (registeredTranscodeClass in registeredTranscodeClasses) {
                val decoders = decoderRegistry.getDecoders(dataClass, registeredResourceClass)
                val transcoder =
                    transcoderRegistry.get(registeredResourceClass, registeredTranscodeClass)
                decodePaths.add(
                    CoreDecodePath(
                        dataClass = dataClass,
                        resourceClass = registeredResourceClass,
                        transcodeClass = registeredTranscodeClass,
                        decoders = decoders,
                        transcoder = transcoder,
                    )
                )
            }
        }
        return decodePaths
    }

    /**
     * Resolves and caches all registered intermediate resource classes reachable from [modelClass]
     * that are assignable to [resourceClass] and transcodable to [transcodeClass].
     */
    public fun <Model : Any, TResource : Any, Transcode : Any> getRegisteredResourceClasses(
        modelClass: KClass<Model>,
        resourceClass: KClass<TResource>,
        transcodeClass: KClass<Transcode>,
    ): List<KClass<*>> {
        var result = modelToResourceClassCache.get(modelClass, resourceClass, transcodeClass)
        if (result == null) {
            val resolved = ArrayList<KClass<*>>()
            val dataClasses = modelLoaderRegistry.getDataClasses(modelClass)
            for (dataClass in dataClasses) {
                val registeredResourceClasses =
                    decoderRegistry.getResourceClasses(dataClass, resourceClass)
                for (registeredResourceClass in registeredResourceClasses) {
                    val registeredTranscodeClasses =
                        transcoderRegistry.getTranscodeClasses(
                            registeredResourceClass,
                            transcodeClass,
                        )
                    if (
                        registeredTranscodeClasses.isNotEmpty() &&
                            registeredResourceClass !in resolved
                    ) {
                        resolved.add(registeredResourceClass)
                    }
                }
            }
            val immutableResult = resolved.toList()
            modelToResourceClassCache.put(
                modelClass,
                resourceClass,
                transcodeClass,
                immutableResult,
            )
            result = immutableResult
        }
        return result
    }

    /** Returns `true` if a [CoreResourceEncoder] is registered for [resource]'s class. */
    public fun isResourceEncoderAvailable(resource: CoreResource<*>): Boolean =
        findResultEncoder(resource) != null

    /**
     * Returns the [CoreResourceEncoder] registered for [resource]'s class.
     *
     * @throws NoResultEncoderAvailableException if no matching encoder is registered.
     */
    public fun <X : Any> getResultEncoder(resource: CoreResource<X>): CoreResourceEncoder<X> =
        findResultEncoder(resource)
            ?: throw NoResultEncoderAvailableException(resource.resourceClass)

    @Suppress("UNCHECKED_CAST")
    private fun <X : Any> findResultEncoder(resource: CoreResource<X>): CoreResourceEncoder<X>? {
        val byDeclaredClass = resourceEncoderRegistry.get(resource.resourceClass)
        if (byDeclaredClass != null) {
            return byDeclaredClass
        }
        val value = resource.get()
        val valueClass = value::class
        val byRuntimeClass =
            if (valueClass != resource.resourceClass) {
                resourceEncoderRegistry.get(valueClass) as CoreResourceEncoder<X>?
            } else {
                null
            }
        return byRuntimeClass
            ?: (resourceEncoderFallback.findFirstInstanceEntry(value)?.component
                as CoreResourceEncoder<X>?)
    }

    /**
     * Returns the [CoreEncoder] registered for [data]'s runtime class.
     *
     * @throws NoSourceEncoderAvailableException if no matching encoder is registered.
     */
    @Suppress("UNCHECKED_CAST")
    public fun <X : Any> getSourceEncoder(data: X): CoreEncoder<X> {
        val dataClass = data::class as KClass<X>
        val encoder =
            encoderRegistry.getEncoder(dataClass) ?: findFallbackSourceEncoder(data, dataClass)
        return encoder ?: throw NoSourceEncoderAvailableException(dataClass)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <X : Any> findFallbackSourceEncoder(
        data: X,
        dataClass: KClass<X>,
    ): CoreEncoder<X>? {
        val matched = sourceEncoderFallback.findFirstInstanceEntry(data) ?: return null
        learnRuntimeSubtype(subClass = dataClass, superClass = matched.typeClass)
        return matched.component as CoreEncoder<X>
    }

    /** Builds a [CoreDataRewinder] for [data]. */
    public fun <X : Any> getRewinder(data: X): CoreDataRewinder<X> =
        dataRewinderRegistry.build(data)

    /**
     * Returns all registered [CoreModelLoader]s capable of handling [model].
     *
     * @throws NoModelLoaderAvailableException if none are registered or none handle [model].
     */
    public fun <Model : Any> getModelLoaders(model: Model): List<CoreModelLoader<Model, *>> {
        modelSubtypeLearner.learnIfNeeded(model)
        return modelLoaderRegistry.getModelLoaders(model)
    }

    internal fun learnDataSubtypesIfMutable(data: Any, declaredDataClass: KClass<*>? = null) {
        val mutableHierarchy = typeHierarchy as? MutableTypeHierarchy ?: return
        val dataClass = data::class
        if (dataClass == Any::class) {
            return
        }
        if (shouldLearnDeclaredSupertype(mutableHierarchy, data, dataClass, declaredDataClass)) {
            learnRuntimeSubtype(subClass = dataClass, superClass = checkNotNull(declaredDataClass))
        }
        dataSubtypeLearner.learnIfNeeded(data)
    }

    private fun shouldLearnDeclaredSupertype(
        hierarchy: MutableTypeHierarchy,
        data: Any,
        dataClass: KClass<*>,
        declaredDataClass: KClass<*>?,
    ): Boolean {
        if (
            declaredDataClass == null ||
                declaredDataClass == dataClass ||
                declaredDataClass == Any::class
        ) {
            return false
        }
        return !hierarchy.isAssignableFrom(declaredDataClass, dataClass) &&
            declaredDataClass.isInstance(data)
    }

    private fun recordRegisteredModelClass(modelClass: KClass<*>) {
        modelSubtypeLearner.recordRegistered(modelClass)
    }

    private fun learnRuntimeSubtype(subClass: KClass<*>, superClass: KClass<*>): Boolean {
        val mutableHierarchy = typeHierarchy as? MutableTypeHierarchy ?: return false
        val canRegister =
            subClass != superClass &&
                subClass != Any::class &&
                superClass != Any::class &&
                !mutableHierarchy.isAssignableFrom(superClass, subClass) &&
                !mutableHierarchy.isAssignableFrom(subClass, superClass)
        if (canRegister) {
            mutableHierarchy.registerSubtype(subClass, superClass)
            loadPathCache = CoreLoadPathCache()
            modelToResourceClassCache.clear()
        }
        return canRegister
    }

    private inner class SubtypeLearner {
        private val lock = ReentrantLock()
        private val registeredClasses = ArrayList<KClass<*>>()
        @Volatile private var candidatesSnapshot: Array<KClass<*>> = emptyArray()
        private val learnedClasses = HashSet<KClass<*>>()
        @Volatile private var learnedSnapshot: Set<KClass<*>> = emptySet()
        @Volatile private var lastLearnedClass: KClass<*>? = null
        private var generation: Long = 0L

        fun recordRegistered(typeClass: KClass<*>) {
            if (typeHierarchy !is MutableTypeHierarchy || typeClass == Any::class) {
                return
            }
            lock.withLock {
                if (typeClass !in registeredClasses) {
                    registeredClasses.add(typeClass)
                    candidatesSnapshot = registeredClasses.toTypedArray()
                }
                generation++
                learnedClasses.clear()
                learnedSnapshot = emptySet()
                lastLearnedClass = null
            }
        }

        fun learnIfNeeded(instance: Any): Boolean {
            val runtimeClass = instance::class
            return if (isAlreadyKnownOrEmpty(runtimeClass)) {
                false
            } else {
                learnUncachedSubtypes(instance, runtimeClass)
            }
        }

        private fun isAlreadyKnownOrEmpty(runtimeClass: KClass<*>): Boolean {
            if (typeHierarchy !is MutableTypeHierarchy || runtimeClass == Any::class) {
                return true
            }
            return runtimeClass == lastLearnedClass ||
                candidatesSnapshot.isEmpty() ||
                runtimeClass in learnedSnapshot
        }

        private fun learnUncachedSubtypes(instance: Any, runtimeClass: KClass<*>): Boolean {
            var gen = 0L
            var candidates: Array<KClass<*>>? = null
            lock.withLock {
                if (runtimeClass !in learnedClasses && registeredClasses.isNotEmpty()) {
                    gen = generation
                    candidates = candidatesSnapshot
                }
            }
            val snapshot = candidates ?: return false
            var learnedAnyEdge = false
            for (i in snapshot.indices) {
                val candidate = snapshot[i]
                if (
                    candidate.isInstance(instance) && learnRuntimeSubtype(runtimeClass, candidate)
                ) {
                    learnedAnyEdge = true
                }
            }
            lock.withLock {
                if (generation == gen && learnedClasses.add(runtimeClass)) {
                    learnedSnapshot = HashSet(learnedClasses)
                    lastLearnedClass = runtimeClass
                }
            }
            return learnedAnyEdge
        }
    }

    /**
     * Returns all registered [CoreImageHeaderParser]s.
     *
     * @throws NoImageHeaderParserException if no parsers have been registered.
     */
    public fun getImageHeaderParsers(): List<CoreImageHeaderParser> {
        val result = imageHeaderParserRegistry.getParsers()
        if (result.isEmpty()) {
            throw NoImageHeaderParserException()
        }
        return result
    }

    /** Base runtime exception thrown when a required component is missing from [CoreRegistry]. */
    public open class MissingComponentException(message: String) : RuntimeException(message)

    /** Thrown when no [CoreModelLoader] is registered or able to handle a requested model. */
    public open class NoModelLoaderAvailableException : MissingComponentException {
        /** Creates an exception for [model] when no loader matches its runtime class. */
        public constructor(
            model: Any
        ) : super("Failed to find any ModelLoaders registered for model class: ${model::class}")

        /**
         * Creates an exception when loaders matched [model]'s class but none reported
         * `handles(model) == true`.
         */
        public constructor(
            model: Any,
            matchingButNotHandlingModelLoaders: List<CoreModelLoader<*, *>>,
        ) : super(
            "Found ModelLoaders for model class: $matchingButNotHandlingModelLoaders, " +
                "but none that handle this specific model instance: $model"
        )

        /** Creates an exception when no loader is registered for ([modelClass], [dataClass]). */
        public constructor(
            modelClass: KClass<*>,
            dataClass: KClass<*>,
        ) : super("Failed to find any ModelLoaders for model: $modelClass and data: $dataClass")
    }

    /** Thrown when no [CoreResourceEncoder] is registered for [resourceClass]. */
    public open class NoResultEncoderAvailableException(resourceClass: KClass<*>) :
        MissingComponentException(
            "Failed to find result encoder for resource class: $resourceClass, you may need to " +
                "consider registering a new Encoder for the requested type or " +
                "DiskCacheStrategy.DATA/DiskCacheStrategy.NONE if caching your transformed " +
                "resource is unnecessary."
        )

    /** Thrown when no [CoreEncoder] is registered for [dataClass]. */
    public open class NoSourceEncoderAvailableException(dataClass: KClass<*>) :
        MissingComponentException("Failed to find source encoder for data class: $dataClass")

    /** Thrown when no [CoreImageHeaderParser] has been registered. */
    public class NoImageHeaderParserException :
        MissingComponentException("Failed to find image header parser.")

    private class FallbackComponentList<C : Any> {
        private val lock = ReentrantLock()
        private val entries = ArrayList<Entry<C>>()

        fun append(typeClass: KClass<*>, component: C) {
            lock.withLock { entries.add(Entry(typeClass, component)) }
        }

        fun prepend(typeClass: KClass<*>, component: C) {
            lock.withLock { entries.add(0, Entry(typeClass, component)) }
        }

        fun findFirstInstanceEntry(instance: Any): Entry<C>? =
            lock.withLock {
                var matched: Entry<C>? = null
                for (i in entries.indices) {
                    val entry = entries[i]
                    if (entry.typeClass.isInstance(instance)) {
                        matched = entry
                        break
                    }
                }
                matched
            }

        class Entry<C : Any>(val typeClass: KClass<*>, val component: C)
    }

    public companion object {
        /** Highest-priority default decoder bucket for animated formats (GIF, WebP, etc.). */
        public const val BUCKET_ANIMATION: String = "Animation"

        /** Default decoder bucket for static raster image decoders. */
        public const val BUCKET_BITMAP: String = "Bitmap"

        /** Default decoder bucket for drawable-wrapped raster decoders. */
        public const val BUCKET_BITMAP_DRAWABLE: String = "BitmapDrawable"

        private const val BUCKET_PREPEND_ALL = "legacy_prepend_all"
        private const val BUCKET_APPEND_ALL = "legacy_append"
    }
}
