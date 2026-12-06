package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.data.CoreDataRewinder
import kotlin.reflect.KClass

/**
 * Attempts to decode and transcode fetched data of type [Data] by trying one or more
 * [CoreDecodePath]s in priority order.
 *
 * @param Data The fetched data type.
 * @param ResourceType The intermediate decoded resource type.
 * @param Transcode The final transcoded resource type.
 */
public class CoreLoadPath<Data : Any, ResourceType : Any, Transcode : Any>(
    public val dataClass: KClass<Data>,
    public val resourceClass: KClass<ResourceType>,
    public val transcodeClass: KClass<Transcode>,
    public val decodePaths: List<CoreDecodePath<Data, ResourceType, Transcode>>,
) {
    private val failureMessage: String

    init {
        require(decodePaths.isNotEmpty()) { "decodePaths must not be empty" }
        failureMessage =
            "Failed CoreLoadPath{" +
                "${dataClass.simpleName ?: "Unknown"}->" +
                "${resourceClass.simpleName ?: "Unknown"}->" +
                "${transcodeClass.simpleName ?: "Unknown"}}"
    }

    /**
     * Attempts each [CoreDecodePath] in order until one succeeds, or throws [CoreGlideException]
     * aggregating all path failures.
     */
    public fun load(
        rewinder: CoreDataRewinder<Data>,
        options: CoreOptions,
        width: Int,
        height: Int,
        decodeCallback: CoreDecodePath.DecodeCallback<ResourceType>,
    ): CoreResource<Transcode> {
        var result: CoreResource<Transcode>? = null
        var exceptions: MutableList<Throwable>? = null
        for (i in decodePaths.indices) {
            val path = decodePaths[i]
            try {
                result = path.decode(rewinder, width, height, options, decodeCallback)
            } catch (e: CoreGlideException) {
                if (exceptions == null) {
                    exceptions = ArrayList()
                }
                exceptions.add(e)
            }
            if (result != null) {
                break
            }
        }
        return result ?: throw CoreGlideException(failureMessage, exceptions ?: emptyList())
    }

    /**
     * Suspends while attempting each [CoreDecodePath] in order until one succeeds, or throws
     * [CoreGlideException] aggregating all path failures.
     */
    public suspend fun loadSuspending(
        rewinder: CoreDataRewinder<Data>,
        options: CoreOptions,
        width: Int,
        height: Int,
        decodeCallback: CoreDecodePath.DecodeCallback<ResourceType>,
    ): CoreResource<Transcode> {
        var result: CoreResource<Transcode>? = null
        var exceptions: MutableList<Throwable>? = null
        for (i in decodePaths.indices) {
            val path = decodePaths[i]
            try {
                result = path.decodeSuspending(rewinder, width, height, options, decodeCallback)
            } catch (e: CoreGlideException) {
                if (exceptions == null) {
                    exceptions = ArrayList()
                }
                exceptions.add(e)
            }
            if (result != null) {
                break
            }
        }
        return result ?: throw CoreGlideException(failureMessage, exceptions ?: emptyList())
    }

    override fun toString(): String = "CoreLoadPath{decodePaths=$decodePaths}"
}
