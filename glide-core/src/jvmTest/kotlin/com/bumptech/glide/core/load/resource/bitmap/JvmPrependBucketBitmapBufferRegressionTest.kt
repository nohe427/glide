package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withJvmDefaults
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path.Companion.toOkioPath

class JvmPrependBucketBitmapBufferRegressionTest {
    @Test
    fun withJvmDefaultsPreservesUnrewoundBufferAndRejectsMarkupPathsForPrependedDecoders() =
        runBlocking {
            val tempDir = Files.createTempDirectory("glide-jvm-buf-reg-").toFile()
            val svgFile = File(tempDir, "sample.svg")
            svgFile.writeText("<svg width='10' height='10'/>")
            try {
                assertFalse(
                    CoreMarkupSniffer.handlesNonMarkupPath(svgFile.toOkioPath(), FileSystem.SYSTEM)
                )
                assertPrependedBucketBitmapDecodersPreserveBuffer(
                    GlideCore.Builder()
                        .withJvmDefaults(cacheDirectory = File(tempDir, "cache").toOkioPath())
                )
            } finally {
                tempDir.deleteRecursively()
            }
        }
}
