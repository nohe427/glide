package com.bumptech.glide.core.load

import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer

/**
 * Utilities for running a prioritized list of [CoreImageHeaderParser] instances non-destructively
 * over [ByteArray] and [BufferedSource] inputs.
 */
public object CoreImageHeaderParserUtils {
    /**
     * Max image header read limit (5 MiB) enforced when peeking [BufferedSource] inputs across
     * parsers, matching `ImageHeaderParserUtils.MARK_READ_LIMIT`.
     */
    public const val MARK_READ_LIMIT: Int = 5 * 1024 * 1024

    /** Returns the [CoreImageType] from the first parser in [parsers] that recognizes [data]. */
    public fun getType(parsers: List<CoreImageHeaderParser>, data: ByteArray?): CoreImageType {
        if (data == null) {
            return CoreImageType.UNKNOWN
        }
        return getTypeInternal(parsers) { parser -> parser.getType(data) }
    }

    /**
     * Returns the [CoreImageType] from the first parser in [parsers] that recognizes [source].
     *
     * Reads are performed via bounded [BufferedSource.peek] views (capped at [MARK_READ_LIMIT]), so
     * [source] is never consumed and every parser observes the exact same starting byte offset.
     */
    public fun getType(
        parsers: List<CoreImageHeaderParser>,
        source: BufferedSource?,
    ): CoreImageType {
        if (source == null) {
            return CoreImageType.UNKNOWN
        }
        return getTypeInternal(parsers) { parser -> parser.getType(boundedPeek(source)) }
    }

    /**
     * Returns the EXIF orientation from the first parser in [parsers] that returns a value other
     * than [CoreImageHeaderParser.UNKNOWN_ORIENTATION] for [data].
     */
    public fun getOrientation(
        parsers: List<CoreImageHeaderParser>,
        data: ByteArray?,
        arrayPool: CoreLruArrayPool,
    ): Int {
        if (data == null) {
            return CoreImageHeaderParser.UNKNOWN_ORIENTATION
        }
        return getOrientationInternal(parsers) { parser -> parser.getOrientation(data, arrayPool) }
    }

    /**
     * Returns the EXIF orientation from the first parser in [parsers] that returns a value other
     * than [CoreImageHeaderParser.UNKNOWN_ORIENTATION] for [source].
     *
     * Reads are performed via bounded [BufferedSource.peek] views (capped at [MARK_READ_LIMIT]), so
     * [source] is never consumed and every parser observes the exact same starting byte offset.
     */
    public fun getOrientation(
        parsers: List<CoreImageHeaderParser>,
        source: BufferedSource?,
        arrayPool: CoreLruArrayPool,
    ): Int {
        if (source == null) {
            return CoreImageHeaderParser.UNKNOWN_ORIENTATION
        }
        return getOrientationInternal(parsers) { parser ->
            parser.getOrientation(boundedPeek(source), arrayPool)
        }
    }

    /**
     * Returns `true` if any parser in [parsers] detects JPEG Multi-Picture Format (MPF) data in
     * [data].
     */
    public fun hasJpegMpf(
        parsers: List<CoreImageHeaderParser>,
        data: ByteArray?,
        arrayPool: CoreLruArrayPool,
    ): Boolean {
        if (data == null) {
            return false
        }
        return hasJpegMpfInternal(parsers) { parser -> parser.hasJpegMpf(data, arrayPool) }
    }

    /**
     * Returns `true` if any parser in [parsers] detects JPEG Multi-Picture Format (MPF) data in
     * [source].
     *
     * Reads are performed via bounded [BufferedSource.peek] views (capped at [MARK_READ_LIMIT]), so
     * [source] is never consumed and every parser observes the exact same starting byte offset.
     */
    public fun hasJpegMpf(
        parsers: List<CoreImageHeaderParser>,
        source: BufferedSource?,
        arrayPool: CoreLruArrayPool,
    ): Boolean {
        if (source == null) {
            return false
        }
        return hasJpegMpfInternal(parsers) { parser ->
            parser.hasJpegMpf(boundedPeek(source), arrayPool)
        }
    }

    private inline fun getTypeInternal(
        parsers: List<CoreImageHeaderParser>,
        reader: (CoreImageHeaderParser) -> CoreImageType,
    ): CoreImageType {
        for (i in parsers.indices) {
            val type = reader(parsers[i])
            if (type != CoreImageType.UNKNOWN) {
                return type
            }
        }
        return CoreImageType.UNKNOWN
    }

    private inline fun getOrientationInternal(
        parsers: List<CoreImageHeaderParser>,
        reader: (CoreImageHeaderParser) -> Int,
    ): Int {
        for (i in parsers.indices) {
            val orientation = reader(parsers[i])
            if (orientation != CoreImageHeaderParser.UNKNOWN_ORIENTATION) {
                return orientation
            }
        }
        return CoreImageHeaderParser.UNKNOWN_ORIENTATION
    }

    private inline fun hasJpegMpfInternal(
        parsers: List<CoreImageHeaderParser>,
        reader: (CoreImageHeaderParser) -> Boolean,
    ): Boolean {
        for (i in parsers.indices) {
            if (reader(parsers[i])) {
                return true
            }
        }
        return false
    }

    private fun boundedPeek(source: BufferedSource): BufferedSource =
        BoundedSource(source.peek(), MARK_READ_LIMIT.toLong()).buffer()

    private class BoundedSource(private val delegate: Source, private var remaining: Long) :
        Source {
        override fun read(sink: Buffer, byteCount: Long): Long =
            when {
                byteCount == 0L -> 0L
                remaining <= 0L -> -1L
                else -> {
                    val toRead = minOf(byteCount, remaining)
                    val bytesRead = delegate.read(sink, toRead)
                    if (bytesRead > 0L) {
                        remaining -= bytesRead
                    }
                    bytesRead
                }
            }

        override fun timeout(): Timeout = delegate.timeout()

        override fun close() {
            delegate.close()
        }
    }
}
