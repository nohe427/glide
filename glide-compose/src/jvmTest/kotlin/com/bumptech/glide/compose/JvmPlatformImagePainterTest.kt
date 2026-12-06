package com.bumptech.glide.compose

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.painter.BitmapPainter
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.JvmPlatformImage
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.withJvmDefaults
import java.awt.Color as AwtColor
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Base64
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.test.runTest

class JvmPlatformImagePainterTest {
    @Test
    fun jvmPlatformImage_convertsArgbAndRgbBufferedImagesToBitmapPainter() {
        val argb = BufferedImage(24, 16, BufferedImage.TYPE_INT_ARGB)
        argb.setRGB(0, 0, AwtColor(0x11, 0x22, 0x33, 0xFF).rgb)
        val argbPainter = JvmPlatformImage(argb).toPainter()
        assertIs<BitmapPainter>(argbPainter)
        assertEquals(Size(24f, 16f), argbPainter.intrinsicSize)

        val rgb = BufferedImage(12, 8, BufferedImage.TYPE_INT_RGB)
        rgb.setRGB(0, 0, AwtColor(0xAA, 0xBB, 0xCC).rgb)
        val rgbPainter = JvmPlatformImage(rgb).toPainter()
        assertIs<BitmapPainter>(rgbPainter)
        assertEquals(Size(12f, 8f), rgbPainter.intrinsicSize)
    }

    @Test
    fun glideRequestManager_endToEndDataUriLoadsIntoBitmapPainter() = runTest {
        val source = BufferedImage(10, 6, BufferedImage.TYPE_INT_ARGB)
        source.setRGB(0, 0, AwtColor.MAGENTA.rgb)
        val pngBytes =
            ByteArrayOutputStream().use { out ->
                ImageIO.write(source, "png", out)
                out.toByteArray()
            }
        val dataUrl = "data:image/png;base64," + Base64.getEncoder().encodeToString(pngBytes)

        val core = GlideCore.builder().withJvmDefaults().build()
        try {
            val request = GlideRequestManager(core).load(dataUrl).buildImageRequest()
            val result = core.execute(request)
            val success = assertIs<GlideResult.Success<PlatformImage>>(result)
            success.use {
                val painter = it.value.toPainter()
                assertIs<BitmapPainter>(painter)
                assertEquals(Size(10f, 6f), painter.intrinsicSize)
            }
        } finally {
            core.shutdown()
        }
    }
}
