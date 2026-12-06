package com.bumptech.glide.core.load.data

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.load.CoreDataSource
import kotlin.reflect.KClass

/**
 * Lazily retrieves data of type [T] from which a resource can be decoded.
 *
 * @param T The type of data to be loaded.
 */
public interface CoreDataFetcher<T : Any> {
    /**
     * Callback invoked when data loading completes or fails.
     *
     * @param T The type of data expected by the callback.
     */
    public interface DataCallback<T : Any> {
        /** Called with the loaded [data] on success, or `null` if no data could be produced. */
        public fun onDataReady(data: T?)

        /** Called with the non-null failure [e] when loading fails. */
        public fun onLoadFailed(e: Exception)
    }

    /** Asynchronously or synchronously loads data at [priority] and reports to [callback]. */
    public fun loadData(priority: CorePriority, callback: DataCallback<in T>)

    /** Cleans up or releases any resources acquired during [loadData]. */
    public fun cleanup()

    /** Signals that an in-flight or pending load is no longer needed. */
    public fun cancel()

    /** The [KClass] of data this fetcher produces. */
    public val dataClass: KClass<T>

    /** The [CoreDataSource] from which this fetcher loads data. */
    public val dataSource: CoreDataSource
}
