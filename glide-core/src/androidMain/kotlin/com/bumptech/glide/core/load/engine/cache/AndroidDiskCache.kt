package com.bumptech.glide.core.load.engine.cache

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageDecoder
import android.os.Build
import android.os.ParcelFileDescriptor
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.CoroutineDispatcher
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath

/** Default Android disk cache directory name under [Context.getCacheDir]. */
public const val DEFAULT_ANDROID_DISK_CACHE_DIR: String = "image_manager_disk_cache"

/** Default Android disk cache capacity (250 MiB), matching Glide's `DiskCache.Factory`. */
public const val DEFAULT_ANDROID_DISK_CACHE_SIZE: Long = 250L * 1024L * 1024L

/**
 * Creates a filesystem-backed [CoreDiskCache] rooted at `(context.applicationContext ?:
 * context).cacheDir / directoryName` over [FileSystem.SYSTEM].
 *
 * Returned [CoreDiskCache.Snapshot]s expose a non-null [CoreDiskCache.Snapshot.filePath]
 * convertible via [Path.toFile] for zero-copy [mmapFile], [ParcelFileDescriptor], and
 * [ImageDecoder] reads.
 */
public fun createAndroidDiskCache(
    context: Context,
    directoryName: String = DEFAULT_ANDROID_DISK_CACHE_DIR,
    maxSize: Long = DEFAULT_ANDROID_DISK_CACHE_SIZE,
    dispatcher: CoroutineDispatcher = GlideDispatchers.default().diskDispatcher,
): CoreDiskCache {
    val baseContext = context.applicationContext ?: context
    val directory = baseContext.cacheDir.toOkioPath() / directoryName
    return CoreDiskLruCacheWrapper(
        fileSystem = FileSystem.SYSTEM,
        directory = directory,
        maxSize = maxSize,
        dispatcher = dispatcher,
    )
}

/**
 * Zero-copy Android file fast paths over local filesystem [CoreDiskCache.Snapshot]s and [Path]s.
 *
 * Avoids copying disk-cache streams onto the JVM heap by opening [ByteBuffer] mmaps,
 * [ParcelFileDescriptor]s, and API 28+ [ImageDecoder.Source] handles directly from
 * [CoreDiskCache.Snapshot.filePath].
 */
public object AndroidDiskCacheFileFastPath {
    /** Memory-maps [file] read-only into a [ByteBuffer] with zero heap copies. */
    public fun mmapFile(file: File): ByteBuffer =
        com.bumptech.glide.core.load.engine.cache.mmapFile(file)

    /** Memory-maps [path] read-only into a [ByteBuffer] with zero heap copies. */
    public fun mmapFile(path: Path): ByteBuffer =
        com.bumptech.glide.core.load.engine.cache.mmapFile(path)

    /**
     * Memory-maps [snapshot] via [CoreDiskCache.Snapshot.filePath] with zero heap copies, or
     * returns `null` if [snapshot] is not backed by a local filesystem path.
     */
    public fun mmapSnapshot(snapshot: CoreDiskCache.Snapshot): ByteBuffer? = snapshot.mmap()

    /**
     * Opens a [ParcelFileDescriptor] directly on [path] with zero byte copies.
     *
     * Callers are responsible for closing the returned [ParcelFileDescriptor].
     */
    public fun openParcelFileDescriptor(
        path: Path,
        mode: Int = ParcelFileDescriptor.MODE_READ_ONLY,
    ): ParcelFileDescriptor = ParcelFileDescriptor.open(path.toFile(), mode)

    /**
     * Opens a [ParcelFileDescriptor] directly on [snapshot]'s [CoreDiskCache.Snapshot.filePath]
     * with zero byte copies, or returns `null` when [snapshot] has no local filesystem path.
     */
    public fun openParcelFileDescriptor(
        snapshot: CoreDiskCache.Snapshot,
        mode: Int = ParcelFileDescriptor.MODE_READ_ONLY,
    ): ParcelFileDescriptor? = snapshot.filePath?.let { openParcelFileDescriptor(it, mode) }

    /**
     * Creates an API 28+ [ImageDecoder.Source] directly from [path] with zero byte copies, or
     * returns `null` on Android API levels below 28 (Android P).
     */
    @SuppressLint("NewApi")
    public fun createImageDecoderSource(path: Path): ImageDecoder.Source? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Api28ImageDecoderSource.create(path.toFile())
        } else {
            null
        }

    /**
     * Creates an API 28+ [ImageDecoder.Source] directly from [snapshot]'s
     * [CoreDiskCache.Snapshot.filePath] with zero byte copies, or returns `null` when [snapshot]
     * has no local filesystem path or when running below Android API 28 (Android P).
     */
    @SuppressLint("NewApi")
    public fun createImageDecoderSource(snapshot: CoreDiskCache.Snapshot): ImageDecoder.Source? =
        snapshot.filePath?.let(::createImageDecoderSource)

    @SuppressLint("NewApi")
    private object Api28ImageDecoderSource {
        fun create(file: File): ImageDecoder.Source = ImageDecoder.createSource(file)
    }
}
