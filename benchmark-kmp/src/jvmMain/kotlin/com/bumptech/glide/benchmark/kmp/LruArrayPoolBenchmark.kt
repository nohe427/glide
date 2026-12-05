package com.bumptech.glide.benchmark.kmp

import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool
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

/** Benchmarks Glide's [LruArrayPool] array recycling and ceiling bucket lookup paths. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
open class LruArrayPoolBenchmark {
    private lateinit var hitPool: LruArrayPool
    private lateinit var mixedPool: LruArrayPool
    private lateinit var mixedSizes: IntArray
    private var mixedIndex = 0

    @Setup(Level.Trial)
    open fun setUp() {
        hitPool = LruArrayPool(POOL_SIZE_BYTES)
        repeat(2) { hitPool.put(ByteArray(ArrayPool.STANDARD_BUFFER_SIZE_BYTES)) }

        mixedPool = LruArrayPool(POOL_SIZE_BYTES)
        mixedSizes = intArrayOf(4 * 1024, 16 * 1024, 64 * 1024, 256 * 1024)
        for (size in mixedSizes) {
            repeat(2) { mixedPool.put(ByteArray(size)) }
        }
        mixedIndex = 0
    }

    @Benchmark
    open fun getAndPut_byteArray64KB_hit(bh: Blackhole) {
        val array = hitPool.get(ArrayPool.STANDARD_BUFFER_SIZE_BYTES, ByteArray::class.java)
        bh.consume(array)
        hitPool.put(array)
    }

    @Benchmark
    open fun getAndPut_mixedSizes_ceilingLookup(bh: Blackhole) {
        val idx = mixedIndex
        mixedIndex = (idx + 1) and 3
        val requestedSize = mixedSizes[idx]
        val array = mixedPool.get(requestedSize, ByteArray::class.java)
        bh.consume(array)
        mixedPool.put(array)
    }

    private companion object {
        const val POOL_SIZE_BYTES = 4 * 1024 * 1024
    }
}
