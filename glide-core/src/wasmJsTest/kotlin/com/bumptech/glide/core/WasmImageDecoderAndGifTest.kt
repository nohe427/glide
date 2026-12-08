@file:OptIn(ExperimentalWasmJsInterop::class)
@file:Suppress("MagicNumber", "TooManyFunctions")

package com.bumptech.glide.core

import com.bumptech.glide.core.gifdecoder.AnimatedGifBufferedSourceDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifHeaderParser
import com.bumptech.glide.core.gifdecoder.GifAnimationPayload
import com.bumptech.glide.core.gifdecoder.GifBytesTestUtil
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import com.bumptech.glide.core.gifdecoder.WasmGifImageAdapter
import com.bumptech.glide.core.gifdecoder.toWasmPlatformImage
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.data.CoreDataRewinderRegistry
import com.bumptech.glide.core.load.engine.CoreDecodePath
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import com.bumptech.glide.core.load.resource.bitmap.CoreDefaultImageHeaderParser
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import com.bumptech.glide.core.load.resource.bitmap.WasmByteArrayImageDecoder
import com.bumptech.glide.core.load.resource.bitmap.WasmImageDecoder
import com.bumptech.glide.core.load.resource.transcode.CoreUnitTranscoder
import com.bumptech.glide.core.request.target.CoreTarget
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import okio.Buffer
import okio.BufferedSource

private fun saveImageBitmapGlobals(): JsAny =
    js("({ createImageBitmap: globalThis.createImageBitmap, ImageData: globalThis.ImageData })")

private fun restoreImageBitmapGlobals(saved: JsAny): Unit =
    js(
        """{
            globalThis.createImageBitmap = saved.createImageBitmap;
            globalThis.ImageData = saved.ImageData;
        }"""
    )

private fun clearCreateImageBitmapGlobal(): Unit =
    js("{ globalThis.createImageBitmap = undefined; }")

private fun installImageBitmapMock(defaultWidth: Int, defaultHeight: Int): JsAny =
    js(
        """{
            const state = {
                calls: 0,
                lastResizeWidth: -1,
                lastResizeHeight: -1,
                closeCount: 0,
                lastImageDataWidth: -1,
                lastImageDataHeight: -1,
                lastImageDataFirstPixel: [-1, -1, -1, -1],
            };
            globalThis.ImageData = class MockImageData {
                constructor(data, width, height) {
                    this.data = data;
                    this.width = width;
                    this.height = height;
                }
            };
            globalThis.createImageBitmap = (source, options) => {
                state.calls += 1;
                const hasResize = options != null && typeof options.resizeWidth === 'number';
                state.lastResizeWidth = hasResize ? (options.resizeWidth | 0) : -1;
                state.lastResizeHeight = hasResize ? (options.resizeHeight | 0) : -1;
                if (source && source.data && typeof source.width === 'number') {
                    state.lastImageDataWidth = source.width | 0;
                    state.lastImageDataHeight = source.height | 0;
                    state.lastImageDataFirstPixel = [
                        source.data[0] | 0,
                        source.data[1] | 0,
                        source.data[2] | 0,
                        source.data[3] | 0,
                    ];
                }
                const outW = hasResize ? state.lastResizeWidth
                    : (source && typeof source.width === 'number' ? (source.width | 0) : defaultWidth);
                const outH = hasResize ? state.lastResizeHeight
                    : (source && typeof source.height === 'number' ? (source.height | 0) : defaultHeight);
                return Promise.resolve({
                    width: outW,
                    height: outH,
                    close: () => {
                        state.closeCount += 1;
                    },
                });
            };
            return state;
        }"""
    )

private fun imageMockResizeWidth(state: JsAny): Int = js("state.lastResizeWidth | 0")

private fun imageMockResizeHeight(state: JsAny): Int = js("state.lastResizeHeight | 0")

private fun imageMockCallCount(state: JsAny): Int = js("state.calls | 0")

private fun imageMockCloseCount(state: JsAny): Int = js("state.closeCount | 0")

private fun imageMockFirstPixelChannel(state: JsAny, channel: Int): Int =
    js("state.lastImageDataFirstPixel[channel] | 0")

private fun installDeferredImageBitmapMock(): JsAny =
    js(
        """{
            const state = { closeCount: 0, resolveFn: null, started: false };
            globalThis.createImageBitmap = () => new Promise((resolve) => {
                state.started = true;
                state.resolveFn = () => resolve({
                    width: 64,
                    height: 64,
                    close: () => {
                        state.closeCount += 1;
                    },
                });
            });
            return state;
        }"""
    )

private fun deferredImageMockResolve(state: JsAny): Unit =
    js("{ if (state.resolveFn) { state.resolveFn(); } }")

private fun deferredImageMockStarted(state: JsAny): Boolean = js("Boolean(state.started)")

private fun flushJsMicrotasks(): JsAny = js("Promise.resolve(null)")

private fun buildSyntheticPngHeader(width: Int, height: Int): ByteArray {
    val out = Buffer()
    out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
    out.writeInt(13) // IHDR chunk length
    out.writeUtf8("IHDR")
    out.writeInt(width)
    out.writeInt(height)
    out.writeByte(8) // bit depth
    out.writeByte(6) // RGBA color type
    out.writeByte(0)
    out.writeByte(0)
    out.writeByte(0)
    out.writeInt(0) // CRC placeholder
    return out.readByteArray()
}

private fun buildSyntheticJpegHeader(width: Int, height: Int): ByteArray {
    val out = Buffer()
    out.writeByte(0xFF)
    out.writeByte(0xD8) // SOI
    out.writeByte(0xFF)
    out.writeByte(0xC0) // SOF0
    out.writeShort(11) // segment length
    out.writeByte(8) // precision
    out.writeShort(height)
    out.writeShort(width)
    out.writeByte(1) // 1 component
    out.writeByte(1)
    out.writeByte(0x11)
    out.writeByte(0)
    out.writeByte(0xFF)
    out.writeByte(0xD9) // EOI
    return out.readByteArray()
}

private fun buildIsoBox(type: String, payload: ByteArray): ByteArray {
    val out = Buffer()
    out.writeInt(8 + payload.size)
    out.writeUtf8(type)
    out.write(payload)
    return out.readByteArray()
}

private fun buildIsoFullBox(type: String, version: Int, flags: Int, payload: ByteArray): ByteArray {
    val out = Buffer()
    out.writeInt(12 + payload.size)
    out.writeUtf8(type)
    out.writeByte(version)
    out.writeByte((flags ushr 16) and 0xFF)
    out.writeByte((flags ushr 8) and 0xFF)
    out.writeByte(flags and 0xFF)
    out.write(payload)
    return out.readByteArray()
}

private fun buildFtypBox(majorBrand: String, minorBrands: List<String>): ByteArray {
    val payload = Buffer()
    payload.writeUtf8(majorBrand)
    payload.writeInt(0)
    for (brand in minorBrands) {
        payload.writeUtf8(brand)
    }
    return buildIsoBox("ftyp", payload.readByteArray())
}

private fun buildIspeBox(width: Int, height: Int): ByteArray {
    val payload = Buffer()
    payload.writeInt(width)
    payload.writeInt(height)
    return buildIsoFullBox("ispe", version = 0, flags = 0, payload = payload.readByteArray())
}

private fun buildSimpleAvif(width: Int, height: Int): ByteArray {
    val ispe = buildIspeBox(width, height)
    val ipco = buildIsoBox("ipco", ispe)
    val iprp = buildIsoBox("iprp", ipco)
    val meta = buildIsoFullBox("meta", version = 0, flags = 0, payload = iprp)
    val out = Buffer()
    out.write(buildFtypBox("avif", listOf("mif1", "miaf")))
    out.write(meta)
    return out.readByteArray()
}

private fun buildMultiItemHeifWithRotation(
    thumbW: Int,
    thumbH: Int,
    primaryW: Int,
    primaryH: Int,
    irotAngle: Int,
): ByteArray {
    val mdat = buildIsoBox("mdat", byteArrayOf(1, 2, 3, 4))
    val pitm =
        buildIsoFullBox(
            "pitm",
            version = 0,
            flags = 0,
            payload = Buffer().apply { writeShort(2) }.readByteArray(),
        )
    val iprp = buildMultiItemIprp(thumbW, thumbH, primaryW, primaryH, irotAngle)
    val meta =
        buildIsoFullBox(
            "meta",
            version = 0,
            flags = 0,
            payload =
                Buffer()
                    .apply {
                        write(pitm)
                        write(iprp)
                    }
                    .readByteArray(),
        )
    return Buffer()
        .apply {
            write(buildFtypBox("mif1", listOf("heic", "miaf")))
            write(mdat)
            write(meta)
        }
        .readByteArray()
}

private fun buildMultiItemIprp(
    thumbW: Int,
    thumbH: Int,
    primaryW: Int,
    primaryH: Int,
    irotAngle: Int,
): ByteArray {
    val ipcoPayload =
        Buffer()
            .apply {
                write(buildIspeBox(thumbW, thumbH))
                write(buildIspeBox(primaryW, primaryH))
                write(buildIsoBox("irot", byteArrayOf((irotAngle and 0x03).toByte())))
            }
            .readByteArray()
    val ipmaPayload =
        Buffer()
            .apply {
                writeInt(2) // entry_count
                writeShort(1) // item 1 (thumbnail)
                writeByte(1)
                writeByte(1) // prop 1 (ispeThumb)
                writeShort(2) // item 2 (primary)
                writeByte(2)
                writeByte(2) // prop 2 (ispePrimary)
                writeByte(3) // prop 3 (irot)
            }
            .readByteArray()
    return buildIsoBox(
        "iprp",
        Buffer()
            .apply {
                write(buildIsoBox("ipco", ipcoPayload))
                write(buildIsoFullBox("ipma", version = 0, flags = 0, payload = ipmaPayload))
            }
            .readByteArray(),
    )
}

private fun buildSyntheticTiffHeader(width: Int, height: Int): ByteArray {
    val out = Buffer()
    // Little-endian TIFF "II*\0" + IFD0 at offset 8
    out.writeUtf8("II")
    out.writeShortLe(42)
    out.writeIntLe(8)
    out.writeShortLe(2) // 2 entries
    // Entry 1: ImageWidth (0x0100), LONG (4), count 1, width
    out.writeShortLe(0x0100)
    out.writeShortLe(4)
    out.writeIntLe(1)
    out.writeIntLe(width)
    // Entry 2: ImageLength (0x0101), LONG (4), count 1, height
    out.writeShortLe(0x0101)
    out.writeShortLe(4)
    out.writeIntLe(1)
    out.writeIntLe(height)
    out.writeIntLe(0) // next IFD = 0
    return out.readByteArray()
}

public class WasmImageDecoderAndGifTest {
    @Test
    public fun pngAndJpegDownsamplingPassesResizeOptionsAndClosesIdempotently() = runTest {
        val saved = saveImageBitmapGlobals()
        try {
            val state = installImageBitmapMock(defaultWidth = 400, defaultHeight = 200)
            val pngBytes = buildSyntheticPngHeader(width = 400, height = 200)
            val decoder = WasmImageDecoder()
            val options =
                CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.FIT_CENTER)

            val resource =
                decoder.decodeSuspending(
                    source = Buffer().write(pngBytes),
                    width = 100,
                    height = 100,
                    options = options,
                )
            assertNotNull(resource)
            assertEquals(100, imageMockResizeWidth(state))
            assertEquals(50, imageMockResizeHeight(state))

            val image = resource.get()
            assertEquals(100, image.width)
            assertEquals(50, image.height)
            assertEquals(100 * 50 * 4, image.byteSize)
            assertEquals(100 * 50 * 4, resource.size)
            assertTrue(image.isImageBitmapBacked)
            assertFalse(image.isRecycled)
            assertNotNull(image.imageBitmap)
            assertNull(image.pixels)

            // Recycle resource and image multiple times — imageBitmap.close() must fire once.
            resource.recycle()
            resource.recycle()
            image.recycle()
            assertTrue(image.isRecycled)
            assertEquals(1, imageMockCloseCount(state))
            assertEquals(100 * 50 * 4, image.byteSize)
            assertFailsWith<IllegalStateException> { image.imageBitmap }

            // JPEG SOF0 header parsing with SIZE_ORIGINAL omits resize options.
            val jpegBytes = buildSyntheticJpegHeader(width = 320, height = 160)
            val byteDecoder = WasmByteArrayImageDecoder()
            val jpegResource =
                byteDecoder.decodeSuspending(
                    source = jpegBytes,
                    width = CoreTarget.SIZE_ORIGINAL,
                    height = CoreTarget.SIZE_ORIGINAL,
                    options = CoreOptions(),
                )
            assertNotNull(jpegResource)
            assertEquals(-1, imageMockResizeWidth(state))
            assertEquals(-1, imageMockResizeHeight(state))
            jpegResource.recycle()
            assertEquals(2, imageMockCloseCount(state))
        } finally {
            restoreImageBitmapGlobals(saved)
        }
    }

    @Test
    public fun decodeThrowsClearUnsupportedOperationExceptionWhenCreateImageBitmapMissing() =
        runTest {
            val saved = saveImageBitmapGlobals()
            try {
                clearCreateImageBitmapGlobal()
                val pngBytes = buildSyntheticPngHeader(width = 16, height = 16)
                val decoder = WasmImageDecoder()
                val ex =
                    assertFailsWith<UnsupportedOperationException> {
                        decoder.decodeSuspending(
                            source = Buffer().write(pngBytes),
                            width = 16,
                            height = 16,
                            options = CoreOptions(),
                        )
                    }
                assertTrue(ex.message.orEmpty().contains("createImageBitmap"))
            } finally {
                restoreImageBitmapGlobals(saved)
            }
        }

    @Test
    public fun gifAdapterDecodesRealFixtureIntoPixelBackedWasmPlatformImage() {
        val gifBytes = loadGifFixture("transparent_disposal_background.gif")
        val header = CoreGifHeaderParser().setData(gifBytes).parseHeader()
        assertEquals(CoreGifDecoder.STATUS_OK, header.status)
        assertTrue(header.frameCount > 0)

        val firstFrameImage = WasmGifImageAdapter.decodeFirstFrame(gifBytes)
        assertNotNull(firstFrameImage)
        assertEquals(header.width, firstFrameImage.width)
        assertEquals(header.height, firstFrameImage.height)
        assertEquals(header.width * header.height * 4, firstFrameImage.byteSize)
        assertFalse(firstFrameImage.isImageBitmapBacked)
        assertNotNull(firstFrameImage.pixels)
        assertEquals(header.width * header.height, firstFrameImage.pixels!!.size)
        firstFrameImage.recycle()
        assertTrue(firstFrameImage.isRecycled)
        assertFailsWith<IllegalStateException> { firstFrameImage.pixels }
    }

    @Test
    public fun gifAdapterUploadsRgbaImageDataToImageBitmap() = runTest {
        val syntheticOut = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(
            out = syntheticOut,
            width = 2,
            height = 2,
            hasGct = true,
            gctSizeExponent = 0,
        )
        GifBytesTestUtil.writeRgbColorTable(syntheticOut, intArrayOf(0xAA2244, 0x00FF00))
        GifBytesTestUtil.writeImageDescriptor(
            out = syntheticOut,
            imageLeft = 0,
            imageTop = 0,
            imageWidth = 2,
            imageHeight = 2,
            hasLct = false,
            numColors = 0,
        )
        GifBytesTestUtil.writeLzwImageData(syntheticOut, minCodeSize = 2, byteArrayOf(0, 1, 1, 0))
        GifBytesTestUtil.writeTrailer(syntheticOut)
        val syntheticBytes = syntheticOut.readByteArray()

        val syntheticHeader = CoreGifHeaderParser().setData(syntheticBytes).parseHeader()
        val gifDecoder = CoreGifDecoder(syntheticHeader, syntheticBytes)
        gifDecoder.advance()
        val frame = assertNotNull(gifDecoder.getNextFrame())
        val pixelImage = frame.toWasmPlatformImage()
        assertEquals(2, pixelImage.width)
        assertEquals(2, pixelImage.height)
        assertEquals(2 * 2 * 4, pixelImage.byteSize)

        val saved = saveImageBitmapGlobals()
        try {
            val state = installImageBitmapMock(defaultWidth = 2, defaultHeight = 2)
            val gpuImage = WasmGifImageAdapter.toImageBitmapPlatformImage(frame)
            assertTrue(gpuImage.isImageBitmapBacked)
            assertEquals(2, gpuImage.width)
            assertEquals(2, gpuImage.height)
            assertEquals(0xAA, imageMockFirstPixelChannel(state, 0))
            assertEquals(0x22, imageMockFirstPixelChannel(state, 1))
            assertEquals(0x44, imageMockFirstPixelChannel(state, 2))
            assertEquals(0xFF, imageMockFirstPixelChannel(state, 3))
            gpuImage.recycle()
            assertEquals(1, imageMockCloseCount(state))
        } finally {
            restoreImageBitmapGlobals(saved)
        }
        gifDecoder.clear()
    }

    @Test
    public fun cancelledInFlightCreateImageBitmapClosesDiscardedBitmapOnce() = runTest {
        val saved = saveImageBitmapGlobals()
        try {
            val state = installDeferredImageBitmapMock()
            val pngBytes = buildSyntheticPngHeader(width = 64, height = 64)
            val decoder = WasmImageDecoder()

            val job = async {
                decoder.decodeSuspending(
                    source = Buffer().write(pngBytes),
                    width = 64,
                    height = 64,
                    options = CoreOptions(),
                )
            }
            yield()
            assertTrue(deferredImageMockStarted(state))

            // Cancel coroutine BEFORE the JS createImageBitmap Promise resolves.
            job.cancel()
            assertFailsWith<CancellationException> { job.await() }
            assertEquals(0, imageMockCloseCount(state))

            // Now resolve the in-flight Promise and drain JS microtasks.
            deferredImageMockResolve(state)
            awaitJsPromise(flushJsMicrotasks())
            assertEquals(1, imageMockCloseCount(state))
        } finally {
            restoreImageBitmapGlobals(saved)
        }
    }

    @Test
    public fun gifAdapterRejectsPixelCountOverflowingIntByteBuffer() = runTest {
        val oversizedFrame =
            GifFrameBuffer(width = 32768, height = 32768, pixels = IntArray(0), hasAlpha = true)
        val ex =
            assertFailsWith<IllegalArgumentException> {
                WasmGifImageAdapter.toImageBitmapPlatformImage(oversizedFrame)
            }
        assertTrue(ex.message.orEmpty().contains("overflow"))
    }

    @Test
    public fun halfUpRoundingPreventsFloat32OvershootAndMatchesAndroidJvmParity() = runTest {
        for (strategy in
            listOf(CoreDownsampleStrategy.FIT_CENTER, CoreDownsampleStrategy.CENTER_INSIDE)) {
            val opts = CoreOptions().set(CoreDownsampleStrategy.OPTION, strategy)
            assertEquals(
                WasmImageDecoder.Companion.ImageDimensions(100, 100),
                WasmImageDecoder.calculateResizeTarget(149, 149, 100, 100, options = opts),
            )
            assertEquals(
                WasmImageDecoder.Companion.ImageDimensions(100, 67),
                WasmImageDecoder.calculateResizeTarget(149, 100, 100, 100, options = opts),
            )
            assertEquals(
                WasmImageDecoder.Companion.ImageDimensions(200, 100),
                WasmImageDecoder.calculateResizeTarget(298, 149, 200, 100, options = opts),
            )
        }

        // 320x240 -> 100x100 CENTER_OUTSIDE: 100f / 240f * 320f = 133.33334f -> 133 (not 134).
        val centerOutsideOpts =
            CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.CENTER_OUTSIDE)
        assertEquals(
            WasmImageDecoder.Companion.ImageDimensions(133, 100),
            WasmImageDecoder.calculateResizeTarget(320, 240, 100, 100, options = centerOutsideOpts),
        )

        val saved = saveImageBitmapGlobals()
        try {
            val state = installImageBitmapMock(defaultWidth = 149, defaultHeight = 149)
            val png149 = buildSyntheticPngHeader(width = 149, height = 149)
            val fitCenterOpts =
                CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.FIT_CENTER)
            val resource =
                assertNotNull(
                    WasmImageDecoder()
                        .decodeSuspending(Buffer().write(png149), 100, 100, fitCenterOpts)
                )
            assertEquals(100, imageMockResizeWidth(state))
            assertEquals(100, imageMockResizeHeight(state))
            resource.recycle()
        } finally {
            restoreImageBitmapGlobals(saved)
        }
    }

    @Test
    public fun isobmffAvifAndHeifParseIspeAndResizeInSingleStep() = runTest {
        val avifBytes = buildSimpleAvif(width = 800, height = 600)
        assertEquals(
            WasmImageDecoder.Companion.ImageDimensions(800, 600),
            WasmImageDecoder.parseHeaderDimensions(avifBytes),
        )

        // Multi-item HEIF: thumbnail 64x48 + primary 1200x800 + irot(90deg) -> oriented 800x1200.
        val heifBytes =
            buildMultiItemHeifWithRotation(
                thumbW = 64,
                thumbH = 48,
                primaryW = 1200,
                primaryH = 800,
                irotAngle = 1,
            )
        assertEquals(
            WasmImageDecoder.Companion.ImageDimensions(800, 1200),
            WasmImageDecoder.parseHeaderDimensions(heifBytes),
        )

        val saved = saveImageBitmapGlobals()
        try {
            val state = installImageBitmapMock(defaultWidth = 800, defaultHeight = 600)
            val decoder = WasmByteArrayImageDecoder()
            val fitCenterOpts =
                CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.FIT_CENTER)

            val avifRes =
                assertNotNull(decoder.decodeSuspending(avifBytes, 200, 200, fitCenterOpts))
            assertEquals(1, imageMockCallCount(state))
            assertEquals(200, imageMockResizeWidth(state))
            assertEquals(150, imageMockResizeHeight(state))
            avifRes.recycle()

            val heifRes =
                assertNotNull(decoder.decodeSuspending(heifBytes, 400, 400, fitCenterOpts))
            assertEquals(2, imageMockCallCount(state))
            assertEquals(267, imageMockResizeWidth(state))
            assertEquals(400, imageMockResizeHeight(state))
            heifRes.recycle()
        } finally {
            restoreImageBitmapGlobals(saved)
        }
    }

    @Test
    public fun tiffAndUnparsedFallbackResizeCloseFullBitmapAndRespectTargetBounds() = runTest {
        val tiffBytes = buildSyntheticTiffHeader(width = 640, height = 480)
        assertEquals(
            WasmImageDecoder.Companion.ImageDimensions(640, 480),
            WasmImageDecoder.parseHeaderDimensions(tiffBytes),
        )

        val saved = saveImageBitmapGlobals()
        try {
            val state = installImageBitmapMock(defaultWidth = 800, defaultHeight = 400)
            val decoder = WasmByteArrayImageDecoder()
            val fitCenterOpts =
                CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.FIT_CENTER)

            // TIFF parses header -> 1 createImageBitmap call.
            val tiffRes =
                assertNotNull(decoder.decodeSuspending(tiffBytes, 160, 160, fitCenterOpts))
            assertEquals(1, imageMockCallCount(state))
            assertEquals(160, imageMockResizeWidth(state))
            assertEquals(120, imageMockResizeHeight(state))
            tiffRes.recycle()
            assertEquals(1, imageMockCloseCount(state))

            // Unrecognized RAW/custom bytes -> two-step fallback resizes & closes fullBitmap.
            val rawOpaqueBytes = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06)
            assertNull(WasmImageDecoder.parseHeaderDimensions(rawOpaqueBytes))
            val fallbackRes =
                assertNotNull(decoder.decodeSuspending(rawOpaqueBytes, 200, 200, fitCenterOpts))
            assertEquals(3, imageMockCallCount(state))
            assertEquals(200, imageMockResizeWidth(state))
            assertEquals(100, imageMockResizeHeight(state))
            assertEquals(200, fallbackRes.get().width)
            assertEquals(100, fallbackRes.get().height)
            // Intermediate fullBitmap was already closed before returning resized ImageBitmap.
            assertEquals(2, imageMockCloseCount(state))
            fallbackRes.recycle()
            assertEquals(3, imageMockCloseCount(state))
        } finally {
            restoreImageBitmapGlobals(saved)
        }
    }

    private fun buildWasmGifDecodePath():
        CoreDecodePath<BufferedSource, WasmPlatformImage, WasmPlatformImage> {
        val parsers = listOf(CoreDefaultImageHeaderParser())
        val pool = CoreLruArrayPool()
        val gifDecoder =
            AnimatedGifBufferedSourceDecoder({ parsers }, pool) { decoded ->
                decoded.decoder.clear()
                val payload =
                    if (decoded.header.frameCount > 1) {
                        GifAnimationPayload(decoded.bytes, decoded.sampleSize)
                    } else {
                        null
                    }
                WasmPlatformImageResource(
                    WasmPlatformImage.fromPixelsWithAnimation(
                        width = decoded.firstFrame.width,
                        height = decoded.firstFrame.height,
                        pixels = decoded.firstFrame.pixels,
                        hasAlpha = decoded.firstFrame.hasAlpha,
                        animatedGif = payload,
                    )
                )
            }
        return CoreDecodePath(
            dataClass = BufferedSource::class,
            resourceClass = WasmPlatformImage::class,
            transcodeClass = WasmPlatformImage::class,
            decoders = listOf(gifDecoder, WasmImageDecoder({ parsers }, pool)),
            transcoder = CoreUnitTranscoder.get(),
        )
    }

    private fun passthroughDecodeCallback(): CoreDecodePath.DecodeCallback<WasmPlatformImage> =
        object : CoreDecodePath.DecodeCallback<WasmPlatformImage> {
            override fun onResourceDecoded(
                resource: CoreResource<WasmPlatformImage>
            ): CoreResource<WasmPlatformImage> = resource
        }

    @Test
    public fun animatedGifBufferedSourceFallbackLeavesStreamUnconsumedOnWasm() = runTest {
        val saved = saveImageBitmapGlobals()
        try {
            val state = installImageBitmapMock(defaultWidth = 120, defaultHeight = 80)
            val decodePath = buildWasmGifDecodePath()
            val zeroFrameOut = Buffer()
            GifBytesTestUtil.writeHeaderAndLsd(zeroFrameOut, 120, 80, hasGct = true, 0)
            GifBytesTestUtil.writeRgbColorTable(zeroFrameOut, intArrayOf(0xFF0000, 0x0000FF))
            GifBytesTestUtil.writeTrailer(zeroFrameOut)
            val options =
                CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.FIT_CENTER)
            val fallbackRes =
                assertNotNull(
                    decodePath.decodeSuspending(
                        rewinder = CoreDataRewinderRegistry().build<BufferedSource>(zeroFrameOut),
                        width = 60,
                        height = 60,
                        options = options,
                        callback = passthroughDecodeCallback(),
                    )
                )
            assertEquals(1, imageMockCallCount(state))
            assertEquals(60, imageMockResizeWidth(state))
            assertEquals(40, imageMockResizeHeight(state))
            fallbackRes.recycle()
        } finally {
            restoreImageBitmapGlobals(saved)
        }
    }

    @Test
    public fun animatedGifBufferedSourceDecodesPartialFrameZeroOnWasm() = runTest {
        val saved = saveImageBitmapGlobals()
        try {
            val state = installImageBitmapMock(defaultWidth = 2, defaultHeight = 2)
            val decodePath = buildWasmGifDecodePath()
            val partialOut = Buffer()
            GifBytesTestUtil.writeHeaderAndLsd(partialOut, 2, 2, hasGct = true, 1)
            GifBytesTestUtil.writeRgbColorTable(
                partialOut,
                intArrayOf(0x000000, 0xFF0000, 0x0000FF, 0x00FF00),
            )
            GifBytesTestUtil.writeGraphicsControlExtension(
                partialOut,
                delayTime = 5,
                hasTransparency = true,
                transparentIndex = 0,
            )
            GifBytesTestUtil.writeImageDescriptor(partialOut, 0, 0, 2, 2, false, 0)
            partialOut.writeByte(2)
            partialOut.writeByte(2)
            partialOut.writeByte(0xCC)
            partialOut.writeByte(0x0B)
            partialOut.writeByte(0x00)
            GifBytesTestUtil.writeTrailer(partialOut)

            val partialRes =
                assertNotNull(
                    decodePath.decodeSuspending(
                        rewinder = CoreDataRewinderRegistry().build<BufferedSource>(partialOut),
                        width = CoreTarget.SIZE_ORIGINAL,
                        height = CoreTarget.SIZE_ORIGINAL,
                        options = CoreOptions(),
                        callback = passthroughDecodeCallback(),
                    )
                )
            assertEquals(0, imageMockCallCount(state))
            assertEquals(0xFFFF0000.toInt(), partialRes.get().pixels!![0])
            partialRes.recycle()
        } finally {
            restoreImageBitmapGlobals(saved)
        }
    }
}
