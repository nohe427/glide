package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.concurrent.AtomicRef
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.cache.CoreDiskCache
import kotlin.reflect.KClass
import okio.BufferedSource
import okio.IOException
import okio.Path
import okio.use

/**
 * Generates [CoreDataFetcher]s from [CoreDiskCache] entries containing original unmodified source
 * data keyed by [CoreDataCacheKey].
 */
public class CoreDataCacheGenerator(
    private val cacheKeys: List<CoreKey>,
    private val helper: CoreDecodeHelper<*>,
) : CoreDataFetcherGenerator {
    public constructor(helper: CoreDecodeHelper<*>) : this(helper.getCacheKeys(), helper)

    private var sourceIdIndex: Int = -1
    private var sourceKey: CoreKey? = null
    private var currentSnapshot: CoreDiskCache.Snapshot? = null
    private var candidateFetchers: List<CoreDataFetcher<*>> = emptyList()
    private var candidateIndex: Int = 0
    private val activeFetcher = AtomicRef<CoreDataFetcher<*>?>(null)

    override suspend fun fetchNext(): CoreDataFetcherGenerator.FetchOutcome? {
        while (candidateIndex >= candidateFetchers.size) {
            closeCurrentSnapshot()
            sourceIdIndex++
            if (sourceIdIndex >= cacheKeys.size) {
                return null
            }

            val sourceId = cacheKeys[sourceIdIndex]
            val originalKey = CoreDataCacheKey(sourceId, helper.signature)
            val snapshot = helper.diskCache.get(originalKey)
            if (snapshot != null) {
                currentSnapshot = snapshot
                sourceKey = sourceId
                candidateFetchers =
                    buildSnapshotCandidateFetchers(
                        snapshot = snapshot,
                        helper = helper,
                        dataSource = CoreDataSource.DATA_DISK_CACHE,
                    )
                candidateIndex = 0
            }
        }

        val fetcher = candidateFetchers[candidateIndex++]
        val currentKey = checkNotNull(sourceKey)
        activeFetcher.value = fetcher
        return try {
            awaitCoreDataFetcher(
                fetcher = fetcher,
                priority = helper.priority,
                sourceKey = currentKey,
                dataSource = CoreDataSource.DATA_DISK_CACHE,
                attemptedKey = currentKey,
            )
        } finally {
            activeFetcher.value = null
        }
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

/**
 * Builds candidate [CoreDataFetcher]s for a cached [CoreDiskCache.Snapshot]:
 * 1. Registered `CoreModelLoader<CoreDiskCache.Snapshot, *>` loaders.
 * 2. Registered `CoreModelLoader<Path, *>` loaders when [CoreDiskCache.Snapshot.filePath] is
 *    available (enabling zero-copy filesystem reads).
 * 3. Built-in fallback fetchers for [BufferedSource] and [ByteArray] when matching decode paths
 *    exist in [CoreDecodeHelper].
 */
internal fun buildSnapshotCandidateFetchers(
    snapshot: CoreDiskCache.Snapshot,
    helper: CoreDecodeHelper<*>,
    dataSource: CoreDataSource,
): List<CoreDataFetcher<*>> {
    val fetchers = ArrayList<CoreDataFetcher<*>>()

    val snapshotLoaders = helper.getModelLoadersOrEmpty(snapshot)
    for (i in snapshotLoaders.indices) {
        val loadData =
            snapshotLoaders[i].buildLoadData(snapshot, helper.width, helper.height, helper.options)
        if (loadData != null && helper.hasLoadPath(loadData.fetcher.dataClass)) {
            fetchers.add(loadData.fetcher)
        }
    }

    val filePath: Path? = snapshot.filePath
    if (filePath != null) {
        val pathLoaders = helper.getModelLoadersOrEmpty(filePath)
        for (i in pathLoaders.indices) {
            val loadData =
                pathLoaders[i].buildLoadData(filePath, helper.width, helper.height, helper.options)
            if (loadData != null && helper.hasLoadPath(loadData.fetcher.dataClass)) {
                fetchers.add(loadData.fetcher)
            }
        }
    }

    if (fetchers.isEmpty()) {
        if (helper.hasLoadPath(BufferedSource::class)) {
            fetchers.add(SnapshotBufferedSourceFetcher(snapshot, dataSource))
        }
        if (helper.hasLoadPath(ByteArray::class)) {
            fetchers.add(SnapshotByteArrayFetcher(snapshot, dataSource))
        }
    }

    return fetchers
}

private class SnapshotBufferedSourceFetcher(
    private val snapshot: CoreDiskCache.Snapshot,
    override val dataSource: CoreDataSource,
) : CoreDataFetcher<BufferedSource> {
    private var openSource: BufferedSource? = null

    override fun loadData(
        priority: CorePriority,
        callback: CoreDataFetcher.DataCallback<in BufferedSource>,
    ) {
        try {
            val source = snapshot.openSource()
            openSource = source
            callback.onDataReady(source)
        } catch (e: IOException) {
            callback.onLoadFailed(e)
        }
    }

    override fun cleanup() {
        val source = openSource
        openSource = null
        try {
            source?.close()
        } catch (_: IOException) {
            // Best-effort close.
        }
    }

    override fun cancel() {
        // Synchronous snapshot stream read; cleaned up via cleanup()/close().
    }

    override val dataClass: KClass<BufferedSource> = BufferedSource::class
}

private class SnapshotByteArrayFetcher(
    private val snapshot: CoreDiskCache.Snapshot,
    override val dataSource: CoreDataSource,
) : CoreDataFetcher<ByteArray> {
    override fun loadData(
        priority: CorePriority,
        callback: CoreDataFetcher.DataCallback<in ByteArray>,
    ) {
        try {
            val bytes = snapshot.openSource().use { it.readByteArray() }
            callback.onDataReady(bytes)
        } catch (e: IOException) {
            callback.onLoadFailed(e)
        }
    }

    override fun cleanup() {
        // Snapshot lifecycle is managed by the owning cache generator.
    }

    override fun cancel() {
        // Synchronous read; nothing to cancel.
    }

    override val dataClass: KClass<ByteArray> = ByteArray::class
}
