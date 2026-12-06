package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.load.CoreKey

/**
 * Tracks in-flight [CoreEngineJob]s partitioned into normal loads and `onlyRetrieveFromCache`
 * loads.
 *
 * Callers must hold [CoreEngine]'s engine lock when accessing this map.
 */
internal class CoreJobs {
    private val jobs = HashMap<CoreKey, CoreEngineJob<*>>()
    private val onlyCacheJobs = HashMap<CoreKey, CoreEngineJob<*>>()

    fun get(key: CoreKey, onlyRetrieveFromCache: Boolean): CoreEngineJob<*>? =
        getJobMap(onlyRetrieveFromCache)[key]

    fun put(key: CoreKey, job: CoreEngineJob<*>) {
        getJobMap(job.onlyRetrieveFromCache)[key] = job
    }

    fun removeIfCurrent(key: CoreKey, expected: CoreEngineJob<*>) {
        val jobMap = getJobMap(expected.onlyRetrieveFromCache)
        if (jobMap[key] == expected) {
            jobMap.remove(key)
        }
    }

    fun activeCount(): Int = jobs.size + onlyCacheJobs.size

    private fun getJobMap(onlyRetrieveFromCache: Boolean): HashMap<CoreKey, CoreEngineJob<*>> =
        if (onlyRetrieveFromCache) onlyCacheJobs else jobs
}
