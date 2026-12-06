package com.bumptech.glide.core.gifdecoder

import kotlin.math.ln
import kotlin.math.roundToInt
import okio.Buffer

/** Multiplatform utility for building synthetic GIF byte streams in tests. */
internal object GifBytesTestUtil {
    fun writeHeaderAndLsd(
        out: Buffer,
        width: Int,
        height: Int,
        hasGct: Boolean,
        gctSizeExponent: Int,
        bgIndex: Int = 0,
    ) {
        out.writeUtf8("GIF89a")
        out.writeShortLe(width)
        out.writeShortLe(height)
        val gctFlag = if (hasGct) 0x80 else 0x00
        val colorResolution = 1 shl 5
        val packed = gctFlag or colorResolution or (gctSizeExponent and 0x07)
        out.writeByte(packed)
        out.writeByte(bgIndex)
        out.writeByte(0) // pixel aspect ratio
    }

    fun writeColorTable(out: Buffer, numColors: Int) {
        for (i in 0 until numColors) {
            out.writeByte((0xFF0000 and i))
            out.writeByte((0x00FF00 and i))
            out.writeByte((0x0000FF and i))
        }
    }

    fun writeRgbColorTable(out: Buffer, rgbColors: IntArray) {
        for (color in rgbColors) {
            out.writeByte((color shr 16) and 0xFF)
            out.writeByte((color shr 8) and 0xFF)
            out.writeByte(color and 0xFF)
        }
    }

    fun writeGraphicsControlExtension(
        out: Buffer,
        delayTime: Int,
        disposalMethod: Int = CoreGifFrame.DISPOSAL_UNSPECIFIED,
        hasTransparency: Boolean = false,
        transparentIndex: Int = 0,
    ) {
        out.writeByte(0x21)
        out.writeByte(0xF9)
        out.writeByte(0x04)
        val packed = ((disposalMethod and 0x07) shl 2) or (if (hasTransparency) 1 else 0)
        out.writeByte(packed)
        out.writeShortLe(delayTime)
        out.writeByte(transparentIndex)
        out.writeByte(0x00)
    }

    fun writeImageDescriptor(
        out: Buffer,
        imageLeft: Int,
        imageTop: Int,
        imageWidth: Int,
        imageHeight: Int,
        hasLct: Boolean,
        numColors: Int,
        interlace: Boolean = false,
    ) {
        var packed = 0
        if (hasLct) {
            val sizeExponent = (ln(numColors.toDouble()) / ln(2.0)).roundToInt() - 1
            packed = packed or 0x80 or (sizeExponent and 0x07)
        }
        if (interlace) {
            packed = packed or 0x40
        }
        out.writeByte(0x2C)
        out.writeShortLe(imageLeft)
        out.writeShortLe(imageTop)
        out.writeShortLe(imageWidth)
        out.writeShortLe(imageHeight)
        out.writeByte(packed)
    }

    fun writeFakeImageData(out: Buffer, lzwMinCodeSize: Int) {
        out.writeByte(lzwMinCodeSize)
        out.writeByte(0x01)
        out.writeByte(0x01)
        out.writeByte(0x00)
    }

    /**
     * Writes uncompressed-style valid LZW image data (emitting a CLEAR code before codes would
     * exceed the initial code table size) so any pixel index sequence decodes identically in
     * standard GIF decoders.
     */
    fun writeLzwImageData(out: Buffer, minCodeSize: Int, pixelIndices: ByteArray) {
        out.writeByte(minCodeSize)
        val clearCode = 1 shl minCodeSize
        val eoiCode = clearCode + 1
        val codeSize = minCodeSize + 1
        val maxEntriesBeforeResize = (1 shl codeSize) - (clearCode + 2)

        val bitStream = mutableListOf<Byte>()
        var bitBuffer = 0
        var bitCount = 0

        fun emitCode(code: Int) {
            bitBuffer = bitBuffer or (code shl bitCount)
            bitCount += codeSize
            while (bitCount >= 8) {
                bitStream.add((bitBuffer and 0xFF).toByte())
                bitBuffer = bitBuffer ushr 8
                bitCount -= 8
            }
        }

        emitCode(clearCode)
        var emittedSinceClear = 0
        for (pixel in pixelIndices) {
            emitCode(pixel.toInt() and 0xFF)
            emittedSinceClear++
            if (emittedSinceClear >= maxEntriesBeforeResize) {
                emitCode(clearCode)
                emittedSinceClear = 0
            }
        }
        emitCode(eoiCode)
        if (bitCount > 0) {
            bitStream.add((bitBuffer and 0xFF).toByte())
        }

        var offset = 0
        while (offset < bitStream.size) {
            val chunk = minOf(255, bitStream.size - offset)
            out.writeByte(chunk)
            for (i in 0 until chunk) {
                out.writeByte(bitStream[offset + i].toInt() and 0xFF)
            }
            offset += chunk
        }
        out.writeByte(0x00) // Block terminator
    }

    fun writeTrailer(out: Buffer) {
        out.writeByte(0x3B)
    }
}
