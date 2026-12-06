package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath

/** Default JVM disk cache directory name under `java.io.tmpdir`. */
public const val DEFAULT_JVM_DISK_CACHE_DIR: String = "glide-disk-cache"

/** Default JVM disk cache capacity (250 MiB), matching Glide's `DiskCache.Factory`. */
public const val DEFAULT_JVM_DISK_CACHE_SIZE: Long = 250L * 1024L * 1024L

/** Returns the default JVM disk cache directory located under `java.io.tmpdir / directoryName`. */
public fun defaultJvmCacheDir(directoryName: String = DEFAULT_JVM_DISK_CACHE_DIR): Path =
    File(System.getProperty("java.io.tmpdir")).toOkioPath() / directoryName

/**
 * Creates a filesystem-backed [CoreDiskCache] rooted at [directory] over [FileSystem.SYSTEM].
 *
 * Returned [CoreDiskCache.Snapshot]s expose a non-null [CoreDiskCache.Snapshot.filePath] enabling
 * zero-copy direct file decoding and [mmapFile] reads.
 */
public fun createJvmDiskCache(
    directory: Path = defaultJvmCacheDir(),
    maxSize: Long = DEFAULT_JVM_DISK_CACHE_SIZE,
    dispatcher: CoroutineDispatcher = GlideDispatchers.default().diskDispatcher,
): CoreDiskCache =
    CoreDiskLruCacheWrapper(
        fileSystem = FileSystem.SYSTEM,
        directory = directory,
        maxSize = maxSize,
        dispatcher = dispatcher,
    )
