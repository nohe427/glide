@file:OptIn(ExperimentalWasmJsInterop::class)
@file:Suppress("MagicNumber", "TooManyFunctions")

package com.bumptech.glide.core

import com.bumptech.glide.core.gifdecoder.CoreGifDecoder
import com.bumptech.glide.core.gifdecoder.CoreGifHeaderParser
import com.bumptech.glide.core.gifdecoder.GifBytesTestUtil
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import com.bumptech.glide.core.gifdecoder.WasmGifImageAdapter
import com.bumptech.glide.core.gifdecoder.toWasmPlatformImage
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import com.bumptech.glide.core.load.resource.bitmap.WasmByteArrayImageDecoder
import com.bumptech.glide.core.load.resource.bitmap.WasmImageDecoder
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
}
