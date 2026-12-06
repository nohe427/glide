package com.bumptech.glide.core.load.engine.cache

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.signature.CoreObjectKey
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AndroidDiskCacheFastPathTest {
    @Test
    fun androidDiskCacheExposesFilePathForZeroCopyMmapPfdAndImageDecoder() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cacheDirName = "fast_path_test_${System.nanoTime()}"
        val diskCache =
            createAndroidDiskCache(
                context = context,
                directoryName = cacheDirName,
                maxSize = CACHE_SIZE_BYTES,
                dispatcher = Dispatchers.Unconfined,
            )

        val pngBytes =
            createPngBytes(width = IMAGE_WIDTH, height = IMAGE_HEIGHT, color = Color.GREEN)
        val key = CoreObjectKey("fast-path-png")

        diskCache.put(key) { sink ->
            sink.write(pngBytes)
            true
        }

        val snapshot = diskCache.get(key)
        assertNotNull(snapshot)
        snapshot!!.use { snap ->
            val filePath = snap.filePath
            assertNotNull("FileSystem.SYSTEM disk cache must expose Snapshot.filePath", filePath)
            val file = filePath!!.toFile()
            assertTrue(file.isFile)
            assertEquals(pngBytes.size.toLong(), file.length())

            // 1. Zero-copy mmap via Snapshot & Path.
            val mapped = AndroidDiskCacheFileFastPath.mmapSnapshot(snap)
            assertNotNull(mapped)
            val mappedBytes = ByteArray(mapped!!.remaining())
            mapped.get(mappedBytes)
            assertArrayEquals(pngBytes, mappedBytes)

            // 2. Zero-copy ParcelFileDescriptor.
            val pfd = AndroidDiskCacheFileFastPath.openParcelFileDescriptor(snap)
            assertNotNull(pfd)
            pfd!!.use { descriptor ->
                val pfdBytes = FileInputStream(descriptor.fileDescriptor).use { it.readBytes() }
                assertArrayEquals(pngBytes, pfdBytes)
            }

            // 3. Zero-copy API 28+ ImageDecoder.Source (Robolectric pinned to SDK 34).
            val source = AndroidDiskCacheFileFastPath.createImageDecoderSource(snap)
            assertNotNull(source)
            val decoded = ImageDecoder.decodeBitmap(source!!)
            assertEquals(IMAGE_WIDTH, decoded.width)
            assertEquals(IMAGE_HEIGHT, decoded.height)
            decoded.recycle()
        }

        diskCache.clear()
    }

    @Test
    fun mmapFileRejectsEmptyAndMissingFiles() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val emptyFile = File(context.cacheDir, "empty_${System.nanoTime()}.bin")
        emptyFile.writeBytes(ByteArray(0))
        try {
            assertThrows(IOException::class.java) {
                AndroidDiskCacheFileFastPath.mmapFile(emptyFile)
            }
        } finally {
            emptyFile.delete()
        }

        val missingFile = File(context.cacheDir, "missing_${System.nanoTime()}.bin")
        assertThrows(IOException::class.java) { AndroidDiskCacheFileFastPath.mmapFile(missingFile) }
    }

    @Test
    fun openParcelFileDescriptorSupportsExplicitMode() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempFile = File(context.cacheDir, "pfd_${System.nanoTime()}.bin")
        val payload = "zero-copy-pfd".encodeToByteArray()
        tempFile.writeBytes(payload)
        try {
            val pfd =
                AndroidDiskCacheFileFastPath.openParcelFileDescriptor(
                    path = tempFile.toOkioPath(),
                    mode = ParcelFileDescriptor.MODE_READ_ONLY,
                )
            pfd.use { descriptor ->
                val read = FileInputStream(descriptor.fileDescriptor).use { it.readBytes() }
                assertArrayEquals(payload, read)
            }
        } finally {
            tempFile.delete()
        }
    }

    private fun createPngBytes(width: Int, height: Int, color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private companion object {
        private const val CACHE_SIZE_BYTES = 4L * 1024L * 1024L
        private const val IMAGE_WIDTH = 8
        private const val IMAGE_HEIGHT = 6
        private const val PNG_QUALITY = 100
    }
}
