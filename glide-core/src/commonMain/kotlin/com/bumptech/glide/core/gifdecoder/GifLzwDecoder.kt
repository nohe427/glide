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
        val maxPixels = minOf(npix, pixels.size)
        if (maxPixels <= 0) {
            return false
        }

        val clampedLimit = minOf(limit, rawData.size)
        var pos = startPos
        var partialDecode = false
        var pi = 0

        if (pos < 0 || pos >= clampedLimit) {
            partialDecode = true
        } else {
            fun readByte(): Int =
                if (pos >= clampedLimit) 0 else rawData[pos++].toInt() and MASK_INT_LOWEST_BYTE

            fun readBlock(): Int {
                val blockSize = readByte()
                if (blockSize <= 0) {
                    return 0
                }
                val toRead = minOf(blockSize, maxOf(0, clampedLimit - pos), subBlock.size)
                if (toRead > 0) {
                    rawData.copyInto(
                        destination = subBlock,
                        destinationOffset = 0,
                        startIndex = pos,
                        endIndex = pos + toRead,
                    )
                    pos += toRead
                }
                return toRead
            }

            val dataSize = readByte()
            if (dataSize !in MIN_LZW_CODE_SIZE..MAX_LZW_CODE_SIZE) {
                partialDecode = true
            } else {
                val prefixTable = prefix ?: ShortArray(MAX_STACK_SIZE).also { prefix = it }
                val suffixTable = suffix ?: ByteArray(MAX_STACK_SIZE).also { suffix = it }
                val stack = pixelStack ?: ByteArray(MAX_STACK_SIZE + 1).also { pixelStack = it }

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

                var i = 0
                var datum = 0
                var bits = 0
                var count = 0
                var first = 0
                var top = 0
                var bi = 0
                var stopDecoding = false

                while (i < maxPixels && !stopDecoding) {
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

                    while (bits >= codeSize && i < maxPixels && !stopDecoding) {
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
                            if (pi < maxPixels) {
                                partialDecode = true
                            }
                            stopDecoding = true
                            break
                        } else if (oldCode == NULL_CODE) {
                            if (code >= clear) {
                                partialDecode = true
                                stopDecoding = true
                                break
                            }
                            if (pi < maxPixels) {
                                pixels[pi] = suffixTable[code]
                                ++pi
                                ++i
                            }
                            oldCode = code
                            first = code
                            continue
                        }

                        if (code > available || code >= MAX_STACK_SIZE) {
                            partialDecode = true
                            stopDecoding = true
                            break
                        }

                        val inCode = code
                        if (code == available) {
                            if (top >= MAX_STACK_SIZE) {
                                partialDecode = true
                                stopDecoding = true
                                break
                            }
                            stack[top] = first.toByte()
                            ++top
                            code = oldCode
                        }

                        while (code >= clear) {
                            if (code >= MAX_STACK_SIZE || top >= MAX_STACK_SIZE) {
                                partialDecode = true
                                stopDecoding = true
                                break
                            }
                            stack[top] = suffixTable[code]
                            ++top
                            val nextCode = prefixTable[code].toInt()
                            if (nextCode < 0 || nextCode >= code) {
                                partialDecode = true
                                stopDecoding = true
                                break
                            }
                            code = nextCode
                        }
                        if (stopDecoding) {
                            break
                        }
                        first = suffixTable[code].toInt() and MASK_INT_LOWEST_BYTE

                        if (pi < maxPixels) {
                            pixels[pi] = first.toByte()
                            ++pi
                            ++i
                        }

                        while (top > 0) {
                            val pixel = stack[--top]
                            if (pi < maxPixels) {
                                pixels[pi] = pixel
                                ++pi
                                ++i
                            }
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
            }
        }

        if (pi < maxPixels) {
            pixels.fill(0, pi, maxPixels)
        }
        return partialDecode
    }

    private companion object {
        private const val MAX_STACK_SIZE = 4 * 1024
        private const val MIN_LZW_CODE_SIZE = 2
        private const val MAX_LZW_CODE_SIZE = 11
        private const val NULL_CODE = -1
        private const val MASK_INT_LOWEST_BYTE = 0x000000FF
        private const val BITS_PER_BYTE = 8
    }
}
