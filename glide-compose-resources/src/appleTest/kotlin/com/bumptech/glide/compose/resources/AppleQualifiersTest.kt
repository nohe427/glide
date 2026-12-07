package com.bumptech.glide.compose.resources

import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.request.target.CoreTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

class AppleQualifiersTest {
    @Test
    fun systemQualifiersAndDirectModelConstructorResolveWithoutApplicationHost() {
        val systemQualifiers = currentSystemDrawableResourceQualifiers()
        assertTrue(systemQualifiers.densityDpi in VALID_DPI_BUCKETS)
        assertTrue(systemQualifiers.canonicalKey().isNotBlank())

        val directModel = DrawableResourceModel(TestRes.drawable.test_raster)
        assertEquals(systemQualifiers, directModel.qualifiers)
    }

    @Test
    fun systemQualifiersAndModelLoaderFallbackWorkOffMainThread() = runTest {
        withContext(Dispatchers.Default) {
            val backgroundQualifiers = currentSystemDrawableResourceQualifiers()
            assertTrue(backgroundQualifiers.densityDpi in VALID_DPI_BUCKETS)

            val loadData =
                DrawableResourceModelLoader()
                    .buildLoadData(
                        model = TestRes.drawable.test_raster,
                        width = CoreTarget.SIZE_ORIGINAL,
                        height = CoreTarget.SIZE_ORIGINAL,
                        options = CoreOptions(),
                    )
            val key = assertIs<DrawableResourceKey>(loadData.sourceKey)
            assertEquals(backgroundQualifiers, key.qualifiers)
        }

        withContext(Dispatchers.IO) {
            val ioQualifiers = currentSystemDrawableResourceQualifiers()
            assertTrue(ioQualifiers.densityDpi in VALID_DPI_BUCKETS)
        }
    }

    private companion object {
        private val VALID_DPI_BUCKETS = setOf(120, 160, 240, 320, 480, 640)
    }
}
