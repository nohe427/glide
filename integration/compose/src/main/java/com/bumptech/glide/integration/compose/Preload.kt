package com.bumptech.glide.integration.compose

import android.graphics.drawable.Drawable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import com.bumptech.glide.Glide
import com.bumptech.glide.ListPreloader
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.RequestManager
import com.bumptech.glide.request.Request
import com.bumptech.glide.request.target.SizeReadyCallback
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.request.transition.Transition
import com.bumptech.glide.util.Util

private const val DEFAULT_ITEMS_TO_PRELOAD = 10
private const val INITIAL_ACTIVE_CAPACITY = 8
private val UNSET_ITEM = Any()

/**
 * Preloads ahead of the data access position on the returned [GlidePreloadingData], similar to
 * [ListPreloader] and `RecyclerViewPreloader`.
 *
 * The only time this API is useful is when your UI also loads an item with exactly the same
 * options, model and size. You can ensure you're doing so by using the [RequestBuilder] returned by
 * [GlidePreloadingData.get]
 *
 * Typical usage will look something like this:
 * ```
 * val glidePreloadingData =
 *   rememberGlidePreloadingData(myDataList, THUMBNAIL_SIZE) { myDataItem, requestBuilder ->
 *     // THUMBNAIL_SIZE is applied for you, but .load() is not because determining the model from
 *     // the underlying data isn't trivial. Don't forget to call .load()!
 *     requestBuilder.load(myDataItem.url)
 *   }
 *
 *  LazyRow(...) {
 *    item { Text(text = "Header") }
 *    items(glidePreloadingData.size) { index ->
 *      val (myDataItem, preloadRequest) = glidePreloadingData[index]
 *      GlideImage(model = item.url, contentDescription = item.description, ...) { primaryRequest ->
 *        primaryRequest.thumbnail(preloadRequest)
 *      }
 *    }
 *  }
 *  ```
 *
 * Note that preloading will not occur until the first access of `glidePreloadingData`. If you have
 * multiple disjoint data sets that you'd like to preload, or have some number of preceding header
 * rows prior to your first image, you can optionally add a few manual calls to make preloading
 * continue smoothly across data sets. One way you might do so is to call the next data set toward
 * the end of the previous data set, e.g.:
 *
 *  ```
 *  val itemsToPreload = 15
 *  items(firstDataSet.size) { index ->
 *    ... // Do something with first data set.
 *
 *    // Then as you get to the end of the first data set, start preloading the next data set
 *    manually
 *    if (index >= firstDataSet.size - itemsToPreload) {
 *      nextDataSet[itemsToPreload - (firstDataSet.size - index)]
 *    }
 *  }
 *  ```
 *
 * @param dataSize The total number of items to display and preload.
 * @param dataGetter A getter for the item at the given index (ie [List.get].
 * @param preloadImageSize The override size we'll pass to [RequestBuilder.override] .
 * @param numberOfItemsToPreload The number of items to preload ahead of the user's current
 *   position. This should be tested for each application. If the total memory size of the preloaded
 *   images exceeds the memory cache size, preloading for a lazy list is not effective. However if
 *   you preload too few things, the buffer may be small enough that images are not available when
 *   they could be, so it's always a balancing act. The smaller the preloaded image, the more you
 *   can preload.
 * @param fixedVisibleItemCount The number of visible items. In some cases this can vary widely in
 *   which case you can leave this value `null`. If the number of visible items is always one or
 *   two, it might make sense to just set this to the larger of the two to reduce churn in the
 *   preloader.
 * @param requestBuilderTransform See [ListPreloader.PreloadModelProvider.getPreloadRequestBuilder].
 *   You should call [RequestBuilder.load] on the given `item` so that any type specific options
 *   applied the matching [RequestManager.load] method are applied identically to the preload
 *   request. Remember that the request produced by this transform must exactly match the request
 *   made in your non-preload request for preloading to be useful.
 */
@Composable
public fun <DataT : Any> rememberGlidePreloadingData(
    dataSize: Int,
    dataGetter: (Int) -> DataT,
    preloadImageSize: Size,
    numberOfItemsToPreload: Int = DEFAULT_ITEMS_TO_PRELOAD,
    fixedVisibleItemCount: Int? = null,
    requestBuilderTransform: PreloadRequestBuilderTransform<DataT>,
): GlidePreloadingData<DataT> =
    rememberGlidePreloadingDataImpl(
        dataSize = dataSize,
        dataGetter = dataGetter,
        liveDataSizeProvider = null,
        preloadImageSize = preloadImageSize,
        numberOfItemsToPreload = numberOfItemsToPreload,
        fixedVisibleItemCount = fixedVisibleItemCount,
        requestBuilderTransform = requestBuilderTransform,
    )

/**
 * A helper for [rememberGlidePreloadingData] that accepts a [List]. See the more general equivalent
 * for details.
 */
@Composable
public fun <DataT : Any> rememberGlidePreloadingData(
    data: List<DataT>,
    preloadImageSize: Size,
    numberOfItemsToPreload: Int = DEFAULT_ITEMS_TO_PRELOAD,
    fixedVisibleItemCount: Int? = null,
    requestBuilderTransform: PreloadRequestBuilderTransform<DataT>,
): GlidePreloadingData<DataT> {
    return rememberGlidePreloadingDataImpl(
        dataSize = data.size,
        dataGetter = data::get,
        liveDataSizeProvider = data::size,
        preloadImageSize = preloadImageSize,
        numberOfItemsToPreload = numberOfItemsToPreload,
        fixedVisibleItemCount = fixedVisibleItemCount,
        requestBuilderTransform = requestBuilderTransform,
    )
}

@Suppress("LongParameterList")
@Composable
private fun <DataT : Any> rememberGlidePreloadingDataImpl(
    dataSize: Int,
    dataGetter: (Int) -> DataT,
    liveDataSizeProvider: (() -> Int)?,
    preloadImageSize: Size,
    numberOfItemsToPreload: Int,
    fixedVisibleItemCount: Int?,
    requestBuilderTransform: PreloadRequestBuilderTransform<DataT>,
): GlidePreloadingData<DataT> {
    val requestManager = LocalContext.current.let { remember(it) { Glide.with(it) } }
    val controller =
        remember(requestManager) {
            PreloadController(
                requestManager = requestManager,
                initialMaxPreload = numberOfItemsToPreload,
                initialFixedVisibleItemCount = fixedVisibleItemCount,
                preloaderData =
                    PreloaderData(
                        dataSize = dataSize,
                        dataAccessor = dataGetter,
                        requestBuilderTransform = requestBuilderTransform,
                        size = preloadImageSize,
                        liveDataSizeProvider = liveDataSizeProvider,
                    ),
            )
        }
    val visibleGeneration =
        controller.prepareForComposition(
            dataSize = dataSize,
            dataAccessor = dataGetter,
            liveDataSizeProvider = liveDataSizeProvider,
            requestBuilderTransform = requestBuilderTransform,
            preloadImageSize = preloadImageSize,
            numberOfItemsToPreload = numberOfItemsToPreload,
            fixedVisibleItemCount = fixedVisibleItemCount,
        )
    return remember(
        controller,
        dataSize,
        dataGetter,
        preloadImageSize,
        requestBuilderTransform,
        visibleGeneration,
    ) {
        PreloadDataImpl(
            size = dataSize,
            indexToData = dataGetter,
            requestManager = requestManager,
            preloadImageSize = preloadImageSize,
            requestBuilderTransform = requestBuilderTransform,
            controller = controller,
        )
    }
}

private class PreloaderData<DataT>(
    var dataSize: Int,
    var dataAccessor: (Int) -> DataT,
    var requestBuilderTransform: PreloadRequestBuilderTransform<DataT>,
    size: Size,
    var liveDataSizeProvider: (() -> Int)? = null,
) {
    var size: Size = size
        private set

    var sizeIntArray: IntArray = size.toIntArray()
        private set

    fun update(
        dataSize: Int,
        dataAccessor: (Int) -> DataT,
        requestBuilderTransform: PreloadRequestBuilderTransform<DataT>,
        size: Size,
        liveDataSizeProvider: (() -> Int)?,
    ) {
        this.dataSize = dataSize
        this.dataAccessor = dataAccessor
        this.requestBuilderTransform = requestBuilderTransform
        this.liveDataSizeProvider = liveDataSizeProvider
        if (this.size != size) {
            this.size = size
            this.sizeIntArray = size.toIntArray()
        }
    }

    fun boundedDataSize(): Int = clampDataSize(dataSize, liveDataSizeProvider)

    fun preloadRequests(requestManager: RequestManager, item: DataT): RequestBuilder<Drawable> {
        return buildPreloadRequest(requestManager, item, size, requestBuilderTransform)
    }
}

/**
 * Wraps a set of data, triggers image preloads based on the positions provided to [get] and exposes
 * the data and the preload [RequestBuilder].
 */
public interface GlidePreloadingData<DataT> {
    /** The total number of items in the data set. */
    public val size: Int

    /**
     * Returns the [DataT] at a given index in the data and a [RequestBuilder] that will trigger a
     * request that exactly matches the preload request for this index.
     *
     * The returned [RequestBuilder] should always be used to display the item at the given index.
     * Otherwise the preload request triggered by this call is likely useless work. The
     * [RequestBuilder] can either be used as the primary request, or more likely, passed as the
     * [RequestBuilder.thumbnail] to a higher resolution request.
     *
     * This method has side affects! Calling it will trigger preloads based on the given [index].
     * Preloading assumes sequential access in a manner that matches what the user will see. If you
     * need to look up data at indices for other reasons, use the underlying data source directly so
     * that you do not confuse the preloader. Only use this method when obtaining data to display to
     * the user.
     */
    @Composable public operator fun get(index: Int): Pair<DataT, RequestBuilder<Drawable>>
}

private class PreloadDataImpl<DataT : Any>(
    override val size: Int,
    private val indexToData: (Int) -> DataT,
    private val requestManager: RequestManager,
    private val preloadImageSize: Size,
    private val requestBuilderTransform: PreloadRequestBuilderTransform<DataT>,
    private val controller: PreloadController<DataT>,
) : GlidePreloadingData<DataT> {

    @Composable
    override fun get(index: Int): Pair<DataT, RequestBuilder<Drawable>> {
        val item = indexToData(index)
        val requestBuilder =
            buildPreloadRequest(requestManager, item, preloadImageSize, requestBuilderTransform)
        remember(controller, index) { PreloadIndexTracker(controller, index) }
        return item to requestBuilder
    }
}

private class PreloadIndexTracker(
    private val controller: PreloadController<*>,
    private val index: Int,
) : RememberObserver {
    override fun onRemembered() {
        controller.onIndexRemembered(index)
    }

    override fun onForgotten() {
        controller.onIndexForgotten(index)
    }

    override fun onAbandoned() = Unit
}

private class PreloadController<DataT : Any>(
    private val requestManager: RequestManager,
    initialMaxPreload: Int,
    initialFixedVisibleItemCount: Int?,
    private val preloaderData: PreloaderData<DataT>,
) : RememberObserver {
    private var maxPreload: Int = initialMaxPreload
    private var fixedVisibleItemCount: Int? = initialFixedVisibleItemCount

    private var pendingDataSize: Int = preloaderData.dataSize
    private var pendingDataAccessor: (Int) -> DataT = preloaderData.dataAccessor
    private var pendingLiveDataSizeProvider: (() -> Int)? = preloaderData.liveDataSizeProvider
    private var pendingTransform: PreloadRequestBuilderTransform<DataT> =
        preloaderData.requestBuilderTransform
    private var pendingSize: Size = preloaderData.size
    private var pendingMaxPreload: Int = initialMaxPreload
    private var pendingFixedVisibleItemCount: Int? = initialFixedVisibleItemCount

    private var visibleGeneration: Int = 0
    private var disposed: Boolean = false
    private var flushScheduled: Boolean = false
    private var suppressListPreloaderOnce: Boolean = false

    private var preloaderLastFirstVisible: Int = -1
    private var preloaderIsIncreasing: Boolean = true
    private var preloaderTotalCount: Int = 0

    private val activeTracker = ActiveIndexTracker()
    private val windowCache = PreloadWindowCache<DataT>(initialMaxPreload.coerceAtLeast(0))
    private val modelProvider = PreloadModelProvider(requestManager, preloaderData, this)
    private val dimensionsProvider = PreloadDimensionsProvider(preloaderData)
    private var preloader: ListPreloader<DataT> =
        ListPreloader(requestManager, modelProvider, dimensionsProvider, initialMaxPreload)
    private val singleItemList = ArrayList<DataT>(1)

    private val flushRunnable = Runnable {
        flushScheduled = false
        if (!disposed) {
            flush()
        }
    }

    override fun onRemembered() {
        disposed = false
        if (activeTracker.size > 0) {
            scheduleFlush()
        }
    }

    override fun onForgotten() {
        disposed = true
        flushScheduled = false
        Util.removeCallbacksOnUiThread(flushRunnable)
        windowCache.clearAll(requestManager)
        activeTracker.clearRecordedItems()
        resetPreloaderOnClearIfNeeded()
    }

    override fun onAbandoned() {
        onForgotten()
    }

    fun onIndexRemembered(index: Int) {
        activeTracker.add(index)
        scheduleFlush()
    }

    fun onIndexForgotten(index: Int) {
        activeTracker.remove(index)
        if (!disposed && activeTracker.size > 0) {
            scheduleFlush()
        }
    }

    @Suppress("LongParameterList")
    fun prepareForComposition(
        dataSize: Int,
        dataAccessor: (Int) -> DataT,
        liveDataSizeProvider: (() -> Int)?,
        requestBuilderTransform: PreloadRequestBuilderTransform<DataT>,
        preloadImageSize: Size,
        numberOfItemsToPreload: Int,
        fixedVisibleItemCount: Int?,
    ): Int {
        val boundedDataSize = clampDataSize(dataSize, liveDataSizeProvider)
        val configChanged =
            boundedDataSize != pendingDataSize ||
                dataAccessor != pendingDataAccessor ||
                requestBuilderTransform != pendingTransform ||
                preloadImageSize != pendingSize ||
                numberOfItemsToPreload != pendingMaxPreload ||
                fixedVisibleItemCount != pendingFixedVisibleItemCount
        val activeChanged = activeTracker.hasAnyItemChanged(boundedDataSize, dataAccessor)
        if (activeChanged) {
            visibleGeneration++
        }
        val windowChanged =
            !configChanged &&
                !activeChanged &&
                windowCache.hasAnyWindowItemChanged(boundedDataSize, dataAccessor)

        pendingDataSize = boundedDataSize
        pendingDataAccessor = dataAccessor
        pendingLiveDataSizeProvider = liveDataSizeProvider
        pendingTransform = requestBuilderTransform
        pendingSize = preloadImageSize
        pendingMaxPreload = numberOfItemsToPreload
        pendingFixedVisibleItemCount = fixedVisibleItemCount

        if (configChanged || activeChanged || windowChanged) {
            scheduleFlush()
        }
        return visibleGeneration
    }

    fun getPreloadItemsForListPreloader(position: Int): List<DataT> {
        var result: List<DataT> = emptyList()
        if (!suppressListPreloaderOnce && position in 0 until preloaderData.boundedDataSize()) {
            val item = preloaderData.dataAccessor(position)
            val covered =
                windowCache.isCoveredSupplementally(
                    index = position,
                    item = item,
                    size = preloaderData.size,
                    transform = preloaderData.requestBuilderTransform,
                )
            if (!covered) {
                windowCache.recordListPreloaderItem(
                    index = position,
                    item = item,
                    size = preloaderData.size,
                    transform = preloaderData.requestBuilderTransform,
                    requestManager = requestManager,
                )
                if (singleItemList.isEmpty()) {
                    singleItemList.add(item)
                } else {
                    singleItemList[0] = item
                }
                result = singleItemList
            }
        }
        return result
    }

    private fun scheduleFlush() {
        if (!disposed && !flushScheduled) {
            flushScheduled = true
            Util.postOnUiThread(flushRunnable)
        }
    }

    private fun flush() {
        val maxPreloadChanged = pendingMaxPreload != maxPreload
        val prevIncreasing = preloaderIsIncreasing
        val prevLastFirstVisible = preloaderLastFirstVisible
        val prevTotalCount = preloaderTotalCount
        maxPreload = pendingMaxPreload
        fixedVisibleItemCount = pendingFixedVisibleItemCount
        val effectiveDataSize = clampDataSize(pendingDataSize, pendingLiveDataSizeProvider)
        pendingDataSize = effectiveDataSize
        preloaderData.update(
            effectiveDataSize,
            pendingDataAccessor,
            pendingTransform,
            pendingSize,
            pendingLiveDataSizeProvider,
        )

        val dataSize = preloaderData.dataSize
        if (maxPreloadChanged) {
            windowCache.resize(maxPreload.coerceAtLeast(0), requestManager)
            resetPreloaderOnClearIfNeeded(forceRebuild = true)
        }
        if (dataSize <= 0) {
            windowCache.clearAll(requestManager)
            activeTracker.clearRecordedItems()
            resetPreloaderOnClearIfNeeded(forceRebuild = false)
            return
        }
        val firstVisible = activeTracker.minValidIndex(dataSize)
        if (firstVisible < 0) {
            windowCache.trimAbove(dataSize, requestManager)
            return
        }
        val visibleCount =
            (fixedVisibleItemCount ?: (activeTracker.maxValidIndex(dataSize) - firstVisible + 1))
                .coerceAtLeast(0)
        val grewAtZero = firstVisible == 0 && prevLastFirstVisible == 0 && dataSize > prevTotalCount
        if (maxPreloadChanged && !prevIncreasing && !grewAtZero) {
            suppressListPreloaderOnce = true
            preloader.onScroll(/* absListView= */ null, firstVisible + 1, 0, dataSize)
            suppressListPreloaderOnce = false
            preloaderLastFirstVisible = firstVisible + 1
            preloaderIsIncreasing = true
            preloaderTotalCount = dataSize
        }

        val newIncreasing =
            resolveDirection(
                firstVisible = firstVisible,
                lastFirstVisible = preloaderLastFirstVisible,
                currentIncreasing = preloaderIsIncreasing,
                dataGrew = dataSize > preloaderTotalCount,
            )
        reconcilePreloadWindow(firstVisible, visibleCount, dataSize, newIncreasing)
    }

    private fun reconcilePreloadWindow(
        firstVisible: Int,
        visibleCount: Int,
        dataSize: Int,
        newIncreasing: Boolean,
    ) {
        if (newIncreasing != preloaderIsIncreasing) {
            windowCache.clearAll(requestManager)
        }
        val windowStart =
            computeWindowStart(firstVisible, visibleCount, dataSize, newIncreasing, maxPreload)
        val windowEnd =
            computeWindowEnd(firstVisible, windowStart, dataSize, newIncreasing, maxPreload)
        windowCache.trimOutsideWindow(windowStart, windowEnd, requestManager)
        if (firstVisible != preloaderLastFirstVisible || preloaderTotalCount != dataSize) {
            preloaderIsIncreasing = newIncreasing
            preloaderLastFirstVisible = firstVisible
            preloaderTotalCount = dataSize
            preloader.onScroll(/* absListView= */ null, firstVisible, visibleCount, dataSize)
        }
        windowCache.reconcile(windowStart, windowEnd, newIncreasing, preloaderData, requestManager)
        activeTracker.syncItems(preloaderData.boundedDataSize(), preloaderData.dataAccessor)
    }

    private fun resetPreloaderOnClearIfNeeded(forceRebuild: Boolean = false) {
        if (preloaderTotalCount == 0 && preloaderLastFirstVisible < 0 && !forceRebuild) {
            return
        }
        val wasIncreasing = preloaderIsIncreasing
        if (wasIncreasing && preloaderLastFirstVisible >= 0) {
            preloader.onScroll(/* absListView= */ null, -1, 0, 0)
            preloaderLastFirstVisible = -1
            preloaderIsIncreasing = false
            preloaderTotalCount = 0
        } else if (preloaderLastFirstVisible >= 0) {
            preloader.onScroll(/* absListView= */ null, preloaderLastFirstVisible + 1, 0, 0)
        }
        if (forceRebuild || !wasIncreasing) {
            preloader = ListPreloader(requestManager, modelProvider, dimensionsProvider, maxPreload)
            preloaderLastFirstVisible = -1
            preloaderIsIncreasing = true
            preloaderTotalCount = 0
        }
    }
}

private class ActiveIndexTracker {
    private var indices = IntArray(INITIAL_ACTIVE_CAPACITY)
    private var counts = IntArray(INITIAL_ACTIVE_CAPACITY)
    private var items = arrayOfNulls<Any?>(INITIAL_ACTIVE_CAPACITY)
    var size: Int = 0
        private set

    fun add(index: Int) {
        if (size == 0 || index > indices[size - 1]) {
            ensureCapacity(size + 1)
            indices[size] = index
            counts[size] = 1
            items[size] = UNSET_ITEM
            size++
            return
        }
        val pos = findIndex(index)
        if (pos >= 0) {
            counts[pos]++
            return
        }
        val insertAt = -(pos + 1)
        ensureCapacity(size + 1)
        System.arraycopy(indices, insertAt, indices, insertAt + 1, size - insertAt)
        System.arraycopy(counts, insertAt, counts, insertAt + 1, size - insertAt)
        System.arraycopy(items, insertAt, items, insertAt + 1, size - insertAt)
        indices[insertAt] = index
        counts[insertAt] = 1
        items[insertAt] = UNSET_ITEM
        size++
    }

    fun remove(index: Int) {
        val pos = findIndex(index)
        if (pos < 0) return
        if (counts[pos] > 1) {
            counts[pos]--
            return
        }
        val tail = size - pos - 1
        if (tail > 0) {
            System.arraycopy(indices, pos + 1, indices, pos, tail)
            System.arraycopy(counts, pos + 1, counts, pos, tail)
            System.arraycopy(items, pos + 1, items, pos, tail)
        }
        size--
        items[size] = null
    }

    fun minValidIndex(dataSize: Int): Int {
        var result = -1
        if (dataSize > 0) {
            for (i in 0 until size) {
                val idx = indices[i]
                if (idx in 0 until dataSize) {
                    result = idx
                    break
                }
            }
        }
        return result
    }

    fun maxValidIndex(dataSize: Int): Int {
        var result = -1
        if (dataSize > 0) {
            for (i in size - 1 downTo 0) {
                val idx = indices[i]
                if (idx in 0 until dataSize) {
                    result = idx
                    break
                }
            }
        }
        return result
    }

    fun hasAnyItemChanged(dataSize: Int, dataAccessor: (Int) -> Any): Boolean {
        var changed = false
        for (i in 0 until size) {
            val idx = indices[i]
            val recorded = items[i]
            if (
                idx in 0 until dataSize && recorded !== UNSET_ITEM && dataAccessor(idx) != recorded
            ) {
                changed = true
                break
            }
        }
        return changed
    }

    fun syncItems(dataSize: Int, dataAccessor: (Int) -> Any) {
        for (i in 0 until size) {
            val idx = indices[i]
            items[i] = if (idx in 0 until dataSize) dataAccessor(idx) else UNSET_ITEM
        }
    }

    fun clearRecordedItems() {
        for (i in 0 until size) {
            items[i] = UNSET_ITEM
        }
    }

    private fun findIndex(index: Int): Int {
        var low = 0
        var high = size - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val midVal = indices[mid]
            if (midVal < index) {
                low = mid + 1
            } else if (midVal > index) {
                high = mid - 1
            } else {
                return mid
            }
        }
        return -(low + 1)
    }

    private fun ensureCapacity(required: Int) {
        if (required <= indices.size) return
        val newCap = maxOf(indices.size * 2, required)
        indices = indices.copyOf(newCap)
        counts = counts.copyOf(newCap)
        items = items.copyOf(newCap)
    }
}

private class PreloadWindowCache<DataT : Any>(initialCapacity: Int) {
    private var slots: Array<PreloadSlot<DataT>?> = arrayOfNulls(initialCapacity)
    private var lastWindowStart: Int = 0
    private var lastWindowEnd: Int = 0

    fun resize(capacity: Int, requestManager: RequestManager) {
        clearAll(requestManager)
        if (slots.size != capacity) {
            slots = arrayOfNulls(capacity)
        }
    }

    fun clearAll(requestManager: RequestManager) {
        for (i in slots.indices) {
            slots[i]?.reset(requestManager)
        }
        lastWindowStart = 0
        lastWindowEnd = 0
    }

    fun trimOutsideWindow(windowStart: Int, windowEnd: Int, requestManager: RequestManager) {
        for (i in slots.indices) {
            val slot = slots[i] ?: continue
            if (slot.index != -1 && slot.index !in windowStart until windowEnd) {
                slot.reset(requestManager)
            }
        }
    }

    fun trimAbove(dataSize: Int, requestManager: RequestManager) {
        for (i in slots.indices) {
            val slot = slots[i] ?: continue
            if (slot.index >= dataSize) {
                slot.reset(requestManager)
            }
        }
        if (lastWindowEnd > dataSize) {
            lastWindowEnd = dataSize.coerceAtLeast(lastWindowStart)
        }
    }

    fun isCoveredSupplementally(
        index: Int,
        item: DataT,
        size: Size,
        transform: PreloadRequestBuilderTransform<DataT>,
    ): Boolean {
        val slot = if (slots.isNotEmpty()) slots[index % slots.size] else null
        return slot != null && slot.isSupplemental && slot.matches(index, item, size, transform)
    }

    fun recordListPreloaderItem(
        index: Int,
        item: DataT,
        size: Size,
        transform: PreloadRequestBuilderTransform<DataT>,
        requestManager: RequestManager,
    ) {
        if (slots.isEmpty()) return
        val slot = getOrCreateSlot(index)
        if (slot.isSupplemental) {
            slot.clearTarget(requestManager)
        }
        slot.set(index, item, size, transform, supplemental = false)
    }

    fun reconcile(
        windowStart: Int,
        windowEnd: Int,
        increasing: Boolean,
        data: PreloaderData<DataT>,
        requestManager: RequestManager,
    ) {
        if (slots.isNotEmpty() && windowEnd > windowStart) {
            if (increasing) {
                for (index in windowStart until windowEnd) {
                    reconcileIndex(index, data, requestManager)
                }
            } else {
                var index = windowEnd - 1
                while (index >= windowStart) {
                    reconcileIndex(index, data, requestManager)
                    index--
                }
            }
        }
        lastWindowStart = windowStart
        lastWindowEnd = windowEnd
    }

    private fun reconcileIndex(
        index: Int,
        data: PreloaderData<DataT>,
        requestManager: RequestManager,
    ) {
        if (index !in 0 until data.boundedDataSize()) {
            return
        }
        val item = data.dataAccessor(index)
        val slot = getOrCreateSlot(index)
        if (!slot.matches(index, item, data.size, data.requestBuilderTransform)) {
            slot.clearTarget(requestManager)
            val target = slot.getOrCreateTarget()
            target.width = data.size.width.toInt()
            target.height = data.size.height.toInt()
            slot.set(index, item, data.size, data.requestBuilderTransform, supplemental = true)
            data.preloadRequests(requestManager, item).into(target)
        }
    }

    fun hasAnyWindowItemChanged(dataSize: Int, dataAccessor: (Int) -> DataT): Boolean {
        var changed = false
        if (slots.isNotEmpty() && lastWindowEnd > lastWindowStart) {
            val limit = minOf(lastWindowEnd, dataSize)
            for (index in lastWindowStart until limit) {
                val slot = slots[index % slots.size]
                if (slot == null || slot.index != index || dataAccessor(index) != slot.item) {
                    changed = true
                    break
                }
            }
        }
        return changed
    }

    private fun getOrCreateSlot(index: Int): PreloadSlot<DataT> {
        val pos = index % slots.size
        var slot = slots[pos]
        if (slot == null) {
            slot = PreloadSlot()
            slots[pos] = slot
        }
        return slot
    }
}

private class PreloadSlot<DataT : Any> {
    var index: Int = -1
        private set

    var item: DataT? = null
        private set

    private var size: Size = Size.Unspecified
    private var transform: PreloadRequestBuilderTransform<DataT>? = null

    var isSupplemental: Boolean = false
        private set

    private var target: ComposePreloadTarget? = null

    fun matches(
        index: Int,
        item: DataT,
        size: Size,
        transform: PreloadRequestBuilderTransform<DataT>,
    ): Boolean =
        this.index == index && this.item == item && this.size == size && this.transform == transform

    fun set(
        index: Int,
        item: DataT,
        size: Size,
        transform: PreloadRequestBuilderTransform<DataT>,
        supplemental: Boolean,
    ) {
        this.index = index
        this.item = item
        this.size = size
        this.transform = transform
        this.isSupplemental = supplemental
    }

    fun clearTarget(requestManager: RequestManager) {
        val currentTarget = target
        if (currentTarget != null && currentTarget.getRequest() != null) {
            requestManager.clear(currentTarget)
        }
        isSupplemental = false
    }

    fun getOrCreateTarget(): ComposePreloadTarget {
        var current = target
        if (current == null) {
            current = ComposePreloadTarget()
            target = current
        }
        return current
    }

    fun reset(requestManager: RequestManager) {
        clearTarget(requestManager)
        index = -1
        item = null
        size = Size.Unspecified
        transform = null
    }
}

private class ComposePreloadTarget : Target<Drawable> {
    var width: Int = 0
    var height: Int = 0
    private var request: Request? = null

    override fun onLoadStarted(placeholder: Drawable?) = Unit

    override fun onLoadFailed(errorDrawable: Drawable?) = Unit

    override fun onResourceReady(resource: Drawable, transition: Transition<in Drawable>?) = Unit

    override fun onLoadCleared(placeholder: Drawable?) = Unit

    override fun getSize(cb: SizeReadyCallback) {
        cb.onSizeReady(width, height)
    }

    override fun removeCallback(cb: SizeReadyCallback) = Unit

    override fun setRequest(request: Request?) {
        this.request = request
    }

    override fun getRequest(): Request? = request

    override fun onStart() = Unit

    override fun onStop() = Unit

    override fun onDestroy() = Unit
}

private class PreloadDimensionsProvider<DataT : Any>(
    private val updatedData: PreloaderData<DataT>
) : ListPreloader.PreloadSizeProvider<DataT> {
    override fun getPreloadSize(item: DataT, adapterPosition: Int, perItemPosition: Int): IntArray =
        updatedData.sizeIntArray
}

private fun Size.toIntArray() = intArrayOf(width.toInt(), height.toInt())

private fun clampDataSize(dataSize: Int, liveDataSizeProvider: (() -> Int)?): Int {
    val liveSize = liveDataSizeProvider?.invoke()
    return if (liveSize != null) {
        minOf(dataSize, liveSize).coerceAtLeast(0)
    } else {
        dataSize
    }
}

private fun resolveDirection(
    firstVisible: Int,
    lastFirstVisible: Int,
    currentIncreasing: Boolean,
    dataGrew: Boolean,
): Boolean =
    when {
        firstVisible > lastFirstVisible -> true
        firstVisible < lastFirstVisible -> false
        firstVisible == 0 && dataGrew -> true
        else -> currentIncreasing
    }

private fun computeWindowStart(
    firstVisible: Int,
    visibleCount: Int,
    dataSize: Int,
    increasing: Boolean,
    maxPreload: Int,
): Int =
    when {
        maxPreload <= 0 -> 0
        increasing ->
            (firstVisible.toLong() + visibleCount.toLong()).coerceIn(0L, dataSize.toLong()).toInt()
        else ->
            (firstVisible.coerceIn(0, dataSize).toLong() - maxPreload.toLong())
                .coerceAtLeast(0L)
                .toInt()
    }

private fun computeWindowEnd(
    firstVisible: Int,
    windowStart: Int,
    dataSize: Int,
    increasing: Boolean,
    maxPreload: Int,
): Int =
    when {
        maxPreload <= 0 -> 0
        increasing ->
            (windowStart.toLong() + maxPreload.toLong()).coerceAtMost(dataSize.toLong()).toInt()
        else -> firstVisible.coerceIn(0, dataSize)
    }

private fun <DataT> buildPreloadRequest(
    requestManager: RequestManager,
    item: DataT,
    size: Size,
    requestBuilderTransform: PreloadRequestBuilderTransform<DataT>,
): RequestBuilder<Drawable> =
    requestBuilderTransform(
        item,
        requestManager.asDrawable().override(size.width.toInt(), size.height.toInt()),
    )

private class PreloadModelProvider<DataT : Any>(
    private val requestManager: RequestManager,
    private val data: PreloaderData<DataT>,
    private val controller: PreloadController<DataT>,
) : ListPreloader.PreloadModelProvider<DataT> {

    override fun getPreloadItems(position: Int): List<DataT> {
        return controller.getPreloadItemsForListPreloader(position)
    }

    override fun getPreloadRequestBuilder(item: DataT): RequestBuilder<*> {
        return data.preloadRequests(requestManager, item)
    }
}

/**
 * Provides the data to load and a [RequestBuilder] to load it with.
 *
 * You must at least call [RequestBuilder.load] with the appropriate model extracted from `item` on
 * the given `requestBuilder`. You can also optionally call any other methods available on
 * `requestBuilder` to customize your load.
 */
public typealias PreloadRequestBuilderTransform<DataTypeT> =
    (item: DataTypeT, requestBuilder: RequestBuilder<Drawable>) -> RequestBuilder<Drawable>
