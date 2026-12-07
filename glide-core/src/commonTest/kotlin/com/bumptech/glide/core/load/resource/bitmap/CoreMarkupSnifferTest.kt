@file:OptIn(ExperimentalCoroutinesApi::class)
@file:Suppress("MagicNumber")

package com.bumptech.glide.core.load.resource.bitmap

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.load.resource.transcode.CoreResourceTranscoder
import com.bumptech.glide.core.registry.MutableTypeHierarchy
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import okio.Buffer
import okio.BufferedSource

class CoreMarkupSnifferTest {
    @Test
    fun looksLikeMarkupDocumentSniffsXmlSvgHtmlAndPreservesRasterAndEmptyInputs() {
        assertFalse(CoreMarkupSniffer.handlesNonMarkupBytes(ByteArray(0)))
        assertFalse(CoreMarkupSniffer.handlesNonMarkupSource(Buffer()))

        val markupPayloads =
            listOf(
                "<svg width='12' height='12'/>".encodeToByteArray(),
                "  \n\t<?xml version='1.0'?><svg/>".encodeToByteArray(),
                byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
                    "<vector xmlns:android='http://schemas.android.com/apk/res/android'/>"
                        .encodeToByteArray(),
                "<!DOCTYPE html><html></html>".encodeToByteArray(),
            )
        for (payload in markupPayloads) {
            assertTrue(CoreMarkupSniffer.looksLikeMarkupDocument(payload))
            assertFalse(CoreMarkupSniffer.handlesNonMarkupBytes(payload))

            val buf = Buffer().write(payload)
            assertFalse(CoreMarkupSniffer.handlesNonMarkupSource(buf))
            // Sniffing must never drain the BufferedSource.
            assertEquals(payload.size.toLong(), buf.size)
        }

        val rasterPrefix = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        assertFalse(CoreMarkupSniffer.looksLikeMarkupDocument(rasterPrefix))
        assertTrue(CoreMarkupSniffer.handlesNonMarkupBytes(rasterPrefix))
        val rasterBuf = Buffer().write(rasterPrefix)
        assertTrue(CoreMarkupSniffer.handlesNonMarkupSource(rasterBuf))
        assertEquals(rasterPrefix.size.toLong(), rasterBuf.size)
    }
}

internal suspend fun assertPrependedBucketBitmapDecodersPreserveBuffer(
    coreBuilder: GlideCore.Builder
) {
    val core =
        coreBuilder
            .components {
                (typeHierarchy as? MutableTypeHierarchy)?.registerSubtype(
                    CustomRegressionImage::class,
                    PlatformImage::class,
                )
                prepend(CustomBufferModel::class, BufferedSource::class, CustomBufferLoaderFactory)
                prepend(
                    CoreRegistry.BUCKET_BITMAP,
                    BufferedSource::class,
                    CustomDoc::class,
                    CustomDocBufferedSourceDecoder,
                )
                prepend(
                    CoreRegistry.BUCKET_BITMAP,
                    ByteArray::class,
                    CustomDoc::class,
                    CustomDocByteArrayDecoder,
                )
                register(CustomDoc::class, PlatformImage::class, CustomDocToPlatformImageTranscoder)
            }
            .build()
    try {
        val svgPayload = "<svg width='16' height='16'/>".encodeToByteArray()
        val bomXmlPayload =
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
                "  <?xml version='1.0'?><svg/>".encodeToByteArray()
        val nonMarkupCustomPayload = "CUST_MAGIC_DATA".encodeToByteArray()

        for (payload in listOf(svgPayload, bomXmlPayload, nonMarkupCustomPayload)) {
            val fromUnrewoundBuffer =
                core.execute(
                    ImageRequest.Builder(CustomBufferModel(payload), PlatformImage::class).build()
                )
            val bufSuccess = assertIs<GlideResult.Success<PlatformImage>>(fromUnrewoundBuffer)
            try {
                assertEquals(CoreDataSource.LOCAL, bufSuccess.dataSource)
                val img = assertIs<CustomRegressionImage>(bufSuccess.value)
                assertEquals(payload.size, img.payloadSize)
            } finally {
                bufSuccess.release()
            }

            val fromBytes =
                core.execute(ImageRequest.Builder(payload, PlatformImage::class).build())
            val bytesSuccess = assertIs<GlideResult.Success<PlatformImage>>(fromBytes)
            try {
                assertEquals(CoreDataSource.LOCAL, bytesSuccess.dataSource)
                val img = assertIs<CustomRegressionImage>(bytesSuccess.value)
                assertEquals(payload.size, img.payloadSize)
            } finally {
                bytesSuccess.release()
            }
        }
    } finally {
        core.clearDiskCache()
        core.shutdown()
    }
}

private class CustomBufferModel(val bytes: ByteArray) {
    override fun equals(other: Any?): Boolean =
        other is CustomBufferModel && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()
}

private data class CustomDoc(val bytes: ByteArray) {
    override fun equals(other: Any?): Boolean =
        other is CustomDoc && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()
}

private class CustomRegressionImage(val payloadSize: Int) : PlatformImage {
    override val width: Int = 16
    override val height: Int = 16
    override val byteSize: Int = 1024
}

private object CustomBufferLoaderFactory :
    CoreModelLoaderFactory<CustomBufferModel, BufferedSource> {
    override fun build(
        multiFactory: CoreMultiModelLoaderFactory
    ): CoreModelLoader<CustomBufferModel, BufferedSource> =
        object : CoreModelLoader<CustomBufferModel, BufferedSource> {
            override fun handles(model: CustomBufferModel): Boolean = true

            override fun buildLoadData(
                model: CustomBufferModel,
                width: Int,
                height: Int,
                options: CoreOptions,
            ): CoreModelLoader.LoadData<BufferedSource> =
                CoreModelLoader.LoadData(
                    sourceKey = CoreObjectKey(model),
                    fetcher =
                        object : CoreDataFetcher<BufferedSource> {
                            override val dataClass: KClass<BufferedSource> = BufferedSource::class
                            override val dataSource: CoreDataSource = CoreDataSource.LOCAL

                            override fun loadData(
                                priority: CorePriority,
                                callback: CoreDataFetcher.DataCallback<in BufferedSource>,
                            ) {
                                callback.onDataReady(Buffer().write(model.bytes))
                            }

                            override fun cleanup() = Unit

                            override fun cancel() = Unit
                        },
                )
        }

    override fun teardown() = Unit
}

private object CustomDocBufferedSourceDecoder : CoreResourceDecoder<BufferedSource, CustomDoc> {
    override fun handles(source: BufferedSource, options: CoreOptions): Boolean {
        val prefix = source.peek().readUtf8()
        return prefix.contains("<svg") || prefix.startsWith("CUST_MAGIC")
    }

    override fun decode(
        source: BufferedSource,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<CustomDoc> {
        val bytes = source.readByteArray()
        return CustomDocResource(CustomDoc(bytes))
    }
}

private object CustomDocByteArrayDecoder : CoreResourceDecoder<ByteArray, CustomDoc> {
    override fun handles(source: ByteArray, options: CoreOptions): Boolean {
        val text = source.decodeToString()
        return text.contains("<svg") || text.startsWith("CUST_MAGIC")
    }

    override fun decode(
        source: ByteArray,
        width: Int,
        height: Int,
        options: CoreOptions,
    ): CoreResource<CustomDoc> = CustomDocResource(CustomDoc(source))
}

private class CustomDocResource(private val doc: CustomDoc) : CoreResource<CustomDoc> {
    override val resourceClass: KClass<CustomDoc> = CustomDoc::class
    override val size: Int = doc.bytes.size

    override fun get(): CustomDoc = doc

    override fun recycle() = Unit
}

private object CustomDocToPlatformImageTranscoder :
    CoreResourceTranscoder<CustomDoc, PlatformImage> {
    override fun transcode(
        toTranscode: CoreResource<CustomDoc>,
        options: CoreOptions,
    ): CoreResource<PlatformImage> {
        val image = CustomRegressionImage(toTranscode.get().bytes.size)
        return object : CoreResource<PlatformImage> {
            override val resourceClass: KClass<PlatformImage> = PlatformImage::class
            override val size: Int = image.byteSize

            override fun get(): PlatformImage = image

            override fun recycle() = Unit
        }
    }
}
