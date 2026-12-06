package com.bumptech.glide.core.load.engine.cache

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import okio.Path

/**
 * Memory-maps [file] read-only into a [ByteBuffer] without copying stream bytes onto the heap,
 * matching `ByteBufferUtil.fromFile` (`#2240` > `Int.MAX_VALUE` check and `b/67710449` 0-byte empty
 * file check).
 *
 * @throws IOException if [file] does not exist, is empty, exceeds [Int.MAX_VALUE] bytes, or cannot
 *   be mapped.
 */
public fun mmapFile(file: File): ByteBuffer {
    var raf: RandomAccessFile? = null
    var channel: FileChannel? = null
    try {
        val fileLength = file.length()
        if (fileLength > Int.MAX_VALUE) {
            throw IOException("File too large to map into memory")
        }
        if (fileLength == 0L) {
            throw IOException("File unsuitable for memory mapping")
        }
        raf = RandomAccessFile(file, "r")
        channel = raf.channel
        return channel.map(FileChannel.MapMode.READ_ONLY, 0L, fileLength).load()
    } finally {
        if (channel != null) {
            try {
                channel.close()
            } catch (_: IOException) {
                // Best-effort close.
            }
        }
        if (raf != null) {
            try {
                raf.close()
            } catch (_: IOException) {
                // Best-effort close.
            }
        }
    }
}

/**
 * Memory-maps the local filesystem [path] read-only into a [ByteBuffer] with zero heap stream
 * copies.
 */
public fun mmapFile(path: Path): ByteBuffer = mmapFile(path.toFile())

/**
 * Memory-maps this [CoreDiskCache.Snapshot] via [CoreDiskCache.Snapshot.filePath] with zero byte
 * copies, or returns `null` when this snapshot is not backed by a local filesystem file.
 */
public fun CoreDiskCache.Snapshot.mmap(): ByteBuffer? = filePath?.let(::mmapFile)
