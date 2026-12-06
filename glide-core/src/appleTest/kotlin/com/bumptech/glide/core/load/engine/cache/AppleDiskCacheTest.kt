package com.bumptech.glide.core.load.engine.cache

import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.use
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import platform.Foundation.NSUserDomainMask

class AppleDiskCacheTest {
    @Test
    fun defaultAppleCacheDirResolvesUnderNsCachesDirectory() {
        val cachesDirs =
            NSSearchPathForDirectoriesInDomains(
                directory = NSCachesDirectory,
                domainMask = NSUserDomainMask,
                expandTilde = true,
            )
        val expectedBase = cachesDirs.firstOrNull() as? String
        val resolved = defaultAppleCacheDir("custom-glide-cache")
        if (!expectedBase.isNullOrEmpty()) {
            assertEquals(expectedBase.toPath() / "custom-glide-cache", resolved)
        } else {
            assertEquals("custom-glide-cache", resolved.name)
        }
    }

    @Test
    fun createAppleDiskCacheRoundTripsEntriesAndExposesFilePath() = runTest {
        val tempDir = NSTemporaryDirectory().toPath() / "glide-apple-cache-${NSUUID().UUIDString}"
        try {
            val cache = createAppleDiskCache(directory = tempDir, maxSize = MAX_CACHE_BYTES)
            val key = CoreObjectKey("apple-disk-cache-key")
            val payload = "apple-disk-cache-payload".encodeToByteArray()

            cache.put(key) { sink ->
                sink.write(payload)
                true
            }

            val snapshot = assertNotNull(cache.get(key))
            snapshot.use { snap ->
                val filePath = assertNotNull(snap.filePath)
                assertTrue(FileSystem.SYSTEM.exists(filePath))
                val readBytes = snap.openSource().use { it.readByteArray() }
                assertEquals(payload.decodeToString(), readBytes.decodeToString())
            }

            cache.clear()
            assertNull(cache.get(key))
        } finally {
            FileSystem.SYSTEM.deleteRecursively(tempDir, mustExist = false)
        }
    }

    private companion object {
        private const val MAX_CACHE_BYTES = 1024L * 1024L
    }
}
