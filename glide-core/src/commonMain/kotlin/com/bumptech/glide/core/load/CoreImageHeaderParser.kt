package com.bumptech.glide.core.load

import com.bumptech.glide.core.load.engine.bitmap_recycle.CoreLruArrayPool
import okio.BufferedSource

/** Multiplatform interface for sniffing image formats, EXIF orientations, and JPEG MPF metadata. */
public interface CoreImageHeaderParser {
    /** Sniffs and returns the [CoreImageType] from [data]. */
    public fun getType(data: ByteArray): CoreImageType

    /** Sniffs and returns the [CoreImageType] from [source]. */
    public fun getType(source: BufferedSource): CoreImageType

    /**
     * Parses the EXIF orientation from [data] using [arrayPool] for temporary buffers.
     *
     * @return The EXIF orientation tag value if present, or [UNKNOWN_ORIENTATION] (`-1`) if the
     *   header could not be parsed or does not contain an orientation.
     */
    public fun getOrientation(data: ByteArray, arrayPool: CoreLruArrayPool): Int

    /**
     * Parses the EXIF orientation from [source] using [arrayPool] for temporary buffers.
     *
     * @return The EXIF orientation tag value if present, or [UNKNOWN_ORIENTATION] (`-1`) if the
     *   header could not be parsed or does not contain an orientation.
     */
    public fun getOrientation(source: BufferedSource, arrayPool: CoreLruArrayPool): Int

    /**
     * Returns whether [data] is a JPEG containing Multi-Picture Format (MPF) APP2 metadata (used
     * for Ultra HDR Gainmaps).
     */
    public fun hasJpegMpf(data: ByteArray, arrayPool: CoreLruArrayPool): Boolean

    /**
     * Returns whether [source] is a JPEG containing Multi-Picture Format (MPF) APP2 metadata (used
     * for Ultra HDR Gainmaps).
     */
    public fun hasJpegMpf(source: BufferedSource, arrayPool: CoreLruArrayPool): Boolean

    public companion object {
        /**
         * Constant indicating we were unable to parse the orientation from the image either because
         * no EXIF segment containing orientation data existed, or because reading the segment
         * failed.
         */
        public const val UNKNOWN_ORIENTATION: Int = -1
    }
}
