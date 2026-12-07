package com.bumptech.glide.benchmark.kmp

import com.bumptech.glide.compose.GlideSize
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.gifdecoder.GifDecoder
import com.bumptech.glide.gifdecoder.GifHeaderParser
import com.bumptech.glide.gifdecoder.StandardGifDecoder
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.ImageHeaderParser
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool
import com.bumptech.glide.load.resource.bitmap.DefaultImageHeaderParser
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import kotlinx.benchmark.Blackhole
import org.junit.Test

class BenchmarkSuitesSmokeTest {
    private fun newTestBlackhole(): Blackhole =
        Blackhole(
            "Today's password is swordfish. I understand instantiating Blackholes directly is dangerous."
        )

    @Test
    fun engineMemoryHitBenchmark_executesActiveAndCacheHitsCleanly() {
        val benchmark = EngineMemoryHitBenchmark()
        val bh = newTestBlackhole()
        benchmark.setUp()
        try {
            repeat(5) {
                benchmark.activeResourceHit(bh)
                assertThat(benchmark.lastDataSource()).isEqualTo(DataSource.MEMORY_CACHE)
            }
            repeat(5) {
                benchmark.memoryCacheHit(bh)
                assertThat(benchmark.lastDataSource()).isEqualTo(DataSource.MEMORY_CACHE)
            }
        } finally {
            benchmark.tearDown()
        }
    }

    @Test
    fun lruCacheBenchmark_executesHitAndEvictPaths() {
        val benchmark = LruCacheBenchmark()
        val bh = newTestBlackhole()
        benchmark.setUp()
        repeat(1500) { benchmark.getHit_1000Entries(bh) }
        repeat(1500) { benchmark.putAndEvict_steadyState(bh) }
    }

    @Test
    fun lruArrayPoolBenchmark_executesHitAndCeilingLookupPaths() {
        val benchmark = LruArrayPoolBenchmark()
        val bh = newTestBlackhole()
        benchmark.setUp()
        repeat(20) { benchmark.getAndPut_byteArray64KB_hit(bh) }
        repeat(20) { benchmark.getAndPut_mixedSizes_ceilingLookup(bh) }
    }

    @Test
    fun safeKeyGeneratorBenchmark_executesHitAndMissPaths() {
        val benchmark = SafeKeyGeneratorBenchmark()
        val bh = newTestBlackhole()
        benchmark.setUp()
        repeat(100) { benchmark.getSafeKey_cacheHit(bh) }
        repeat(1200) { benchmark.getSafeKey_cacheMiss_sha256(bh) }
    }

    @Test
    fun diskLruCacheBenchmark_executesGetPutAndJournalOpenCleanly() {
        val benchmark = DiskLruCacheBenchmark()
        val bh = newTestBlackhole()
        benchmark.setUp()
        try {
            repeat(10) { benchmark.diskCacheGet_hit(bh) }
            repeat(5) { benchmark.diskCachePutAndCommit_64KB(bh) }
            repeat(3) { benchmark.journalOpen_1000Entries(bh) }
        } finally {
            benchmark.tearDown()
        }
    }

    @Test
    fun gifDecoderBenchmark_executesHeaderAndFrameDecodePaths() {
        val benchmark = GifDecoderBenchmark()
        val bh = newTestBlackhole()
        benchmark.setUp()
        repeat(5) { benchmark.parseHeader_multiFrame(bh) }
        repeat(10) { benchmark.decodeFrames_lzwPipeline(bh) }
    }

    @Test
    fun preloadWindowTrackerBenchmark_executes1000ItemScrollAndMutationCleanly() {
        val benchmark = PreloadWindowTrackerBenchmark()
        val bh = newTestBlackhole()
        benchmark.setUp()
        try {
            assertThat(benchmark.activeScrollPreloadCount()).isEqualTo(10)
            assertThat(benchmark.activeMutationPreloadCount()).isEqualTo(10)
            repeat(1020) { benchmark.slidingWindowScrollStep1000Items(bh) }
            assertThat(benchmark.activeScrollPreloadCount()).isGreaterThan(0)
            repeat(20) {
                benchmark.dataSetMutationReconcile1000Items(bh)
                assertThat(benchmark.activeMutationPreloadCount()).isEqualTo(10)
            }
        } finally {
            benchmark.tearDown()
        }
    }

    @Test
    fun glideComposeMemoryHitBenchmark_executesSizeInferenceAndPainterHitCleanly() {
        val benchmark = GlideComposeMemoryHitBenchmark()
        val bh = newTestBlackhole()
        benchmark.setUp()
        try {
            assertThat(ComposeConstraintFixtures.bounded(320, 200))
                .isNotEqualTo(ComposeConstraintFixtures.zeroWidth(200))
            assertThat(GlideSize(320, CoreTarget.SIZE_ORIGINAL).height)
                .isEqualTo(CoreTarget.SIZE_ORIGINAL)
            repeat(8) { benchmark.inferredGlideSizeConstraintInference(bh) }
            repeat(4) { benchmark.inferredGlideSizeZeroConstraints(bh) }
            repeat(5) {
                benchmark.glidePainterMemoryCacheHit(bh)
                val state = benchmark.triggerPainterHitForSmokeTest()
                assertThat(state).isInstanceOf(RequestState.Success::class.java)
                val success = state as RequestState.Success
                assertThat(success.dataSource).isEqualTo(CoreDataSource.MEMORY_CACHE)
            }
        } finally {
            benchmark.tearDown()
        }
    }

    @Test
    fun allRepoFixtures_areValidAndExercisedOnPureJvm() {
        val parser = GifHeaderParser()
        val provider = GifDecoderBenchmark.PooledBitmapProvider()

        // 1. test.gif
        val testGif = GifDecoderBenchmark.loadFixtureBytes("test.gif")
        assertThat(testGif).isNotEmpty()
        val testHeader = parser.setData(testGif).parseHeader()
        assertThat(testHeader.status).isEqualTo(GifDecoder.STATUS_OK)
        assertThat(testHeader.numFrames).isGreaterThan(0)
        val testDecoder = StandardGifDecoder(provider, testHeader, ByteBuffer.wrap(testGif))
        testDecoder.advance()
        val testFrame = testDecoder.nextFrame
        assertThat(testFrame).isNotNull()
        assertThat(testDecoder.status).isEqualTo(GifDecoder.STATUS_OK)
        provider.release(testFrame!!)

        // 2. partial_gif_decode.gif
        val partialGif = GifDecoderBenchmark.loadFixtureBytes("partial_gif_decode.gif")
        assertThat(partialGif).isNotEmpty()
        val partialHeader = parser.setData(partialGif).parseHeader()
        assertThat(partialHeader.numFrames).isGreaterThan(1)
        val partialDecoder =
            StandardGifDecoder(provider, partialHeader, ByteBuffer.wrap(partialGif))
        partialDecoder.advance()
        val partialFrame = partialDecoder.nextFrame
        assertThat(partialFrame).isNotNull()
        assertThat(partialDecoder.status).isEqualTo(GifDecoder.STATUS_OK)
        provider.release(partialFrame!!)

        // 3. white_black_row.gif
        val whiteBlackGif = GifDecoderBenchmark.loadFixtureBytes("white_black_row.gif")
        assertThat(whiteBlackGif).isNotEmpty()
        val whiteBlackHeader = parser.setData(whiteBlackGif).parseHeader()
        val whiteBlackDecoder =
            StandardGifDecoder(provider, whiteBlackHeader, ByteBuffer.wrap(whiteBlackGif))
        whiteBlackDecoder.advance()
        val rowBitmap = whiteBlackDecoder.nextFrame
        assertThat(rowBitmap).isNotNull()
        assertThat(rowBitmap!!.getPixel(2, 0)).isEqualTo(rowBitmap.getPixel(0, 0))
        assertThat(rowBitmap.getPixel(3, 0)).isEqualTo(rowBitmap.getPixel(1, 0))
        provider.release(rowBitmap)

        // 4. transparent_disposal_background.gif
        val disposalGif =
            GifDecoderBenchmark.loadFixtureBytes("transparent_disposal_background.gif")
        assertThat(disposalGif).isNotEmpty()
        val disposalHeader = parser.setData(disposalGif).parseHeader()
        val disposalDecoder =
            StandardGifDecoder(provider, disposalHeader, ByteBuffer.wrap(disposalGif))
        disposalDecoder.advance()
        val firstFrame = disposalDecoder.nextFrame
        assertThat(firstFrame).isNotNull()
        disposalDecoder.advance()
        val secondFrame = disposalDecoder.nextFrame
        assertThat(secondFrame).isNotNull()
        disposalDecoder.advance()
        val firstFrameLoop = disposalDecoder.nextFrame
        assertThat(firstFrameLoop).isNotNull()
        assertThat(firstFrame!!.sameAs(firstFrameLoop)).isTrue()
        provider.release(secondFrame!!)
        provider.release(firstFrameLoop!!)

        // 5. Landscape_6.jpg
        val landscapeJpeg = GifDecoderBenchmark.loadFixtureBytes("Landscape_6.jpg")
        assertThat(landscapeJpeg).isNotEmpty()
        val headerParser = DefaultImageHeaderParser()
        assertThat(headerParser.getType(ByteBuffer.wrap(landscapeJpeg)))
            .isEqualTo(ImageHeaderParser.ImageType.JPEG)
        assertThat(headerParser.getOrientation(ByteArrayInputStream(landscapeJpeg), LruArrayPool()))
            .isEqualTo(6)
    }
}
