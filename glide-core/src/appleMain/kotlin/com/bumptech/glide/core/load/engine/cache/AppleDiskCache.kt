package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import kotlinx.coroutines.CoroutineDispatcher
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUserDomainMask

/** Default Apple disk cache directory name under `NSCachesDirectory`. */
public const val DEFAULT_APPLE_DISK_CACHE_DIR: String = "glide-disk-cache"

/** Default Apple disk cache capacity (250 MiB), matching Glide's `DiskCache.Factory`. */
public const val DEFAULT_APPLE_DISK_CACHE_SIZE: Long = 250L * 1024L * 1024L

/**
 * Returns the default Apple disk cache directory located under `NSCachesDirectory / directoryName`
 * via [NSSearchPathForDirectoriesInDomains], falling back to `NSTemporaryDirectory() /
 * directoryName` if no user caches directory is returned.
 */
public fun defaultAppleCacheDir(directoryName: String = DEFAULT_APPLE_DISK_CACHE_DIR): Path {
    val directories =
        NSSearchPathForDirectoriesInDomains(
            directory = NSCachesDirectory,
            domainMask = NSUserDomainMask,
            expandTilde = true,
        )
    val baseDir =
        (directories.firstOrNull() as? String)?.takeIf { it.isNotEmpty() } ?: NSTemporaryDirectory()
    return baseDir.toPath() / directoryName
}

/**
 * Creates a filesystem-backed [CoreDiskCache] rooted at [directory] over [FileSystem.SYSTEM].
 *
 * Returned [CoreDiskCache.Snapshot]s expose a non-null [CoreDiskCache.Snapshot.filePath] enabling
 * zero-copy `CGImageSourceCreateWithURL` decoding.
 */
public fun createAppleDiskCache(
    directory: Path = defaultAppleCacheDir(),
    maxSize: Long = DEFAULT_APPLE_DISK_CACHE_SIZE,
    dispatcher: CoroutineDispatcher = GlideDispatchers.default().diskDispatcher,
): CoreDiskCache =
    CoreDiskLruCacheWrapper(
        fileSystem = FileSystem.SYSTEM,
        directory = directory,
        maxSize = maxSize,
        dispatcher = dispatcher,
    )
