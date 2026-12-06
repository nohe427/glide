package com.bumptech.glide.core.load.model

import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.data.CoreDataFetcher

/**
 * Translates an arbitrary model of type [Model] into a [CoreDataFetcher] capable of producing data
 * of type [Data] for decoding.
 *
 * @param Model The input model type.
 * @param Data The output data type consumed by decoders.
 */
public interface CoreModelLoader<Model : Any, Data : Any> {
    /**
     * Contains the primary [sourceKey], optional [alternateKeys] pointing to equivalent cached
     * data, and the [fetcher] used to retrieve uncached data.
     *
     * @param Data The type of data loaded by [fetcher].
     */
    public class LoadData<Data : Any>(
        public val sourceKey: CoreKey,
        public val alternateKeys: List<CoreKey>,
        public val fetcher: CoreDataFetcher<Data>,
    ) {
        /** Creates a [LoadData] with an empty [alternateKeys] list. */
        public constructor(
            sourceKey: CoreKey,
            fetcher: CoreDataFetcher<Data>,
        ) : this(sourceKey, emptyList(), fetcher)
    }

    /**
     * Returns [LoadData] for [model] at target dimensions [width] and [height] with [options], or
     * `null` if this loader cannot produce a fetcher for [model].
     */
    public fun buildLoadData(
        model: Model,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): LoadData<Data>?

    /**
     * Returns `true` if [model] is of a recognized form that this loader can likely handle without
     * performing I/O.
     */
    public fun handles(model: Model): Boolean
}
