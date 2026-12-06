package com.bumptech.glide.core.gifdecoder

/**
 * Internal reusable LZW table state and decoder for GIF frames, factored out of [CoreGifDecoder] to
 * keep each class cohesive and easy to audit.
 */
internal class GifLzwDecoder {
    private var prefix: ShortArray? = null
    private var suffix: ByteArray? = null
    private var pixelStack: ByteArray? = null

    /**
     * Decodes LZW-compressed pixel indices from [rawData] starting at `rawDataOffset +
     * frame.bufferFrameStart` into [pixels], returning `true` if a partial decode occurred.
     */
    @Suppress(
        "CyclomaticComplexMethod",
        "LongMethod",
        "LongParameterList",
        "LoopWithTooManyJumpStatements",
        "NestedBlockDepth",
    )
    fun decode(
        rawData: ByteArray,
        startPos: Int,
        limit: Int,
        npix: Int,
        pixels: ByteArray,
        subBlock: ByteArray,
    ): Boolean {
        val prefixTable = prefix ?: ShortArray(MAX_STACK_SIZE).also { prefix = it }
        val suffixTable = suffix ?: ByteArray(MAX_STACK_SIZE).also { suffix = it }
        val stack = pixelStack ?: ByteArray(MAX_STACK_SIZE + 1).also { pixelStack = it }

        var pos = startPos
        fun readByte(): Int =
            if (pos >= limit) 0 else rawData[pos++].toInt() and MASK_INT_LOWEST_BYTE

        fun readBlock(): Int {
            val blockSize = readByte()
            if (blockSize > 0) {
                val toRead = minOf(blockSize, limit - pos)
                if (toRead > 0) {
                    rawData.copyInto(
                        destination = subBlock,
                        destinationOffset = 0,
                        startIndex = pos,
                        endIndex = pos + toRead,
                    )
                    pos += toRead
                }
            }
            return blockSize
        }

        val dataSize = readByte()
        val clear = 1 shl dataSize
        val endOfInformation = clear + 1
        var available = clear + 2
        var oldCode = NULL_CODE
        var codeSize = dataSize + 1
        var codeMask = (1 shl codeSize) - 1

        for (code in 0 until clear) {
            prefixTable[code] = 0
            suffixTable[code] = code.toByte()
        }

        var partialDecode = false
        var i = 0
        var datum = 0
        var bits = 0
        var count = 0
        var first = 0
        var top = 0
        var pi = 0
        var bi = 0

        while (i < npix) {
            if (count == 0) {
                count = readBlock()
                if (count <= 0) {
                    partialDecode = true
                    break
                }
                bi = 0
            }

            datum += (subBlock[bi].toInt() and MASK_INT_LOWEST_BYTE) shl bits
            bits += BITS_PER_BYTE
            ++bi
            --count

            while (bits >= codeSize) {
                var code = datum and codeMask
                datum = datum shr codeSize
                bits -= codeSize

                if (code == clear) {
                    codeSize = dataSize + 1
                    codeMask = (1 shl codeSize) - 1
                    available = clear + 2
                    oldCode = NULL_CODE
                    continue
                } else if (code == endOfInformation) {
                    break
                } else if (oldCode == NULL_CODE) {
                    pixels[pi] = suffixTable[code]
                    ++pi
                    ++i
                    oldCode = code
                    first = code
                    continue
                }

                val inCode = code
                if (code >= available) {
                    stack[top] = first.toByte()
                    ++top
                    code = oldCode
                }

                while (code >= clear) {
                    stack[top] = suffixTable[code]
                    ++top
                    code = prefixTable[code].toInt()
                }
                first = suffixTable[code].toInt() and MASK_INT_LOWEST_BYTE

                pixels[pi] = first.toByte()
                ++pi
                ++i

                while (top > 0) {
                    pixels[pi] = stack[--top]
                    ++pi
                    ++i
                }

                if (available < MAX_STACK_SIZE) {
                    prefixTable[available] = oldCode.toShort()
                    suffixTable[available] = first.toByte()
                    ++available
                    if ((available and codeMask) == 0 && available < MAX_STACK_SIZE) {
                        ++codeSize
                        codeMask += available
                    }
                }
                oldCode = inCode
            }
        }

        if (pi < npix) {
            pixels.fill(0, pi, npix)
        }
        return partialDecode
    }

    private companion object {
        private const val MAX_STACK_SIZE = 4 * 1024
        private const val NULL_CODE = -1
        private const val MASK_INT_LOWEST_BYTE = 0x000000FF
        private const val BITS_PER_BYTE = 8
    }
}
