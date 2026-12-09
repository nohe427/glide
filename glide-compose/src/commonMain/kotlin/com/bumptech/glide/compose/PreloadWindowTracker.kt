package com.bumptech.glide.compose

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Size
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.load.engine.MainFrameScheduler
import com.bumptech.glide.core.request.CoreRequest
import com.bumptech.glide.core.request.CoreRequestListener
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.request.target.CoreSizeReadyCallback
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.request.transition.CoreTransition
import com.bumptech.glide.core.util.WeakSet
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged

/** Default number of items preloaded ahead of the visible window. */
public const val DEFAULT_MAX_PRELOAD: Int = 10

/**
 * Configures a preload [GlideRequestBuilder] for a given `item`.
 *
 * Call [GlideRequestBuilder.load] with the model extracted from `item` and apply the exact same
 * options used by your primary UI request so memory-cache keys match.
 *
 * @sample com.bumptech.glide.compose.samples.lazyListPreloaderSample
 */
public typealias PreloadRequestBuilderTransform<DataT> =
    (item: DataT, requestBuilder: GlideRequestBuilder) -> GlideRequestBuilder

/**
 * Unique identity key for an active preload request, combining the item's logical [itemKey] with
 * its target pixel dimensions ([width] x [height]).
 *
 * @sample com.bumptech.glide.compose.samples.preloadWindowTrackerSample
 */
@Immutable
public data class PreloadKey(
    /** Stable logical identity key for the data item (for example an ID, URL, or the item). */
    public val itemKey: Any,
    /** Target preload width in pixels (or `CoreTarget.SIZE_ORIGINAL`). */
    public val width: Int,
    /** Target preload height in pixels (or `CoreTarget.SIZE_ORIGINAL`). */
    public val height: Int,
)

/**
 * Scroll direction tracked by [PreloadWindowTracker].
 *
 * @sample com.bumptech.glide.compose.samples.preloadWindowTrackerSample
 */
public enum class PreloadScrollDirection {
    /** Scrolling toward higher indices (preloading after the last visible item). */
    FORWARD,

    /** Scrolling toward lower indices (preloading before the first visible item). */
    BACKWARD,
}

/**
 * Pure-KMP preload window engine managing a bounded window (`<= maxPreload`) of `:glide-core`
 * [CoreRequest]s keyed by [PreloadKey].
 *
 * Unlike legacy Android `ListPreloader` (which coupled to `AbsListView.OnScrollListener` and
 * ignored dynamic dataset mutations), [PreloadWindowTracker]:
 * - Tracks dataset mutations via [onDataSetChanged], cancelling obsolete preload requests and
 *   recomputing the preload window immediately without out-of-bounds crashes.
 * - Preserves overlapping in-flight preload requests across scroll updates and direction reversals
 *   instead of cancelling and re-enqueuing items still inside the desired window.
 * - Supports list/grid headers, dividers, and footers via [headerItemCount] or [itemIndexMapper].
 *
 * @sample com.bumptech.glide.compose.samples.preloadWindowTrackerSample
 */
@Stable
@Suppress("LongParameterList", "TooManyFunctions")
public class PreloadWindowTracker<DataT : Any>
internal constructor(
    private val requestManager: GlideRequestManager,
    /** Maximum number of ahead items to preload simultaneously. */
    public val maxPreload: Int,
    dataSize: Int,
    dataGetter: (Int) -> DataT,
    preloadSizeProvider: (item: DataT, index: Int) -> GlideSize?,
    keyProvider: (item: DataT, index: Int) -> Any,
    headerItemCount: Int,
    itemIndexMapper: ((viewportIndex: Int) -> Int?)?,
    requestBuilderTransform: PreloadRequestBuilderTransform<DataT>,
    private val preloadLauncher: (GlideRequestBuilder, GlideSize) -> CoreRequest,
) {
    /** Creates a [PreloadWindowTracker] backed by [requestManager]'s `GlideCore.enqueuePreload`. */
    public constructor(
        requestManager: GlideRequestManager,
        maxPreload: Int = DEFAULT_MAX_PRELOAD,
        dataSize: Int,
        dataGetter: (Int) -> DataT,
        preloadSizeProvider: (item: DataT, index: Int) -> GlideSize?,
        keyProvider: (item: DataT, index: Int) -> Any = { item, _ -> item },
        headerItemCount: Int = 0,
        itemIndexMapper: ((viewportIndex: Int) -> Int?)? = null,
        requestBuilderTransform: PreloadRequestBuilderTransform<DataT>,
    ) : this(
        requestManager = requestManager,
        maxPreload = maxPreload,
        dataSize = dataSize,
        dataGetter = dataGetter,
        preloadSizeProvider = preloadSizeProvider,
        keyProvider = keyProvider,
        headerItemCount = headerItemCount,
        itemIndexMapper = itemIndexMapper,
        requestBuilderTransform = requestBuilderTransform,
        preloadLauncher = DEFAULT_PRELOAD_LAUNCHER,
    )

    private var dataSize: Int = dataSize
    private var dataGetter: (Int) -> DataT = dataGetter
    private var preloadSizeProvider: (item: DataT, index: Int) -> GlideSize? = preloadSizeProvider
    private var keyProvider: (item: DataT, index: Int) -> Any = keyProvider
    private var headerItemCount: Int = headerItemCount
    private var itemIndexMapper: ((viewportIndex: Int) -> Int?)? = itemIndexMapper
    private var requestBuilderTransform: PreloadRequestBuilderTransform<DataT> =
        requestBuilderTransform

    private val activeRequests = LinkedHashMap<PreloadKey, CoreRequest>()
    private var hasObservedScroll: Boolean = false
    private var lastVisibleViewportIndices: List<Int> = emptyList()
    private var lastDirectDataRange: IntRange? = null
    private var lastFirstVisibleDataIndex: Int? = null
    private var lastLastVisibleDataIndex: Int? = null
    private var direction: PreloadScrollDirection = PreloadScrollDirection.FORWARD
    private var generation: Long = 0L

    init {
        require(maxPreload >= 0) { "maxPreload must be non-negative, got $maxPreload" }
        require(dataSize >= 0) { "dataSize must be non-negative, got $dataSize" }
        require(headerItemCount >= 0) {
            "headerItemCount must be non-negative, got $headerItemCount"
        }
        CoordinatedPreloadLifecycle.getOrCreate(requestManager.glideCore)
    }

    /** Snapshot of [PreloadKey]s currently tracked as active in the preload window. */
    public val activePreloadKeys: Set<PreloadKey>
        get() = activeRequests.keys.toSet()

    /** Number of currently tracked preload requests (`<= maxPreload`). */
    public val activePreloadCount: Int
        get() = activeRequests.size

    /** Current inferred [PreloadScrollDirection]. */
    public val currentDirection: PreloadScrollDirection
        get() = direction

    /** Monotonically increasing counter incremented on every [onDataSetChanged] call. */
    public val dataSetGeneration: Long
        get() = generation

    /**
     * Notifies the tracker of the currently visible viewport indices (such as
     * `LazyListState.layoutInfo.visibleItemsInfo.map { it.index }`), mapping them through
     * [itemIndexMapper] or [headerItemCount] before reconciling the preload window.
     */
    public fun onVisibleItemsChanged(visibleViewportIndices: List<Int>) {
        if (visibleViewportIndices.isEmpty()) {
            lastVisibleViewportIndices = emptyList()
            if (dataSize == 0) {
                resetVisibleDataAndCancelAll()
            }
            return
        }
        hasObservedScroll = true
        lastVisibleViewportIndices = visibleViewportIndices.toList()
        lastDirectDataRange = null

        val mappedRange = mapViewportIndicesToDataRange(lastVisibleViewportIndices)
        if (mappedRange == null) {
            resetVisibleDataAndCancelAll()
        } else {
            applyObservedDataRange(mappedRange.first, mappedRange.last)
        }
    }

    /**
     * Notifies the tracker of an inclusive visible viewport index range from
     * [firstVisibleViewportIndex] to [lastVisibleViewportIndex].
     */
    public fun onVisibleRangeChanged(
        firstVisibleViewportIndex: Int,
        lastVisibleViewportIndex: Int,
    ) {
        if (lastVisibleViewportIndex < firstVisibleViewportIndex) {
            onVisibleItemsChanged(emptyList())
        } else {
            val indices = (firstVisibleViewportIndex..lastVisibleViewportIndex).toList()
            onVisibleItemsChanged(indices)
        }
    }

    /**
     * Notifies the tracker directly of an inclusive visible **data** index range from
     * [firstVisibleDataIndex] to [lastVisibleDataIndex] (bypassing header mapping).
     */
    public fun onVisibleDataRangeChanged(firstVisibleDataIndex: Int, lastVisibleDataIndex: Int) {
        if (dataSize <= 0 || lastVisibleDataIndex < firstVisibleDataIndex) {
            lastDirectDataRange = null
            resetVisibleDataAndCancelAll()
            return
        }
        hasObservedScroll = true
        lastVisibleViewportIndices = emptyList()
        lastDirectDataRange = firstVisibleDataIndex..lastVisibleDataIndex

        val validRange = clampDataRange(firstVisibleDataIndex, lastVisibleDataIndex)
        if (validRange == null) {
            resetVisibleDataAndCancelAll()
        } else {
            applyObservedDataRange(validRange.first, validRange.last)
        }
    }

    /**
     * Updates the backing dataset and immediately reconciles active preloads against the latest
     * visible window—cancelling stale requests outside the updated window and enqueuing newly
     * entered items without out-of-bounds errors.
     */
    public fun onDataSetChanged(
        dataSize: Int,
        dataGetter: (Int) -> DataT,
        preloadSizeProvider: (item: DataT, index: Int) -> GlideSize? = this.preloadSizeProvider,
        keyProvider: (item: DataT, index: Int) -> Any = this.keyProvider,
        headerItemCount: Int = this.headerItemCount,
        itemIndexMapper: ((viewportIndex: Int) -> Int?)? = this.itemIndexMapper,
        requestBuilderTransform: PreloadRequestBuilderTransform<DataT> =
            this.requestBuilderTransform,
    ) {
        require(dataSize >= 0) { "dataSize must be non-negative, got $dataSize" }
        require(headerItemCount >= 0) {
            "headerItemCount must be non-negative, got $headerItemCount"
        }

        generation++
        this.dataSize = dataSize
        this.dataGetter = dataGetter
        this.preloadSizeProvider = preloadSizeProvider
        this.keyProvider = keyProvider
        this.headerItemCount = headerItemCount
        this.itemIndexMapper = itemIndexMapper
        this.requestBuilderTransform = requestBuilderTransform

        if (dataSize == 0) {
            clear()
            return
        }
        if (!hasObservedScroll) {
            return
        }

        val recomputedRange = recomputeVisibleDataRangeAfterMutation()
        if (recomputedRange == null) {
            resetVisibleDataAndCancelAll()
        } else {
            lastFirstVisibleDataIndex = recomputedRange.first
            lastLastVisibleDataIndex = recomputedRange.last
            reconcilePreloadWindow(recomputedRange.first, recomputedRange.last)
        }
    }

    /** Convenience overload of [onDataSetChanged] accepting a [List] snapshot. */
    public fun onDataSetChanged(
        items: List<DataT>,
        preloadSizeProvider: (item: DataT, index: Int) -> GlideSize? = this.preloadSizeProvider,
        keyProvider: (item: DataT, index: Int) -> Any = this.keyProvider,
        headerItemCount: Int = this.headerItemCount,
        itemIndexMapper: ((viewportIndex: Int) -> Int?)? = this.itemIndexMapper,
        requestBuilderTransform: PreloadRequestBuilderTransform<DataT> =
            this.requestBuilderTransform,
    ) {
        onDataSetChanged(
            dataSize = items.size,
            dataGetter = items::get,
            preloadSizeProvider = preloadSizeProvider,
            keyProvider = keyProvider,
            headerItemCount = headerItemCount,
            itemIndexMapper = itemIndexMapper,
            requestBuilderTransform = requestBuilderTransform,
        )
    }

    /** Cancels all active preload [CoreRequest]s and resets scroll tracking state. */
    public fun clear() {
        cancelAll()
        hasObservedScroll = false
        lastVisibleViewportIndices = emptyList()
        lastDirectDataRange = null
        lastFirstVisibleDataIndex = null
        lastLastVisibleDataIndex = null
        direction = PreloadScrollDirection.FORWARD
    }

    private fun applyObservedDataRange(firstDataIndex: Int, lastDataIndex: Int) {
        updateScrollDirection(firstDataIndex, lastDataIndex)
        lastFirstVisibleDataIndex = firstDataIndex
        lastLastVisibleDataIndex = lastDataIndex
        reconcilePreloadWindow(firstDataIndex, lastDataIndex)
    }

    private fun updateScrollDirection(firstDataIndex: Int, lastDataIndex: Int) {
        val prevFirst = lastFirstVisibleDataIndex
        val prevLast = lastLastVisibleDataIndex
        if (prevFirst == null || prevLast == null) {
            direction = PreloadScrollDirection.FORWARD
        } else if (
            firstDataIndex > prevFirst || (firstDataIndex == prevFirst && lastDataIndex > prevLast)
        ) {
            direction = PreloadScrollDirection.FORWARD
        } else if (
            firstDataIndex < prevFirst || (firstDataIndex == prevFirst && lastDataIndex < prevLast)
        ) {
            direction = PreloadScrollDirection.BACKWARD
        }
    }

    private fun recomputeVisibleDataRangeAfterMutation(): IntRange? {
        val directRange = lastDirectDataRange
        return when {
            lastVisibleViewportIndices.isNotEmpty() ->
                mapViewportIndicesToDataRange(lastVisibleViewportIndices)
            directRange != null -> clampDataRange(directRange.first, directRange.last)
            else -> null
        }
    }

    private fun mapViewportIndicesToDataRange(viewportIndices: List<Int>): IntRange? {
        var minData = Int.MAX_VALUE
        var maxData = Int.MIN_VALUE
        for (viewportIndex in viewportIndices) {
            val mapped = mapViewportIndexToDataIndex(viewportIndex)
            if (mapped != null && mapped in 0 until dataSize) {
                if (mapped < minData) minData = mapped
                if (mapped > maxData) maxData = mapped
            }
        }
        return if (minData <= maxData) minData..maxData else null
    }

    private fun mapViewportIndexToDataIndex(viewportIndex: Int): Int? {
        val mapper = itemIndexMapper
        return if (mapper != null) {
            mapper(viewportIndex)
        } else {
            val offsetIndex = viewportIndex - headerItemCount
            if (offsetIndex >= 0) offsetIndex else null
        }
    }

    private fun clampDataRange(first: Int, last: Int): IntRange? {
        val start = maxOf(0, first)
        val end = minOf(dataSize - 1, last)
        return if (start <= end) start..end else null
    }

    private fun reconcilePreloadWindow(firstDataIndex: Int, lastDataIndex: Int) {
        if (dataSize <= 0 || maxPreload <= 0) {
            cancelAll()
            return
        }

        val desiredIndices = computeDesiredIndices(firstDataIndex, lastDataIndex)
        val desiredEntries = buildDesiredEntries(desiredIndices)

        val iterator = activeRequests.entries.iterator()
        while (iterator.hasNext()) {
            val (key, request) = iterator.next()
            if (!desiredEntries.containsKey(key)) {
                request.clear()
                iterator.remove()
            }
        }

        for ((key, itemAndSize) in desiredEntries) {
            if (!activeRequests.containsKey(key)) {
                val (item, size) = itemAndSize
                val baseBuilder = requestManager.load(null).override(size.width, size.height)
                val configured = requestBuilderTransform(item, baseBuilder)
                if (
                    configured.model != null ||
                        configured.fallbackBuilder != null ||
                        configured.errorBuilder != null
                ) {
                    val effectiveSize = configured.overrideSize() ?: size
                    activeRequests[key] = preloadLauncher(configured, effectiveSize)
                }
            }
        }
    }

    private fun computeDesiredIndices(firstDataIndex: Int, lastDataIndex: Int): IntProgression {
        val clampedFirst = firstDataIndex.coerceIn(0, dataSize - 1)
        val clampedLast = lastDataIndex.coerceIn(clampedFirst, dataSize - 1)
        return when (direction) {
            PreloadScrollDirection.FORWARD -> {
                val start = clampedLast + 1
                val end = minOf(dataSize - 1, clampedLast + maxPreload)
                if (start <= end) start..end else IntRange.EMPTY
            }
            PreloadScrollDirection.BACKWARD -> {
                val end = clampedFirst - 1
                val start = maxOf(0, clampedFirst - maxPreload)
                if (start <= end) end downTo start else IntRange.EMPTY
            }
        }
    }

    private fun buildDesiredEntries(
        desiredIndices: IntProgression
    ): LinkedHashMap<PreloadKey, Pair<DataT, GlideSize>> {
        val desiredEntries = LinkedHashMap<PreloadKey, Pair<DataT, GlideSize>>()
        for (dataIndex in desiredIndices) {
            if (dataIndex in 0 until dataSize) {
                val item = dataGetter(dataIndex)
                val size = preloadSizeProvider(item, dataIndex)
                if (size != null) {
                    val key =
                        PreloadKey(
                            itemKey = keyProvider(item, dataIndex),
                            width = size.width,
                            height = size.height,
                        )
                    if (!desiredEntries.containsKey(key)) {
                        desiredEntries[key] = item to size
                    }
                }
            }
        }
        return desiredEntries
    }

    private fun resetVisibleDataAndCancelAll() {
        lastFirstVisibleDataIndex = null
        lastLastVisibleDataIndex = null
        cancelAll()
    }

    private fun cancelAll() {
        if (activeRequests.isEmpty()) {
            return
        }
        val requestsToClear = activeRequests.values.toList()
        activeRequests.clear()
        for (request in requestsToClear) {
            request.clear()
        }
    }

    private companion object {
        private val DEFAULT_PRELOAD_LAUNCHER: (GlideRequestBuilder, GlideSize) -> CoreRequest =
            { builder, size ->
                enqueuePreloadRequest(builder = builder, resolvedSize = size)
            }
    }
}

private fun enqueuePreloadRequest(
    builder: GlideRequestBuilder,
    resolvedSize: GlideSize,
): CoreRequest {
    val hasCoordinatedBranches =
        builder.thumbnailBuilder != null ||
            builder.thumbnailSizeMultiplier != null ||
            builder.errorBuilder != null ||
            builder.fallbackBuilder != null
    return if (!hasCoordinatedBranches) {
        builder.glideCore.enqueuePreload(builder.buildImageRequest(resolvedSize))
    } else {
        enqueueCoordinatedPreloadRequest(builder = builder, resolvedSize = resolvedSize)
    }
}

private fun enqueueCoordinatedPreloadRequest(
    builder: GlideRequestBuilder,
    resolvedSize: GlideSize,
): CoreRequest {
    val lifecycle = CoordinatedPreloadLifecycle.getOrCreate(builder.glideCore)
    val target =
        CoordinatedPreloadTarget(
            width = resolvedSize.width,
            height = resolvedSize.height,
            mainFrameScheduler = builder.glideCore.mainFrameScheduler,
            lifecycle = lifecycle,
        )
    val rootRequest =
        CoordinatedRequestFactory.build(
            builder = withTerminalFailureListener(builder, target),
            resolvedSize = resolvedSize,
            target = target,
            loadScope = lifecycle.createLoadScope(builder.glideCore.dispatchers.sourceDispatcher),
            events = null,
        )
    target.request = rootRequest
    if (!lifecycle.registerActive(rootRequest)) {
        rootRequest.clear()
    } else {
        rootRequest.begin()
    }
    return rootRequest
}

private fun withTerminalFailureListener(
    builder: GlideRequestBuilder,
    listener: CoreRequestListener<PlatformImage>,
): GlideRequestBuilder {
    val resolvedConfig =
        if (builder.config === RequestConfig.DEFAULT) {
            builder.glideCore.defaultRequestConfig
        } else {
            builder.config
        }
    val updatedConfig = resolvedConfig.copy { addListener(listener) }
    return GlideRequestBuilder(
        glideCore = builder.glideCore,
        model = builder.model,
        config = updatedConfig,
        clearOnStop = builder.clearOnStop,
        thumbnailBuilder = builder.thumbnailBuilder,
        thumbnailSizeMultiplier = builder.thumbnailSizeMultiplier,
        errorBuilder = builder.errorBuilder?.let { withTerminalFailureListener(it, listener) },
        fallbackBuilder =
            builder.fallbackBuilder?.let { withTerminalFailureListener(it, listener) },
        hasExplicitOverride = builder.hasExplicitOverride,
        hasExplicitPriority = builder.hasExplicitPriority,
        defaultConfig = builder.defaultConfig,
        hasExplicitDiskCacheStrategy = builder.hasExplicitDiskCacheStrategy,
        hasExplicitMemoryCacheable = builder.hasExplicitMemoryCacheable,
        baseConfig = updatedConfig,
        modelOptionsProvider = builder.modelOptionsProvider,
    )
}

private fun CoreRequest.isTerminatedWithoutSuccess(): Boolean =
    !isRunning && !isComplete && !isCleared

@Suppress("TooManyFunctions")
private class CoordinatedPreloadTarget(
    private val width: Int,
    private val height: Int,
    private val mainFrameScheduler: MainFrameScheduler,
    private val lifecycle: CoordinatedPreloadLifecycle,
) : CoreTarget<PlatformImage, Any?>, CoreRequestListener<PlatformImage>, () -> Unit {
    override var request: CoreRequest? = null
    private val isClearScheduled = AtomicBoolean(false)

    override fun invoke() {
        request?.clear()
    }

    override fun onLoadStarted(placeholder: Any?) = Unit

    override fun onLoadFailed(errorPlaceholder: Any?) {
        scheduleClearIfTerminated()
    }

    override fun onResourceReady(
        resource: PlatformImage,
        transition: CoreTransition<in PlatformImage, *>?,
    ) {
        val activeRequest = request
        if (
            activeRequest != null &&
                (activeRequest.isComplete || activeRequest.isTerminatedWithoutSuccess())
        ) {
            scheduleTerminalClear()
        }
    }

    override fun onLoadCleared(placeholder: Any?) {
        request?.let(lifecycle::unregisterActive)
    }

    override fun onLoadFailed(
        e: CoreGlideException?,
        model: Any?,
        target: CoreTarget<PlatformImage, *>,
        isFirstResource: Boolean,
    ): Boolean {
        scheduleClearIfTerminated()
        return false
    }

    override fun onResourceReady(
        resource: PlatformImage,
        model: Any,
        target: CoreTarget<PlatformImage, *>,
        dataSource: CoreDataSource,
        isFirstResource: Boolean,
    ): Boolean = false

    override fun getSize(cb: CoreSizeReadyCallback) {
        cb.onSizeReady(width, height)
    }

    override fun removeCallback(cb: CoreSizeReadyCallback) = Unit

    private fun scheduleClearIfTerminated() {
        val activeRequest = request
        if (activeRequest != null && activeRequest.isTerminatedWithoutSuccess()) {
            scheduleTerminalClear()
        }
    }

    private fun scheduleTerminalClear() {
        if (!lifecycle.isShutdown && isClearScheduled.compareAndSet(false, true)) {
            mainFrameScheduler.scheduleNextFrame(this)
        }
    }
}

private class CoordinatedPreloadLifecycle(glideCore: GlideCore) : () -> Unit {
    private val coreWeakSet = WeakSet<GlideCore>().apply { add(glideCore) }
    private val lock = ReentrantLock()
    private val parentJob: CompletableJob = SupervisorJob()
    private val activeRequests = LinkedHashSet<CoreRequest>()
    private var shutdownFlag: Boolean = false

    val isShutdown: Boolean
        get() = lock.withLock { shutdownFlag }

    fun createLoadScope(dispatcher: CoroutineDispatcher): CoroutineScope =
        CoroutineScope(parentJob + dispatcher)

    fun registerActive(request: CoreRequest): Boolean =
        lock.withLock {
            if (shutdownFlag) {
                false
            } else {
                activeRequests.add(request)
                true
            }
        }

    fun unregisterActive(request: CoreRequest) {
        lock.withLock { activeRequests.remove(request) }
    }

    override fun invoke() {
        val requestsToClear =
            lock.withLock {
                if (shutdownFlag) {
                    emptyList()
                } else {
                    shutdownFlag = true
                    activeRequests.toList().also { activeRequests.clear() }
                }
            }
        parentJob.cancel()
        for (request in requestsToClear) {
            request.clear()
        }
    }

    companion object {
        private val registryLock = ReentrantLock()
        private val entries = ArrayList<CoordinatedPreloadLifecycle>()

        fun getOrCreate(glideCore: GlideCore): CoordinatedPreloadLifecycle =
            registryLock.withLock {
                val iterator = entries.iterator()
                var matched: CoordinatedPreloadLifecycle? = null
                while (iterator.hasNext()) {
                    val entry = iterator.next()
                    if (entry.coreWeakSet.isEmpty()) {
                        iterator.remove()
                    } else if (entry.coreWeakSet.contains(glideCore)) {
                        matched = entry
                    }
                }
                matched
                    ?: CoordinatedPreloadLifecycle(glideCore).also { newEntry ->
                        entries.add(newEntry)
                        glideCore.registerShutdownHook(newEntry)
                    }
            }
    }
}

/**
 * Remembers and drives a [PreloadWindowTracker] attached to a Compose [LazyListState].
 *
 * Reads `state.layoutInfo.visibleItemsInfo` exclusively inside `LaunchedEffect` + `snapshotFlow`
 * (never during composition) so scrolling never triggers unnecessary recompositions of the list.
 * Cancels all active preload requests automatically when leaving composition.
 *
 * @sample com.bumptech.glide.compose.samples.lazyListPreloaderSample
 */
@Composable
@Suppress("LongParameterList")
public fun <DataT : Any> rememberGlideLazyListPreloader(
    state: LazyListState,
    data: List<DataT>,
    preloadSize: GlideSize,
    maxPreload: Int = DEFAULT_MAX_PRELOAD,
    headerItemCount: Int = 0,
    itemIndexMapper: ((viewportIndex: Int) -> Int?)? = null,
    keyProvider: (item: DataT, index: Int) -> Any = { item, _ -> item },
    requestManager: GlideRequestManager? = LocalGlideRequestManager.current,
    requestBuilderTransform: PreloadRequestBuilderTransform<DataT>,
): PreloadWindowTracker<DataT> {
    val effectiveRequestManager = requestManager ?: rememberDefaultGlideRequestManager()
    val sizeProvider: (DataT, Int) -> GlideSize = remember(preloadSize) { { _, _ -> preloadSize } }
    val tracker =
        remember(effectiveRequestManager, maxPreload) {
            PreloadWindowTracker(
                requestManager = effectiveRequestManager,
                maxPreload = maxPreload,
                dataSize = data.size,
                dataGetter = data::get,
                preloadSizeProvider = sizeProvider,
                keyProvider = keyProvider,
                headerItemCount = headerItemCount,
                itemIndexMapper = itemIndexMapper,
                requestBuilderTransform = requestBuilderTransform,
            )
        }

    val dataSize = data.size
    val syncState = remember(tracker) { PreloaderSyncState() }
    SideEffect {
        if (syncState.initialized) {
            tracker.onDataSetChanged(
                dataSize = dataSize,
                dataGetter = data::get,
                preloadSizeProvider = sizeProvider,
                keyProvider = keyProvider,
                headerItemCount = headerItemCount,
                itemIndexMapper = itemIndexMapper,
                requestBuilderTransform = requestBuilderTransform,
            )
        } else {
            syncState.initialized = true
        }
    }

    LaunchedEffect(tracker, state) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.map { it.index } }
            .distinctUntilChanged()
            .collect { visibleIndices -> tracker.onVisibleItemsChanged(visibleIndices) }
    }

    DisposableEffect(tracker) { onDispose { tracker.clear() } }

    return tracker
}

/**
 * Remembers and drives a [PreloadWindowTracker] attached to a Compose [LazyGridState].
 *
 * Reads `state.layoutInfo.visibleItemsInfo` exclusively inside `LaunchedEffect` + `snapshotFlow`
 * (never during composition) so scrolling never triggers unnecessary recompositions of the grid.
 * Cancels all active preload requests automatically when leaving composition.
 *
 * @sample com.bumptech.glide.compose.samples.lazyGridPreloaderSample
 */
@Composable
@Suppress("LongParameterList")
public fun <DataT : Any> rememberGlideLazyGridPreloader(
    state: LazyGridState,
    data: List<DataT>,
    preloadSize: GlideSize,
    maxPreload: Int = DEFAULT_MAX_PRELOAD,
    headerItemCount: Int = 0,
    itemIndexMapper: ((viewportIndex: Int) -> Int?)? = null,
    keyProvider: (item: DataT, index: Int) -> Any = { item, _ -> item },
    requestManager: GlideRequestManager? = LocalGlideRequestManager.current,
    requestBuilderTransform: PreloadRequestBuilderTransform<DataT>,
): PreloadWindowTracker<DataT> {
    val effectiveRequestManager = requestManager ?: rememberDefaultGlideRequestManager()
    val sizeProvider: (DataT, Int) -> GlideSize = remember(preloadSize) { { _, _ -> preloadSize } }
    val tracker =
        remember(effectiveRequestManager, maxPreload) {
            PreloadWindowTracker(
                requestManager = effectiveRequestManager,
                maxPreload = maxPreload,
                dataSize = data.size,
                dataGetter = data::get,
                preloadSizeProvider = sizeProvider,
                keyProvider = keyProvider,
                headerItemCount = headerItemCount,
                itemIndexMapper = itemIndexMapper,
                requestBuilderTransform = requestBuilderTransform,
            )
        }

    val dataSize = data.size
    val syncState = remember(tracker) { PreloaderSyncState() }
    SideEffect {
        if (syncState.initialized) {
            tracker.onDataSetChanged(
                dataSize = dataSize,
                dataGetter = data::get,
                preloadSizeProvider = sizeProvider,
                keyProvider = keyProvider,
                headerItemCount = headerItemCount,
                itemIndexMapper = itemIndexMapper,
                requestBuilderTransform = requestBuilderTransform,
            )
        } else {
            syncState.initialized = true
        }
    }

    LaunchedEffect(tracker, state) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.map { it.index } }
            .distinctUntilChanged()
            .collect { visibleIndices -> tracker.onVisibleItemsChanged(visibleIndices) }
    }

    DisposableEffect(tracker) { onDispose { tracker.clear() } }

    return tracker
}

/**
 * Wraps a dataset, triggers KMP image preloads via [PreloadWindowTracker] as items are accessed
 * through [get], and exposes each item paired with a matching preload [GlideRequestBuilder].
 *
 * @sample com.bumptech.glide.compose.samples.glidePreloadingDataSample
 */
@Stable
public interface GlidePreloadingData<DataT : Any> {
    /** The total number of items in the dataset. */
    public val size: Int

    /**
     * Returns the item at [index] together with a [GlideRequestBuilder] configured identically to
     * the preload request for that item, and notifies the backing [PreloadWindowTracker].
     */
    @Composable public operator fun get(index: Int): Pair<DataT, GlideRequestBuilder>
}

/**
 * Remembers a [GlidePreloadingData] backed by a pure-KMP [PreloadWindowTracker] that handles
 * dynamic dataset changes cleanly and cancels active preload requests when leaving composition.
 *
 * @sample com.bumptech.glide.compose.samples.glidePreloadingDataSample
 */
@Composable
@Suppress("LongParameterList")
public fun <DataT : Any> rememberGlidePreloadingData(
    dataSize: Int,
    dataGetter: (Int) -> DataT,
    preloadImageSize: Size,
    numberOfItemsToPreload: Int = DEFAULT_MAX_PRELOAD,
    fixedVisibleItemCount: Int? = null,
    keyProvider: (item: DataT, index: Int) -> Any = { item, _ -> item },
    requestManager: GlideRequestManager? = LocalGlideRequestManager.current,
    requestBuilderTransform: PreloadRequestBuilderTransform<DataT>,
): GlidePreloadingData<DataT> {
    val effectiveRequestManager = requestManager ?: rememberDefaultGlideRequestManager()
    val preloadSize = remember(preloadImageSize) { preloadImageSize.toGlideSize() }
    val sizeProvider: (DataT, Int) -> GlideSize = remember(preloadSize) { { _, _ -> preloadSize } }
    val tracker =
        remember(effectiveRequestManager, numberOfItemsToPreload) {
            PreloadWindowTracker(
                requestManager = effectiveRequestManager,
                maxPreload = numberOfItemsToPreload,
                dataSize = dataSize,
                dataGetter = dataGetter,
                preloadSizeProvider = sizeProvider,
                keyProvider = keyProvider,
                requestBuilderTransform = requestBuilderTransform,
            )
        }

    val syncState = remember(tracker) { PreloaderSyncState() }
    SideEffect {
        if (syncState.initialized) {
            tracker.onDataSetChanged(
                dataSize = dataSize,
                dataGetter = dataGetter,
                preloadSizeProvider = sizeProvider,
                keyProvider = keyProvider,
                requestBuilderTransform = requestBuilderTransform,
            )
        } else {
            syncState.initialized = true
        }
    }

    DisposableEffect(tracker) { onDispose { tracker.clear() } }

    return remember(
        tracker,
        dataSize,
        dataGetter,
        effectiveRequestManager,
        preloadSize,
        fixedVisibleItemCount,
        requestBuilderTransform,
    ) {
        PreloadDataImpl(
            size = dataSize,
            dataGetter = dataGetter,
            requestManager = effectiveRequestManager,
            preloadSize = preloadSize,
            fixedVisibleItemCount = fixedVisibleItemCount,
            tracker = tracker,
            requestBuilderTransform = requestBuilderTransform,
        )
    }
}

/**
 * Convenience overload of [rememberGlidePreloadingData] accepting a [List].
 *
 * @sample com.bumptech.glide.compose.samples.glidePreloadingDataSample
 */
@Composable
@Suppress("LongParameterList")
public fun <DataT : Any> rememberGlidePreloadingData(
    data: List<DataT>,
    preloadImageSize: Size,
    numberOfItemsToPreload: Int = DEFAULT_MAX_PRELOAD,
    fixedVisibleItemCount: Int? = null,
    keyProvider: (item: DataT, index: Int) -> Any = { item, _ -> item },
    requestManager: GlideRequestManager? = LocalGlideRequestManager.current,
    requestBuilderTransform: PreloadRequestBuilderTransform<DataT>,
): GlidePreloadingData<DataT> =
    rememberGlidePreloadingData(
        dataSize = data.size,
        dataGetter = data::get,
        preloadImageSize = preloadImageSize,
        numberOfItemsToPreload = numberOfItemsToPreload,
        fixedVisibleItemCount = fixedVisibleItemCount,
        keyProvider = keyProvider,
        requestManager = requestManager,
        requestBuilderTransform = requestBuilderTransform,
    )

private class PreloaderSyncState(var initialized: Boolean = false)

internal fun Size.toGlideSize(): GlideSize =
    GlideSize(width = width.toInt(), height = height.toInt())

@Stable
internal class PreloadDataImpl<DataT : Any>(
    override val size: Int,
    private val dataGetter: (Int) -> DataT,
    private val requestManager: GlideRequestManager,
    private val preloadSize: GlideSize,
    private val fixedVisibleItemCount: Int?,
    internal val tracker: PreloadWindowTracker<DataT>,
    private val requestBuilderTransform: PreloadRequestBuilderTransform<DataT>,
) : GlidePreloadingData<DataT> {
    internal fun buildEntry(index: Int): Pair<DataT, GlideRequestBuilder> {
        val item = dataGetter(index)
        val requestBuilder =
            requestBuilderTransform(
                item,
                requestManager.load(null).override(preloadSize.width, preloadSize.height),
            )
        return item to requestBuilder
    }

    internal fun notifyAccessed(index: Int) {
        val visibleCount = (fixedVisibleItemCount ?: 1).coerceAtLeast(1)
        val lastVisible = (index + visibleCount - 1).coerceAtMost((size - 1).coerceAtLeast(0))
        tracker.onVisibleDataRangeChanged(
            firstVisibleDataIndex = index,
            lastVisibleDataIndex = lastVisible,
        )
    }

    @Composable
    override fun get(index: Int): Pair<DataT, GlideRequestBuilder> {
        val entry = buildEntry(index)
        LaunchedEffect(tracker, size, fixedVisibleItemCount, index) { notifyAccessed(index) }
        return entry
    }
}
