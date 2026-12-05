package com.bumptech.glide.benchmark.kmp

import com.bumptech.glide.util.LruCache
import java.util.concurrent.TimeUnit
import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.BenchmarkMode
import kotlinx.benchmark.Blackhole
import kotlinx.benchmark.Mode
import kotlinx.benchmark.OutputTimeUnit
import kotlinx.benchmark.Scope
import kotlinx.benchmark.State
import org.openjdk.jmh.annotations.Level
import org.openjdk.jmh.annotations.Setup

/** Benchmarks Glide's [LruCache] steady-state lookup and eviction paths. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
open class LruCacheBenchmark {
    private lateinit var hitCache: LruCache<String, Any>
    private lateinit var hitKeys: Array<String>
    private var hitIndex = 0

    private lateinit var evictCache: LruCache<String, Any>
    private lateinit var evictKeys: Array<String>
    private lateinit var evictValues: Array<Any>
    private var evictIndex = 0

    @Setup(Level.Trial)
    open fun setUp() {
        hitCache = LruCache(HIT_ENTRY_COUNT.toLong())
        hitKeys = Array(HIT_ENTRY_COUNT) { i -> "lru-hit-key-$i" }
        for (i in 0 until HIT_ENTRY_COUNT) {
            hitCache.put(hitKeys[i], Any())
        }
        hitIndex = 0

        evictCache = LruCache(HIT_ENTRY_COUNT.toLong())
        evictKeys = Array(EVICT_KEY_POOL_SIZE) { i -> "lru-evict-key-$i" }
        evictValues = Array(EVICT_KEY_POOL_SIZE) { Any() }
        for (i in 0 until HIT_ENTRY_COUNT) {
            evictCache.put(evictKeys[i], evictValues[i])
        }
        evictIndex = HIT_ENTRY_COUNT
    }

    @Benchmark
    open fun getHit_1000Entries(bh: Blackhole) {
        val idx = hitIndex
        hitIndex = if (idx + 1 == HIT_ENTRY_COUNT) 0 else idx + 1
        bh.consume(hitCache.get(hitKeys[idx]))
    }

    @Benchmark
    open fun putAndEvict_steadyState(bh: Blackhole) {
        val idx = evictIndex
        evictIndex = if (idx + 1 == EVICT_KEY_POOL_SIZE) 0 else idx + 1
        bh.consume(evictCache.put(evictKeys[idx], evictValues[idx]))
    }

    private companion object {
        const val HIT_ENTRY_COUNT = 1000
        const val EVICT_KEY_POOL_SIZE = 2000
    }
}
