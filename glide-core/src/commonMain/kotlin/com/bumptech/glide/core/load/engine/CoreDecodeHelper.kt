package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceEncoder
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.data.CoreDataRewinder
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.registry.CoreTypeMapLookup
import kotlin.reflect.KClass

/**
 * Holds resolved request metadata and [CoreRegistry] lookups shared across [CoreDecodeJob] and its
 * [CoreDataFetcherGenerator] stages.
 *
 * Uses [CoreRegistry] and [CoreTypeMapLookup] to resolve model loaders, load paths, encoders, and
 * transformations without JVM reflection.
 */
@Suppress("LongParameterList", "TooManyFunctions")
public class CoreDecodeHelper<Transcode : Any>(
    public val registry: CoreRegistry,
    public val model: Any,
    public val signature: CoreKey,
    public val width: Int,
    public val height: Int,
    public val resourceClass: KClass<*>,
    public val transcodeClass: KClass<Transcode>,
    public val transformations: Map<KClass<*>, CoreTransformation<*>>,
    public val options: CoreOptions,
    public val diskCacheStrategy: CoreDiskCacheStrategy,
    public val diskCache: CoreDiskCache,
    public val isTransformationRequired: Boolean,
    public val isScaleOnlyOrNoTransform: Boolean,
    public val priority: CorePriority,
) {
    private val loadData = ArrayList<CoreModelLoader.LoadData<*>>()
    private val cacheKeys = ArrayList<CoreKey>()
    private var isLoadDataSet: Boolean = false
    private var isCacheKeysSet: Boolean = false

    /** Runtime [KClass] of [model]. */
    public val modelClass: KClass<*>
        get() = model::class

    /** Builds a [CoreDataRewinder] for [data]. */
    public fun <T : Any> getRewinder(data: T): CoreDataRewinder<T> = registry.getRewinder(data)

    /** Returns all registered intermediate resource classes reachable for this request. */
    public fun getRegisteredResourceClasses(): List<KClass<*>> =
        registry.getRegisteredResourceClasses(modelClass, resourceClass, transcodeClass)

    /** Returns `true` if a [CoreLoadPath] exists from [dataClass] to [transcodeClass]. */
    public fun hasLoadPath(dataClass: KClass<*>): Boolean = getLoadPath(dataClass) != null

    /**
     * Learns runtime subtype edges for fetched [data] when [CoreRegistry.typeHierarchy] is mutable.
     */
    internal fun learnDataSubtypes(data: Any, declaredDataClass: KClass<*>? = null) {
        registry.learnDataSubtypesIfMutable(data, declaredDataClass)
    }

    /** Returns the [CoreLoadPath] from [dataClass] to [transcodeClass], or `null` if none. */
    @Suppress("UNCHECKED_CAST")
    public fun <Data : Any> getLoadPath(
        dataClass: KClass<Data>
    ): CoreLoadPath<Data, *, Transcode>? =
        registry.getLoadPath(dataClass, resourceClass as KClass<Any>, transcodeClass)

    /**
     * Resolves the [CoreTransformation] for [decodedResourceClass] using [CoreTypeMapLookup] and
     * [CoreRegistry.typeHierarchy].
     */
    public fun <Z : Any> getTransformation(decodedResourceClass: KClass<Z>): CoreTransformation<Z> =
        CoreTypeMapLookup.getTransformation(
            transformations = transformations,
            resourceClass = decodedResourceClass,
            isTransformationRequired = isTransformationRequired,
            typeHierarchy = registry.typeHierarchy,
        )

    /** Returns `true` if a [CoreResourceEncoder] is registered for [resource]. */
    public fun isResourceEncoderAvailable(resource: CoreResource<*>): Boolean =
        registry.isResourceEncoderAvailable(resource)

    /** Returns the [CoreResourceEncoder] registered for [resource]. */
    public fun <Z : Any> getResultEncoder(resource: CoreResource<Z>): CoreResourceEncoder<Z> =
        registry.getResultEncoder(resource)

    /** Returns the [CoreEncoder] registered for [data]. */
    public fun <X : Any> getSourceEncoder(data: X): CoreEncoder<X> = registry.getSourceEncoder(data)

    /** Returns all model loaders capable of handling [targetModel], or empty if none match. */
    public fun <Model : Any> getModelLoadersOrEmpty(
        targetModel: Model
    ): List<CoreModelLoader<Model, *>> =
        try {
            registry.getModelLoaders(targetModel)
        } catch (_: CoreRegistry.NoModelLoaderAvailableException) {
            emptyList()
        }

    /** Returns `true` if [key] matches any primary source key produced by [getLoadData]. */
    public fun isSourceKey(key: CoreKey): Boolean {
        val currentLoadData = getLoadData()
        for (i in currentLoadData.indices) {
            if (currentLoadData[i].sourceKey == key) {
                return true
            }
        }
        return false
    }

    /** Returns all non-null [CoreModelLoader.LoadData] instances for [model]. */
    public fun getLoadData(): List<CoreModelLoader.LoadData<*>> {
        if (!isLoadDataSet) {
            isLoadDataSet = true
            loadData.clear()
            val modelLoaders = registry.getModelLoaders(model)
            for (i in modelLoaders.indices) {
                val current = modelLoaders[i].buildLoadData(model, width, height, options)
                if (current != null) {
                    loadData.add(current)
                }
            }
        }
        return loadData
    }

    /** Returns all distinct primary and alternate cache keys across [getLoadData]. */
    public fun getCacheKeys(): List<CoreKey> {
        if (!isCacheKeysSet) {
            isCacheKeysSet = true
            cacheKeys.clear()
            val currentLoadData = getLoadData()
            for (i in currentLoadData.indices) {
                val data = currentLoadData[i]
                if (data.sourceKey !in cacheKeys) {
                    cacheKeys.add(data.sourceKey)
                }
                for (j in data.alternateKeys.indices) {
                    val alt = data.alternateKeys[j]
                    if (alt !in cacheKeys) {
                        cacheKeys.add(alt)
                    }
                }
            }
        }
        return cacheKeys
    }
}
