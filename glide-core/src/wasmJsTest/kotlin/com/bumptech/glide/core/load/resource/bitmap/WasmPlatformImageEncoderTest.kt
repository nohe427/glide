@file:OptIn(ExperimentalWasmJsInterop::class)
@file:Suppress("MagicNumber")

package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.WasmPlatformImage
import com.bumptech.glide.core.WasmPlatformImageResource
import com.bumptech.glide.core.awaitJsPromise
import com.bumptech.glide.core.gifdecoder.GifBytesTestUtil
import com.bumptech.glide.core.jsCreateImageBitmap
import com.bumptech.glide.core.jsCreateImageData
import com.bumptech.glide.core.jsNewUint8ClampedArray
import com.bumptech.glide.core.jsUint8ClampedArraySet
import com.bumptech.glide.core.load.CoreEncodeStrategy
import com.bumptech.glide.core.load.CoreImageType
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.withWasmDefaults
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.Sink
import okio.Timeout
import okio.buffer

private fun isRealBrowserDom(): Boolean =
    js(
        "typeof document !== 'undefined' && document !== null && " +
            "typeof document.createElement === 'function'"
    )

private fun saveEncoderGlobals(): JsAny =
    js(
        """({
            hasDocumentProp: Object.prototype.hasOwnProperty.call(globalThis, 'document'),
            document: globalThis.document,
            ImageData: globalThis.ImageData,
            OffscreenCanvas: globalThis.OffscreenCanvas,
        })"""
    )

private fun restoreEncoderGlobals(saved: JsAny): Unit =
    js(
        """{
            if (saved.hasDocumentProp) {
                globalThis.document = saved.document;
            } else {
                delete globalThis.document;
            }
            globalThis.ImageData = saved.ImageData;
            globalThis.OffscreenCanvas = saved.OffscreenCanvas;
        }"""
    )

private fun createMockJsImageBitmap(width: Int, height: Int): JsAny =
    js("({ width: width, height: height, close: () => {} })")

private fun installMockCanvasDom(pngDataUrl: String, jpegDataUrl: String): JsAny =
    js(
        """{
            const state = {
                calls: 0,
                drawImageCalls: 0,
                putImageDataCalls: 0,
                lastMimeType: '',
                lastQuality: -1,
                lastWidth: 0,
                lastHeight: 0,
                lastResetWidth: -1,
                lastResetHeight: -1,
            };
            globalThis.ImageData = class MockImageData {
                constructor(data, width, height) {
                    this.data = data;
                    this.width = width;
                    this.height = height;
                }
            };
            globalThis.document = {
                createElement: (tag) => {
                    if (tag !== 'canvas') return null;
                    const canvas = {
                        _w: 0,
                        _h: 0,
                        get width() { return this._w; },
                        set width(v) {
                            this._w = v;
                            if (v > 0) state.lastWidth = v;
                            state.lastResetWidth = v;
                        },
                        get height() { return this._h; },
                        set height(v) {
                            this._h = v;
                            if (v > 0) state.lastHeight = v;
                            state.lastResetHeight = v;
                        },
                        getContext: (kind) => {
                            if (kind !== '2d') return null;
                            return {
                                drawImage: () => { state.drawImageCalls += 1; },
                                putImageData: () => { state.putImageDataCalls += 1; },
                            };
                        },
                        toDataURL: (mimeType, quality) => {
                            state.calls += 1;
                            state.lastMimeType = String(mimeType);
                            state.lastQuality = typeof quality === 'number' ? quality : -1;
                            return mimeType === 'image/jpeg' ? jpegDataUrl : pngDataUrl;
                        },
                    };
                    return canvas;
                },
            };
            return state;
        }"""
    )

private fun installMockOffscreenCanvas(r: Int, g: Int, b: Int, a: Int): JsAny =
    js(
        """{
            const state = { calls: 0, drawImageCalls: 0 };
            delete globalThis.document;
            globalThis.OffscreenCanvas = class MockOffscreenCanvas {
                constructor(width, height) {
                    this.width = width;
                    this.height = height;
                }
                getContext(kind) {
                    if (kind !== '2d') return null;
                    const w = this.width;
                    const h = this.height;
                    return {
                        drawImage: () => { state.drawImageCalls += 1; },
                        getImageData: () => {
                            state.calls += 1;
                            const data = new Uint8ClampedArray(w * h * 4);
                            for (let i = 0; i < data.length; i += 4) {
                                data[i] = r;
                                data[i + 1] = g;
                                data[i + 2] = b;
                                data[i + 3] = a;
                            }
                            return { data: data, width: w, height: h };
                        },
                    };
                }
            };
            return state;
        }"""
    )

private fun mockStateInt(state: JsAny, field: String): Int = js("state[field] | 0")

private fun mockStateString(state: JsAny, field: String): String = js("String(state[field])")

private fun mockStateDouble(state: JsAny, field: String): Double = js("Number(state[field])")

public class WasmPlatformImageEncoderTest {
    private val encoder = WasmPlatformImageEncoder()
    private val headerParser = CoreDefaultImageHeaderParser()

    @Test
    public fun encodeStrategyIsTransformed() {
        assertEquals(CoreEncodeStrategy.TRANSFORMED, encoder.getEncodeStrategy(CoreOptions()))
    }

    @Test
    public fun encodesPixelBackedImagesAsValidPngWithCorrectAlphaMetadata() {
        val alphaImage =
            WasmPlatformImage.fromPixels(
                width = 4,
                height = 3,
                pixels = IntArray(4 * 3) { 0x80FF2211.toInt() },
                hasAlpha = true,
            )
        val alphaTracker = TrackingBufferSink()
        val alphaSink = alphaTracker.buffer()
        assertTrue(encoder.encode(WasmPlatformImageResource(alphaImage), alphaSink, CoreOptions()))
        alphaSink.flush()
        assertFalse(alphaTracker.closed)
        val alphaBytes = alphaTracker.buffer.readByteArray()
        assertEquals(CoreImageType.PNG_A, headerParser.getType(alphaBytes))
        // Verify PNG IEND trailer is present.
        assertEquals(0x82.toByte(), alphaBytes[alphaBytes.size - 1])
        assertEquals('D'.code.toByte(), alphaBytes[alphaBytes.size - 5])

        val opaqueImage =
            WasmPlatformImage.fromPixels(
                width = 4,
                height = 3,
                pixels = IntArray(4 * 3) { 0xFF0044EE.toInt() },
                hasAlpha = false,
            )
        val opaqueBuffer = Buffer()
        assertTrue(
            encoder.encode(WasmPlatformImageResource(opaqueImage), opaqueBuffer, CoreOptions())
        )
        val opaqueBytes = opaqueBuffer.readByteArray()
        val opaqueType = headerParser.getType(opaqueBytes)
        if (isRealBrowserDom()) {
            assertEquals(CoreImageType.JPEG, opaqueType)
        } else {
            // Without browser canvas in headless Node, auto format falls back to lossless RGB PNG.
            assertEquals(CoreImageType.PNG, opaqueType)
        }
    }

    @Test
    public fun encodesViaDomCanvasAndHonorsFormatAndQualityOptions() = runTest {
        if (isRealBrowserDom()) {
            verifyRealBrowserCanvasEncoding()
            return@runTest
        }

        val saved = saveEncoderGlobals()
        try {
            val state =
                installMockCanvasDom(
                    pngDataUrl = ONE_BY_ONE_PNG_DATA_URL,
                    jpegDataUrl = ONE_BY_ONE_JPEG_DATA_URL,
                )
            val alphaBitmap =
                WasmPlatformImage.fromImageBitmap(createMockJsImageBitmap(16, 12), hasAlpha = true)
            val pngBuf = Buffer()
            assertTrue(
                encoder.encode(WasmPlatformImageResource(alphaBitmap), pngBuf, CoreOptions())
            )
            assertEquals(1, mockStateInt(state, "calls"))
            assertEquals(1, mockStateInt(state, "drawImageCalls"))
            assertEquals("image/png", mockStateString(state, "lastMimeType"))
            assertEquals(0, mockStateInt(state, "lastResetWidth"))
            assertEquals(CoreImageType.PNG, headerParser.getType(pngBuf.readByteArray()))

            val opaqueBitmap =
                WasmPlatformImage.fromImageBitmap(createMockJsImageBitmap(16, 12), hasAlpha = false)
            val jpegOpts =
                CoreOptions().set(WasmPlatformImageEncoder.COMPRESSION_QUALITY, LOW_QUALITY)
            val jpegBuf = Buffer()
            assertTrue(encoder.encode(WasmPlatformImageResource(opaqueBitmap), jpegBuf, jpegOpts))
            assertEquals("image/jpeg", mockStateString(state, "lastMimeType"))
            assertEquals(0.25, mockStateDouble(state, "lastQuality"), 0.001)
            assertEquals(CoreImageType.JPEG, headerParser.getType(jpegBuf.readByteArray()))

            val pixelOpaque =
                WasmPlatformImage.fromPixels(
                    width = 2,
                    height = 2,
                    pixels = IntArray(4) { 0xFF112233.toInt() },
                    hasAlpha = false,
                )
            val pixelJpegBuf = Buffer()
            assertTrue(
                encoder.encode(WasmPlatformImageResource(pixelOpaque), pixelJpegBuf, CoreOptions())
            )
            assertEquals(1, mockStateInt(state, "putImageDataCalls"))
            assertEquals(CoreImageType.JPEG, headerParser.getType(pixelJpegBuf.readByteArray()))
            alphaBitmap.recycle()
            opaqueBitmap.recycle()
        } finally {
            restoreEncoderGlobals(saved)
        }
    }

    @Test
    public fun encodesViaOffscreenCanvasAndHandlesMissingNodeDom() = runTest {
        if (isRealBrowserDom()) {
            return@runTest
        }
        val saved = saveEncoderGlobals()
        try {
            val nodeBitmapImg =
                WasmPlatformImage.fromImageBitmap(createMockJsImageBitmap(8, 8), hasAlpha = true)
            val nodeTracker = TrackingBufferSink()
            val nodeSink = nodeTracker.buffer()
            assertFalse(
                encoder.encode(WasmPlatformImageResource(nodeBitmapImg), nodeSink, CoreOptions())
            )
            nodeSink.flush()
            assertFalse(nodeTracker.closed)
            assertEquals(0L, nodeTracker.buffer.size)
            nodeBitmapImg.recycle()

            val offscreenState = installMockOffscreenCanvas(r = 0xAA, g = 0x22, b = 0x44, a = 0x80)
            val workerBitmap =
                WasmPlatformImage.fromImageBitmap(createMockJsImageBitmap(6, 5), hasAlpha = true)
            val workerBuf = Buffer()
            assertTrue(
                encoder.encode(WasmPlatformImageResource(workerBitmap), workerBuf, CoreOptions())
            )
            assertEquals(1, mockStateInt(offscreenState, "calls"))
            assertEquals(1, mockStateInt(offscreenState, "drawImageCalls"))
            assertEquals(CoreImageType.PNG_A, headerParser.getType(workerBuf.readByteArray()))
            workerBitmap.recycle()
        } finally {
            restoreEncoderGlobals(saved)
        }
    }

    @Test
    public fun skipsAnimatedAndRecycledWasmImages() = runTest {
        val animatedGifBytes = buildTwoFrameGifBytes()
        val core = GlideCore.Builder().withWasmDefaults().build()
        try {
            val animResult =
                core.execute(
                    ImageRequest.Builder(animatedGifBytes, WasmPlatformImage::class).build()
                ) as GlideResult.Success<WasmPlatformImage>
            val animatedImage = animResult.value
            assertTrue(animatedImage.isAnimated)
            val animTracker = TrackingBufferSink()
            val animSink = animTracker.buffer()
            assertFalse(
                encoder.encode(WasmPlatformImageResource(animatedImage), animSink, CoreOptions())
            )
            animSink.flush()
            assertFalse(animTracker.closed)
            assertEquals(0L, animTracker.buffer.size)
            animResult.release()
        } finally {
            core.shutdown()
        }

        val recycled =
            WasmPlatformImage.fromPixels(
                width = 2,
                height = 2,
                pixels = IntArray(4) { 0xFFFF0000.toInt() },
                hasAlpha = true,
            )
        recycled.recycle()
        val recycledTracker = TrackingBufferSink()
        val recycledSink = recycledTracker.buffer()
        assertFalse(
            encoder.encode(WasmPlatformImageResource(recycled), recycledSink, CoreOptions())
        )
        recycledSink.flush()
        assertFalse(recycledTracker.closed)
        assertEquals(0L, recycledTracker.buffer.size)

        val liveImg =
            WasmPlatformImage.fromPixels(
                width = 2,
                height = 2,
                pixels = IntArray(4) { 0xFF112233.toInt() },
                hasAlpha = false,
            )
        val badFormatOpts =
            CoreOptions().set(WasmPlatformImageEncoder.COMPRESSION_FORMAT, "nonexistent")
        val badTracker = TrackingBufferSink()
        val badSink = badTracker.buffer()
        assertFalse(encoder.encode(WasmPlatformImageResource(liveImg), badSink, badFormatOpts))
        badSink.flush()
        assertFalse(badTracker.closed)
        assertEquals(0L, badTracker.buffer.size)
        liveImg.recycle()
    }

    private class TrackingBufferSink : Sink {
        val buffer = Buffer()
        var closed = false

        override fun write(source: Buffer, byteCount: Long) {
            buffer.write(source, byteCount)
        }

        override fun flush() {
            buffer.flush()
        }

        override fun timeout(): Timeout = buffer.timeout()

        override fun close() {
            closed = true
            buffer.close()
        }
    }

    private suspend fun verifyRealBrowserCanvasEncoding() {
        val rgba = jsNewUint8ClampedArray(4 * 4 * 4)
        for (i in 0 until 4 * 4) {
            val base = i * 4
            jsUint8ClampedArraySet(rgba, base, 0xFF)
            jsUint8ClampedArraySet(rgba, base + 1, 0x10)
            jsUint8ClampedArraySet(rgba, base + 2, 0x20)
            jsUint8ClampedArraySet(rgba, base + 3, 0x80)
        }
        val imageData = jsCreateImageData(rgba, 4, 4)
        val bitmap = assertNotNull(awaitJsPromise(jsCreateImageBitmap(imageData)))
        val alphaImage = WasmPlatformImage.fromImageBitmap(bitmap, hasAlpha = true)
        val pngBuffer = Buffer()
        assertTrue(encoder.encode(WasmPlatformImageResource(alphaImage), pngBuffer, CoreOptions()))
        val pngBytes = pngBuffer.readByteArray()
        assertEquals(CoreImageType.PNG_A, headerParser.getType(pngBytes))
        val roundTripped =
            assertNotNull(
                WasmImageDecoder.decodeBytes(
                    bytes = pngBytes,
                    width = CoreTarget.SIZE_ORIGINAL,
                    height = CoreTarget.SIZE_ORIGINAL,
                )
            )
        assertEquals(4, roundTripped.get().width)
        assertEquals(4, roundTripped.get().height)
        roundTripped.recycle()

        val jpegOpts =
            CoreOptions()
                .set(WasmPlatformImageEncoder.COMPRESSION_FORMAT, "jpeg")
                .set(WasmPlatformImageEncoder.COMPRESSION_QUALITY, LOW_QUALITY)
        val jpegBuffer = Buffer()
        assertTrue(encoder.encode(WasmPlatformImageResource(alphaImage), jpegBuffer, jpegOpts))
        assertEquals(CoreImageType.JPEG, headerParser.getType(jpegBuffer.readByteArray()))
        alphaImage.recycle()
    }

    private fun buildTwoFrameGifBytes(): ByteArray {
        val out = Buffer()
        GifBytesTestUtil.writeHeaderAndLsd(out, 2, 2, hasGct = true, gctSizeExponent = 0)
        GifBytesTestUtil.writeRgbColorTable(out, intArrayOf(0xFF0000, 0x0000FF))
        GifBytesTestUtil.writeGraphicsControlExtension(out, delayTime = 5)
        GifBytesTestUtil.writeImageDescriptor(out, 0, 0, 2, 2, hasLct = false, numColors = 0)
        GifBytesTestUtil.writeLzwImageData(out, minCodeSize = 2, byteArrayOf(0, 0, 0, 0))
        GifBytesTestUtil.writeGraphicsControlExtension(out, delayTime = 5)
        GifBytesTestUtil.writeImageDescriptor(out, 0, 0, 2, 2, hasLct = false, numColors = 0)
        GifBytesTestUtil.writeLzwImageData(out, minCodeSize = 2, byteArrayOf(1, 1, 1, 1))
        GifBytesTestUtil.writeTrailer(out)
        return out.readByteArray()
    }

    private companion object {
        private const val LOW_QUALITY = 25
        private const val ONE_BY_ONE_PNG_DATA_URL =
            "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC"
        private const val ONE_BY_ONE_JPEG_DATA_URL =
            "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQEASABIAAD/2wBDAP//////////////////////////////////////////////////////////////////////////////////////wgALCAABAAEBAREA/8QAFBABAAAAAAAAAAAAAAAAAAAAAP/aAAgBAQABPxA="
    }
}
