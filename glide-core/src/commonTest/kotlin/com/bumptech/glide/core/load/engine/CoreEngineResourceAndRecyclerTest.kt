package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.load.engine.cache.Sha256Digest
import com.bumptech.glide.core.signature.CoreEmptySignature
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

public class CoreEngineResourceAndRecyclerTest {
    private class FakeResource(
        private val value: String = "payload",
        override val size: Int = 64,
        private val onRecycle: () -> Unit = {},
    ) : CoreResource<String> {
        var recycleCount: Int = 0
            private set

        override val resourceClass: KClass<String> = String::class

        override fun get(): String = value

        override fun recycle() {
            recycleCount++
            onRecycle()
        }
    }

    private class TagTransformation(private val tag: String) : CoreTransformation<String> {
        override fun transform(
            resource: CoreResource<String>,
            outWidth: Int,
            outHeight: Int,
        ): CoreResource<String> = resource

        override fun updateDiskCacheKey(digest: KeyDigest) {
            digest.updateUtf8(tag)
        }

        override fun equals(other: Any?): Boolean = other is TagTransformation && tag == other.tag

        override fun hashCode(): Int = tag.hashCode()
    }

    @Test
    public fun engineResourceAcquireIfInUsePreventsReleaseRace5782() {
        val wrapped = FakeResource()
        val key = CoreObjectKey("k1")
        var releasedKey: CoreKey? = null
        var acquireIfInUseInsideListener: Boolean? = null
        lateinit var engineResource: CoreEngineResource<String>
        engineResource =
            CoreEngineResource(
                resource = wrapped,
                isMemoryCacheable = true,
                isRecyclable = true,
                key = key,
                listener =
                    CoreEngineResource.ResourceListener { k, res ->
                        releasedKey = k
                        // Verify listener runs outside internal lock and sees count == 0 (#5782).
                        acquireIfInUseInsideListener = res.acquireIfInUse()
                    },
            )

        // Count is 0 initially: acquireIfInUse must return false (#5782).
        assertFalse(engineResource.acquireIfInUse())
        assertEquals(0, engineResource.acquiredCount)

        // Acquire normally, then acquireIfInUse succeeds while acquired > 0.
        engineResource.acquire()
        assertTrue(engineResource.acquireIfInUse())
        assertEquals(2, engineResource.acquiredCount)

        // Cannot recycle while acquired.
        assertFailsWith<IllegalStateException> { engineResource.recycle() }

        // First release drops to 1; listener not called yet.
        engineResource.release()
        assertEquals(null, releasedKey)
        assertEquals(1, engineResource.acquiredCount)

        // Second release drops to 0; listener fires and acquireIfInUse returns false.
        engineResource.release()
        assertEquals(key, releasedKey)
        assertEquals(false, acquireIfInUseInsideListener)
        assertEquals(0, engineResource.acquiredCount)

        // Now recycle succeeds once and rejects second recycle / acquire.
        engineResource.recycle()
        assertEquals(1, wrapped.recycleCount)
        assertFailsWith<IllegalStateException> { engineResource.recycle() }
        assertFailsWith<IllegalStateException> { engineResource.acquire() }
    }

    @Test
    public fun engineResourceRespectsIsRecyclableFalse() {
        val wrapped = FakeResource()
        val engineResource =
            CoreEngineResource(
                resource = wrapped,
                isMemoryCacheable = true,
                isRecyclable = false,
                key = CoreObjectKey("non-recyclable"),
                listener = CoreEngineResource.ResourceListener { _, _ -> },
            )

        engineResource.recycle()
        assertEquals(0, wrapped.recycleCount)
    }

    @Test
    public fun lockedResourceDefersRecycleUntilUnlock() {
        val wrapped = FakeResource()
        val locked = CoreLockedResource(wrapped)

        assertEquals("payload", locked.get())
        assertEquals(64, locked.size)
        assertEquals(String::class, locked.resourceClass)

        // Recycle while locked is deferred.
        locked.recycle()
        assertEquals(0, wrapped.recycleCount)

        // Unlock performs the deferred recycle.
        locked.unlock()
        assertEquals(1, wrapped.recycleCount)

        // Second unlock throws.
        assertFailsWith<IllegalStateException> { locked.unlock() }
        // Second recycle throws.
        assertFailsWith<IllegalStateException> { locked.recycle() }
    }

    @Test
    public fun lockedResourceRecyclesImmediatelyWhenUnlockedFirst() {
        val wrapped = FakeResource()
        val locked = CoreLockedResource(wrapped)

        locked.unlock()
        assertEquals(0, wrapped.recycleCount)

        locked.recycle()
        assertEquals(1, wrapped.recycleCount)
    }

    @Test
    public fun resourceRecyclerEnforcesForceNextFrameAndReentrantDeferral() {
        val queued = ArrayDeque<() -> Unit>()
        val scheduler = MainFrameScheduler { action -> queued.addLast(action) }
        val recycler = CoreResourceRecycler(scheduler)

        // forceNextFrame = false recycles synchronously.
        val syncResource = FakeResource()
        recycler.recycle(syncResource, forceNextFrame = false)
        assertEquals(1, syncResource.recycleCount)
        assertTrue(queued.isEmpty())

        // forceNextFrame = true (b/145519760) always defers via MainFrameScheduler.
        val deferredResource = FakeResource()
        recycler.recycle(deferredResource, forceNextFrame = true)
        assertEquals(0, deferredResource.recycleCount)
        assertEquals(1, queued.size)
        queued.removeFirst().invoke()
        assertEquals(1, deferredResource.recycleCount)

        // Re-entrant recycle inside parent.recycle() defers child via MainFrameScheduler.
        val child = FakeResource("child")
        val parent = FakeResource("parent") { recycler.recycle(child, forceNextFrame = false) }
        recycler.recycle(parent, forceNextFrame = false)
        assertEquals(1, parent.recycleCount)
        assertEquals(0, child.recycleCount)
        assertEquals(1, queued.size)

        queued.removeFirst().invoke()
        assertEquals(1, child.recycleCount)
    }

    @Test
    public fun defaultMainFrameSchedulerAlwaysPostsAsynchronouslyNeverInline() = runTest {
        val scheduler = createDefaultMainFrameScheduler()
        val callerLock = ReentrantLock()
        val inScheduleCall = AtomicBoolean(false)
        val ranInline = AtomicBoolean(false)
        val executed = AtomicBoolean(false)
        val completed = CompletableDeferred<Unit>()

        callerLock.withLock {
            inScheduleCall.value = true
            try {
                scheduler.scheduleNextFrame {
                    // If scheduleNextFrame invoked this action inline on the calling stack,
                    // ReentrantLock is re-entered on the same thread while inScheduleCall is true.
                    // If posted asynchronously to another thread, callerLock blocks until the
                    // caller exits scheduleNextFrame and clears inScheduleCall. If posted to the
                    // same thread's event loop, it executes on a later turn after this block.
                    callerLock.withLock {
                        if (inScheduleCall.value) {
                            ranInline.value = true
                        }
                    }
                    executed.value = true
                    completed.complete(Unit)
                }
            } finally {
                inScheduleCall.value = false
            }
        }

        withContext(Dispatchers.Default) { withTimeout(5_000L) { completed.await() } }
        assertFalse(ranInline.value, "MainFrameScheduler.scheduleNextFrame must NEVER run inline")
        assertTrue(executed.value)
    }

    @Test
    public fun engineKeyComparesAllFieldsAndRejectsDiskCacheDigest() {
        val opt = CoreOption.memory("k", "v1")
        val opts1 = CoreOptions().set(opt, "v1")
        val opts2 = CoreOptions().set(opt, "v2")
        val tx1 = mapOf<KClass<*>, CoreTransformation<*>>(String::class to TagTransformation("a"))
        val tx2 = mapOf<KClass<*>, CoreTransformation<*>>(String::class to TagTransformation("b"))

        fun makeKey(
            model: Any = "url",
            signature: CoreKey = CoreEmptySignature,
            width: Int = 100,
            height: Int = 200,
            resourceClass: KClass<*> = String::class,
            transcodeClass: KClass<*> = CharSequence::class,
            transformations: Map<KClass<*>, CoreTransformation<*>> = tx1,
            options: CoreOptions = opts1,
        ) =
            CoreEngineKey(
                model = model,
                signature = signature,
                width = width,
                height = height,
                resourceClass = resourceClass,
                transcodeClass = transcodeClass,
                transformations = transformations,
                options = options,
            )

        val base = makeKey()
        val equalCopy = makeKey(options = CoreOptions().set(opt, "v1"))
        assertEquals(base, equalCopy)
        assertEquals(base.hashCode(), equalCopy.hashCode())

        val variants =
            listOf(
                makeKey(model = "other"),
                makeKey(signature = CoreObjectKey("sig")),
                makeKey(width = 101),
                makeKey(height = 201),
                makeKey(resourceClass = Int::class),
                makeKey(transcodeClass = Any::class),
                makeKey(transformations = tx2),
                makeKey(options = opts2),
            )
        for (variant in variants) {
            assertNotEquals(base, variant)
        }

        assertFailsWith<UnsupportedOperationException> { base.updateDiskCacheKey(Sha256Digest()) }
    }

    @Test
    public fun dataCacheKeyDigestsSourceKeyThenSignatureInExactOrder() {
        val sourceKey = CoreObjectKey("source-A")
        val signature = CoreObjectKey("sig-B")
        val dataCacheKey = CoreDataCacheKey(sourceKey, signature)
        val sameKey = CoreDataCacheKey(CoreObjectKey("source-A"), CoreObjectKey("sig-B"))
        val swappedKey = CoreDataCacheKey(signature, sourceKey)

        assertEquals(dataCacheKey, sameKey)
        assertEquals(dataCacheKey.hashCode(), sameKey.hashCode())
        assertNotEquals(dataCacheKey, swappedKey)

        val expectedDigest =
            Sha256Digest().apply {
                sourceKey.updateDiskCacheKey(this)
                signature.updateDiskCacheKey(this)
            }
        val actualDigest = Sha256Digest().apply { dataCacheKey.updateDiskCacheKey(this) }
        val swappedDigest = Sha256Digest().apply { swappedKey.updateDiskCacheKey(this) }

        assertContentEquals(expectedDigest.digest(), actualDigest.digest())
        assertFalse(actualDigest.digest().contentEquals(swappedDigest.digest()))
    }
}
