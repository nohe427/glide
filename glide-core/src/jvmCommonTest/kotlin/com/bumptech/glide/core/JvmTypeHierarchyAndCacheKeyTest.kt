package com.bumptech.glide.core

import com.bumptech.glide.core.load.CoreEncoder
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.CoreResourceCacheKey
import com.bumptech.glide.core.load.engine.cache.Sha256Digest
import com.bumptech.glide.core.registry.JvmTypeHierarchy
import com.bumptech.glide.core.registry.createDefaultTypeHierarchy
import com.bumptech.glide.core.signature.CoreObjectKey
import com.bumptech.glide.core.util.registerStableTypeKey
import com.bumptech.glide.core.util.stableTypeCacheKey
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import okio.BufferedSink

public class JvmTypeHierarchyAndCacheKeyTest {
    private interface CustomJavaInterface

    private open class CustomJavaBase : CustomJavaInterface

    private class CustomJavaSub : CustomJavaBase()

    private class MarkerTransform(private val id: String) : CoreTransformation<String> {
        override fun transform(
            resource: CoreResource<String>,
            outWidth: Int,
            outHeight: Int,
        ): CoreResource<String> = resource

        override fun updateDiskCacheKey(digest: KeyDigest) {
            digest.updateUtf8(id)
        }

        override fun equals(other: Any?): Boolean = other is MarkerTransform && id == other.id

        override fun hashCode(): Int = id.hashCode()
    }

    @Test
    public fun jvmTypeHierarchyPreservesOpenWorldJavaInheritanceAndAnonymousSubclasses() {
        val defaultHierarchy = createDefaultTypeHierarchy()
        assertTrue(defaultHierarchy is JvmTypeHierarchy)

        // Open-world JDK types without any manual registration
        assertTrue(
            defaultHierarchy.isAssignableFrom(InputStream::class, ByteArrayInputStream::class)
        )
        assertTrue(
            defaultHierarchy.isAssignableFrom(
                InputStream::class.java,
                ByteArrayInputStream::class.java,
            )
        )
        assertFalse(
            defaultHierarchy.isAssignableFrom(ByteArrayInputStream::class, InputStream::class)
        )

        // Arbitrary user interfaces, subclasses, and anonymous classes
        val anonymous = object : CustomJavaBase() {}
        assertTrue(
            defaultHierarchy.isAssignableFrom(CustomJavaInterface::class, CustomJavaSub::class)
        )
        assertTrue(defaultHierarchy.isAssignableFrom(CustomJavaInterface::class, anonymous::class))
        assertTrue(defaultHierarchy.isAssignableFrom(CustomJavaBase::class, anonymous::class))
        assertFalse(defaultHierarchy.isAssignableFrom(CustomJavaSub::class, anonymous::class))
    }

    @Test
    public fun stableTypeCacheKeyMatchesJavaClassGetNameExactlyOnJvm() {
        val classes: List<KClass<*>> =
            listOf(
                String::class,
                Any::class,
                ByteArray::class,
                Array<String>::class,
                Int::class,
                CustomJavaSub::class,
                InputStream::class,
            )
        for (kClass in classes) {
            assertEquals(kClass.java.name, kClass.stableTypeCacheKey())
        }

        // registerStableTypeKey is a documented no-op on JVM to prevent disk-cache key drift
        registerStableTypeKey(CustomJavaSub::class, "ignored.on.jvm")
        assertEquals(CustomJavaSub::class.java.name, CustomJavaSub::class.stableTypeCacheKey())
    }

    @Test
    public fun resourceCacheKeyMatchesGlide5010ResourceCacheKeyByteForByte() {
        assertResourceCacheKeyParity(transformId = "com.example.CircleCrop.1")
        assertResourceCacheKeyParity(transformId = null)
    }

    private fun assertResourceCacheKeyParity(transformId: String?) {
        val sourceKeyString = "https://example.com/photo.jpg"
        val signatureString = "v5-signature"
        val optionKeyName = "com.example.quality"
        val optionValue = "high"
        val width = 1080
        val height = 720
        val decodedClass = CustomJavaSub::class

        val diskOption =
            CoreOption.disk<String>(optionKeyName, optionValue) { keyBytes, value, digest ->
                digest.update(keyBytes)
                digest.updateUtf8(value)
            }
        val options = CoreOptions().set(diskOption, optionValue)
        val key =
            CoreResourceCacheKey(
                sourceKey = CoreObjectKey(sourceKeyString),
                signature = CoreObjectKey(signatureString),
                width = width,
                height = height,
                transformation = transformId?.let { MarkerTransform(it) },
                decodedResourceClass = decodedClass,
                options = options,
            )
        val expected =
            computeGlide5010ResourceCacheKeySha256(
                sourceKey = sourceKeyString,
                signature = signatureString,
                width = width,
                height = height,
                transformId = transformId,
                optionKeyName = optionKeyName,
                optionValue = optionValue,
                decodedClass = decodedClass.java,
            )
        val actual = Sha256Digest().apply { key.updateDiskCacheKey(this) }.digest()
        assertContentEquals(expected, actual)
    }

    @Test
    public fun jvmRegistryClassConvenienceOverloadsWorkWithOpenWorldSubtypes() {
        val registry = CoreRegistry()
        val streamEncoder =
            object : CoreEncoder<InputStream> {
                override fun encode(
                    data: InputStream,
                    sink: BufferedSink,
                    options: CoreOptions,
                ): Boolean = true
            }
        val decoder =
            object : CoreResourceDecoder<InputStream, CustomJavaSub> {
                override fun handles(source: InputStream, options: CoreOptions): Boolean = true

                override fun decode(
                    source: InputStream,
                    width: Int,
                    height: Int,
                    options: CoreOptions,
                ): CoreResource<CustomJavaSub>? = null
            }

        registry
            .append(InputStream::class.java, streamEncoder)
            .append(InputStream::class.java, CustomJavaSub::class.java, decoder)

        assertSame<Any?>(
            streamEncoder,
            registry.getSourceEncoder(ByteArrayInputStream(ByteArray(0))),
        )
        val loadPath =
            registry.getLoadPath(
                ByteArrayInputStream::class.java,
                CustomJavaInterface::class.java,
                CustomJavaInterface::class.java,
            )
        assertNotNull(loadPath)
    }

    /**
     * Computes the exact SHA-256 digest matching Glide 5.0.10's
     * `ResourceCacheKey.updateDiskCacheKey`
     * (`library/src/main/java/com/bumptech/glide/load/engine/ResourceCacheKey.java:75-87`).
     */
    @Suppress("LongParameterList")
    private fun computeGlide5010ResourceCacheKeySha256(
        sourceKey: String,
        signature: String,
        width: Int,
        height: Int,
        transformId: String?,
        optionKeyName: String,
        optionValue: String,
        decodedClass: Class<*>,
    ): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        val dimensions = ByteBuffer.allocate(8).putInt(width).putInt(height).array()
        md.update(signature.toByteArray(Charsets.UTF_8))
        md.update(sourceKey.toByteArray(Charsets.UTF_8))
        md.update(dimensions)
        if (transformId != null) {
            md.update(transformId.toByteArray(Charsets.UTF_8))
        }
        md.update(optionKeyName.toByteArray(Charsets.UTF_8))
        md.update(optionValue.toByteArray(Charsets.UTF_8))
        md.update(decodedClass.name.toByteArray(Charsets.UTF_8))
        return md.digest()
    }
}
