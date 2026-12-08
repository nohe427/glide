package com.bumptech.glide.compose.resources

import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.withAndroidDefaults
import java.nio.file.Files
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ANDROID_ROBOLECTRIC_SDK])
class AndroidUriRoutingIntegrationTest : BaseUriRoutingIntegrationTest()

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ANDROID_ROBOLECTRIC_SDK])
class AndroidComposeResourceUriReaderTest {
    @Test
    fun androidUriReaderLoadsComposeResourcesWithSpacesAndAssets() = runTest {
        val tempRoot = Files.createTempDirectory("glide android spaces ")
        try {
            val bytes = TestRes.readBytes("drawable/test_raster.png")
            val resourceDir = tempRoot.resolve("my app/composeResources/sample/drawable")
            resourceDir.createDirectories()
            val imageFile = resourceDir.resolve("test_raster.png")
            imageFile.writeBytes(bytes)

            val reader = createDefaultComposeResourceUriReader()
            val encodedUri = imageFile.toUri().toString()
            val rawTripleSlashUri = "file://${imageFile.toAbsolutePath()}"
            val rawSingleSlashUri = "file:${imageFile.toAbsolutePath()}"

            assertContentEquals(bytes, reader.readUriBytes(encodedUri))
            assertContentEquals(bytes, reader.readUriBytes(rawTripleSlashUri))
            assertContentEquals(bytes, reader.readUriBytes(rawSingleSlashUri))

            val context = ApplicationProvider.getApplicationContext<android.content.Context>()
            val contextReader = AndroidComposeResourceUriReader(context)
            val assetUri =
                "file:///android_asset/composeResources/glide_test_resources/" +
                    "drawable/test_raster.png"
            assertContentEquals(bytes, contextReader.readUriBytes(assetUri))

            val core =
                GlideCore.builder()
                    .withAndroidDefaults(context)
                    .installComposeResources(context)
                    .build()
            try {
                for (uri in listOf(encodedUri, rawTripleSlashUri, rawSingleSlashUri)) {
                    val result =
                        core.execute(
                            ImageRequest.builder(uri, PlatformImage::class)
                                .config { override(CoreTarget.SIZE_ORIGINAL) }
                                .build()
                        )
                    val success = assertIs<GlideResult.Success<PlatformImage>>(result)
                    try {
                        assertEquals(CoreDataSource.LOCAL, success.dataSource)
                        assertEquals(RASTER_DIM, success.value.width)
                    } finally {
                        success.release()
                    }
                }
            } finally {
                core.clearDiskCache()
                core.shutdown()
            }
        } finally {
            tempRoot.toFile().deleteRecursively()
        }
    }

    @Test
    fun androidUriReaderLoadsJarComposeResourceWithSpacesAndRejectsHttpOrGeneralFile() = runTest {
        val tempRoot = Files.createTempDirectory("glide android jar spaces ")
        try {
            val bytes = TestRes.readBytes("drawable/test_raster.png")
            val jarDir = tempRoot.resolve("jar dir").also { it.createDirectories() }
            val jarPath = jarDir.resolve("resources.jar")
            JarOutputStream(Files.newOutputStream(jarPath)).use { jar ->
                jar.putNextEntry(JarEntry("composeResources/sample/drawable/test_raster.png"))
                jar.write(bytes)
                jar.closeEntry()
            }

            val reader = createDefaultComposeResourceUriReader()
            val encodedJarUri =
                "jar:${jarPath.toUri()}!/composeResources/sample/drawable/test_raster.png"
            val unencodedJarUri =
                "jar:file:${jarPath.toAbsolutePath()}!/composeResources/sample/drawable/test_raster.png"
            assertContentEquals(bytes, reader.readUriBytes(encodedJarUri))
            assertContentEquals(bytes, reader.readUriBytes(unencodedJarUri))

            assertFailsWith<IllegalArgumentException> {
                reader.readUriBytes("http://localhost/composeResources/sample/drawable/test.png")
            }
            assertFailsWith<IllegalArgumentException> {
                reader.readUriBytes("https://example.com/composeResources/sample/drawable/test.png")
            }
            assertFailsWith<IllegalArgumentException> {
                reader.readUriBytes("file:///tmp/my photos/image.png")
            }
        } finally {
            tempRoot.toFile().deleteRecursively()
        }
    }

    private companion object {
        private const val RASTER_DIM = 2
    }
}

private const val ANDROID_ROBOLECTRIC_SDK = 35
