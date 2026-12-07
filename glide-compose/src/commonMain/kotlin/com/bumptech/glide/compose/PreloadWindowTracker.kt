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
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.load.engine.CoreCallbackExecutor
import com.bumptech.glide.core.load.engine.MainFrameScheduler
import com.bumptech.glide.core.request.CoreErrorRequestCoordinator
import com.bumptech.glide.core.request.CoreRequest
import com.bumptech.glide.core.request.CoreRequestCoordinator
import com.bumptech.glide.core.request.CoreSingleRequest
import com.bumptech.glide.core.request.CoreThumbnailRequestCoordinator
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.request.target.CoreSizeReadyCallback
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.request.transition.CoreTransition
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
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
                CoordinatedPreloadFactory.enqueue(builder = builder, resolvedSize = size)
            }
    }
}

private class PreloadBuildContext(
    val requestLock: ReentrantLock,
    val target: CoreTarget<PlatformImage, Any?>,
    val loadScope: CoroutineScope,
)

private class CoordinatedPreloadTarget(
    private val width: Int,
    private val height: Int,
    private val mainFrameScheduler: MainFrameScheduler,
) : CoreTarget<PlatformImage, Any?> {
    override var request: CoreRequest? = null

    override fun onLoadStarted(placeholder: Any?) = Unit

    override fun onLoadFailed(errorPlaceholder: Any?) = Unit

    override fun onResourceReady(
        resource: PlatformImage,
        transition: CoreTransition<in PlatformImage, *>?,
    ) {
        val activeRequest = request
        if (activeRequest != null && activeRequest.isComplete) {
            mainFrameScheduler.scheduleNextFrame { activeRequest.clear() }
        }
    }

    override fun onLoadCleared(placeholder: Any?) = Unit

    override fun getSize(cb: CoreSizeReadyCallback) {
        cb.onSizeReady(width, height)
    }

    override fun removeCallback(cb: CoreSizeReadyCallback) = Unit
}

private object CoordinatedPreloadFactory {
    fun enqueue(builder: GlideRequestBuilder, resolvedSize: GlideSize): CoreRequest {
        if (!hasCoordinatedBranches(builder)) {
            return builder.glideCore.enqueuePreload(builder.buildImageRequest(resolvedSize))
        }
        val requestLock = ReentrantLock()
        val loadScope =
            CoroutineScope(SupervisorJob() + builder.glideCore.dispatchers.sourceDispatcher)
        val target =
            CoordinatedPreloadTarget(
                width = resolvedSize.width,
                height = resolvedSize.height,
                mainFrameScheduler = builder.glideCore.mainFrameScheduler,
            )
        val context =
            PreloadBuildContext(requestLock = requestLock, target = target, loadScope = loadScope)
        val rootRequest =
            buildNodeRequest(
                context = context,
                builder = builder,
                parentCoordinator = null,
                parentSize = resolvedSize,
                priorityOverride = null,
            )
        target.request = rootRequest
        rootRequest.begin()
        return rootRequest
    }

    private fun hasCoordinatedBranches(builder: GlideRequestBuilder): Boolean =
        builder.thumbnailBuilder != null ||
            builder.thumbnailSizeMultiplier != null ||
            builder.errorBuilder != null ||
            builder.fallbackBuilder != null

    private fun buildNodeRequest(
        context: PreloadBuildContext,
        builder: GlideRequestBuilder,
        parentCoordinator: CoreRequestCoordinator?,
        parentSize: GlideSize,
        priorityOverride: CorePriority?,
    ): CoreRequest {
        val effectiveErrorBranch = resolveEffectiveErrorBranch(builder)
        val errorCoordinator =
            if (effectiveErrorBranch != null) {
                CoreErrorRequestCoordinator(
                    requestLock = context.requestLock,
                    parent = parentCoordinator,
                )
            } else {
                null
            }
        val nextParentCoordinator = errorCoordinator ?: parentCoordinator
        val effectiveSize = builder.overrideSize() ?: parentSize
        val effectivePriority = priorityOverride ?: resolveEffectiveConfig(builder).priority

        val primaryRequest =
            buildThumbnailOrSingleRequest(
                context = context,
                builder = builder,
                parentCoordinator = nextParentCoordinator,
                effectiveSize = effectiveSize,
                effectivePriority = effectivePriority,
            )

        if (errorCoordinator == null || effectiveErrorBranch == null) {
            return primaryRequest
        }

        val errorRequest =
            buildNodeRequest(
                context = context,
                builder = effectiveErrorBranch,
                parentCoordinator = errorCoordinator,
                parentSize = effectiveSize,
                priorityOverride = null,
            )
        errorCoordinator.setRequests(primary = primaryRequest, error = errorRequest)
        return errorCoordinator
    }

    private fun resolveEffectiveErrorBranch(builder: GlideRequestBuilder): GlideRequestBuilder? =
        if (builder.model == null && builder.fallbackBuilder != null) {
            val fallback = builder.fallbackBuilder
            if (fallback.errorBuilder == null && builder.errorBuilder != null) {
                fallback.error(builder.errorBuilder)
            } else {
                fallback
            }
        } else {
            builder.errorBuilder
        }

    private fun buildThumbnailOrSingleRequest(
        context: PreloadBuildContext,
        builder: GlideRequestBuilder,
        parentCoordinator: CoreRequestCoordinator?,
        effectiveSize: GlideSize,
        effectivePriority: CorePriority,
    ): CoreRequest {
        // Do not start thumbnail work when primary model is null; primary fails immediately.
        val hasThumbBuilder = builder.model != null && builder.thumbnailBuilder != null
        val hasThumbMultiplier = builder.model != null && builder.thumbnailSizeMultiplier != null
        if (!hasThumbBuilder && !hasThumbMultiplier) {
            return createSingleRequest(
                context = context,
                builder = builder,
                requestCoordinator = parentCoordinator,
                effectiveSize = effectiveSize,
                effectivePriority = effectivePriority,
                configOverride = null,
            )
        }

        val thumbCoordinator =
            CoreThumbnailRequestCoordinator(
                requestLock = context.requestLock,
                parent = parentCoordinator,
            )
        val fullRequest =
            createSingleRequest(
                context = context,
                builder = builder,
                requestCoordinator = thumbCoordinator,
                effectiveSize = effectiveSize,
                effectivePriority = effectivePriority,
                configOverride = null,
            )
        val thumbRequest =
            createThumbnailChildRequest(
                context = context,
                builder = builder,
                hasThumbBuilder = hasThumbBuilder,
                thumbCoordinator = thumbCoordinator,
                effectiveSize = effectiveSize,
                effectivePriority = effectivePriority,
            )
        thumbCoordinator.setRequests(full = fullRequest, thumb = thumbRequest)
        return thumbCoordinator
    }

    @Suppress("LongParameterList")
    private fun createThumbnailChildRequest(
        context: PreloadBuildContext,
        builder: GlideRequestBuilder,
        hasThumbBuilder: Boolean,
        thumbCoordinator: CoreThumbnailRequestCoordinator,
        effectiveSize: GlideSize,
        effectivePriority: CorePriority,
    ): CoreRequest =
        if (hasThumbBuilder) {
            val thumbBuilder = checkNotNull(builder.thumbnailBuilder)
            val thumbPriority =
                if (thumbBuilder.hasExplicitPriority) {
                    resolveEffectiveConfig(thumbBuilder).priority
                } else {
                    getThumbnailPriority(effectivePriority)
                }
            buildNodeRequest(
                context = context,
                builder = thumbBuilder,
                parentCoordinator = thumbCoordinator,
                parentSize = effectiveSize,
                priorityOverride = thumbPriority,
            )
        } else {
            val multiplier = checkNotNull(builder.thumbnailSizeMultiplier)
            val thumbPriority = getThumbnailPriority(effectivePriority)
            val thumbConfig =
                resolveEffectiveConfig(builder).copy {
                    override(effectiveSize.width, effectiveSize.height)
                    sizeMultiplier(multiplier)
                    priority(thumbPriority)
                }
            createSingleRequest(
                context = context,
                builder = builder,
                requestCoordinator = thumbCoordinator,
                effectiveSize = effectiveSize,
                effectivePriority = thumbPriority,
                configOverride = thumbConfig,
            )
        }

    @Suppress("LongParameterList")
    private fun createSingleRequest(
        context: PreloadBuildContext,
        builder: GlideRequestBuilder,
        requestCoordinator: CoreRequestCoordinator?,
        effectiveSize: GlideSize,
        effectivePriority: CorePriority,
        configOverride: RequestConfig?,
    ): CoreSingleRequest<PlatformImage, Any?> {
        val baseConfig = configOverride ?: resolveEffectiveConfig(builder)
        val finalConfig =
            baseConfig.copy {
                override(effectiveSize.width, effectiveSize.height)
                priority(effectivePriority)
            }
        return CoreSingleRequest(
            registry = builder.glideCore.registry,
            engine = builder.glideCore.engine,
            requestLock = context.requestLock,
            model = builder.model,
            transcodeClass = PlatformImage::class,
            requestConfig = finalConfig,
            target = context.target,
            scope = context.loadScope,
            overrideWidth = effectiveSize.width,
            overrideHeight = effectiveSize.height,
            priority = effectivePriority,
            requestCoordinator = requestCoordinator,
            callbackExecutor = CoreCallbackExecutor.DIRECT,
        )
    }

    private fun resolveEffectiveConfig(builder: GlideRequestBuilder): RequestConfig =
        if (builder.config === RequestConfig.DEFAULT) {
            builder.glideCore.defaultRequestConfig
        } else {
            builder.config
        }

    private fun getThumbnailPriority(current: CorePriority): CorePriority =
        when (current) {
            CorePriority.LOW -> CorePriority.NORMAL
            CorePriority.NORMAL -> CorePriority.HIGH
            CorePriority.HIGH,
            CorePriority.IMMEDIATE -> CorePriority.IMMEDIATE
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
