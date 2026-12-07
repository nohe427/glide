@file:OptIn(ExperimentalCoroutinesApi::class)

package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withAppleDefaults
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath

class ApplePrependBucketBitmapBufferRegressionTest {
    @Test
    fun withAppleDefaultsPreservesUnrewoundBufferAndRejectsMarkupPathsForPrependedDecoders() =
        runTest {
            val suffix = Random.nextLong().toString().trimStart('-')
            val baseDir =
                "${FileSystem.SYSTEM_TEMPORARY_DIRECTORY}/glide_apple_reg_$suffix".toPath()
            FileSystem.SYSTEM.createDirectories(baseDir)
            val svgPath = "$baseDir/sample.svg".toPath()
            FileSystem.SYSTEM.write(svgPath) { writeUtf8("<svg width='10' height='10'/>") }
            try {
                assertFalse(CoreMarkupSniffer.handlesNonMarkupPath(svgPath, FileSystem.SYSTEM))
                assertPrependedBucketBitmapDecodersPreserveBuffer(
                    GlideCore.Builder()
                        .withAppleDefaults(cacheDirectory = "$baseDir/cache".toPath())
                )
            } finally {
                FileSystem.SYSTEM.deleteRecursively(baseDir)
            }
        }
}
