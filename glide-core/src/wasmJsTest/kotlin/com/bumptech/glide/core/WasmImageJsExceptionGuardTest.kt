@file:OptIn(ExperimentalWasmJsInterop::class)
@file:Suppress("MagicNumber", "TooManyFunctions")

package com.bumptech.glide.core

import com.bumptech.glide.core.load.CoreImageType
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataRewinderRegistry
import com.bumptech.glide.core.load.engine.CoreDecodePath
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.resource.bitmap.CoreDefaultImageHeaderParser
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import com.bumptech.glide.core.load.resource.bitmap.WasmByteArrayImageDecoder
import com.bumptech.glide.core.load.resource.bitmap.WasmImageDecoder
import com.bumptech.glide.core.load.resource.bitmap.WasmPlatformImageEncoder
import com.bumptech.glide.core.load.resource.transcode.CoreUnitTranscoder
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import okio.Buffer

private fun isRealBrowserDom(): Boolean =
    js(
        "typeof document !== 'undefined' && document !== null && " +
            "typeof document.createElement === 'function'"
    )

private fun saveGuardGlobals(): JsAny =
    js(
        """({
            document: Object.getOwnPropertyDescriptor(globalThis, 'document') || null,
            ImageData: Object.getOwnPropertyDescriptor(globalThis, 'ImageData') || null,
            Uint8ClampedArray:
                Object.getOwnPropertyDescriptor(globalThis, 'Uint8ClampedArray') || null,
            Uint8Array: Object.getOwnPropertyDescriptor(globalThis, 'Uint8Array') || null,
            Blob: Object.getOwnPropertyDescriptor(globalThis, 'Blob') || null,
            createImageBitmap:
                Object.getOwnPropertyDescriptor(globalThis, 'createImageBitmap') || null,
            OffscreenCanvas:
                Object.getOwnPropertyDescriptor(globalThis, 'OffscreenCanvas') || null,
        })"""
    )

private fun restoreGuardGlobals(saved: JsAny): Unit =
    js(
        """{
            const keys = [
                'document',
                'ImageData',
                'Uint8ClampedArray',
                'Uint8Array',
                'Blob',
                'createImageBitmap',
                'OffscreenCanvas',
            ];
            for (const key of keys) {
                const current = Object.getOwnPropertyDescriptor(globalThis, key);
                if (current && !current.configurable) {
                    continue;
                }
                const desc = saved[key];
                if (desc) {
                    Object.defineProperty(globalThis, key, desc);
                } else {
                    delete globalThis[key];
                }
            }
        }"""
    )

private fun installMinimalDomCanvasIfMissing(): Unit =
    js(
        """{
            if (typeof document === 'undefined' || !document ||
                typeof document.createElement !== 'function') {
                globalThis.document = {
                    createElement: (tag) => {
                        if (tag !== 'canvas') return null;
                        return {
                            width: 0,
                            height: 0,
                            getContext: () => ({
                                drawImage: () => {},
                                putImageData: () => {},
                            }),
                            toDataURL: () => 'data:image/png;base64,',
                        };
                    },
                };
            }
            if (typeof globalThis.ImageData !== 'function') {
                globalThis.ImageData = class MockImageData {
                    constructor(data, width, height) {
                        this.data = data;
                        this.width = width;
                        this.height = height;
                    }
                };
            }
        }"""
    )

private fun installThrowingUint8ClampedArray(): Unit =
    js(
        """{
            Object.defineProperty(globalThis, 'Uint8ClampedArray', {
                value: function ThrowingUint8ClampedArray() {
                    throw new RangeError('Simulated Uint8ClampedArray OOM');
                },
                writable: true,
                configurable: true,
                enumerable: false,
            });
        }"""
    )

private fun installThrowingImageDataConstructor(): Unit =
    js(
        """{
            Object.defineProperty(globalThis, 'ImageData', {
                value: function ThrowingImageData() {
                    throw new Error('Simulated ImageData constructor failure');
                },
                writable: true,
                configurable: true,
                enumerable: false,
            });
        }"""
    )

private fun installThrowingImageDataGetter(): Unit =
    js(
        """{
            Object.defineProperty(globalThis, 'ImageData', {
                get() {
                    throw new Error('Simulated ImageData getter blocked');
                },
                configurable: true,
                enumerable: false,
            });
        }"""
    )

private fun installThrowingOffscreenRgbaReadMock(): Unit =
    js(
        """{
            const currentDoc = Object.getOwnPropertyDescriptor(globalThis, 'document');
            if (!currentDoc || currentDoc.configurable) {
                delete globalThis.document;
            }
            globalThis.OffscreenCanvas = class MockThrowingOffscreenCanvas {
                constructor(width, height) {
                    this.width = width;
                    this.height = height;
                }
                getContext(kind) {
                    if (kind !== '2d') return null;
                    const w = this.width;
                    const h = this.height;
                    return {
                        drawImage: () => {},
                        getImageData: () => ({
                            width: w,
                            height: h,
                            data: new Proxy({}, {
                                get() {
                                    throw new TypeError('Simulated detached RGBA read');
                                },
                            }),
                        }),
                    };
                }
            };
        }"""
    )

private fun createMockBitmap(width: Int, height: Int): JsAny =
    js("({ width: width, height: height, close: () => {} })")

private fun installPassThroughCreateImageBitmap(): Unit =
    js(
        """{
            globalThis.createImageBitmap = () => Promise.resolve({
                width: 4,
                height: 4,
                close: () => {},
            });
        }"""
    )

private fun installThrowingUint8Array(): Unit =
    js(
        """{
            Object.defineProperty(globalThis, 'Uint8Array', {
                value: function ThrowingUint8Array() {
                    throw new RangeError('Simulated Uint8Array failure');
                },
                writable: true,
                configurable: true,
                enumerable: false,
            });
        }"""
    )

private fun installThrowingBlobConstructor(): Unit =
    js(
        """{
            Object.defineProperty(globalThis, 'Blob', {
                value: function ThrowingBlob() {
                    throw new TypeError('Simulated Blob failure');
                },
                writable: true,
                configurable: true,
                enumerable: false,
            });
        }"""
    )

private fun installThrowingBlobGetter(): Unit =
    js(
        """{
            Object.defineProperty(globalThis, 'Blob', {
                get() {
                    throw new Error('Simulated Blob getter blocked');
                },
                configurable: true,
                enumerable: false,
            });
        }"""
    )

private fun installThrowingCreateImageBitmapGetter(): Unit =
    js(
        """{
            Object.defineProperty(globalThis, 'createImageBitmap', {
                get() {
                    throw new Error('Simulated createImageBitmap getter blocked');
                },
                configurable: true,
                enumerable: false,
            });
        }"""
    )

private fun installThrowingSyncCreateImageBitmap(): Unit =
    js(
        """{
            Object.defineProperty(globalThis, 'createImageBitmap', {
                value: () => {
                    throw new TypeError('Simulated sync createImageBitmap error');
                },
                writable: true,
                configurable: true,
                enumerable: true,
            });
        }"""
    )

private fun installNonThenableCreateImageBitmap(): Unit =
    js(
        """{
            Object.defineProperty(globalThis, 'createImageBitmap', {
                value: () => ({}),
                writable: true,
                configurable: true,
                enumerable: true,
            });
        }"""
    )

private fun installSecondStepSyncThrowingCreateImageBitmap(): JsAny =
    js(
        """{
            const state = { calls: 0, closeCount: 0 };
            Object.defineProperty(globalThis, 'createImageBitmap', {
                value: () => {
                    state.calls += 1;
                    if (state.calls === 1) {
                        return Promise.resolve({
                            width: 800,
                            height: 600,
                            close: () => {
                                state.closeCount += 1;
                            },
                        });
                    }
                    throw new RangeError('Simulated sync resize createImageBitmap error');
                },
                writable: true,
                configurable: true,
                enumerable: true,
            });
            return state;
        }"""
    )

private fun installThrowingDimensionBitmapFactory(
    throwOnWidth: Boolean,
    throwOnClose: Boolean = false,
): JsAny =
    js(
        """{
            const state = { closeCount: 0 };
            Object.defineProperty(globalThis, 'createImageBitmap', {
                value: () => Promise.resolve({
                    get width() {
                        if (throwOnWidth) {
                            throw new TypeError('Simulated bitmap.width error');
                        }
                        return 400;
                    },
                    get height() {
                        if (!throwOnWidth) {
                            throw new TypeError('Simulated bitmap.height error');
                        }
                        return 200;
                    },
                    close: () => {
                        state.closeCount += 1;
                        if (throwOnClose) {
                            throw new Error('Simulated bitmap.close error');
                        }
                    },
                }),
                writable: true,
                configurable: true,
                enumerable: true,
            });
            return state;
        }"""
    )

private fun createTrackedBadBitmap(throwOnWidth: Boolean, throwOnClose: Boolean): JsAny =
    js(
        """{
            const state = { closeCount: 0 };
            const bitmap = {
                get width() {
                    if (throwOnWidth) {
                        throw new TypeError('Simulated bitmap.width error');
                    }
                    return 64;
                },
                get height() {
                    if (!throwOnWidth) {
                        throw new TypeError('Simulated bitmap.height error');
                    }
                    return 64;
                },
                close: () => {
                    state.closeCount += 1;
                    if (throwOnClose) {
                        throw new Error('Simulated bitmap.close error');
                    }
                },
            };
            return { bitmap: bitmap, state: state };
        }"""
    )

private fun createThrowingCloseBitmap(): JsAny =
    js(
        """{
            const state = { closeCount: 0 };
            const bitmap = {
                width: 16,
                height: 16,
                close: () => {
                    state.closeCount += 1;
                    throw new Error('Simulated close error during recycle');
                },
            };
            return { bitmap: bitmap, state: state };
        }"""
    )

private fun installTwoStepDeferredResizeMock(): JsAny =
    js(
        """{
            const state = { calls: 0, closeCount: 0, secondStarted: false, resolveSecond: null };
            Object.defineProperty(globalThis, 'createImageBitmap', {
                value: () => {
                    state.calls += 1;
                    if (state.calls === 1) {
                        return Promise.resolve({
                            width: 400,
                            height: 400,
                            close: () => {
                                state.closeCount += 1;
                            },
                        });
                    }
                    return new Promise((resolve) => {
                        state.secondStarted = true;
                        state.resolveSecond = () => resolve({
                            width: 100,
                            height: 100,
                            close: () => {
                                state.closeCount += 1;
                            },
                        });
                    });
                },
                writable: true,
                configurable: true,
                enumerable: true,
            });
            return state;
        }"""
    )

private fun trackedBitmap(bundle: JsAny): JsAny = js("bundle.bitmap")

private fun trackedState(bundle: JsAny): JsAny = js("bundle.state")

private fun stateCloseCount(state: JsAny): Int = js("state.closeCount | 0")

private fun stateSecondStarted(state: JsAny): Boolean = js("Boolean(state.secondStarted)")

private fun resolveSecondStep(state: JsAny): Unit =
    js("{ if (state.resolveSecond) { state.resolveSecond(); } }")

private fun flushMicrotasks(): JsAny = js("Promise.resolve(null)")

private fun buildPngBytes(width: Int, height: Int): ByteArray {
    val out = Buffer()
    out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
    out.writeInt(13)
    out.writeUtf8("IHDR")
    out.writeInt(width)
    out.writeInt(height)
    out.writeByte(8)
    out.writeByte(6)
    out.writeByte(0)
    out.writeByte(0)
    out.writeByte(0)
    out.writeInt(0)
    return out.readByteArray()
}

private fun passthroughCallback(): CoreDecodePath.DecodeCallback<WasmPlatformImage> =
    object : CoreDecodePath.DecodeCallback<WasmPlatformImage> {
        override fun onResourceDecoded(
            resource: CoreResource<WasmPlatformImage>
        ): CoreResource<WasmPlatformImage> = resource
    }

private fun buildByteArrayFallbackDecodePath(
    onFallback: () -> Unit
): CoreDecodePath<ByteArray, WasmPlatformImage, WasmPlatformImage> {
    val fallbackDecoder =
        object : CoreResourceDecoder<ByteArray, WasmPlatformImage> {
            override fun handles(source: ByteArray, options: CoreOptions): Boolean = true

            override fun decode(
                source: ByteArray,
                width: Int,
                height: Int,
                options: CoreOptions,
            ): CoreResource<WasmPlatformImage> {
                onFallback()
                return WasmPlatformImageResource(
                    WasmPlatformImage.fromPixels(
                        width = 1,
                        height = 1,
                        pixels = intArrayOf(0xFF112233.toInt()),
                        hasAlpha = true,
                    )
                )
            }
        }
    return CoreDecodePath(
        dataClass = ByteArray::class,
        resourceClass = WasmPlatformImage::class,
        transcodeClass = WasmPlatformImage::class,
        decoders = listOf(WasmByteArrayImageDecoder(), fallbackDecoder),
        transcoder = CoreUnitTranscoder.get(),
    )
}

public class WasmImageJsExceptionGuardTest {
    private val encoder = WasmPlatformImageEncoder()
    private val headerParser = CoreDefaultImageHeaderParser()

    @Test
    public fun encoderFallsBackToPngAndReturnsFalseForExplicitFormatsWhenUint8ClampedArrayThrows() {
        val saved = saveGuardGlobals()
        try {
            if (!isRealBrowserDom()) {
                installMinimalDomCanvasIfMissing()
            }
            installThrowingUint8ClampedArray()

            val alphaImg =
                WasmPlatformImage.fromPixels(
                    width = 2,
                    height = 2,
                    pixels = IntArray(4) { 0x80FF0000.toInt() },
                    hasAlpha = true,
                )
            val alphaOut = Buffer()
            assertTrue(encoder.encode(WasmPlatformImageResource(alphaImg), alphaOut, CoreOptions()))
            assertEquals(CoreImageType.PNG_A, headerParser.getType(alphaOut.readByteArray()))

            val opaqueImg =
                WasmPlatformImage.fromPixels(
                    width = 2,
                    height = 2,
                    pixels = IntArray(4) { 0xFF00FF00.toInt() },
                    hasAlpha = false,
                )
            val autoOpaqueOut = Buffer()
            assertTrue(
                encoder.encode(WasmPlatformImageResource(opaqueImg), autoOpaqueOut, CoreOptions())
            )
            assertEquals(CoreImageType.PNG, headerParser.getType(autoOpaqueOut.readByteArray()))

            val pngOpts = CoreOptions().set(WasmPlatformImageEncoder.COMPRESSION_FORMAT, "png")
            val explicitPngOut = Buffer()
            assertTrue(
                encoder.encode(WasmPlatformImageResource(opaqueImg), explicitPngOut, pngOpts)
            )
            assertEquals(CoreImageType.PNG, headerParser.getType(explicitPngOut.readByteArray()))

            val jpegOpts = CoreOptions().set(WasmPlatformImageEncoder.COMPRESSION_FORMAT, "jpeg")
            val jpegOut = Buffer()
            assertFalse(encoder.encode(WasmPlatformImageResource(opaqueImg), jpegOut, jpegOpts))
            assertEquals(0L, jpegOut.size)

            val webpOpts = CoreOptions().set(WasmPlatformImageEncoder.COMPRESSION_FORMAT, "webp")
            val webpOut = Buffer()
            assertFalse(encoder.encode(WasmPlatformImageResource(alphaImg), webpOut, webpOpts))
            assertEquals(0L, webpOut.size)
        } finally {
            restoreGuardGlobals(saved)
        }
    }

    @Test
    public fun encoderFallsBackToPngAndReturnsFalseForExplicitFormatsWhenImageDataThrows() {
        val saved = saveGuardGlobals()
        try {
            if (!isRealBrowserDom()) {
                installMinimalDomCanvasIfMissing()
            }
            installThrowingImageDataConstructor()

            val alphaImg =
                WasmPlatformImage.fromPixels(
                    width = 2,
                    height = 2,
                    pixels = IntArray(4) { 0x80112233.toInt() },
                    hasAlpha = true,
                )
            val alphaOut = Buffer()
            assertTrue(encoder.encode(WasmPlatformImageResource(alphaImg), alphaOut, CoreOptions()))
            assertEquals(CoreImageType.PNG_A, headerParser.getType(alphaOut.readByteArray()))

            val opaqueImg =
                WasmPlatformImage.fromPixels(
                    width = 2,
                    height = 2,
                    pixels = IntArray(4) { 0xFF334455.toInt() },
                    hasAlpha = false,
                )
            val autoOut = Buffer()
            assertTrue(encoder.encode(WasmPlatformImageResource(opaqueImg), autoOut, CoreOptions()))
            assertEquals(CoreImageType.PNG, headerParser.getType(autoOut.readByteArray()))

            val jpegOpts = CoreOptions().set(WasmPlatformImageEncoder.COMPRESSION_FORMAT, "jpeg")
            val jpegOut = Buffer()
            assertFalse(encoder.encode(WasmPlatformImageResource(opaqueImg), jpegOut, jpegOpts))
            assertEquals(0L, jpegOut.size)

            installThrowingImageDataGetter()
            val getterPngOut = Buffer()
            assertTrue(
                encoder.encode(WasmPlatformImageResource(alphaImg), getterPngOut, CoreOptions())
            )
            assertEquals(CoreImageType.PNG_A, headerParser.getType(getterPngOut.readByteArray()))

            val getterJpegOut = Buffer()
            assertFalse(
                encoder.encode(WasmPlatformImageResource(opaqueImg), getterJpegOut, jpegOpts)
            )
            assertEquals(0L, getterJpegOut.size)
        } finally {
            restoreGuardGlobals(saved)
        }
    }

    @Test
    public fun encoderReturnsFalseCleanlyWhenOffscreenCanvasRgbaReadThrowsJsException() {
        val saved = saveGuardGlobals()
        try {
            installThrowingOffscreenRgbaReadMock()
            val bitmapImage =
                WasmPlatformImage.fromImageBitmap(createMockBitmap(2, 2), hasAlpha = true)
            val out = Buffer()
            assertFalse(encoder.encode(WasmPlatformImageResource(bitmapImage), out, CoreOptions()))
            bitmapImage.recycle()
        } finally {
            restoreGuardGlobals(saved)
        }
    }

    @Test
    public fun decoderWrapsUint8ArrayJsExceptionAndAllowsDecodePathFallback() = runTest {
        val pngBytes = buildPngBytes(16, 16)
        val saved = saveGuardGlobals()
        try {
            installPassThroughCreateImageBitmap()

            installThrowingUint8Array()
            val u8Ex =
                assertFailsWith<IllegalStateException> {
                    WasmImageDecoder.decodeBytes(pngBytes, 16, 16)
                }
            assertFalse(u8Ex is CancellationException)
            assertTrue(u8Ex.message.orEmpty().contains("Simulated Uint8Array failure"))

            var u8FallbackCalls = 0
            val u8Path = buildByteArrayFallbackDecodePath { u8FallbackCalls++ }
            val u8Res =
                assertNotNull(
                    u8Path.decodeSuspending(
                        rewinder = CoreDataRewinderRegistry().build(pngBytes),
                        width = 16,
                        height = 16,
                        options = CoreOptions(),
                        callback = passthroughCallback(),
                    )
                )
            assertEquals(1, u8FallbackCalls)
            u8Res.recycle()
        } finally {
            restoreGuardGlobals(saved)
        }
    }

    @Test
    public fun decoderWrapsBlobJsExceptionsAndAllowsDecodePathFallback() = runTest {
        val pngBytes = buildPngBytes(16, 16)
        val savedBlob = saveGuardGlobals()
        try {
            installPassThroughCreateImageBitmap()

            installThrowingBlobConstructor()
            val blobEx =
                assertFailsWith<IllegalStateException> {
                    WasmImageDecoder.decodeBytes(pngBytes, 16, 16)
                }
            assertTrue(blobEx.message.orEmpty().contains("Simulated Blob failure"))

            var blobFallbackCalls = 0
            val blobPath = buildByteArrayFallbackDecodePath { blobFallbackCalls++ }
            val blobRes =
                assertNotNull(
                    blobPath.decodeSuspending(
                        rewinder = CoreDataRewinderRegistry().build(pngBytes),
                        width = 16,
                        height = 16,
                        options = CoreOptions(),
                        callback = passthroughCallback(),
                    )
                )
            assertEquals(1, blobFallbackCalls)
            blobRes.recycle()

            installThrowingBlobGetter()
            val blobGetterEx =
                assertFailsWith<IllegalStateException> {
                    WasmImageDecoder.decodeBytes(pngBytes, 16, 16)
                }
            assertTrue(blobGetterEx.message.orEmpty().contains("Simulated Blob getter blocked"))
        } finally {
            restoreGuardGlobals(savedBlob)
        }
    }

    @Test
    public fun decoderWrapsSyncCreateImageBitmapErrorsAndClosesFullBitmap() = runTest {
        val pngBytes = buildPngBytes(32, 32)
        val rawUnknownBytes = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05)
        val fitCenterOpts =
            CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.FIT_CENTER)

        val saved = saveGuardGlobals()
        try {
            // 1. Throwing globalThis.createImageBitmap getter.
            installThrowingCreateImageBitmapGetter()
            val getterEx =
                assertFailsWith<IllegalStateException> {
                    WasmImageDecoder.decodeBytes(pngBytes, 32, 32)
                }
            assertTrue(
                getterEx.message.orEmpty().contains("Simulated createImageBitmap getter blocked")
            )

            // 2. Synchronous throw from createImageBitmap() before Promise creation.
            installThrowingSyncCreateImageBitmap()
            val syncEx =
                assertFailsWith<IllegalStateException> {
                    WasmImageDecoder.decodeBytes(pngBytes, 32, 32)
                }
            assertTrue(syncEx.message.orEmpty().contains("Simulated sync createImageBitmap error"))

            var syncFallbackCalls = 0
            val decodePath = buildByteArrayFallbackDecodePath { syncFallbackCalls++ }
            val fallbackRes =
                assertNotNull(
                    decodePath.decodeSuspending(
                        rewinder = CoreDataRewinderRegistry().build(pngBytes),
                        width = 32,
                        height = 32,
                        options = CoreOptions(),
                        callback = passthroughCallback(),
                    )
                )
            assertEquals(1, syncFallbackCalls)
            fallbackRes.recycle()

            // 3. Non-thenable returned from createImageBitmap() (promise.then throws JsException).
            installNonThenableCreateImageBitmap()
            assertIs<IllegalStateException>(
                assertFailsWith<Exception> { WasmImageDecoder.decodeBytes(pngBytes, 32, 32) }
            )

            // 4. Two-step resize: 1st step opens fullBitmap, 2nd step throws synchronously ->
            // closed.
            val twoStepState = installSecondStepSyncThrowingCreateImageBitmap()
            val twoStepEx =
                assertFailsWith<IllegalStateException> {
                    WasmImageDecoder.decodeBytes(rawUnknownBytes, 100, 100, fitCenterOpts)
                }
            assertTrue(
                twoStepEx.message
                    .orEmpty()
                    .contains("Simulated sync resize createImageBitmap error")
            )
            assertEquals(1, stateCloseCount(twoStepState))
        } finally {
            restoreGuardGlobals(saved)
        }
    }

    @Test
    public fun twoStepResizeThrowingBitmapDimensionsClosesFullBitmapOnceAndAllowsFallback() =
        runTest {
            val rawUnknownBytes = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05)
            val fitCenterOpts =
                CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.FIT_CENTER)

            val saved = saveGuardGlobals()
            try {
                // 1. fullBitmap.width getter throws -> fullBitmap closed once, Exception thrown.
                val widthState = installThrowingDimensionBitmapFactory(throwOnWidth = true)
                val widthEx =
                    assertFailsWith<IllegalStateException> {
                        WasmImageDecoder.decodeBytes(rawUnknownBytes, 100, 100, fitCenterOpts)
                    }
                assertTrue(widthEx.message.orEmpty().contains("Simulated bitmap.width error"))
                assertEquals(1, stateCloseCount(widthState))

                // 2. DecodePath catches IllegalStateException and falls back cleanly.
                var fallbackCalls = 0
                val decodePath = buildByteArrayFallbackDecodePath { fallbackCalls++ }
                val fallbackRes =
                    assertNotNull(
                        decodePath.decodeSuspending(
                            rewinder = CoreDataRewinderRegistry().build(rawUnknownBytes),
                            width = 100,
                            height = 100,
                            options = fitCenterOpts,
                            callback = passthroughCallback(),
                        )
                    )
                assertEquals(1, fallbackCalls)
                assertEquals(2, stateCloseCount(widthState))
                fallbackRes.recycle()

                // 3. fullBitmap.height getter throws -> fullBitmap closed once.
                val heightState = installThrowingDimensionBitmapFactory(throwOnWidth = false)
                val heightEx =
                    assertFailsWith<IllegalStateException> {
                        WasmImageDecoder.decodeBytes(rawUnknownBytes, 100, 100, fitCenterOpts)
                    }
                assertTrue(heightEx.message.orEmpty().contains("Simulated bitmap.height error"))
                assertEquals(1, stateCloseCount(heightState))
            } finally {
                restoreGuardGlobals(saved)
            }
        }

    @Test
    public fun fromImageBitmapAndDecodeBytesWrapDimensionJsExceptionsAndCloseBitmapOnce() =
        runTest {
            // 1. Direct fromImageBitmap with throwing width/height getters.
            val badWidthBundle = createTrackedBadBitmap(throwOnWidth = true, throwOnClose = false)
            val directWidthEx =
                assertFailsWith<IllegalStateException> {
                    WasmPlatformImage.fromImageBitmap(trackedBitmap(badWidthBundle))
                }
            assertTrue(directWidthEx.message.orEmpty().contains("Simulated bitmap.width error"))
            assertEquals(1, stateCloseCount(trackedState(badWidthBundle)))

            val badHeightBundle = createTrackedBadBitmap(throwOnWidth = false, throwOnClose = false)
            val directHeightEx =
                assertFailsWith<IllegalStateException> {
                    WasmPlatformImage.fromImageBitmap(trackedBitmap(badHeightBundle))
                }
            assertTrue(directHeightEx.message.orEmpty().contains("Simulated bitmap.height error"))
            assertEquals(1, stateCloseCount(trackedState(badHeightBundle)))

            // 2. close() throwing JsException on cleanup must not mask primary width exception.
            val badBothBundle = createTrackedBadBitmap(throwOnWidth = true, throwOnClose = true)
            val primaryEx =
                assertFailsWith<IllegalStateException> {
                    WasmPlatformImage.fromImageBitmap(trackedBitmap(badBothBundle))
                }
            assertTrue(primaryEx.message.orEmpty().contains("Simulated bitmap.width error"))
            assertEquals(1, stateCloseCount(trackedState(badBothBundle)))

            // 3. WasmPlatformImage.recycle() tolerates throwing bitmap.close().
            val badRecycleBundle = createThrowingCloseBitmap()
            val recyclable = WasmPlatformImage.fromImageBitmap(trackedBitmap(badRecycleBundle))
            recyclable.recycle()
            assertTrue(recyclable.isRecycled)
            assertEquals(1, stateCloseCount(trackedState(badRecycleBundle)))

            // 4. decodeBytes + CoreDecodePath with known-dimension PNG whose bitmap.width throws.
            val pngBytes = buildPngBytes(64, 64)
            val saved = saveGuardGlobals()
            try {
                val state = installThrowingDimensionBitmapFactory(throwOnWidth = true)
                val decodeEx =
                    assertFailsWith<IllegalStateException> {
                        WasmImageDecoder.decodeBytes(pngBytes, 64, 64)
                    }
                assertTrue(decodeEx.message.orEmpty().contains("Simulated bitmap.width error"))
                assertEquals(1, stateCloseCount(state))

                var fallbackCalls = 0
                val decodePath = buildByteArrayFallbackDecodePath { fallbackCalls++ }
                val fallbackRes =
                    assertNotNull(
                        decodePath.decodeSuspending(
                            rewinder = CoreDataRewinderRegistry().build(pngBytes),
                            width = 64,
                            height = 64,
                            options = CoreOptions(),
                            callback = passthroughCallback(),
                        )
                    )
                assertEquals(1, fallbackCalls)
                assertEquals(2, stateCloseCount(state))
                fallbackRes.recycle()
            } finally {
                restoreGuardGlobals(saved)
            }
        }

    @Test
    public fun twoStepResizeCancellationPropagatesCancellationExceptionAndClosesBothBitmaps() =
        runTest {
            val rawUnknownBytes = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05)
            val fitCenterOpts =
                CoreOptions().set(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.FIT_CENTER)
            val saved = saveGuardGlobals()
            try {
                val state = installTwoStepDeferredResizeMock()
                val job = async {
                    WasmImageDecoder.decodeBytes(rawUnknownBytes, 100, 100, fitCenterOpts)
                }
                yield()
                awaitJsPromise(flushMicrotasks())
                assertTrue(stateSecondStarted(state))

                job.cancel()
                assertFailsWith<CancellationException> { job.await() }
                // fullBitmap must already be closed by finally block.
                assertEquals(1, stateCloseCount(state))

                // Resolving the discarded 2nd Promise closes the resized bitmap as well.
                resolveSecondStep(state)
                awaitJsPromise(flushMicrotasks())
                assertEquals(2, stateCloseCount(state))
            } finally {
                restoreGuardGlobals(saved)
            }
        }
}
