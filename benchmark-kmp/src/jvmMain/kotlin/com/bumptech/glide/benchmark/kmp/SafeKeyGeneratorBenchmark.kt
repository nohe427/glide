package com.bumptech.glide.benchmark.kmp

import com.bumptech.glide.load.Key
import com.bumptech.glide.load.engine.cache.SafeKeyGenerator
import com.bumptech.glide.signature.ObjectKey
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

/** Benchmarks [SafeKeyGenerator] cache hit and SHA-256 cache miss key generation paths. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
open class SafeKeyGeneratorBenchmark {
    private lateinit var hitGenerator: SafeKeyGenerator
    private lateinit var hitKeys: Array<Key>
    private var hitIndex = 0

    private lateinit var missGenerator: SafeKeyGenerator
    private lateinit var missKeys: Array<Key>
    private var missIndex = 0

    @Setup(Level.Trial)
    open fun setUp() {
        hitGenerator = SafeKeyGenerator()
        hitKeys = Array(HIT_KEY_COUNT) { i -> ObjectKey("safe-hit-$i") }
        for (key in hitKeys) {
            hitGenerator.getSafeKey(key)
        }
        hitIndex = 0

        missGenerator = SafeKeyGenerator()
        missKeys = Array(MISS_KEY_COUNT) { i -> ObjectKey("safe-miss-$i") }
        missIndex = 0
    }

    @Benchmark
    open fun getSafeKey_cacheHit(bh: Blackhole) {
        val idx = hitIndex
        hitIndex = if (idx + 1 == HIT_KEY_COUNT) 0 else idx + 1
        bh.consume(hitGenerator.getSafeKey(hitKeys[idx]))
    }

    @Benchmark
    open fun getSafeKey_cacheMiss_sha256(bh: Blackhole) {
        val idx = missIndex
        missIndex = (idx + 1) and (MISS_KEY_COUNT - 1)
        bh.consume(missGenerator.getSafeKey(missKeys[idx]))
    }

    private companion object {
        const val HIT_KEY_COUNT = 512
        const val MISS_KEY_COUNT = 2048
    }
}
