package com.bumptech.glide.compose.resources

import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.request.target.CoreTarget
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath

class AppleUriRoutingIntegrationTest : BaseUriRoutingIntegrationTest()

class AppleComposeResourceUriReaderTest {
    @Test
    fun appleUriReaderLoadsComposeFileUrisWithSpacesAndRejectsHttpOrGeneralFile() = runTest {
        val bytes = TestRes.readBytes("drawable/test_raster.png")
        val fs = FileSystem.SYSTEM
        val tempRoot =
            (FileSystem.SYSTEM_TEMPORARY_DIRECTORY.toString() + "/glide_apple_spaces_test").toPath()
        val resourceDir = tempRoot / "my app" / "composeResources" / "sample" / "drawable"
        val imagePath = resourceDir / "test_raster.png"
        fs.createDirectories(resourceDir)
        fs.write(imagePath) { write(bytes) }
        try {
            val reader = createDefaultComposeResourceUriReader()
            val unencodedUri = "file://$imagePath"
            val encodedUri = "file://${imagePath.toString().replace(" ", "%20")}"

            assertContentEquals(bytes, reader.readUriBytes(unencodedUri))
            assertContentEquals(bytes, reader.readUriBytes(encodedUri))

            val core = createPlatformTestGlideCore()
            try {
                for (uri in listOf(unencodedUri, encodedUri)) {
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
            fs.deleteRecursively(tempRoot)
        }
    }

    private companion object {
        private const val RASTER_DIM = 2
    }
}
