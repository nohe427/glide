package com.bumptech.glide.compose

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.painter.BitmapPainter
import com.bumptech.glide.core.WasmPlatformImage
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull

class WasmPlatformImagePainterTest {
    @Test
    fun argbPixelsToRgbaBytesUnpacksChannelsAccurately() {
        val pixels = intArrayOf(0x80112233.toInt(), 0xFFAABBCC.toInt())
        val rgba = assertNotNull(argbPixelsToRgbaBytes(pixels, width = 2, height = 1))
        assertContentEquals(
            byteArrayOf(
                0x11.toByte(),
                0x22.toByte(),
                0x33.toByte(),
                0x80.toByte(),
                0xAA.toByte(),
                0xBB.toByte(),
                0xCC.toByte(),
                0xFF.toByte(),
            ),
            rgba,
        )
    }

    @Test
    fun wasmPlatformImageConvertsPixelsAndHandlesRecycledSafely() {
        val pixels = IntArray(TEST_WIDTH * TEST_HEIGHT) { 0xFF336699.toInt() }
        val image =
            WasmPlatformImage.fromPixels(width = TEST_WIDTH, height = TEST_HEIGHT, pixels = pixels)

        val painter = image.toPainter()
        assertIs<BitmapPainter>(painter)
        assertEquals(Size(TEST_WIDTH.toFloat(), TEST_HEIGHT.toFloat()), painter.intrinsicSize)

        image.recycle()
        val recycledPainter = image.toPainter()
        assertFalse(recycledPainter is BitmapPainter)
        assertEquals(
            Size(TEST_WIDTH.toFloat(), TEST_HEIGHT.toFloat()),
            recycledPainter.intrinsicSize,
        )
    }

    private companion object {
        private const val TEST_WIDTH = 4
        private const val TEST_HEIGHT = 3
    }
}
