package com.bumptech.glide.core.request

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.KeyDigest
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.signature.CoreEmptySignature
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

public class RequestConfigAndCoordinatorsTest {
    private class NoOpTransformation(private val id: String) : CoreTransformation<String> {
        override fun transform(
            resource: CoreResource<String>,
            outWidth: Int,
            outHeight: Int,
        ): CoreResource<String> = resource

        override fun updateDiskCacheKey(digest: KeyDigest) {
            digest.update(id.encodeToByteArray())
        }

        override fun equals(other: Any?): Boolean = other is NoOpTransformation && id == other.id

        override fun hashCode(): Int = id.hashCode()
    }

    private class NoOpListener : CoreRequestListener<String> {
        override fun onLoadFailed(
            e: CoreGlideException?,
            model: Any?,
            target: CoreTarget<String, *>,
            isFirstResource: Boolean,
        ): Boolean = false

        override fun onResourceReady(
            resource: String,
            model: Any,
            target: CoreTarget<String, *>,
            dataSource: CoreDataSource,
            isFirstResource: Boolean,
        ): Boolean = false
    }

    private class FakeRequest(
        private val name: String,
        private val events: MutableList<String>,
        private val onClearAction: () -> Unit = {},
    ) : CoreRequest {
        var runningState: Boolean = false
        var completeState: Boolean = false
        var clearedState: Boolean = false
        var anyResourceSetState: Boolean = false
        var beginCount: Int = 0
        var clearCount: Int = 0
        var pauseCount: Int = 0
        var equivalentGroup: String = name

        override fun begin() {
            beginCount++
            runningState = true
            clearedState = false
            events.add("begin:$name")
        }

        override fun clear() {
            clearCount++
            runningState = false
            completeState = false
            clearedState = true
            anyResourceSetState = false
            events.add("clear:$name")
            onClearAction()
        }

        override fun pause() {
            pauseCount++
            runningState = false
            events.add("pause:$name")
        }

        override val isRunning: Boolean
            get() = runningState

        override val isComplete: Boolean
            get() = completeState

        override val isCleared: Boolean
            get() = clearedState

        override val isAnyResourceSet: Boolean
            get() = anyResourceSetState

        override fun isEquivalentTo(other: CoreRequest?): Boolean =
            other is FakeRequest && equivalentGroup == other.equivalentGroup
    }

    @Test
    @Suppress("LongMethod")
    public fun requestConfigDefaultsAndDslCopyAreImmutable() {
        val defaults = RequestConfig.DEFAULT
        assertEquals(CoreTarget.SIZE_ORIGINAL, defaults.overrideWidth)
        assertEquals(CoreTarget.SIZE_ORIGINAL, defaults.overrideHeight)
        assertEquals(1f, defaults.sizeMultiplier)
        assertEquals(CoreDiskCacheStrategy.AUTOMATIC, defaults.diskCacheStrategy)
        assertEquals(CorePriority.NORMAL, defaults.priority)
        assertEquals(CoreEmptySignature, defaults.signature)
        assertTrue(defaults.isMemoryCacheable)
        assertFalse(defaults.onlyRetrieveFromCache)
        assertFalse(defaults.useUnlimitedSourceExecutorPool)
        assertFalse(defaults.useAnimationPool)
        assertFalse(defaults.isTransformationRequired)
        assertTrue(defaults.isTransformationAllowed)
        assertTrue(defaults.isScaleOnlyOrNoTransform)
        assertNull(defaults.placeholderToken)
        assertNull(defaults.errorToken)
        assertNull(defaults.fallbackToken)
        assertTrue(defaults.transformations.isEmpty())
        assertTrue(defaults.requestListeners.isEmpty())

        val option = CoreOption.memory("test.key", "default")
        val mutableOptions = CoreOptions().set(option, "initial")
        val mutableTransforms: MutableMap<KClass<*>, CoreTransformation<*>> =
            linkedMapOf(String::class to NoOpTransformation("t1"))
        val mutableListeners: MutableList<CoreRequestListener<*>> = mutableListOf(NoOpListener())

        val built = requestConfig {
            override(120, 240)
            sizeMultiplier(0.5f)
            diskCacheStrategy(CoreDiskCacheStrategy.DATA)
            priority(CorePriority.HIGH)
            signature(CoreObjectKey("v1"))
            options(mutableOptions)
            transformations(mutableTransforms, isRequired = true, isScaleOnly = false)
            skipMemoryCache(true)
            onlyRetrieveFromCache(true)
            useUnlimitedSourceExecutorPool(true)
            useAnimationPool(true)
            placeholder("ph")
            error("err")
            fallback("fb")
            listeners(mutableListeners)
        }

        // Mutating caller collections & options must NOT affect the built RequestConfig.
        mutableOptions.set(option, "mutated")
        mutableTransforms.clear()
        mutableListeners.clear()
        built.options.set(option, "mutated-via-getter")

        assertEquals("initial", built.options.get(option))
        assertEquals(1, built.transformations.size)
        assertEquals(1, built.requestListeners.size)
        assertNull(built.transformations as? MutableMap<*, *>)
        assertNull(built.requestListeners as? MutableList<*>)

        // copy {} creates a derived config without altering the original.
        val derived =
            built.copy {
                override(64)
                dontTransform()
                memoryCacheable(true)
            }
        assertEquals(120, built.overrideWidth)
        assertEquals(240, built.overrideHeight)
        assertFalse(built.isMemoryCacheable)
        assertEquals(1, built.transformations.size)

        assertEquals(64, derived.overrideWidth)
        assertEquals(64, derived.overrideHeight)
        assertTrue(derived.isMemoryCacheable)
        assertFalse(derived.isTransformationAllowed)
        assertFalse(derived.isTransformationRequired)
        assertTrue(derived.isScaleOnlyOrNoTransform)
        assertTrue(derived.transformations.isEmpty())
    }

    @Test
    public fun scaleOnlyTransformRequiresExplicitBypassOptionForHardwareEligibility() {
        val bypassOption =
            CoreOption.memory(
                "com.bumptech.glide.load.resource.bitmap.Downsampler." +
                    "BypassTransformationsForHardwareBitmaps",
                false,
            )
        val tx = NoOpTransformation("scale-only")

        // Without bypass option, active transformation cannot receive un-copied HARDWARE bitmaps.
        val withoutBypass = requestConfig { transform(String::class, tx, isScaleOnly = true) }
        assertFalse(withoutBypass.isScaleOnlyOrNoTransform)

        // Enabling bypass option preserves scale-only hardware eligibility.
        val withBypass = requestConfig {
            option(bypassOption, true)
            transform(String::class, tx, isScaleOnly = true)
        }
        assertTrue(withBypass.isScaleOnlyOrNoTransform)

        // Copying to add bypass preserves the caller's original isScaleOnly = true intent.
        val copiedWithBypass = withoutBypass.copy { option(bypassOption, true) }
        assertTrue(copiedWithBypass.isScaleOnlyOrNoTransform)

        // Non-scale-only transforms remain ineligible even when bypass is enabled.
        val nonScaleWithBypass = requestConfig {
            option(bypassOption, true)
            transform(String::class, tx, isScaleOnly = false)
        }
        assertFalse(nonScaleWithBypass.isScaleOnlyOrNoTransform)
    }

    @Test
    public fun sizeMultiplierValidationRejectsOutOfRangeValues() {
        assertFailsWith<IllegalArgumentException> { requestConfig { sizeMultiplier(-0.1f) } }
        assertFailsWith<IllegalArgumentException> { requestConfig { sizeMultiplier(1.01f) } }
        assertFailsWith<IllegalArgumentException> { requestConfig { sizeMultiplier(Float.NaN) } }

        assertEquals(0f, requestConfig { sizeMultiplier(0f) }.sizeMultiplier)
        assertEquals(0.75f, requestConfig { sizeMultiplier(0.75f) }.sizeMultiplier)
        assertEquals(1f, requestConfig { sizeMultiplier(1f) }.sizeMultiplier)
    }

    @Test
    public fun requestConfigEquivalenceFollowsIssue2663Semantics() {
        val listenerA = NoOpListener()
        val listenerB = NoOpListener()

        val configA = requestConfig {
            override(100, 100)
            priority(CorePriority.HIGH)
            placeholder("p")
            addListener(listenerA)
        }
        val configB = requestConfig {
            override(100, 100)
            priority(CorePriority.HIGH)
            placeholder("p")
            addListener(listenerB)
        }
        val configDifferentListenerCount = configB.copy { addListener(NoOpListener()) }
        val configDifferentPriority = configB.copy { priority(CorePriority.LOW) }

        // Distinct listener instances with identical count are equivalent (#2663), though not
        // equal.
        assertNotEquals(configA, configB)
        assertTrue(configA.isEquivalentTo(configB))
        assertTrue(configB.isEquivalentTo(configA))

        // Different listener count or config fields break equivalence.
        assertFalse(configA.isEquivalentTo(configDifferentListenerCount))
        assertFalse(configA.isEquivalentTo(configDifferentPriority))

        // Identical listener instance satisfies equals + hashCode.
        val configSameListener = configA.copy {}
        assertEquals(configA, configSameListener)
        assertEquals(configA.hashCode(), configSameListener.hashCode())

        // Explicit SIZE_ORIGINAL override differs from default (no explicit override).
        val explicitOriginal = requestConfig {
            override(CoreTarget.SIZE_ORIGINAL, CoreTarget.SIZE_ORIGINAL)
        }
        assertNotEquals(RequestConfig.DEFAULT, explicitOriginal)
        assertFalse(RequestConfig.DEFAULT.isEquivalentTo(explicitOriginal))
        assertFalse(explicitOriginal.isEquivalentTo(RequestConfig.DEFAULT))
    }

    @Test
    public fun errorRequestCoordinatorRunsFallbackOnlyWhenPrimaryFails() {
        val lock = ReentrantLock()
        val events = mutableListOf<String>()
        val coordinator = CoreErrorRequestCoordinator(lock)
        val primary = FakeRequest("primary", events)
        val error = FakeRequest("error", events)
        coordinator.setRequests(primary, error)

        coordinator.begin()
        assertTrue(coordinator.isRunning)
        assertEquals(listOf("begin:primary"), events)
        assertTrue(coordinator.canNotifyStatusChanged(primary))
        assertFalse(coordinator.canNotifyStatusChanged(error))
        assertTrue(coordinator.canNotifyCleared(primary))
        assertFalse(coordinator.canNotifyCleared(error))

        // Primary fails -> error starts automatically; status change suppressed while error runs.
        coordinator.onRequestFailed(primary)
        assertEquals(listOf("begin:primary", "begin:error"), events)
        assertTrue(coordinator.isRunning)
        assertFalse(coordinator.canNotifyStatusChanged(error))

        // Error succeeds -> coordinator completes and allows error status notification.
        error.completeState = true
        error.anyResourceSetState = true
        coordinator.onRequestSuccess(error)
        assertTrue(coordinator.isComplete)
        assertTrue(coordinator.isAnyResourceSet)
        assertTrue(coordinator.canNotifyStatusChanged(error))

        // Clear clears primary first, then error.
        events.clear()
        coordinator.clear()
        assertEquals(listOf("clear:primary", "clear:error"), events)
        assertTrue(coordinator.isCleared)
    }

    @Test
    public fun errorRequestCoordinatorPauseAndEquivalence() {
        val lock = ReentrantLock()
        val events = mutableListOf<String>()
        val coordA = CoreErrorRequestCoordinator(lock)
        val primaryA = FakeRequest("p", events)
        val errorA = FakeRequest("e", events)
        coordA.setRequests(primaryA, errorA)

        val coordB = CoreErrorRequestCoordinator(lock)
        val primaryB = FakeRequest("p", events)
        val errorB = FakeRequest("e", events)
        coordB.setRequests(primaryB, errorB)

        assertTrue(coordA.isEquivalentTo(coordB))
        errorB.equivalentGroup = "other"
        assertFalse(coordA.isEquivalentTo(coordB))

        coordA.begin()
        coordA.pause()
        assertFalse(coordA.isRunning)
        assertEquals(1, primaryA.pauseCount)
        assertEquals(0, errorA.pauseCount)
    }

    @Test
    public fun thumbnailCoordinatorClearAndPauseFullBeforeThumbPreservesCallbackOrder() {
        val lock = ReentrantLock()
        val events = mutableListOf<String>()
        val coordinator = CoreThumbnailRequestCoordinator(lock, clearAndPauseFullBeforeThumb = true)
        val full = FakeRequest("full", events) { events.add("onLoadCleared") }
        val thumb = FakeRequest("thumb", events) { events.add("thumbRecycle") }
        coordinator.setRequests(full, thumb)

        coordinator.begin()
        assertEquals(listOf("begin:thumb", "begin:full"), events)

        events.clear()
        coordinator.pause()
        assertEquals(listOf("pause:full", "pause:thumb"), events)

        // Restart then clear: onLoadCleared (from full) MUST fire BEFORE thumb resource recycle.
        coordinator.begin()
        events.clear()
        coordinator.clear()
        assertEquals(listOf("clear:full", "onLoadCleared", "clear:thumb", "thumbRecycle"), events)
        assertTrue(coordinator.isCleared)
    }

    @Test
    public fun thumbnailCoordinatorLegacyOrderAndCompletionSemantics() {
        val lock = ReentrantLock()
        val events = mutableListOf<String>()
        val coordinator =
            CoreThumbnailRequestCoordinator(lock, clearAndPauseFullBeforeThumb = false)
        val full = FakeRequest("full", events)
        val thumb = FakeRequest("thumb", events)
        coordinator.setRequests(full, thumb)

        coordinator.begin()
        events.clear()
        coordinator.pause()
        assertEquals(listOf("pause:thumb", "pause:full"), events)

        coordinator.begin()
        events.clear()
        coordinator.clear()
        assertEquals(listOf("clear:thumb", "clear:full"), events)

        // Full completing before thumb cancels thumb and blocks thumb from setting image.
        events.clear()
        coordinator.begin()
        full.completeState = true
        full.anyResourceSetState = true
        coordinator.onRequestSuccess(full)
        assertTrue(coordinator.isComplete)
        assertFalse(coordinator.canSetImage(thumb))
        assertTrue(coordinator.canSetImage(full))
        assertEquals(listOf("begin:thumb", "begin:full", "clear:thumb"), events)
    }
}
