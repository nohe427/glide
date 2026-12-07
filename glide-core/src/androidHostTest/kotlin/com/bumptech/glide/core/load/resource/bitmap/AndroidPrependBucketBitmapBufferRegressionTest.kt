package com.bumptech.glide.core.load.resource.bitmap

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withAndroidDefaults
import java.io.File
import kotlin.test.assertFalse
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AndroidPrependBucketBitmapBufferRegressionTest {
    @Test
    fun withAndroidDefaultsPreservesUnrewoundBufferAndRejectsMarkupPathsForPrependedDecoders() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val svgFile = File.createTempFile("android-svg-reg-", ".svg", context.cacheDir)
            svgFile.writeText("<svg width='10' height='10'/>")
            try {
                assertFalse(
                    CoreMarkupSniffer.handlesNonMarkupPath(svgFile.toOkioPath(), FileSystem.SYSTEM)
                )
                assertPrependedBucketBitmapDecodersPreserveBuffer(
                    GlideCore.Builder()
                        .withAndroidDefaults(
                            context = context,
                            diskCacheDirectoryName = "android_prepend_reg_${System.nanoTime()}",
                            registerMemoryPressureBridge = false,
                        )
                )
            } finally {
                svgFile.delete()
            }
        }
}
