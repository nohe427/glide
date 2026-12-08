package com.bumptech.glide.parity

import java.io.File
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import okio.FileSystem
import okio.IOException
import okio.Path.Companion.toOkioPath

private const val BACKOFF_MULTIPLIER = 2
private val DELETE_RETRY_TIMEOUT = 5.seconds
private val INITIAL_DELETE_BACKOFF = 10.milliseconds
private val MAX_DELETE_BACKOFF = 100.milliseconds

/**
 * Deletes [cacheDir] recursively, retrying transient `IOException` failures (such as POSIX
 * `ENOTEMPTY`) with bounded backoff while background disk-cache workers finish shutting down.
 */
internal fun deleteTempCacheDirWithRetry(cacheDir: File) {
    val path = cacheDir.toOkioPath()
    val mark = TimeSource.Monotonic.markNow()
    var backoff = INITIAL_DELETE_BACKOFF
    while (true) {
        try {
            FileSystem.SYSTEM.deleteRecursively(path, mustExist = false)
            return
        } catch (e: IOException) {
            if (!FileSystem.SYSTEM.exists(path)) {
                return
            }
            if (mark.elapsedNow() >= DELETE_RETRY_TIMEOUT) {
                throw e
            }
            try {
                Thread.sleep(backoff.inWholeMilliseconds)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw e
            }
            backoff = (backoff * BACKOFF_MULTIPLIER).coerceAtMost(MAX_DELETE_BACKOFF)
        }
    }
}
