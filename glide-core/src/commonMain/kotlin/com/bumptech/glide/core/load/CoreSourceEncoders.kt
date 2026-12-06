package com.bumptech.glide.core.load

import com.bumptech.glide.core.util.CoreLogger
import okio.BufferedSink
import okio.BufferedSource
import okio.IOException

/**
 * [CoreEncoder] that copies bytes from a [BufferedSource] into a [BufferedSink] using
 * [BufferedSource.peek] so the original source remains readable if a disk cache write does not
 * persist and the pipeline falls back to direct decoding.
 */
public class BufferedSourceEncoder : CoreEncoder<BufferedSource> {
    override fun encode(data: BufferedSource, sink: BufferedSink, options: CoreOptions): Boolean =
        try {
            sink.writeAll(data.peek())
            true
        } catch (e: IOException) {
            if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                CoreLogger.d(TAG, "Failed to encode BufferedSource", e)
            }
            false
        }

    private companion object {
        private const val TAG = "BufferedSourceEncoder"
    }
}

/** [CoreEncoder] that writes a [ByteArray] directly to a [BufferedSink]. */
public class ByteArrayEncoder : CoreEncoder<ByteArray> {
    override fun encode(data: ByteArray, sink: BufferedSink, options: CoreOptions): Boolean =
        try {
            sink.write(data)
            true
        } catch (e: IOException) {
            if (CoreLogger.isLoggable(TAG, CoreLogger.DEBUG)) {
                CoreLogger.d(TAG, "Failed to encode ByteArray", e)
            }
            false
        }

    private companion object {
        private const val TAG = "ByteArrayEncoder"
    }
}
