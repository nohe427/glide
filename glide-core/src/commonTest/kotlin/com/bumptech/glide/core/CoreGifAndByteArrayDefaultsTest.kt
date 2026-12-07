package com.bumptech.glide.core

import com.bumptech.glide.core.concurrent.AtomicInt
import com.bumptech.glide.core.gifdecoder.AnimatedGifBufferedSourceDecoder
import com.bumptech.glide.core.gifdecoder.AnimatedGifByteArrayDecoder
import com.bumptech.glide.core.gifdecoder.AnimatedGifPathDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifDecodeSupport
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.GifBytesTestUtil
import com.bumptech.glide.core.load.BufferedSourceToByteArrayDecoder
import com.bumptech.glide.core.load.ByteArrayToByteArrayDecoder
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CorePathToByteArrayDecoder
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.engine.cache.CoreDiskLruCacheWrapper
import com.bumptech.glide.core.load.engine.cache.LruCoreMemoryCache
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.registerDefaultByteArrayComponents
import com.bumptech.glide.core.load.resource.bitmap.CoreDefaultImageHeaderParser
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.BufferedSink
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem

@OptIn(ExperimentalCoroutinesApi::class)
public class CoreGifAndByteArrayDefaultsTest {
    private class TestImage(
        override val width: Int,
        override val height: Int,
        override val byteSize: Int,
        override val isAnimated: Boolean,
        val tag: String,
    ) : PlatformImage

    private class TestImageResource(private val img: TestImage) : CoreResource<PlatformImage> {
        override val resourceClass: KClass<PlatformImage> = PlatformImage::class

        override fun get(): PlatformImage = img

        override val size: Int = img.byteSize

        override fun recycle() = Unit
    }

    @Test
    public fun byteArrayLoadersAndResourceDecodersHandleValidAndEmptyInputs() {
        val fakeFs = FakeFileSystem()
        val sampleFile = "/sample.bin".toPath()
        val payload = byteArrayOf(1, 2, 3, 4)
        fakeFs.write(sampleFile) { write(payload) }

        val bufferedDecoder = BufferedSourceToByteArrayDecoder()
        assertFalse(bufferedDecoder.handles(Buffer(), CoreOptions()))
        assertNull(bufferedDecoder.decode(Buffer(), 1, 1, CoreOptions()))

        val bufferedSource = Buffer().write(payload)
        assertTrue(bufferedDecoder.handles(bufferedSource, CoreOptions()))
        val decodedFromBuffer =
            assertNotNull(bufferedDecoder.decode(bufferedSource, 1, 1, CoreOptions()))
        assertContentEquals(payload, decodedFromBuffer.get())
        assertEquals(payload.size, decodedFromBuffer.size)

        val byteArrayDecoder = ByteArrayToByteArrayDecoder()
        assertFalse(byteArrayDecoder.handles(ByteArray(0), CoreOptions()))
        assertNull(byteArrayDecoder.decode(ByteArray(0), 1, 1, CoreOptions()))
        assertTrue(byteArrayDecoder.handles(payload, CoreOptions()))
        val decodedFromBytes = assertNotNull(byteArrayDecoder.decode(payload, 1, 1, CoreOptions()))
        assertContentEquals(payload, decodedFromBytes.get())

        val pathDecoder = CorePathToByteArrayDecoder(fakeFs)
        val missingFile = "/missing.bin".toPath()
        assertFalse(pathDecoder.handles(missingFile, CoreOptions()))
        assertNull(pathDecoder.decode(missingFile, 1, 1, CoreOptions()))
        assertTrue(pathDecoder.handles(sampleFile, CoreOptions()))
        val decodedFromPath = assertNotNull(pathDecoder.decode(sampleFile, 1, 1, CoreOptions()))
        assertContentEquals(payload, decodedFromPath.get())
    }

    @Test
    @Suppress("LongMethod")
    public fun byteArrayModelDefaultsToNoneDiskCacheAndSkipMemoryCacheUnlessOverridden() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = GlideDispatchers(dispatcher, dispatcher, dispatcher, dispatcher)
        val memoryCache = LruCoreMemoryCache(MEMORY_CACHE_BYTES)
        val diskCache =
            CoreDiskLruCacheWrapper(
                fileSystem = FakeFileSystem(),
                directory = "/byte-array-defaults-cache".toPath(),
                maxSize = DISK_CACHE_BYTES,
                dispatcher = dispatcher,
            )
        val decodeCounter = AtomicInt(0)
        val core =
            GlideCore.Builder()
                .dispatchers(dispatchers)
                .memoryCache(memoryCache)
                .diskCache(diskCache)
                .components {
                    registerDefaultByteArrayComponents()
                    append(
                        ByteArray::class,
                        object : CoreEncoder<ByteArray> {
                            override fun encode(
                                data: ByteArray,
                                sink: BufferedSink,
                                options: CoreOptions,
                            ): Boolean {
                                sink.write(data)
                                return true
                            }
                        },
                    )
                    append(
                        ByteArray::class,
                        PlatformImage::class,
                        object : CoreResourceDecoder<ByteArray, PlatformImage> {
                            override fun handles(source: ByteArray, options: CoreOptions): Boolean =
                                source.isNotEmpty()

                            override fun decode(
                                source: ByteArray,
                                width: Int,
                                height: Int,
                                options: CoreOptions,
                            ): CoreResource<PlatformImage> {
                                val call = decodeCounter.incrementAndGet()
                                return TestImageResource(
                                    TestImage(
                                        width = TEST_DIM,
                                        height = TEST_DIM,
                                        byteSize = TEST_BYTE_SIZE,
                                        isAnimated = false,
                                        tag = "decode-$call",
                                    )
                                )
                            }
                        },
                    )
                }
                .build()

        try {
            val bytes = byteArrayOf(9, 8, 7, 6)

            // 1. Default execute(): skips both memory and disk cache for ByteArray models.
            val first =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(ImageRequest.Builder(bytes, PlatformImage::class).build())
                )
            assertEquals(CoreDataSource.LOCAL, first.dataSource)
            first.release()

            val second =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(ImageRequest.Builder(bytes, PlatformImage::class).build())
                )
            assertEquals(CoreDataSource.LOCAL, second.dataSource)
            assertEquals(2, decodeCounter.value)
            assertEquals(0L, memoryCache.currentSize)
            assertNull(diskCache.get(CoreObjectKey(bytes)))
            second.release()

            // 2. loadFlow() also defaults ByteArray to NONE + skipMemoryCache(true).
            val flowState =
                core
                    .loadFlow(ImageRequest.Builder(bytes, PlatformImage::class).build())
                    .filterIsInstance<LoadState.Success<PlatformImage>>()
                    .first()
            assertEquals(CoreDataSource.LOCAL, flowState.dataSource)
            assertEquals(3, decodeCounter.value)
            assertEquals(0L, memoryCache.currentSize)

            // 3. Copy with unrelated property preserves unset cache defaults.
            val copyOverride = RequestConfig.DEFAULT.copy { override(TEST_DIM, TEST_DIM) }
            val third =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(
                        ImageRequest.Builder(bytes, PlatformImage::class)
                            .config(copyOverride)
                            .build()
                    )
                )
            assertEquals(CoreDataSource.LOCAL, third.dataSource)
            assertEquals(0L, memoryCache.currentSize)
            third.release()

            // 4. Explicit skipMemoryCache(false) enables memory caching while preserving NONE disk.
            val memEnabledConfig = RequestConfig.Builder().skipMemoryCache(false).build()
            val memFirst =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(
                        ImageRequest.Builder(bytes, PlatformImage::class)
                            .config(memEnabledConfig)
                            .build()
                    )
                )
            assertEquals(CoreDataSource.LOCAL, memFirst.dataSource)
            memFirst.release()
            assertTrue(memoryCache.currentSize > 0L)
            assertNull(diskCache.get(CoreObjectKey(bytes)))

            val memHit =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(
                        ImageRequest.Builder(bytes, PlatformImage::class)
                            .config(memEnabledConfig)
                            .build()
                    )
                )
            assertEquals(CoreDataSource.MEMORY_CACHE, memHit.dataSource)
            memHit.release()
            core.clearMemory()

            // 5. Explicit diskCacheStrategy(DATA) writes DATA cache while still skipping memory.
            val diskEnabledConfig =
                RequestConfig.Builder().diskCacheStrategy(CoreDiskCacheStrategy.DATA).build()
            val diskFirst =
                assertIs<GlideResult.Success<PlatformImage>>(
                    core.execute(
                        ImageRequest.Builder(bytes, PlatformImage::class)
                            .config(diskEnabledConfig)
                            .build()
                    )
                )
            assertEquals(CoreDataSource.LOCAL, diskFirst.dataSource)
            diskFirst.release()
            assertEquals(0L, memoryCache.currentSize)
        } finally {
            core.shutdown()
        }
    }

    @Test
    public fun gifDecodersComputeSampleSizeAndHonorDisableAnimation() {
        assertEquals(
            1,
            CoreGifDecodeSupport.computeGifSampleSize(
                headerWidth = 100,
                headerHeight = 100,
                targetWidth = CoreTarget.SIZE_ORIGINAL,
                targetHeight = CoreTarget.SIZE_ORIGINAL,
            ),
        )
        assertEquals(
            4,
            CoreGifDecodeSupport.computeGifSampleSize(
                headerWidth = 400,
                headerHeight = 200,
                targetWidth = 50,
                targetHeight = 50,
            ),
        )

        val gifBytes = buildTwoFrameGifBytes()
        val parsers = listOf(CoreDefaultImageHeaderParser())
        val pool = CoreLruArrayPool()
        val fakeFs = FakeFileSystem()
        val gifPath = "/anim.gif".toPath()
        fakeFs.write(gifPath) { write(gifBytes) }

        val byteDecoder =
            AnimatedGifByteArrayDecoder({ parsers }, pool) { testGifResource(it, "b") }
        val sourceDecoder =
            AnimatedGifBufferedSourceDecoder({ parsers }, pool) { testGifResource(it, "s") }
        val pathDecoder =
            AnimatedGifPathDecoder(fakeFs, { parsers }, pool) { testGifResource(it, "p") }

        val defaultOpts = CoreOptions()
        val disabledOpts = CoreOptions().set(CoreGifDecoder.DISABLE_ANIMATION_OPTION, true)

        assertTrue(byteDecoder.handles(gifBytes, defaultOpts))
        assertFalse(byteDecoder.handles(gifBytes, disabledOpts))
        assertNull(byteDecoder.decode(gifBytes, 2, 2, disabledOpts))
        assertTrue(sourceDecoder.handles(Buffer().write(gifBytes), defaultOpts))
        assertFalse(sourceDecoder.handles(Buffer().write(gifBytes), disabledOpts))
        assertTrue(pathDecoder.handles(gifPath, defaultOpts))
        assertFalse(pathDecoder.handles(gifPath, disabledOpts))

        val decoded =
            assertNotNull(
                byteDecoder.decode(
                    gifBytes,
                    CoreTarget.SIZE_ORIGINAL,
                    CoreTarget.SIZE_ORIGINAL,
                    defaultOpts,
                )
            )
        assertTrue(decoded.get().isAnimated)
        assertEquals(2, decoded.get().width)
        assertEquals(2, decoded.get().height)
    }

    private fun testGifResource(
        decoded: com.bumptech.glide.core.gifdecoder.DecodedGifFirstFrame,
        tag: String,
    ): CoreResource<PlatformImage> {
        val animated = decoded.header.frameCount > 1
        decoded.decoder.clear()
        return TestImageResource(
            TestImage(
                decoded.firstFrame.width,
                decoded.firstFrame.height,
                decoded.bytes.size,
                animated,
                tag,
            )
        )
    }

    @Test
    public fun requestConfigBuilderExplicitFlagsPreserveDefaultSemantics() {
        val defaultCopy = RequestConfig.DEFAULT.copy { override(TEST_DIM) }
        assertFalse(defaultCopy.hasExplicitDiskCacheStrategy)
        assertFalse(defaultCopy.hasExplicitMemoryCacheable)

        val explicitAuto =
            RequestConfig.Builder().diskCacheStrategy(CoreDiskCacheStrategy.AUTOMATIC).build()
        assertTrue(explicitAuto.hasExplicitDiskCacheStrategy)
        assertFalse(explicitAuto.hasExplicitMemoryCacheable)

        val explicitMemTrue = RequestConfig.Builder().skipMemoryCache(false).build()
        assertFalse(explicitMemTrue.hasExplicitDiskCacheStrategy)
        assertTrue(explicitMemTrue.hasExplicitMemoryCacheable)
        assertTrue(explicitMemTrue.isMemoryCacheable)

        // Ensure RequestConfig.copy {} maintains explicit flags cleanly.
        val derived = explicitAuto.copy { priority(CorePriority.HIGH) }
        assertTrue(derived.hasExplicitDiskCacheStrategy)
        assertFalse(derived.hasExplicitMemoryCacheable)
    }

    private fun buildTwoFrameGifBytes(): ByteArray {
        val out = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(out, 2, 2, hasGct = true, gctSizeExponent = 0)
        GifBytesTestUtil.writeRgbColorTable(out, intArrayOf(COLOR_RED, COLOR_BLUE))
        GifBytesTestUtil.writeGraphicsControlExtension(out, delayTime = FRAME_DELAY_CS)
        GifBytesTestUtil.writeImageDescriptor(out, 0, 0, 2, 2, hasLct = false, numColors = 0)
        GifBytesTestUtil.writeLzwImageData(out, minCodeSize = 2, byteArrayOf(0, 0, 0, 0))
        GifBytesTestUtil.writeGraphicsControlExtension(out, delayTime = FRAME_DELAY_CS)
        GifBytesTestUtil.writeImageDescriptor(out, 0, 0, 2, 2, hasLct = false, numColors = 0)
        GifBytesTestUtil.writeLzwImageData(out, minCodeSize = 2, byteArrayOf(1, 1, 1, 1))
        GifBytesTestUtil.writeTrailer(out)
        return out.readByteArray()
    }

    private companion object {
        private const val MEMORY_CACHE_BYTES = 1024L * 1024L
        private const val DISK_CACHE_BYTES = 2L * 1024L * 1024L
        private const val TEST_DIM = 8
        private const val TEST_BYTE_SIZE = 256
        private const val FRAME_DELAY_CS = 5
        private const val COLOR_RED = 0xFF0000
        private const val COLOR_BLUE = 0x0000FF
    }
}
