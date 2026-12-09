package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.CoreSuspendResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataRewinder
import com.bumptech.glide.core.load.resource.transcode.CoreResourceTranscoder
import com.bumptech.glide.core.util.CoreLogger
import kotlin.reflect.KClass
import kotlinx.coroutines.CancellationException

/**
 * Attempts to decode a [ResourceType] from [DataType] using an ordered list of
 * [CoreResourceDecoder]s, invokes [DecodeCallback] for transformation, and transcodes the result
 * into [Transcode].
 *
 * @param DataType The raw data type decoded from.
 * @param ResourceType The intermediate decoded resource type.
 * @param Transcode The final transcoded resource type.
 */
public class CoreDecodePath<DataType : Any, ResourceType : Any, Transcode : Any>(
    public val dataClass: KClass<DataType>,
    public val resourceClass: KClass<ResourceType>,
    public val transcodeClass: KClass<Transcode>,
    public val decoders: List<CoreResourceDecoder<DataType, ResourceType>>,
    public val transcoder: CoreResourceTranscoder<ResourceType, Transcode>,
) {
    private val failureMessage: String =
        "Failed CoreDecodePath{" +
            "${dataClass.simpleName ?: "Unknown"}->" +
            "${resourceClass.simpleName ?: "Unknown"}->" +
            "${transcodeClass.simpleName ?: "Unknown"}}"

    /**
     * Decodes from [rewinder] for target [width] and [height] with [options], passes the decoded
     * resource to [callback], and transcodes the returned resource.
     */
    public fun decode(
        rewinder: CoreDataRewinder<DataType>,
        width: Int,
        height: Int,
        options: CoreOptions,
        callback: DecodeCallback<ResourceType>,
    ): CoreResource<Transcode>? {
        val decoded = decodeResource(rewinder, width, height, options)
        return transformAndTranscode(decoded, options, callback)
    }

    /**
     * Suspends while decoding from [rewinder] for target [width] and [height] with [options],
     * invoking [CoreSuspendResourceDecoder.decodeSuspending] for asynchronous decoders and
     * [CoreResourceDecoder.decode] for synchronous decoders, then transforms and transcodes the
     * result.
     */
    public suspend fun decodeSuspending(
        rewinder: CoreDataRewinder<DataType>,
        width: Int,
        height: Int,
        options: CoreOptions,
        callback: DecodeCallback<ResourceType>,
    ): CoreResource<Transcode>? {
        val decoded = decodeResourceSuspending(rewinder, width, height, options)
        return transformAndTranscode(decoded, options, callback)
    }

    @Suppress("TooGenericExceptionCaught")
    private fun transformAndTranscode(
        decoded: CoreResource<ResourceType>,
        options: CoreOptions,
        callback: DecodeCallback<ResourceType>,
    ): CoreResource<Transcode>? {
        val transformed = callback.onResourceDecoded(decoded)
        val transcoded =
            try {
                transcoder.transcode(transformed, options)
            } catch (t: Throwable) {
                try {
                    transformed.recycle()
                } catch (recycleFailure: Throwable) {
                    t.addSuppressed(recycleFailure)
                }
                throw t
            }
        if (transcoded == null) {
            transformed.recycle()
        }
        return transcoded
    }

    @Suppress("TooGenericExceptionCaught")
    private fun decodeResource(
        rewinder: CoreDataRewinder<DataType>,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<ResourceType> {
        var result: CoreResource<ResourceType>? = null
        var exceptions: MutableList<Throwable>? = null
        for (i in decoders.indices) {
            val decoder = decoders[i]
            try {
                val data = rewinder.rewindAndGet()
                if (decoder.handles(data, options)) {
                    val rewound = rewinder.rewindAndGet()
                    result = decoder.decode(rewound, width, height, options)
                }
            } catch (e: Exception) {
                // Mirror Glide #2406: unexpected decoder failures should not abort remaining
                // fallback decoders in the decode path.
                if (CoreLogger.isLoggable(TAG, CoreLogger.VERBOSE)) {
                    CoreLogger.v(TAG, "Failed to decode data for $decoder", e)
                }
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

    @Suppress("TooGenericExceptionCaught")
    private suspend fun decodeResourceSuspending(
        rewinder: CoreDataRewinder<DataType>,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<ResourceType> {
        var result: CoreResource<ResourceType>? = null
        var exceptions: MutableList<Throwable>? = null
        for (i in decoders.indices) {
            val decoder = decoders[i]
            try {
                val data = rewinder.rewindAndGet()
                if (decoder.handles(data, options)) {
                    val rewound = rewinder.rewindAndGet()
                    result =
                        if (decoder is CoreSuspendResourceDecoder) {
                            decoder.decodeSuspending(rewound, width, height, options)
                        } else {
                            decoder.decode(rewound, width, height, options)
                        }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Mirror Glide #2406: unexpected decoder failures should not abort remaining
                // fallback decoders in the decode path.
                if (CoreLogger.isLoggable(TAG, CoreLogger.VERBOSE)) {
                    CoreLogger.v(TAG, "Failed to decode data for $decoder", e)
                }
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

    override fun toString(): String =
        "CoreDecodePath{dataClass=$dataClass, decoders=$decoders, transcoder=$transcoder}"

    /** Callback invoked after a resource is decoded and before it is transcoded. */
    public interface DecodeCallback<ResourceType : Any> {
        /** Transforms or post-processes [resource] and returns the resulting resource. */
        public fun onResourceDecoded(
            resource: CoreResource<ResourceType>
        ): CoreResource<ResourceType>
    }

    private companion object {
        private const val TAG = "CoreDecodePath"
    }
}
