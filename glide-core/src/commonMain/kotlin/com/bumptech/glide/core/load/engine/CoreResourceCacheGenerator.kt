package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.concurrent.AtomicRef
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
import okio.Path

/**
 * Generates [CoreDataFetcher]s from [CoreDiskCache] entries containing downsampled and transformed
 * resources keyed by [CoreResourceCacheKey].
 */
public class CoreResourceCacheGenerator(private val helper: CoreDecodeHelper<*>) :
    CoreDataFetcherGenerator {
    private var sourceIdIndex: Int = 0
    private var resourceClassIndex: Int = -1
    private var sourceKey: CoreKey? = null
    private var currentKey: CoreResourceCacheKey? = null
    private var currentSnapshot: CoreDiskCache.Snapshot? = null
    private var candidateFetchers: List<CoreDataFetcher<*>> = emptyList()
    private var candidateIndex: Int = 0
    private val activeFetcher = AtomicRef<CoreDataFetcher<*>?>(null)

    override suspend fun fetchNext(): CoreDataFetcherGenerator.FetchOutcome? {
        val sourceIds = helper.getCacheKeys()
        val resourceClasses = if (sourceIds.isEmpty()) emptyList() else resolveResourceClasses()
        val hasCandidate =
            sourceIds.isNotEmpty() &&
                resourceClasses.isNotEmpty() &&
                advanceToNextCandidateSnapshot(sourceIds, resourceClasses)
        if (!hasCandidate) {
            return null
        }

        val fetcher = candidateFetchers[candidateIndex++]
        val resolvedSourceKey = checkNotNull(sourceKey)
        val attemptedKey = checkNotNull(currentKey)
        activeFetcher.value = fetcher
        return try {
            awaitCoreDataFetcher(
                fetcher = fetcher,
                priority = helper.priority,
                sourceKey = resolvedSourceKey,
                dataSource = CoreDataSource.RESOURCE_DISK_CACHE,
                attemptedKey = attemptedKey,
            )
        } finally {
            activeFetcher.value = null
        }
    }

    private fun resolveResourceClasses(): List<kotlin.reflect.KClass<*>> {
        val resourceClasses = helper.getRegisteredResourceClasses()
        if (resourceClasses.isEmpty() && helper.transcodeClass != Path::class) {
            throw IllegalStateException(
                "Failed to find any load path from ${helper.modelClass} to ${helper.transcodeClass}"
            )
        }
        return resourceClasses
    }

    private suspend fun advanceToNextCandidateSnapshot(
        sourceIds: List<CoreKey>,
        resourceClasses: List<kotlin.reflect.KClass<*>>,
    ): Boolean {
        var found = candidateIndex < candidateFetchers.size
        while (!found) {
            closeCurrentSnapshot()
            resourceClassIndex++
            if (resourceClassIndex >= resourceClasses.size) {
                sourceIdIndex++
                if (sourceIdIndex >= sourceIds.size) {
                    break
                }
                resourceClassIndex = 0
            }

            val sourceId = sourceIds[sourceIdIndex]
            val resourceClass = resourceClasses[resourceClassIndex]
            val transformation = helper.getTransformation(resourceClass)
            val resourceCacheKey =
                CoreResourceCacheKey(
                    sourceKey = sourceId,
                    signature = helper.signature,
                    width = helper.width,
                    height = helper.height,
                    transformation = transformation,
                    decodedResourceClass = resourceClass,
                    options = helper.options,
                )
            val snapshot = helper.diskCache.get(resourceCacheKey)
            if (snapshot != null) {
                currentSnapshot = snapshot
                sourceKey = sourceId
                currentKey = resourceCacheKey
                candidateFetchers =
                    buildSnapshotCandidateFetchers(
                        snapshot = snapshot,
                        helper = helper,
                        dataSource = CoreDataSource.RESOURCE_DISK_CACHE,
                    )
                candidateIndex = 0
                found = candidateIndex < candidateFetchers.size
            }
        }
        return found
    }

    override fun cancel() {
        activeFetcher.value?.cancel()
    }

    override fun close() {
        closeCurrentSnapshot()
    }

    private fun closeCurrentSnapshot() {
        val snapshot = currentSnapshot
        currentSnapshot = null
        candidateFetchers = emptyList()
        candidateIndex = 0
        snapshot?.close()
    }
}
