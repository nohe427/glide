package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.concurrent.AtomicRef
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreEncodeStrategy
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceEncoder
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.util.CoreLogger
import kotlin.reflect.KClass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Structured-coroutine decode state machine responsible for loading, decoding, transforming,
 * transcoding, and deferred disk-cache encoding of a single resource request.
 *
 * Replaces Glide's thread-comparison rescheduling (`Thread.currentThread() != currentThread`) with
 * explicit stage transitions across [GlideDispatchers] and [PriorityGate]:
 * - `RESOURCE_CACHE` & `DATA_CACHE` run via [GlideDispatchers.withDisk]
 * - `SOURCE` runs via [GlideDispatchers.withSource], [GlideDispatchers.withUnlimitedSource], or
 *   [GlideDispatchers.withAnimation]
 *
 * Preserves [CoreLockedResource] + deferred disk encoding so callbacks are notified immediately
 * while disk writes finish safely before unlocking, and propagates [CancellationException] without
 * swallowing it as a [CoreGlideException].
 *
 * @param R The final transcoded resource type.
 */
@Suppress("LongParameterList", "TooManyFunctions")
public class CoreDecodeJob<R : Any>(
    private val decodeHelper: CoreDecodeHelper<R>,
    private val dispatchers: GlideDispatchers,
    private val engineKey: CoreKey,
    private val onlyRetrieveFromCache: Boolean,
    private val useUnlimitedSourcePool: Boolean,
    private val useAnimationPool: Boolean,
    private val callback: Callback<R>,
    private val decodePolicyHook: DecodePolicyHook = NoOpDecodePolicyHook,
) {
    /** Callback invoked by [CoreDecodeJob] when decoding succeeds or exhausts all stages. */
    public interface Callback<R : Any> {
        /** Called when [resource] has been decoded and transcoded from [dataSource]. */
        public fun onResourceReady(
            resource: CoreResource<R>,
            dataSource: CoreDataSource,
            isLoadedFromAlternateCacheKey: Boolean,
        )

        /** Called when all viable decode stages failed with aggregated causes in [e]. */
        public fun onLoadFailed(e: CoreGlideException)
    }

    private val throwables = ArrayList<Throwable>()
    private val deferredEncodeManager = DeferredEncodeManager()
    private val isCancelledFlag = AtomicBoolean(false)
    private val currentGenerator = AtomicRef<CoreDataFetcherGenerator?>(null)

    private var stage: Stage = Stage.INITIALIZE
    private var isCallbackNotified: Boolean = false

    /**
     * Returns `true` if this job will attempt to decode from disk cache before falling back to
     * source loading.
     */
    public fun willDecodeFromCache(): Boolean {
        val firstStage = getNextStage(Stage.INITIALIZE)
        return firstStage == Stage.RESOURCE_CACHE || firstStage == Stage.DATA_CACHE
    }

    /** Signals cancellation to this job and any active [CoreDataFetcherGenerator]. */
    public fun cancel() {
        isCancelledFlag.value = true
        currentGenerator.value?.cancel()
    }

    /**
     * Executes the structured decode pipeline across cache and source stages, invoking [callback]
     * with the resulting resource or aggregated [CoreGlideException].
     *
     * Never catches or swallows [CancellationException]; cleans up active generators and any locked
     * deferred-encode resource on cancellation or error.
     */
    @Suppress("TooGenericExceptionCaught", "ThrowsCount")
    public suspend fun run() {
        var decoded: DecodedResult<R>? = null
        try {
            currentCoroutineContext().ensureActive()
            if (isCancelledFlag.value) {
                return
            }
            stage = getNextStage(Stage.INITIALIZE)

            if (stage == Stage.RESOURCE_CACHE || stage == Stage.DATA_CACHE) {
                decoded = dispatchers.withDisk(decodeHelper.priority) { runCacheStages() }
            }

            if (decoded == null && !isCancelledFlag.value && stage == Stage.SOURCE) {
                currentCoroutineContext().ensureActive()
                decoded = withActiveSourceDispatcher { runStage(Stage.SOURCE) }
            }

            currentCoroutineContext().ensureActive()
            if (isCancelledFlag.value) {
                cleanupUndeliveredDecoded(decoded)
                decoded = null
                return
            }

            val ready = decoded
            if (ready != null) {
                decoded = null
                notifyEncodeAndRelease(
                    resource = ready.resource,
                    dataSource = ready.dataSource,
                    isLoadedFromAlternateCacheKey = ready.isLoadedFromAlternateCacheKey,
                )
            } else {
                notifyFailed()
            }
        } catch (e: CancellationException) {
            cleanupUndeliveredDecoded(decoded)
            decoded = null
            throw e
        } catch (e: CoreCallbackException) {
            deferredEncodeManager.unlockAndClear()
            throw e
        } catch (e: Exception) {
            handleUnexpectedFailure(e, decoded)
            decoded = null
        } catch (t: Throwable) {
            handleUnexpectedFailure(t, decoded)
            decoded = null
            throw t
        } finally {
            closeCurrentGenerator()
        }
    }

    private suspend fun runCacheStages(): DecodedResult<R>? {
        while (
            !isCancelledFlag.value && (stage == Stage.RESOURCE_CACHE || stage == Stage.DATA_CACHE)
        ) {
            currentCoroutineContext().ensureActive()
            val decoded = runStage(stage)
            if (decoded != null) {
                return decoded
            }
            stage = getNextStage(stage)
        }
        return null
    }

    private suspend fun runStage(targetStage: Stage): DecodedResult<R>? {
        val generator = createGenerator(targetStage)
        var result: DecodedResult<R>? = null
        if (generator != null) {
            currentGenerator.value = generator
            try {
                while (!isCancelledFlag.value && result == null) {
                    currentCoroutineContext().ensureActive()
                    val outcome = generator.fetchNext() ?: break
                    result = handleFetchOutcome(outcome)
                }
            } finally {
                closeCurrentGenerator()
            }
        }
        return result
    }

    private suspend fun handleFetchOutcome(
        outcome: CoreDataFetcherGenerator.FetchOutcome
    ): DecodedResult<R>? =
        when (outcome) {
            is CoreDataFetcherGenerator.FetchOutcome.Failed -> {
                outcome.fetcher.cleanup()
                throwables.add(CoreGlideException("Fetching data failed", outcome.exception))
                null
            }
            is CoreDataFetcherGenerator.FetchOutcome.DataReady -> {
                val resource = decodeFromData(outcome)
                if (resource != null) {
                    initializeAndWrapResult(resource, outcome)
                } else {
                    deferredEncodeManager.recycleAndUnlockIfPending()
                    null
                }
            }
        }

    @Suppress("TooGenericExceptionCaught")
    private fun initializeAndWrapResult(
        resource: CoreResource<R>,
        outcome: CoreDataFetcherGenerator.FetchOutcome.DataReady,
    ): DecodedResult<R> {
        try {
            if (resource is CoreInitializable) {
                resource.initialize()
            }
            val cacheKeys = decodeHelper.getCacheKeys()
            val isAlternate = cacheKeys.isNotEmpty() && outcome.sourceKey != cacheKeys[0]
            return DecodedResult(
                resource = resource,
                dataSource = outcome.dataSource,
                isLoadedFromAlternateCacheKey = isAlternate,
            )
        } catch (t: Throwable) {
            recycleSuppressingFailure(resource, t)
            throw t
        }
    }

    private fun createGenerator(targetStage: Stage): CoreDataFetcherGenerator? =
        when (targetStage) {
            Stage.RESOURCE_CACHE -> CoreResourceCacheGenerator(decodeHelper)
            Stage.DATA_CACHE -> CoreDataCacheGenerator(decodeHelper)
            Stage.SOURCE -> CoreSourceGenerator(decodeHelper)
            Stage.FINISHED -> null
            else -> throw IllegalStateException("Unrecognized stage: $targetStage")
        }

    private fun closeCurrentGenerator() {
        val gen = currentGenerator.getAndSet(null)
        gen?.close()
    }

    private suspend fun <T> withActiveSourceDispatcher(block: suspend () -> T): T =
        when {
            useUnlimitedSourcePool -> dispatchers.withUnlimitedSource(block)
            useAnimationPool -> dispatchers.withAnimation(decodeHelper.priority, block)
            else -> dispatchers.withSource(decodeHelper.priority, block)
        }

    private suspend fun decodeFromData(
        outcome: CoreDataFetcherGenerator.FetchOutcome.DataReady
    ): CoreResource<R>? {
        try {
            val data = outcome.data
            var result: CoreResource<R>? = null
            if (data != null) {
                val scopeToken = decodePolicyHook.enterDecodeScope(decodeHelper.options)
                result =
                    try {
                        decodeFromFetcher(
                            data = data,
                            dataSource = outcome.dataSource,
                            sourceKey = outcome.sourceKey,
                            declaredDataClass = outcome.fetcher.dataClass,
                        )
                    } catch (e: CoreGlideException) {
                        throwables.add(e)
                        null
                    } finally {
                        decodePolicyHook.exitDecodeScope(scopeToken)
                    }
            }
            if (result == null) {
                deferredEncodeManager.recycleAndUnlockIfPending()
            }
            return result
        } finally {
            outcome.fetcher.cleanup()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun <Data : Any> decodeFromFetcher(
        data: Data,
        dataSource: CoreDataSource,
        sourceKey: CoreKey,
        declaredDataClass: KClass<*>?,
    ): CoreResource<R>? {
        decodeHelper.learnDataSubtypes(data, declaredDataClass)
        val dataClass = data::class as KClass<Data>
        val path = decodeHelper.getLoadPath(dataClass) ?: return null
        return runLoadPath(data, dataSource, sourceKey, path)
    }

    private suspend fun <Data : Any, ResourceType : Any> runLoadPath(
        data: Data,
        dataSource: CoreDataSource,
        sourceKey: CoreKey,
        path: CoreLoadPath<Data, ResourceType, R>,
    ): CoreResource<R> {
        val effectiveOptions =
            decodePolicyHook.prepareDecodeOptions(
                options = decodeHelper.options,
                dataSource = dataSource,
                isScaleOnlyOrNoTransform = decodeHelper.isScaleOnlyOrNoTransform,
            )
        val rewinder = decodeHelper.getRewinder(data)
        return try {
            path.loadSuspending(
                rewinder = rewinder,
                options = effectiveOptions,
                width = decodeHelper.width,
                height = decodeHelper.height,
                decodeCallback =
                    object : CoreDecodePath.DecodeCallback<ResourceType> {
                        override fun onResourceDecoded(
                            resource: CoreResource<ResourceType>
                        ): CoreResource<ResourceType> =
                            onResourceDecodedInternal(dataSource, sourceKey, resource)
                    },
            )
        } finally {
            rewinder.cleanup()
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun <Z : Any> onResourceDecodedInternal(
        dataSource: CoreDataSource,
        sourceKey: CoreKey,
        decoded: CoreResource<Z>,
    ): CoreResource<Z> {
        // Any pending entry from an earlier failed path or stage is stale once a new resource
        // enters decode post-processing, even if this path skips deferred encoding.
        deferredEncodeManager.recycleAndUnlockIfPending()
        val resourceClass = decoded.resourceClass
        var appliedTransformation: CoreTransformation<Z>? = null
        var transformed = decoded
        var decodedRecycled = false
        try {
            if (dataSource != CoreDataSource.RESOURCE_DISK_CACHE) {
                appliedTransformation = decodeHelper.getTransformation(resourceClass)
                if (!decodePolicyHook.shouldBypassTransformation(decoded, decodeHelper.options)) {
                    transformed =
                        appliedTransformation.transform(
                            resource = decoded,
                            outWidth = decodeHelper.width,
                            outHeight = decodeHelper.height,
                        )
                }
            }
            if (decoded != transformed) {
                decodedRecycled = true
                decoded.recycle()
            }
            return maybeInitDeferredEncode(
                dataSource = dataSource,
                sourceKey = sourceKey,
                appliedTransformation = appliedTransformation,
                transformed = transformed,
            )
        } catch (t: Throwable) {
            if (!decodedRecycled) {
                recycleSuppressingFailure(decoded, t)
            }
            if (transformed !== decoded && !deferredEncodeManager.hasResourceToEncode()) {
                recycleSuppressingFailure(transformed, t)
            }
            throw t
        }
    }

    private fun <Z : Any> maybeInitDeferredEncode(
        dataSource: CoreDataSource,
        sourceKey: CoreKey,
        appliedTransformation: CoreTransformation<Z>?,
        transformed: CoreResource<Z>,
    ): CoreResource<Z> {
        val encoder: CoreResourceEncoder<Z>?
        val encodeStrategy: CoreEncodeStrategy
        if (decodeHelper.isResourceEncoderAvailable(transformed)) {
            encoder = decodeHelper.getResultEncoder(transformed)
            encodeStrategy = encoder.getEncodeStrategy(decodeHelper.options)
        } else {
            encoder = null
            encodeStrategy = CoreEncodeStrategy.NONE
        }

        var result: CoreResource<Z> = transformed
        val isFromAlternateCacheKey = !decodeHelper.isSourceKey(sourceKey)
        if (
            decodeHelper.diskCacheStrategy.isResourceCacheable(
                isFromAlternateCacheKey = isFromAlternateCacheKey,
                dataSource = dataSource,
                encodeStrategy = encodeStrategy,
            )
        ) {
            if (encoder != null && encodeStrategy != CoreEncodeStrategy.NONE) {
                val cacheKey =
                    buildResourceDiskCacheKey(
                        encodeStrategy = encodeStrategy,
                        sourceKey = sourceKey,
                        appliedTransformation = appliedTransformation,
                        resourceSubClass = transformed.resourceClass,
                    )
                val lockedResult = CoreLockedResource(transformed)
                deferredEncodeManager.init(cacheKey, encoder, lockedResult)
                result = lockedResult
            } else if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                CoreLogger.d(
                    TAG,
                    "No active CoreResourceEncoder for ${transformed.resourceClass} " +
                        "(encodeStrategy=$encodeStrategy); skipping resource disk cache write.",
                )
            }
        }
        return result
    }

    @Suppress("TooGenericExceptionCaught")
    private fun recycleSuppressingFailure(resource: CoreResource<*>, primaryFailure: Throwable) {
        try {
            resource.recycle()
        } catch (recycleFailure: Throwable) {
            primaryFailure.addSuppressed(recycleFailure)
        }
    }

    private fun buildResourceDiskCacheKey(
        encodeStrategy: CoreEncodeStrategy,
        sourceKey: CoreKey,
        appliedTransformation: CoreTransformation<*>?,
        resourceSubClass: KClass<*>,
    ): CoreKey =
        when (encodeStrategy) {
            CoreEncodeStrategy.SOURCE -> CoreDataCacheKey(sourceKey, decodeHelper.signature)
            CoreEncodeStrategy.TRANSFORMED ->
                CoreResourceCacheKey(
                    sourceKey = sourceKey,
                    signature = decodeHelper.signature,
                    width = decodeHelper.width,
                    height = decodeHelper.height,
                    transformation = appliedTransformation,
                    decodedResourceClass = resourceSubClass,
                    options = decodeHelper.options,
                )
            CoreEncodeStrategy.NONE ->
                throw IllegalArgumentException("Unknown strategy: $encodeStrategy")
        }

    private suspend fun notifyEncodeAndRelease(
        resource: CoreResource<R>,
        dataSource: CoreDataSource,
        isLoadedFromAlternateCacheKey: Boolean,
    ) {
        var lockedResource: CoreLockedResource<R>? = null
        val result: CoreResource<R> =
            if (
                deferredEncodeManager.hasResourceToEncode() &&
                    !deferredEncodeManager.isLockedResource(resource)
            ) {
                CoreLockedResource(resource).also { lockedResource = it }
            } else {
                resource
            }

        try {
            notifyComplete(result, dataSource, isLoadedFromAlternateCacheKey)

            stage = Stage.ENCODE
            if (deferredEncodeManager.hasResourceToEncode()) {
                dispatchers.withDisk(decodeHelper.priority) {
                    deferredEncodeManager.encode(decodeHelper.diskCache, decodeHelper.options)
                }
            }
        } finally {
            releaseAfterNotify(resource, lockedResource)
        }
    }

    private fun releaseAfterNotify(
        resource: CoreResource<R>,
        lockedResource: CoreLockedResource<R>?,
    ) {
        try {
            if (!isCallbackNotified) {
                (lockedResource ?: resource).recycle()
            }
        } finally {
            try {
                lockedResource?.unlock()
            } finally {
                if (isCallbackNotified) {
                    deferredEncodeManager.unlockAndClear()
                } else {
                    deferredEncodeManager.recycleAndUnlockIfPending()
                }
            }
        }
    }

    private fun cleanupUndeliveredDecoded(decoded: DecodedResult<R>?) {
        if (!isCallbackNotified) {
            try {
                decoded?.resource?.recycle()
            } finally {
                deferredEncodeManager.recycleAndUnlockIfPending()
            }
        } else {
            deferredEncodeManager.unlockAndClear()
        }
    }

    private fun handleUnexpectedFailure(t: Throwable, decoded: DecodedResult<R>?) {
        if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
            CoreLogger.d(
                TAG,
                "CoreDecodeJob threw unexpectedly, isCancelled: ${isCancelledFlag.value}, " +
                    "stage: $stage, key: $engineKey",
                t,
            )
        }
        cleanupUndeliveredDecoded(decoded)
        if (stage != Stage.ENCODE && !isCallbackNotified && !isCancelledFlag.value) {
            throwables.add(t)
            notifyFailed()
        }
    }

    private fun notifyComplete(
        resource: CoreResource<R>,
        dataSource: CoreDataSource,
        isLoadedFromAlternateCacheKey: Boolean,
    ) {
        setNotifiedOrThrow()
        callback.onResourceReady(resource, dataSource, isLoadedFromAlternateCacheKey)
    }

    private fun notifyFailed() {
        deferredEncodeManager.recycleAndUnlockIfPending()
        setNotifiedOrThrow()
        val exception = CoreGlideException("Failed to load resource", throwables.toList())
        callback.onLoadFailed(exception)
    }

    private fun setNotifiedOrThrow() {
        if (isCallbackNotified) {
            throw IllegalStateException("Already notified")
        }
        isCallbackNotified = true
    }

    private fun getNextStage(current: Stage): Stage =
        when (current) {
            Stage.INITIALIZE ->
                if (decodeHelper.diskCacheStrategy.decodeCachedResource()) {
                    Stage.RESOURCE_CACHE
                } else {
                    getNextStage(Stage.RESOURCE_CACHE)
                }
            Stage.RESOURCE_CACHE ->
                if (decodeHelper.diskCacheStrategy.decodeCachedData()) {
                    Stage.DATA_CACHE
                } else {
                    getNextStage(Stage.DATA_CACHE)
                }
            Stage.DATA_CACHE -> if (onlyRetrieveFromCache) Stage.FINISHED else Stage.SOURCE
            Stage.SOURCE,
            Stage.ENCODE,
            Stage.FINISHED -> Stage.FINISHED
        }

    private class DecodedResult<R : Any>(
        val resource: CoreResource<R>,
        val dataSource: CoreDataSource,
        val isLoadedFromAlternateCacheKey: Boolean,
    )

    private class DeferredEncodeManager {
        private var key: CoreKey? = null
        private var encoder: CoreResourceEncoder<Any>? = null
        private var toEncode: CoreLockedResource<Any>? = null

        @Suppress("UNCHECKED_CAST")
        fun <X : Any> init(
            key: CoreKey,
            encoder: CoreResourceEncoder<X>,
            toEncode: CoreLockedResource<X>,
        ) {
            recycleAndUnlockIfPending()
            this.key = key
            this.encoder = encoder as CoreResourceEncoder<Any>
            this.toEncode = toEncode as CoreLockedResource<Any>
        }

        fun hasResourceToEncode(): Boolean = toEncode != null

        fun isLockedResource(resource: CoreResource<*>): Boolean = toEncode === resource

        suspend fun encode(diskCache: CoreDiskCache, options: CoreOptions) {
            val encodeKey = key
            val resourceEncoder = encoder
            val locked = toEncode
            if (encodeKey != null && resourceEncoder != null && locked != null) {
                try {
                    diskCache.put(encodeKey) { sink ->
                        resourceEncoder.encode(locked, sink, options)
                    }
                } finally {
                    clear()
                    locked.unlock()
                }
            }
        }

        fun unlockAndClear() {
            val locked = toEncode
            clear()
            locked?.unlock()
        }

        fun recycleAndUnlockIfPending() {
            val locked = toEncode
            if (locked != null) {
                clear()
                try {
                    locked.recycle()
                } finally {
                    locked.unlock()
                }
            }
        }

        fun clear() {
            key = null
            encoder = null
            toEncode = null
        }
    }

    private enum class Stage {
        INITIALIZE,
        RESOURCE_CACHE,
        DATA_CACHE,
        SOURCE,
        ENCODE,
        FINISHED,
    }

    private companion object {
        private const val TAG = "CoreDecodeJob"
    }
}
