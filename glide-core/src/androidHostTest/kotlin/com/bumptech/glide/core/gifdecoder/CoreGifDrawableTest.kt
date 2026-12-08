package com.bumptech.glide.core.gifdecoder

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.getBitmapByteSize
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.loadGifFixture
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.withAndroidDefaults
import java.lang.management.ManagementFactory
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows

@RunWith(RobolectricTestRunner::class)
class CoreGifDrawableTest {
    @Test
    fun finiteLoopGifReplaysAllLoopsOnSubsequentStartCalls() {
        val noLoopBytes = buildSolidMultiFrameGif(frameColors = intArrayOf(0xFF0000, 0x0000FF))
        verifyFiniteReplay(gifBytes = noLoopBytes, expectedIterations = 1)

        val twoIterBytes =
            buildSolidMultiFrameGif(
                frameColors = intArrayOf(0xFF0000, 0x00FF00, 0x0000FF),
                netscapeLoopCount = 1,
            )
        verifyFiniteReplay(gifBytes = twoIterBytes, expectedIterations = 2)
    }

    private fun verifyFiniteReplay(gifBytes: ByteArray, expectedIterations: Int) {
        val pool = CoreLruArrayPool()
        val decoded =
            assertNotNull(
                CoreGifDecodeSupport.decodeFirstFrame(
                    rawBytes = gifBytes,
                    targetWidth = CoreTarget.SIZE_ORIGINAL,
                    targetHeight = CoreTarget.SIZE_ORIGINAL,
                    arrayPool = pool,
                    copyBytes = false,
                )
            )
        val firstBitmap = AndroidGifBitmapBridge.toBitmap(decoded.firstFrame)
        val drawable = CoreGifDrawable(decoded, firstBitmap)
        val looperShadow = Shadows.shadowOf(Looper.getMainLooper())
        val renderedColors = mutableListOf<Int>()
        val probe = Bitmap.createBitmap(DIM, DIM, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, DIM, DIM)

        fun playOnce(): List<Int> {
            renderedColors.clear()
            drawable.start()
            assertTrue(drawable.isRunning)
            var guard = 0
            while (drawable.isRunning && guard < MAX_REPLAY_TICKS) {
                drawable.draw(Canvas(probe))
                renderedColors.add(probe.getPixel(0, 0))
                looperShadow.idleFor(STEP_ADVANCE_MS, TimeUnit.MILLISECONDS)
                guard++
            }
            assertFalse(drawable.isRunning, "Expected finite loop GIF to stop")
            return renderedColors.toList()
        }

        try {
            val firstPlay = playOnce()
            val expectedMinFrames = drawable.frameCount * expectedIterations
            assertTrue(
                firstPlay.size >= expectedMinFrames,
                "Expected >=$expectedMinFrames ticks on first play, got $firstPlay",
            )

            // Replay #1 after loop exhaustion must replay all loops instead of stopping at 0.
            val replay1 = playOnce()
            assertTrue(
                replay1.size >= expectedMinFrames,
                "Expected >=$expectedMinFrames ticks on replay #1, got $replay1",
            )
            assertEquals(Color.RED, replay1.first())
            val distinctPlayed = replay1.toSet()
            assertTrue(distinctPlayed.contains(Color.RED))
            assertTrue(distinctPlayed.contains(Color.BLUE))

            // Replay #2 verifies repeated restarts stay reliable.
            val replay2 = playOnce()
            assertTrue(
                replay2.size >= expectedMinFrames,
                "Expected >=$expectedMinFrames ticks on replay #2, got $replay2",
            )
        } finally {
            probe.recycle()
            drawable.recycle()
        }
    }

    @Test
    fun stopOnLastFrameFollowedByStartReplaysFiniteLoopsCleanly() {
        val gifBytes =
            buildSolidMultiFrameGif(
                frameColors = intArrayOf(0xFF0000, 0x0000FF),
                netscapeLoopCount = 1,
            )
        val decoded =
            assertNotNull(
                CoreGifDecodeSupport.decodeFirstFrame(
                    rawBytes = gifBytes,
                    targetWidth = CoreTarget.SIZE_ORIGINAL,
                    targetHeight = CoreTarget.SIZE_ORIGINAL,
                    arrayPool = CoreLruArrayPool(),
                    copyBytes = false,
                )
            )
        val drawable = CoreGifDrawable(decoded, AndroidGifBitmapBridge.toBitmap(decoded.firstFrame))
        val looperShadow = Shadows.shadowOf(Looper.getMainLooper())
        try {
            drawable.start()
            looperShadow.idleFor(FRAME_DELAY_MS + STEP_MARGIN_MS, TimeUnit.MILLISECONDS)
            assertEquals(1, drawable.currentFrameIndex)
            drawable.stop()

            // Restarting after pausing on the last frame must reset and play all 2 iterations.
            drawable.start()
            var ticks = 0
            while (drawable.isRunning && ticks < MAX_REPLAY_TICKS) {
                looperShadow.idleFor(FRAME_DELAY_MS, TimeUnit.MILLISECONDS)
                ticks++
            }
            assertFalse(drawable.isRunning)
            assertTrue(ticks >= TWO_ITERATIONS_FRAME_COUNT)
        } finally {
            drawable.recycle()
        }
    }

    @Test
    fun concurrentRecycleAndDrawOrTickStressDoesNotCrashOrDeadlock() {
        val gifBytes = loadGifFixture("transparent_disposal_background.gif")
        val looperShadow = Shadows.shadowOf(Looper.getMainLooper())
        val failure = AtomicReference<Throwable?>(null)
        repeat(STRESS_ITERATIONS) { iter ->
            runSingleConcurrentStressIteration(gifBytes, looperShadow, iter, failure)
            assertNull(failure.get(), "Unexpected race failure: ${failure.get()}")
        }
    }

    private fun runSingleConcurrentStressIteration(
        gifBytes: ByteArray,
        looperShadow: org.robolectric.shadows.ShadowLooper,
        iter: Int,
        failure: AtomicReference<Throwable?>,
    ) {
        val drawable = createTestDrawable(gifBytes)
        val canvasBitmap =
            Bitmap.createBitmap(
                drawable.intrinsicWidth,
                drawable.intrinsicHeight,
                Bitmap.Config.ARGB_8888,
            )
        val canvas = Canvas(canvasBitmap)
        drawable.setBounds(0, 0, canvasBitmap.width, canvasBitmap.height)
        drawable.callback = createReentrantTestCallback(drawable)

        val startGate = CountDownLatch(1)
        val stopWorker = AtomicBoolean(false)
        val recyclerThread = Thread {
            startGate.await()
            if (iter % 2 == 0) Thread.yield()
            runRecordingFailure(failure) { drawable.recycle() }
        }
        val cloneThread = Thread {
            startGate.await()
            runRecordingFailure(failure) {
                while (!stopWorker.get()) {
                    (drawable.constantState.newDrawable() as CoreGifDrawable).recycle()
                }
            }
        }
        recyclerThread.start()
        cloneThread.start()
        drawable.start()
        startGate.countDown()
        try {
            runRecordingFailure(failure) {
                repeat(UI_STRESS_STEPS) {
                    drawable.draw(canvas)
                    looperShadow.idleFor(SHORT_STEP_MS, TimeUnit.MILLISECONDS)
                }
            }
        } finally {
            stopWorker.set(true)
            recyclerThread.join(THREAD_JOIN_TIMEOUT_MS)
            cloneThread.join(THREAD_JOIN_TIMEOUT_MS)
            assertFalse(recyclerThread.isAlive, "recycle() deadlocked on iteration $iter")
            assertFalse(cloneThread.isAlive, "newDrawable() deadlocked on iteration $iter")
            drawable.draw(canvas)
            assertFalse(drawable.isRunning)
            assertTrue(drawable.firstFrame.isRecycled)
            canvasBitmap.recycle()
        }
    }

    @Test
    fun partialDecodeFrameContinuesAnimationToSubsequentFrames() {
        val gifBytes = buildThreeFrameGifWithPartialMiddleFrame()
        val decoded =
            assertNotNull(
                CoreGifDecodeSupport.decodeFirstFrame(
                    rawBytes = gifBytes,
                    targetWidth = CoreTarget.SIZE_ORIGINAL,
                    targetHeight = CoreTarget.SIZE_ORIGINAL,
                    arrayPool = CoreLruArrayPool(),
                    copyBytes = false,
                )
            )
        val drawable = CoreGifDrawable(decoded, AndroidGifBitmapBridge.toBitmap(decoded.firstFrame))
        val looperShadow = Shadows.shadowOf(Looper.getMainLooper())
        val canvasBitmap = Bitmap.createBitmap(DIM, DIM, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, DIM, DIM)

        try {
            drawable.start()
            assertTrue(drawable.isRunning)
            assertEquals(0, drawable.currentFrameIndex)

            // Advance onto partial frame 1: must stay running instead of halting.
            looperShadow.idleFor(FRAME_DELAY_MS + STEP_MARGIN_MS, TimeUnit.MILLISECONDS)
            assertEquals(1, drawable.currentFrameIndex)
            assertTrue(drawable.isRunning, "Animation halted on STATUS_PARTIAL_DECODE frame")
            drawable.draw(Canvas(canvasBitmap))
            assertEquals(Color.GREEN, canvasBitmap.getPixel(0, 0))

            // Advance onto valid frame 2: must render frame 2 pixels cleanly.
            looperShadow.idleFor(FRAME_DELAY_MS + STEP_MARGIN_MS, TimeUnit.MILLISECONDS)
            assertEquals(2, drawable.currentFrameIndex)
            drawable.draw(Canvas(canvasBitmap))
            assertEquals(Color.BLUE, canvasBitmap.getPixel(0, 0))
        } finally {
            canvasBitmap.recycle()
            drawable.recycle()
        }
    }

    @Test
    fun singleFrameGifClearsDecoderScratchBuffersAndAccountsExactBitmapMemory() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val singleFrameGif = loadGifFixture("white_black_row.gif")
        val boundedPool = CoreLruArrayPool(POOL_CAPACITY_BYTES)
        val memoryCache = LruCoreMemoryCache(CACHE_CAPACITY_BYTES)
        val core =
            GlideCore.Builder()
                .withAndroidDefaults(
                    context = context,
                    diskCacheDirectoryName = "android_single_gif_${System.nanoTime()}",
                    registerMemoryPressureBridge = false,
                )
                .arrayPool(boundedPool)
                .memoryCache(memoryCache)
                .build()

        try {
            val imageSuccess =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(ImageRequest.Builder(singleFrameGif, PlatformImage::class).build())
                )
            val bitmapImage = assertIs<AndroidPlatformImage.BitmapImage>(imageSuccess.value)
            assertFalse(bitmapImage.isAnimated)
            assertNull(CoreGifDecoder.fromPlatformImage(bitmapImage))
            assertEquals(getBitmapByteSize(bitmapImage.bitmap), bitmapImage.byteSize)
            // Decoder scratch arrays (mainPixels + mainScratch) must already be returned to pool.
            assertTrue(
                boundedPool.currentSize > 0,
                "Expected single-frame GIF decoder scratch arrays returned to CoreLruArrayPool",
            )
            imageSuccess.release()

            val drawableSuccess =
                assertIs<GlideResult.Success<Drawable>>(
                    core.execute(ImageRequest.Builder(singleFrameGif, Drawable::class).build())
                )
            val bitmapDrawable = assertIs<BitmapDrawable>(drawableSuccess.value)
            assertFalse(bitmapDrawable is Animatable)
            drawableSuccess.release()

            // Direct CoreGifDrawable construction on a 1-frame GIF must also clear its decoder.
            val directDecoded =
                assertNotNull(
                    CoreGifDecodeSupport.decodeFirstFrame(
                        rawBytes = singleFrameGif,
                        targetWidth = CoreTarget.SIZE_ORIGINAL,
                        targetHeight = CoreTarget.SIZE_ORIGINAL,
                        arrayPool = boundedPool,
                        copyBytes = false,
                    )
                )
            val directDrawable =
                CoreGifDrawable(
                    directDecoded,
                    AndroidGifBitmapBridge.toBitmap(directDecoded.firstFrame),
                )
            assertEquals(0, directDecoded.decoder.getByteSize())
            assertFalse(directDrawable.isAnimated)
            directDrawable.recycle()
        } finally {
            core.clearDiskCache()
            core.shutdown()
        }
    }

    @Test
    fun newDrawableWhenFirstFrameRecycledDecodesFrameZeroOnceAndPlaysNextFrame() {
        val gifBytes =
            buildSolidMultiFrameGif(frameColors = intArrayOf(RGB_RED, RGB_BLUE), dim = LARGE_DIM)
        val original = createTestDrawable(gifBytes)
        original.recycle()
        assertTrue(original.firstFrame.isRecycled)

        val looperShadow = Shadows.shadowOf(Looper.getMainLooper())
        val cloned = assertIs<CoreGifDrawable>(original.constantState.newDrawable())
        val canvasBitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        try {
            assertEquals(0, cloned.currentFrameIndex)
            assertFalse(cloned.firstFrame.isRecycled)
            cloned.setBounds(0, 0, 1, 1)
            cloned.draw(Canvas(canvasBitmap))
            assertEquals(Color.RED, canvasBitmap.getPixel(0, 0))

            cloned.start()
            looperShadow.idleFor(FRAME_DELAY_MS + STEP_MARGIN_MS, TimeUnit.MILLISECONDS)
            assertEquals(1, cloned.currentFrameIndex)
            cloned.draw(Canvas(canvasBitmap))
            assertEquals(Color.BLUE, canvasBitmap.getPixel(0, 0))
        } finally {
            canvasBitmap.recycle()
            cloned.recycle()
        }

        verifySingleFrameZeroAllocation(gifBytes, original)
    }

    private fun verifySingleFrameZeroAllocation(gifBytes: ByteArray, recycled: CoreGifDrawable) {
        val threadBean = ManagementFactory.getThreadMXBean()
        if (
            threadBean !is com.sun.management.ThreadMXBean ||
                !threadBean.isThreadAllocatedMemorySupported
        ) {
            return
        }
        fun runBaseline(): Int {
            val d = assertNotNull(CoreGifDecodeSupport.decodeFirstFrame(gifBytes, 1))
            val bmp = AndroidGifBitmapBridge.toBitmap(d.firstFrame)
            d.decoder.clear()
            val w = bmp.width
            bmp.recycle()
            return w
        }
        fun runNewDrawable(): Int {
            val d = recycled.constantState.newDrawable() as CoreGifDrawable
            val w = d.intrinsicWidth
            d.recycle()
            return w
        }
        // Warm up before measuring thread-allocated bytes.
        assertEquals(LARGE_DIM, runBaseline())
        assertEquals(LARGE_DIM, runNewDrawable())

        val beforeBase = threadBean.currentThreadAllocatedBytes
        assertEquals(LARGE_DIM, runBaseline())
        val baseBytes = threadBean.currentThreadAllocatedBytes - beforeBase

        val beforeNew = threadBean.currentThreadAllocatedBytes
        assertEquals(LARGE_DIM, runNewDrawable())
        val newDrawableBytes = threadBean.currentThreadAllocatedBytes - beforeNew

        val framePixelBytes = LARGE_DIM.toLong() * LARGE_DIM.toLong() * Int.SIZE_BYTES
        assertTrue(
            newDrawableBytes < baseBytes + framePixelBytes / 2,
            "Expected single frame-0 decode " +
                "(newDrawable=$newDrawableBytes B vs baseline=$baseBytes B)",
        )
    }

    private companion object {
        private const val DIM = 2
        private const val LARGE_DIM = 512
        private const val LZW_MIN_CODE_SIZE = 2
        private const val LZW_CLEAR_CODE = 4
        private const val LZW_INIT_CODE_BITS = 3
        private const val BITS_PER_BYTE = 8
        private const val BYTE_MASK = 0xFF
        private const val FRAME_DELAY_CS = 5
        private const val FRAME_DELAY_MS = 50L
        private const val STEP_ADVANCE_MS = 25L
        private const val STEP_MARGIN_MS = 20L
        private const val SHORT_STEP_MS = 10L
        private const val MAX_REPLAY_TICKS = 40
        private const val TWO_ITERATIONS_FRAME_COUNT = 4
        private const val STRESS_ITERATIONS = 30
        private const val UI_STRESS_STEPS = 8
        private const val THREAD_JOIN_TIMEOUT_MS = 5_000L
        private const val POOL_CAPACITY_BYTES = 1024 * 1024
        private const val CACHE_CAPACITY_BYTES = 1024L * 1024L
        private const val GIF_EXT_INTRODUCER = 0x21
        private const val GIF_APP_EXT_LABEL = 0xFF
        private const val NETSCAPE_APP_ID_BYTES = 11
        private const val NETSCAPE_SUB_BLOCK_SIZE = 3
        private const val RGB_RED = 0xFF0000
        private const val RGB_GREEN = 0x00FF00
        private const val RGB_BLUE = 0x0000FF
        private const val RGB_WHITE = 0xFFFFFF

        private fun createTestDrawable(gifBytes: ByteArray): CoreGifDrawable {
            val decoded =
                assertNotNull(
                    CoreGifDecodeSupport.decodeFirstFrame(
                        rawBytes = gifBytes,
                        targetWidth = CoreTarget.SIZE_ORIGINAL,
                        targetHeight = CoreTarget.SIZE_ORIGINAL,
                        arrayPool = CoreLruArrayPool(),
                        copyBytes = false,
                    )
                )
            return CoreGifDrawable(decoded, AndroidGifBitmapBridge.toBitmap(decoded.firstFrame))
        }

        private fun createReentrantTestCallback(drawable: CoreGifDrawable): Drawable.Callback =
            object : Drawable.Callback {
                override fun invalidateDrawable(who: Drawable) {
                    drawable.isRunning
                    drawable.currentFrameIndex
                }

                override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) = Unit

                override fun unscheduleDrawable(who: Drawable, what: Runnable) {
                    drawable.isRunning
                }
            }

        @Suppress("TooGenericExceptionCaught")
        private inline fun runRecordingFailure(
            failure: AtomicReference<Throwable?>,
            block: () -> Unit,
        ) {
            try {
                block()
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            }
        }

        private fun buildSolidMultiFrameGif(
            frameColors: IntArray,
            netscapeLoopCount: Int? = null,
            dim: Int = DIM,
        ): ByteArray {
            val out = Buffer()
            GifBytesTestUtil.writeHeaderAndLsd(out, dim, dim, hasGct = true, gctSizeExponent = 1)
            GifBytesTestUtil.writeRgbColorTable(
                out,
                intArrayOf(RGB_RED, RGB_GREEN, RGB_BLUE, RGB_WHITE),
            )
            if (netscapeLoopCount != null) {
                writeNetscapeLoopExtension(out, netscapeLoopCount)
            }
            val colorIndices =
                frameColors.map { rgb ->
                    when (rgb) {
                        RGB_RED -> 0.toByte()
                        RGB_GREEN -> 1.toByte()
                        RGB_BLUE -> 2.toByte()
                        else -> 3.toByte()
                    }
                }
            for (idx in colorIndices) {
                GifBytesTestUtil.writeGraphicsControlExtension(out, delayTime = FRAME_DELAY_CS)
                GifBytesTestUtil.writeImageDescriptor(
                    out,
                    0,
                    0,
                    dim,
                    dim,
                    hasLct = false,
                    numColors = 0,
                )
                GifBytesTestUtil.writeLzwImageData(
                    out,
                    minCodeSize = LZW_MIN_CODE_SIZE,
                    pixelIndices = ByteArray(dim * dim) { idx },
                )
            }
            GifBytesTestUtil.writeTrailer(out)
            return out.readByteArray()
        }

        private fun buildThreeFrameGifWithPartialMiddleFrame(): ByteArray {
            val out = Buffer()
            GifBytesTestUtil.writeHeaderAndLsd(out, DIM, DIM, hasGct = true, gctSizeExponent = 1)
            GifBytesTestUtil.writeRgbColorTable(
                out,
                intArrayOf(RGB_RED, RGB_GREEN, RGB_BLUE, RGB_WHITE),
            )
            writeNetscapeLoopExtension(out, loopCount = 0)

            // Frame 0: complete RED frame.
            GifBytesTestUtil.writeGraphicsControlExtension(out, delayTime = FRAME_DELAY_CS)
            GifBytesTestUtil.writeImageDescriptor(
                out,
                0,
                0,
                DIM,
                DIM,
                hasLct = false,
                numColors = 0,
            )
            GifBytesTestUtil.writeLzwImageData(
                out,
                minCodeSize = LZW_MIN_CODE_SIZE,
                pixelIndices = ByteArray(DIM * DIM) { 0 },
            )

            // Frame 1: truncated 2x2 GREEN LZW payload (2 pixels only, missing EOI ->
            // PARTIAL_DECODE).
            GifBytesTestUtil.writeGraphicsControlExtension(out, delayTime = FRAME_DELAY_CS)
            GifBytesTestUtil.writeImageDescriptor(
                out,
                0,
                0,
                DIM,
                DIM,
                hasLct = false,
                numColors = 0,
            )
            val truncatedCodes = pack3BitCodes(LZW_CLEAR_CODE, 1, 1)
            out.writeByte(LZW_MIN_CODE_SIZE)
            out.writeByte(truncatedCodes.size)
            out.write(truncatedCodes)
            out.writeByte(0x00)

            // Frame 2: complete BLUE frame.
            GifBytesTestUtil.writeGraphicsControlExtension(out, delayTime = FRAME_DELAY_CS)
            GifBytesTestUtil.writeImageDescriptor(
                out,
                0,
                0,
                DIM,
                DIM,
                hasLct = false,
                numColors = 0,
            )
            GifBytesTestUtil.writeLzwImageData(
                out,
                minCodeSize = LZW_MIN_CODE_SIZE,
                pixelIndices = ByteArray(DIM * DIM) { 2 },
            )

            GifBytesTestUtil.writeTrailer(out)
            return out.readByteArray()
        }

        private fun writeNetscapeLoopExtension(out: Buffer, loopCount: Int) {
            out.writeByte(GIF_EXT_INTRODUCER)
            out.writeByte(GIF_APP_EXT_LABEL)
            out.writeByte(NETSCAPE_APP_ID_BYTES)
            out.writeUtf8("NETSCAPE2.0")
            out.writeByte(NETSCAPE_SUB_BLOCK_SIZE)
            out.writeByte(1)
            out.writeShortLe(loopCount)
            out.writeByte(0)
        }

        private fun pack3BitCodes(vararg codes: Int): ByteArray {
            val out = mutableListOf<Byte>()
            var bitBuffer = 0
            var bitCount = 0
            for (code in codes) {
                bitBuffer = bitBuffer or (code shl bitCount)
                bitCount += LZW_INIT_CODE_BITS
                while (bitCount >= BITS_PER_BYTE) {
                    out.add((bitBuffer and BYTE_MASK).toByte())
                    bitBuffer = bitBuffer ushr BITS_PER_BYTE
                    bitCount -= BITS_PER_BYTE
                }
            }
            if (bitCount > 0) {
                out.add((bitBuffer and BYTE_MASK).toByte())
            }
            return out.toByteArray()
        }
    }
}
