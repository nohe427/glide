package com.bumptech.glide.benchmark.kmp

import android.graphics.Bitmap
import com.bumptech.glide.gifdecoder.GifDecoder
import com.bumptech.glide.gifdecoder.GifHeaderParser
import com.bumptech.glide.gifdecoder.StandardGifDecoder
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool
import java.nio.ByteBuffer
import java.util.ArrayDeque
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

/**
 * Benchmarks [GifHeaderParser] multi-frame header parsing and [StandardGifDecoder] LZW frame
 * decoding using repo GIF fixtures and a pooled [GifDecoder.BitmapProvider].
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
open class GifDecoderBenchmark {
    private lateinit var testGifBytes: ByteArray
    private lateinit var partialGifBytes: ByteArray
    private lateinit var headerParser: GifHeaderParser
    private lateinit var bitmapProvider: PooledBitmapProvider
    private lateinit var gifDecoder: StandardGifDecoder

    @Setup(Level.Trial)
    open fun setUp() {
        testGifBytes = loadFixtureBytes("test.gif")
        partialGifBytes = loadFixtureBytes("partial_gif_decode.gif")
        headerParser = GifHeaderParser()
        bitmapProvider = PooledBitmapProvider()

        val header = headerParser.setData(testGifBytes).parseHeader()
        gifDecoder = StandardGifDecoder(bitmapProvider, header, ByteBuffer.wrap(testGifBytes))
    }

    @Benchmark
    open fun parseHeader_multiFrame(bh: Blackhole) {
        headerParser.setData(partialGifBytes)
        bh.consume(headerParser.parseHeader())
    }

    @Benchmark
    open fun decodeFrames_lzwPipeline(bh: Blackhole) {
        gifDecoder.advance()
        val frame = gifDecoder.nextFrame
        bh.consume(frame)
        if (frame != null) {
            bitmapProvider.release(frame)
        }
    }

    internal class PooledBitmapProvider : GifDecoder.BitmapProvider {
        private val arrayPool = LruArrayPool(4 * 1024 * 1024)
        private val bitmapPool = ArrayDeque<Bitmap>(8)

        override fun obtain(width: Int, height: Int, config: Bitmap.Config): Bitmap {
            val existing = bitmapPool.pollFirst()
            if (existing != null) {
                existing.reconfigure(width, height, config)
                return existing
            }
            return Bitmap.createBitmap(width, height, config)
        }

        override fun release(bitmap: Bitmap) {
            if (!bitmap.isRecycled && bitmapPool.size < MAX_POOLED_BITMAPS) {
                bitmapPool.offerFirst(bitmap)
            }
        }

        override fun obtainByteArray(size: Int): ByteArray =
            arrayPool.get(size, ByteArray::class.java)

        override fun release(bytes: ByteArray) {
            arrayPool.put(bytes)
        }

        override fun obtainIntArray(size: Int): IntArray = arrayPool.get(size, IntArray::class.java)

        override fun release(array: IntArray) {
            arrayPool.put(array)
        }

        private companion object {
            const val MAX_POOLED_BITMAPS = 8
        }
    }

    companion object {
        internal fun loadFixtureBytes(name: String): ByteArray {
            val stream =
                GifDecoderBenchmark::class.java.classLoader.getResourceAsStream(name)
                    ?: throw IllegalStateException("Missing benchmark fixture resource: $name")
            return stream.use { it.readBytes() }
        }
    }
}
