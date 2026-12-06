package com.bumptech.glide.core

import com.bumptech.glide.core.gifdecoder.AppleGifImageAdapter
import com.bumptech.glide.core.gifdecoder.GifFrameBuffer
import com.bumptech.glide.core.load.CoreOptions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MacosPlatformImageTest {
    @Test
    fun toNSImageAndTranscoderPreserveDimensionsAndDelegateRecycle() {
        val frame =
            GifFrameBuffer(
                width = IMAGE_WIDTH,
                height = IMAGE_HEIGHT,
                pixels = IntArray(IMAGE_WIDTH * IMAGE_HEIGHT) { COLOR_BLUE },
                hasAlpha = true,
            )
        val resource = AppleGifImageAdapter.toResource(frame)
        val nsImage = resource.get().toNSImage()
        assertTrue(nsImage.isValid())

        val transcoder = ApplePlatformImageToNSImageTranscoder()
        val nsImageResource = transcoder.transcode(resource, CoreOptions())
        assertEquals(resource.size, nsImageResource.size)
        assertTrue(nsImageResource.get().isValid())

        nsImageResource.recycle()
        assertTrue(resource.get().isRecycled)
    }

    private companion object {
        private const val IMAGE_WIDTH = 6
        private const val IMAGE_HEIGHT = 4
        private const val COLOR_BLUE = 0xFF0000FF.toInt()
    }
}
