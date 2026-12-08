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
    var candidates = appendModelLoaderFetchers(acc = null, model = snapshot, helper = helper)

    val filePath: Path? = snapshot.filePath
    if (filePath != null) {
        candidates = appendModelLoaderFetchers(acc = candidates, model = filePath, helper = helper)
    }

    if (helper.hasLoadPath(BufferedSource::class)) {
        candidates =
            appendCandidate(candidates, SnapshotBufferedSourceFetcher(snapshot, dataSource))
    }
    if (helper.hasLoadPath(ByteArray::class)) {
        candidates = appendCandidate(candidates, SnapshotByteArrayFetcher(snapshot, dataSource))
    }

    return finishCandidates(candidates)
}

private const val INITIAL_CANDIDATE_LIST_CAPACITY = 4

private fun <Model : Any> appendModelLoaderFetchers(
    acc: Any?,
    model: Model,
    helper: CoreDecodeHelper<*>,
): Any? {
    var result = acc
    val loaders = helper.getModelLoadersOrEmpty(model)
    for (i in loaders.indices) {
        val loadData = loaders[i].buildLoadData(model, helper.width, helper.height, helper.options)
        if (loadData != null && helper.hasLoadPath(loadData.fetcher.dataClass)) {
            result = appendCandidate(result, loadData.fetcher)
        }
    }
    return result
}

@Suppress("UNCHECKED_CAST")
private fun appendCandidate(acc: Any?, fetcher: CoreDataFetcher<*>): Any =
    when (acc) {
        null -> fetcher
        is ArrayList<*> -> (acc as ArrayList<CoreDataFetcher<*>>).apply { add(fetcher) }
        else ->
            ArrayList<CoreDataFetcher<*>>(INITIAL_CANDIDATE_LIST_CAPACITY).apply {
                add(acc as CoreDataFetcher<*>)
                add(fetcher)
            }
    }

@Suppress("UNCHECKED_CAST")
private fun finishCandidates(acc: Any?): List<CoreDataFetcher<*>> =
    when (acc) {
        null -> emptyList()
        is ArrayList<*> -> acc as List<CoreDataFetcher<*>>
        else -> listOf(acc as CoreDataFetcher<*>)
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
