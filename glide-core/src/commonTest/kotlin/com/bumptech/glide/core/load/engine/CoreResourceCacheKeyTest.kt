package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.load.engine.cache.Sha256Digest
import com.bumptech.glide.core.signature.CoreEmptySignature
import com.bumptech.glide.core.signature.CoreObjectKey
import com.bumptech.glide.core.util.StableTypeKeyStore
import com.bumptech.glide.core.util.registerStableTypeKey
import com.bumptech.glide.core.util.stableTypeCacheKey
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

public class CoreResourceCacheKeyTest {
    private object HolderA {
        class DuplicateName
    }

    private object HolderB {
        class DuplicateName
    }

    private class SampleResource

    private class OtherResource

    private class FixedTransformation(private val tag: String) :
        CoreTransformation<SampleResource> {
        override fun transform(
            resource: CoreResource<SampleResource>,
            outWidth: Int,
            outHeight: Int,
        ): CoreResource<SampleResource> = resource

        override fun updateDiskCacheKey(digest: KeyDigest) {
            digest.updateUtf8(tag)
        }

        override fun equals(other: Any?): Boolean = other is FixedTransformation && tag == other.tag

        override fun hashCode(): Int = tag.hashCode()
    }

    @Test
    public fun digestIsDeterministicAndSensitiveToEveryField() {
        val diskOption =
            CoreOption.disk<String>("opt", "v1") { keyBytes, value, digest ->
                digest.update(keyBytes)
                digest.updateUtf8(value)
            }
        val baseOptions = CoreOptions().set(diskOption, "v1")
        val transformA = FixedTransformation("tx-a")

        fun makeKey(
            sourceKey: CoreObjectKey = CoreObjectKey("source-1"),
            signature: com.bumptech.glide.core.load.CoreKey = CoreEmptySignature,
            width: Int = 320,
            height: Int = 240,
            transformation: CoreTransformation<*>? = transformA,
            decodedClass: kotlin.reflect.KClass<*> = SampleResource::class,
            options: CoreOptions = baseOptions,
        ): CoreResourceCacheKey =
            CoreResourceCacheKey(
                sourceKey = sourceKey,
                signature = signature,
                width = width,
                height = height,
                transformation = transformation,
                decodedResourceClass = decodedClass,
                options = options,
            )

        val base = makeKey()
        val same =
            makeKey(
                transformation = FixedTransformation("tx-a"),
                options = CoreOptions().set(diskOption, "v1"),
            )
        assertEquals(base, same)
        assertEquals(base.hashCode(), same.hashCode())
        assertContentEquals(sha256Of(base), sha256Of(same))

        val variants =
            listOf(
                makeKey(sourceKey = CoreObjectKey("source-2")),
                makeKey(signature = CoreObjectKey("sig-2")),
                makeKey(width = 640),
                makeKey(height = 480),
                makeKey(transformation = null),
                makeKey(transformation = FixedTransformation("tx-b")),
                makeKey(decodedClass = OtherResource::class),
                makeKey(options = CoreOptions().set(diskOption, "v2")),
            )

        val baseDigest = sha256Of(base)
        for (variant in variants) {
            assertNotEquals(base, variant)
            assertTrue(!baseDigest.contentEquals(sha256Of(variant)))
        }
    }

    @Test
    public fun stableTypeCacheKeyIsDeterministicAndDisambiguatesCollisions() {
        val keyA1 = HolderA.DuplicateName::class.stableTypeCacheKey()
        val keyA2 = HolderA.DuplicateName::class.stableTypeCacheKey()
        val keyB = HolderB.DuplicateName::class.stableTypeCacheKey()

        assertTrue(keyA1.isNotEmpty())
        assertEquals(keyA1, keyA2)
        assertNotEquals(keyA1, keyB)

        assertFailsWith<IllegalArgumentException> {
            registerStableTypeKey(SampleResource::class, "")
        }

        // Exercise non-JVM StableTypeKeyStore directly on all targets
        StableTypeKeyStore.clearForTesting()
        try {
            val dupA = StableTypeKeyStore.resolve(HolderA.DuplicateName::class)
            val dupB = StableTypeKeyStore.resolve(HolderB.DuplicateName::class)
            assertEquals("DuplicateName", dupA)
            assertEquals("DuplicateName#1", dupB)
            assertEquals(dupA, StableTypeKeyStore.resolve(HolderA.DuplicateName::class))
            assertEquals(dupB, StableTypeKeyStore.resolve(HolderB.DuplicateName::class))

            StableTypeKeyStore.register(SampleResource::class, "com.example.SampleResource")
            assertEquals(
                "com.example.SampleResource",
                StableTypeKeyStore.resolve(SampleResource::class),
            )
        } finally {
            StableTypeKeyStore.clearForTesting()
        }
    }

    private fun sha256Of(key: CoreResourceCacheKey): ByteArray {
        val digest = Sha256Digest()
        key.updateDiskCacheKey(digest)
        return digest.digest()
    }
}
