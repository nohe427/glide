package com.bumptech.glide.compose.resources

import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.cache.Sha256Digest
import com.bumptech.glide.core.request.target.CoreTarget
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getSystemResourceEnvironment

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
        val mainQualifiers = currentSystemDrawableResourceQualifiers()
        val mainEnv = getSystemResourceEnvironment()
        val mainModelKey = DrawableResourceModel(TestRes.drawable.test_raster).toKey()
        assertEquals(mainQualifiers, resolveQualifiersFromEnvironment(mainEnv))

        withContext(Dispatchers.Default) {
            val backgroundQualifiers = currentSystemDrawableResourceQualifiers()
            val backgroundEnv = getSystemResourceEnvironment()
            assertTrue(backgroundQualifiers.densityDpi in VALID_DPI_BUCKETS)
            assertEquals(mainEnv, backgroundEnv)
            assertEquals(mainQualifiers, backgroundQualifiers)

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
            assertEquals(mainModelKey, key)
            assertEquals(mainModelKey.hashCode(), key.hashCode())
            assertContentEquals(digestBytes(mainModelKey), digestBytes(key))

            val envOnlyOptions =
                CoreOptions().set(ComposeResourceOptions.RESOURCE_ENVIRONMENT, backgroundEnv)
            val envOnlyKey =
                assertIs<DrawableResourceKey>(
                    DrawableResourceModelLoader()
                        .buildLoadData(
                            model = TestRes.drawable.test_raster,
                            width = CoreTarget.SIZE_ORIGINAL,
                            height = CoreTarget.SIZE_ORIGINAL,
                            options = envOnlyOptions,
                        )
                        .sourceKey
                )
            assertEquals(mainQualifiers, envOnlyKey.qualifiers)
            assertContentEquals(digestBytes(mainModelKey), digestBytes(envOnlyKey))

            val nullQualifiersKey =
                DrawableResourceKey(
                    resource = TestRes.drawable.test_raster,
                    environment = backgroundEnv,
                    qualifiers = null,
                )
            assertEquals(mainModelKey, nullQualifiersKey)
            assertEquals(mainModelKey.hashCode(), nullQualifiersKey.hashCode())
            assertContentEquals(digestBytes(mainModelKey), digestBytes(nullQualifiersKey))
        }

        withContext(Dispatchers.IO) {
            val ioQualifiers = currentSystemDrawableResourceQualifiers()
            assertTrue(ioQualifiers.densityDpi in VALID_DPI_BUCKETS)
            assertEquals(mainQualifiers, ioQualifiers)
        }
    }

    @Test
    fun directAndWrapperLoadsShareDiskCacheKeyAcrossThreadsOnApple() = runTest {
        val core = createPlatformTestGlideCore()
        core.clearDiskCache()
        core.clearMemory()
        try {
            val directResult =
                core.execute(
                    ImageRequest.builder(TestRes.drawable.test_raster, PlatformImage::class)
                        .config {
                            override(CoreTarget.SIZE_ORIGINAL)
                            diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                        }
                        .build()
                )
            val directSuccess = assertIs<GlideResult.Success<PlatformImage>>(directResult)
            try {
                assertEquals(CoreDataSource.LOCAL, directSuccess.dataSource)
            } finally {
                directSuccess.release()
            }

            core.clearMemory()

            val mainModel = DrawableResourceModel(TestRes.drawable.test_raster)
            val wrapperResult =
                core.execute(
                    ImageRequest.builder(mainModel, PlatformImage::class)
                        .config {
                            override(CoreTarget.SIZE_ORIGINAL)
                            diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                        }
                        .build()
                )
            val wrapperSuccess = assertIs<GlideResult.Success<PlatformImage>>(wrapperResult)
            try {
                assertEquals(CoreDataSource.DATA_DISK_CACHE, wrapperSuccess.dataSource)
            } finally {
                wrapperSuccess.release()
            }
        } finally {
            core.clearDiskCache()
            core.shutdown()
        }
    }

    private fun digestBytes(key: DrawableResourceKey): ByteArray =
        Sha256Digest().also { key.updateDiskCacheKey(it) }.digest()

    private companion object {
        private val VALID_DPI_BUCKETS = setOf(120, 160, 240, 320, 480, 640)
    }
}
