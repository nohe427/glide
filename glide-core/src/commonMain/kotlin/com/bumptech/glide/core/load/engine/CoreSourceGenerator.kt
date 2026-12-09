package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.concurrent.AtomicRef
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.data.CoreDataRewinder
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.util.CoreLogger
import kotlinx.coroutines.CancellationException
import okio.IOException

/**
 * Generates [CoreDataFetcher]s from original source data via registered [CoreModelLoader]s.
 *
 * When [CoreDiskCacheStrategy.isDataCacheable] is `true` for the source fetcher's [CoreDataSource],
 * retrieved data is first encoded into [CoreDecodeHelper.diskCache] and then read back through an
 * internal [CoreDataCacheGenerator] (preserving the original [CoreDataSource]), falling back to
 * direct decoding if the disk cache write did not persist an entry.
 */
public class CoreSourceGenerator(private val helper: CoreDecodeHelper<*>) :
    CoreDataFetcherGenerator {
    private var loadDataListIndex: Int = 0
    private var sourceCacheGenerator: CoreDataCacheGenerator? = null
    private var currentLoadDataDataSource: CoreDataSource? = null
    private val activeFetcher = AtomicRef<CoreDataFetcher<*>?>(null)

    override suspend fun fetchNext(): CoreDataFetcherGenerator.FetchOutcome? {
        var result: CoreDataFetcherGenerator.FetchOutcome? = null
        while (result == null) {
            val cachedOutcome = fetchFromSourceCacheGenerator()
            if (cachedOutcome != null) {
                result = cachedOutcome
            } else {
                val nextLoadData = findNextLoadData() ?: break
                result = fetchSourceCandidate(nextLoadData)
            }
        }
        return result
    }

    private fun findNextLoadData(): CoreModelLoader.LoadData<*>? {
        val allLoadData = helper.getLoadData()
        var found: CoreModelLoader.LoadData<*>? = null
        while (loadDataListIndex < allLoadData.size && found == null) {
            val candidate = allLoadData[loadDataListIndex++]
            if (
                helper.diskCacheStrategy.isDataCacheable(candidate.fetcher.dataSource) ||
                    helper.hasLoadPath(candidate.fetcher.dataClass)
            ) {
                found = candidate
            }
        }
        return found
    }

    private suspend fun fetchFromSourceCacheGenerator(): CoreDataFetcherGenerator.FetchOutcome? {
        val generator = sourceCacheGenerator
        val outcome = generator?.fetchNext()
        return if (generator == null || outcome == null) {
            if (generator != null) {
                generator.close()
                sourceCacheGenerator = null
                currentLoadDataDataSource = null
            }
            null
        } else {
            val originalDataSource = checkNotNull(currentLoadDataDataSource)
            // Override DATA_DISK_CACHE with the original source fetcher's DataSource, matching
            // SourceGenerator.java.
            when (outcome) {
                is CoreDataFetcherGenerator.FetchOutcome.DataReady ->
                    CoreDataFetcherGenerator.FetchOutcome.DataReady(
                        sourceKey = outcome.sourceKey,
                        data = outcome.data,
                        fetcher = outcome.fetcher,
                        dataSource = originalDataSource,
                        attemptedKey = outcome.sourceKey,
                    )
                is CoreDataFetcherGenerator.FetchOutcome.Failed ->
                    CoreDataFetcherGenerator.FetchOutcome.Failed(
                        attemptedKey = outcome.attemptedKey,
                        exception = outcome.exception,
                        fetcher = outcome.fetcher,
                        dataSource = originalDataSource,
                    )
            }
        }
    }

    private suspend fun fetchSourceCandidate(
        loadData: CoreModelLoader.LoadData<*>
    ): CoreDataFetcherGenerator.FetchOutcome? {
        val fetcher = loadData.fetcher
        activeFetcher.value = fetcher
        val outcome =
            try {
                awaitCoreDataFetcher(
                    fetcher = fetcher,
                    priority = helper.priority,
                    sourceKey = loadData.sourceKey,
                    dataSource = fetcher.dataSource,
                    attemptedKey = loadData.sourceKey,
                )
            } finally {
                activeFetcher.value = null
            }

        return when (outcome) {
            is CoreDataFetcherGenerator.FetchOutcome.Failed -> outcome
            is CoreDataFetcherGenerator.FetchOutcome.DataReady -> {
                val data = outcome.data
                if (data != null && helper.diskCacheStrategy.isDataCacheable(fetcher.dataSource)) {
                    cacheDataAndPrepareOutcome(loadData, data)
                } else {
                    outcome
                }
            }
        }
    }

    private suspend fun cacheDataAndPrepareOutcome(
        loadData: CoreModelLoader.LoadData<*>,
        dataToCache: Any,
    ): CoreDataFetcherGenerator.FetchOutcome? {
        var isLoadingFromSourceData = false
        var directOutcome: CoreDataFetcherGenerator.FetchOutcome? = null
        var rewinder: CoreDataRewinder<Any>? = null
        try {
            val activeRewinder = helper.getRewinder(dataToCache)
            rewinder = activeRewinder
            val data = activeRewinder.rewindAndGet()
            val encoder = helper.getSourceEncoder(data)
            val originalKey = CoreDataCacheKey(loadData.sourceKey, helper.signature)
            val diskCache = helper.diskCache
            diskCache.put(originalKey) { sink -> encoder.encode(data, sink, helper.options) }

            val probe = diskCache.get(originalKey)
            if (probe != null) {
                probe.close()
                currentLoadDataDataSource = loadData.fetcher.dataSource
                sourceCacheGenerator = CoreDataCacheGenerator(listOf(loadData.sourceKey), helper)
            } else {
                if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                    CoreLogger.d(
                        TAG,
                        "Attempt to write $originalKey to disk cache did not persist; " +
                            "decoding data directly",
                    )
                }
                val rewoundData = activeRewinder.rewindAndGet()
                isLoadingFromSourceData = true
                directOutcome =
                    CoreDataFetcherGenerator.FetchOutcome.DataReady(
                        sourceKey = loadData.sourceKey,
                        data = rewoundData,
                        fetcher = loadData.fetcher,
                        dataSource = loadData.fetcher.dataSource,
                        attemptedKey = loadData.sourceKey,
                    )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                CoreLogger.d(TAG, "Failed to properly rewind or write data to cache", e)
            }
        } finally {
            var rewinderCleanedUp = false
            try {
                rewinder?.cleanup()
                rewinderCleanedUp = true
            } finally {
                if (!isLoadingFromSourceData || !rewinderCleanedUp) {
                    loadData.fetcher.cleanup()
                }
            }
        }
        return directOutcome
    }

    override fun cancel() {
        activeFetcher.value?.cancel()
        sourceCacheGenerator?.cancel()
    }

    override fun close() {
        sourceCacheGenerator?.close()
        sourceCacheGenerator = null
        currentLoadDataDataSource = null
    }

    private companion object {
        private const val TAG = "CoreSourceGenerator"
    }
}
