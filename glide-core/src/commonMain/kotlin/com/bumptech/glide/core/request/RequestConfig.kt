package com.bumptech.glide.core.request

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.signature.CoreEmptySignature
import kotlin.reflect.KClass

/**
 * Immutable request configuration replacing legacy mutable `BaseRequestOptions` and auto-cloning.
 *
 * All collection and [CoreOptions] inputs are defensively copied on construction and exposed as
 * read-only snapshots so a [RequestConfig] instance can be safely shared across concurrent loads
 * without defensive cloning.
 */
@Suppress("LongParameterList", "TooManyFunctions")
public class RequestConfig
private constructor(
    /** Explicit target width override in pixels, or [CoreTarget.SIZE_ORIGINAL]. */
    public val overrideWidth: Int,
    /** Explicit target height override in pixels, or [CoreTarget.SIZE_ORIGINAL]. */
    public val overrideHeight: Int,
    /** Multiplier in `[0f, 1f]` applied to target dimensions. */
    public val sizeMultiplier: Float,
    /** Strategy controlling source and decoded-resource disk caching. */
    public val diskCacheStrategy: CoreDiskCacheStrategy,
    /** Load scheduling priority. */
    public val priority: CorePriority,
    /** Signature mixed into cache keys to invalidate cached entries on demand. */
    public val signature: CoreKey,
    internal val internalOptions: CoreOptions,
    internal val internalTransformations: Map<KClass<*>, CoreTransformation<*>>,
    /** Whether the decoded resource may be stored in and retrieved from the memory cache. */
    public val isMemoryCacheable: Boolean,
    /** When `true`, only cached data/resources are loaded and remote/source fetches are skipped. */
    public val onlyRetrieveFromCache: Boolean,
    /** Whether to execute source fetches on the unbounded source dispatcher pool. */
    public val useUnlimitedSourceExecutorPool: Boolean,
    /** Whether to execute decoding on the animation dispatcher pool. */
    public val useAnimationPool: Boolean,
    /** Whether a load must fail if a registered transformation cannot be applied. */
    public val isTransformationRequired: Boolean,
    /** Whether transformations are permitted for this request (`false` after `dontTransform()`). */
    public val isTransformationAllowed: Boolean,
    /** Whether transformations are absent or scale-only (used by decode policy hooks). */
    public val isScaleOnlyOrNoTransform: Boolean,
    /** Opaque platform-neutral placeholder token shown while loading or after clearing. */
    public val placeholderToken: Any?,
    /** Opaque platform-neutral error token shown when a load fails. */
    public val errorToken: Any?,
    /** Opaque platform-neutral fallback token shown when the requested model is `null`. */
    public val fallbackToken: Any?,
    internal val internalRequestListeners: List<CoreRequestListener<*>>,
    internal val hasExplicitOverride: Boolean,
    internal val hasExplicitDiskCacheStrategy: Boolean = false,
    internal val hasExplicitMemoryCacheable: Boolean = false,
    internal val requestedScaleOnlyOrNoTransform: Boolean = isScaleOnlyOrNoTransform,
) {
    /**
     * Returns a defensive copy of the [CoreOptions] snapshot so callers cannot mutate this
     * [RequestConfig].
     */
    public val options: CoreOptions
        get() = CoreOptions().apply { putAll(internalOptions) }

    /** Read-only snapshot of registered resource transformations keyed by resource [KClass]. */
    public val transformations: Map<KClass<*>, CoreTransformation<*>>
        get() = internalTransformations

    /** Read-only snapshot of [CoreRequestListener]s attached to this configuration. */
    public val requestListeners: List<CoreRequestListener<*>>
        get() = internalRequestListeners

    /** Returns a new [RequestConfig] derived from this instance via a [Builder] DSL block. */
    public fun copy(block: Builder.() -> Unit): RequestConfig = Builder(this).apply(block).build()

    /**
     * Returns `true` if this configuration is equivalent to [other] under Glide's `#2663` contract:
     * all configuration fields match and [requestListeners] have the same count, without comparing
     * listener object identity.
     */
    public fun isEquivalentTo(other: RequestConfig): Boolean =
        hasSameConfigFields(other) &&
            internalRequestListeners.size == other.internalRequestListeners.size

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RequestConfig) return false
        return hasSameConfigFields(other) &&
            internalRequestListeners == other.internalRequestListeners
    }

    override fun hashCode(): Int {
        var result = sizeMultiplier.toBits()
        result = HASH_MULTIPLIER * result + overrideWidth
        result = HASH_MULTIPLIER * result + overrideHeight
        result = HASH_MULTIPLIER * result + diskCacheStrategy.hashCode()
        result = HASH_MULTIPLIER * result + priority.hashCode()
        result = HASH_MULTIPLIER * result + signature.hashCode()
        result = HASH_MULTIPLIER * result + internalOptions.hashCode()
        result = HASH_MULTIPLIER * result + internalTransformations.hashCode()
        result = HASH_MULTIPLIER * result + isMemoryCacheable.hashCode()
        result = HASH_MULTIPLIER * result + onlyRetrieveFromCache.hashCode()
        result = HASH_MULTIPLIER * result + useUnlimitedSourceExecutorPool.hashCode()
        result = HASH_MULTIPLIER * result + useAnimationPool.hashCode()
        result = HASH_MULTIPLIER * result + isTransformationRequired.hashCode()
        result = HASH_MULTIPLIER * result + isTransformationAllowed.hashCode()
        result = HASH_MULTIPLIER * result + isScaleOnlyOrNoTransform.hashCode()
        result = HASH_MULTIPLIER * result + (placeholderToken?.hashCode() ?: 0)
        result = HASH_MULTIPLIER * result + (errorToken?.hashCode() ?: 0)
        result = HASH_MULTIPLIER * result + (fallbackToken?.hashCode() ?: 0)
        result = HASH_MULTIPLIER * result + internalRequestListeners.hashCode()
        result = HASH_MULTIPLIER * result + hasExplicitOverride.hashCode()
        return result
    }

    override fun toString(): String =
        "RequestConfig(overrideWidth=$overrideWidth, overrideHeight=$overrideHeight, " +
            "sizeMultiplier=$sizeMultiplier, diskCacheStrategy=$diskCacheStrategy, " +
            "priority=$priority, signature=$signature, isMemoryCacheable=$isMemoryCacheable, " +
            "onlyRetrieveFromCache=$onlyRetrieveFromCache, " +
            "listeners=${internalRequestListeners.size})"

    private fun hasSameConfigFields(other: RequestConfig): Boolean =
        hasSameDimensionsAndCacheFields(other) && hasSameTransformAndTokenFields(other)

    @Suppress("ComplexCondition")
    private fun hasSameDimensionsAndCacheFields(other: RequestConfig): Boolean =
        sizeMultiplier.compareTo(other.sizeMultiplier) == 0 &&
            overrideWidth == other.overrideWidth &&
            overrideHeight == other.overrideHeight &&
            hasExplicitOverride == other.hasExplicitOverride &&
            diskCacheStrategy == other.diskCacheStrategy &&
            priority == other.priority &&
            signature == other.signature &&
            internalOptions == other.internalOptions &&
            isMemoryCacheable == other.isMemoryCacheable &&
            onlyRetrieveFromCache == other.onlyRetrieveFromCache

    @Suppress("ComplexCondition")
    private fun hasSameTransformAndTokenFields(other: RequestConfig): Boolean =
        internalTransformations == other.internalTransformations &&
            useUnlimitedSourceExecutorPool == other.useUnlimitedSourceExecutorPool &&
            useAnimationPool == other.useAnimationPool &&
            isTransformationRequired == other.isTransformationRequired &&
            isTransformationAllowed == other.isTransformationAllowed &&
            isScaleOnlyOrNoTransform == other.isScaleOnlyOrNoTransform &&
            placeholderToken == other.placeholderToken &&
            errorToken == other.errorToken &&
            fallbackToken == other.fallbackToken

    /** Mutable DSL builder for constructing an immutable [RequestConfig]. */
    @Suppress("TooManyFunctions")
    public class Builder {
        private var explicitOverride: Boolean = false

        /** Target width override in pixels, or [CoreTarget.SIZE_ORIGINAL]. */
        public var overrideWidth: Int = CoreTarget.SIZE_ORIGINAL
            set(value) {
                field = value
                explicitOverride = true
            }

        /** Target height override in pixels, or [CoreTarget.SIZE_ORIGINAL]. */
        public var overrideHeight: Int = CoreTarget.SIZE_ORIGINAL
            set(value) {
                field = value
                explicitOverride = true
            }

        /** Multiplier in `[0f, 1f]` applied to target dimensions. */
        public var sizeMultiplier: Float = 1f
            set(value) {
                require(value in 0f..1f) { "sizeMultiplier must be between 0 and 1, got $value" }
                field = value
            }

        private var explicitDiskCacheStrategy: Boolean = false
        private var explicitMemoryCacheable: Boolean = false

        /** Strategy controlling disk caching. */
        public var diskCacheStrategy: CoreDiskCacheStrategy = CoreDiskCacheStrategy.AUTOMATIC
            set(value) {
                field = value
                explicitDiskCacheStrategy = true
            }

        /** Request scheduling priority. */
        public var priority: CorePriority = CorePriority.NORMAL

        /** Cache signature key. */
        public var signature: CoreKey = CoreEmptySignature

        /** Whether memory caching is enabled. */
        public var isMemoryCacheable: Boolean = true
            set(value) {
                field = value
                explicitMemoryCacheable = true
            }

        /** Whether to skip source fetches and only read from caches. */
        public var onlyRetrieveFromCache: Boolean = false

        /** Whether to use the unlimited source dispatcher pool. */
        public var useUnlimitedSourceExecutorPool: Boolean = false

        /** Whether to use the animation dispatcher pool. */
        public var useAnimationPool: Boolean = false

        /** Whether a load must fail if a transformation cannot be applied. */
        public var isTransformationRequired: Boolean = false

        /** Whether transformations are allowed. */
        public var isTransformationAllowed: Boolean = true

        /** Whether transformations are absent or scale-only. */
        public var isScaleOnlyOrNoTransform: Boolean = true

        /** Opaque placeholder token shown while loading or after clearing. */
        public var placeholderToken: Any? = null

        /** Opaque error token shown on failure. */
        public var errorToken: Any? = null

        /** Opaque fallback token shown when the model is `null`. */
        public var fallbackToken: Any? = null

        private val optionsBuilder: CoreOptions = CoreOptions()
        private val transformationsBuilder: MutableMap<KClass<*>, CoreTransformation<*>> =
            LinkedHashMap()
        private val listenersBuilder: MutableList<CoreRequestListener<*>> = ArrayList()

        /** Creates a new [Builder] populated with default configuration values. */
        public constructor()

        /** Creates a new [Builder] initialized from [source]. */
        public constructor(source: RequestConfig) {
            overrideWidth = source.overrideWidth
            overrideHeight = source.overrideHeight
            explicitOverride = source.hasExplicitOverride
            sizeMultiplier = source.sizeMultiplier
            diskCacheStrategy = source.diskCacheStrategy
            explicitDiskCacheStrategy = source.hasExplicitDiskCacheStrategy
            priority = source.priority
            signature = source.signature
            optionsBuilder.putAll(source.internalOptions)
            transformationsBuilder.putAll(source.internalTransformations)
            isMemoryCacheable = source.isMemoryCacheable
            explicitMemoryCacheable = source.hasExplicitMemoryCacheable
            onlyRetrieveFromCache = source.onlyRetrieveFromCache
            useUnlimitedSourceExecutorPool = source.useUnlimitedSourceExecutorPool
            useAnimationPool = source.useAnimationPool
            isTransformationRequired = source.isTransformationRequired
            isTransformationAllowed = source.isTransformationAllowed
            isScaleOnlyOrNoTransform = source.requestedScaleOnlyOrNoTransform
            placeholderToken = source.placeholderToken
            errorToken = source.errorToken
            fallbackToken = source.fallbackToken
            listenersBuilder.addAll(source.internalRequestListeners)
        }

        /** Overrides both width and height to [width] x [height]. */
        public fun override(width: Int, height: Int): Builder = apply {
            overrideWidth = width
            overrideHeight = height
        }

        /** Overrides both width and height to [size] x [size]. */
        public fun override(size: Int): Builder = override(size, size)

        /** Sets [sizeMultiplier] (must be within `[0f, 1f]`). */
        public fun sizeMultiplier(multiplier: Float): Builder = apply {
            sizeMultiplier = multiplier
        }

        /** Sets [diskCacheStrategy]. */
        public fun diskCacheStrategy(strategy: CoreDiskCacheStrategy): Builder = apply {
            diskCacheStrategy = strategy
        }

        /** Sets [priority]. */
        public fun priority(priority: CorePriority): Builder = apply { this.priority = priority }

        /** Sets [signature]. */
        public fun signature(signature: CoreKey): Builder = apply { this.signature = signature }

        /** Sets a single [CoreOption] value. */
        public fun <T : Any> option(option: CoreOption<T>, value: T): Builder = apply {
            optionsBuilder.set(option, value)
        }

        /** Merges all entries from [options] into this builder's options snapshot. */
        public fun options(options: CoreOptions): Builder = apply { optionsBuilder.putAll(options) }

        /** Sets [isMemoryCacheable] (equivalent to `skipMemoryCache(!cacheable)`). */
        public fun memoryCacheable(cacheable: Boolean): Builder = apply {
            isMemoryCacheable = cacheable
        }

        /** Sets `isMemoryCacheable = !skip`. */
        public fun skipMemoryCache(skip: Boolean): Builder = apply { isMemoryCacheable = !skip }

        /** Sets [onlyRetrieveFromCache]. */
        public fun onlyRetrieveFromCache(flag: Boolean): Builder = apply {
            onlyRetrieveFromCache = flag
        }

        /** Sets [useUnlimitedSourceExecutorPool]. */
        public fun useUnlimitedSourceExecutorPool(flag: Boolean): Builder = apply {
            useUnlimitedSourceExecutorPool = flag
        }

        /** Sets [useAnimationPool]. */
        public fun useAnimationPool(flag: Boolean): Builder = apply { useAnimationPool = flag }

        /**
         * Registers a required [transformation] for [resourceClass].
         *
         * @param isScaleOnly `true` if the transformation only scales without modifying pixels.
         */
        public fun <T : Any> transform(
            resourceClass: KClass<T>,
            transformation: CoreTransformation<T>,
            isScaleOnly: Boolean = false,
        ): Builder = apply {
            transformationsBuilder[resourceClass] = transformation
            isTransformationAllowed = true
            isTransformationRequired = true
            isScaleOnlyOrNoTransform = isScaleOnly && isScaleOnlyOrNoTransform
        }

        /** Registers an optional [transformation] for [resourceClass]. */
        public fun <T : Any> optionalTransform(
            resourceClass: KClass<T>,
            transformation: CoreTransformation<T>,
            isScaleOnly: Boolean = false,
        ): Builder = apply {
            transformationsBuilder[resourceClass] = transformation
            isTransformationAllowed = true
            isScaleOnlyOrNoTransform = isScaleOnly && isScaleOnlyOrNoTransform
        }

        /** Replaces all registered transformations with a defensive copy of [transformations]. */
        public fun transformations(
            transformations: Map<KClass<*>, CoreTransformation<*>>,
            isRequired: Boolean = transformations.isNotEmpty(),
            isScaleOnly: Boolean = transformations.isEmpty(),
        ): Builder = apply {
            transformationsBuilder.clear()
            transformationsBuilder.putAll(transformations)
            isTransformationAllowed = true
            isTransformationRequired = isRequired
            isScaleOnlyOrNoTransform = isScaleOnly
        }

        /** Disables and clears all transformations on this request. */
        public fun dontTransform(): Builder = apply {
            transformationsBuilder.clear()
            isTransformationAllowed = false
            isTransformationRequired = false
            isScaleOnlyOrNoTransform = true
        }

        /** Sets [placeholderToken]. */
        public fun placeholder(token: Any?): Builder = apply { placeholderToken = token }

        /** Sets [errorToken]. */
        public fun error(token: Any?): Builder = apply { errorToken = token }

        /** Sets [fallbackToken]. */
        public fun fallback(token: Any?): Builder = apply { fallbackToken = token }

        /** Appends [listener] to the list of request listeners. */
        public fun addListener(listener: CoreRequestListener<*>): Builder = apply {
            listenersBuilder.add(listener)
        }

        /** Replaces all request listeners with a single [listener] (or clears if `null`). */
        public fun listener(listener: CoreRequestListener<*>?): Builder = apply {
            listenersBuilder.clear()
            if (listener != null) {
                listenersBuilder.add(listener)
            }
        }

        /** Replaces all request listeners with a defensive copy of [listeners]. */
        public fun listeners(listeners: List<CoreRequestListener<*>>): Builder = apply {
            listenersBuilder.clear()
            listenersBuilder.addAll(listeners)
        }

        /** Clears all registered request listeners. */
        public fun clearListeners(): Builder = apply { listenersBuilder.clear() }

        /** Builds an immutable [RequestConfig] snapshot from this builder's current state. */
        public fun build(): RequestConfig {
            val optionsCopy = CoreOptions().apply { putAll(optionsBuilder) }
            val effectiveTransformations =
                if (!isTransformationAllowed || transformationsBuilder.isEmpty()) {
                    ImmutableMap.empty<KClass<*>, CoreTransformation<*>>()
                } else {
                    ImmutableMap(LinkedHashMap(transformationsBuilder))
                }
            val effectiveListeners =
                if (listenersBuilder.isEmpty()) {
                    ImmutableList.empty<CoreRequestListener<*>>()
                } else {
                    ImmutableList(ArrayList(listenersBuilder))
                }
            val effectiveRequired =
                if (!isTransformationAllowed) false else isTransformationRequired
            val requestedScaleOnly =
                if (!isTransformationAllowed) true else isScaleOnlyOrNoTransform
            val bypassHardwareTransforms =
                optionsBuilder.get(BYPASS_HARDWARE_TRANSFORMS_OPTION) == true
            val effectiveScaleOnly =
                effectiveTransformations.isEmpty() ||
                    (requestedScaleOnly && bypassHardwareTransforms)
            return RequestConfig(
                overrideWidth = overrideWidth,
                overrideHeight = overrideHeight,
                sizeMultiplier = sizeMultiplier,
                diskCacheStrategy = diskCacheStrategy,
                priority = priority,
                signature = signature,
                internalOptions = optionsCopy,
                internalTransformations = effectiveTransformations,
                isMemoryCacheable = isMemoryCacheable,
                onlyRetrieveFromCache = onlyRetrieveFromCache,
                useUnlimitedSourceExecutorPool = useUnlimitedSourceExecutorPool,
                useAnimationPool = useAnimationPool,
                isTransformationRequired = effectiveRequired,
                isTransformationAllowed = isTransformationAllowed,
                isScaleOnlyOrNoTransform = effectiveScaleOnly,
                placeholderToken = placeholderToken,
                errorToken = errorToken,
                fallbackToken = fallbackToken,
                internalRequestListeners = effectiveListeners,
                hasExplicitOverride = explicitOverride,
                hasExplicitDiskCacheStrategy = explicitDiskCacheStrategy,
                hasExplicitMemoryCacheable = explicitMemoryCacheable,
                requestedScaleOnlyOrNoTransform = requestedScaleOnly,
            )
        }
    }

    private class ImmutableMap<K, V>(private val delegate: Map<K, V>) : Map<K, V> by delegate {
        override fun equals(other: Any?): Boolean = delegate == other

        override fun hashCode(): Int = delegate.hashCode()

        override fun toString(): String = delegate.toString()

        companion object {
            private val EMPTY = ImmutableMap<Any?, Any?>(emptyMap())

            @Suppress("UNCHECKED_CAST") fun <K, V> empty(): Map<K, V> = EMPTY as Map<K, V>
        }
    }

    private class ImmutableList<E>(private val delegate: List<E>) : List<E> by delegate {
        override fun equals(other: Any?): Boolean = delegate == other

        override fun hashCode(): Int = delegate.hashCode()

        override fun toString(): String = delegate.toString()

        companion object {
            private val EMPTY = ImmutableList<Any?>(emptyList())

            @Suppress("UNCHECKED_CAST") fun <E> empty(): List<E> = EMPTY as List<E>
        }
    }

    public companion object {
        private const val HASH_MULTIPLIER = 31
        private const val BYPASS_TRANSFORMATIONS_FOR_HARDWARE_BITMAPS_KEY =
            "com.bumptech.glide.load.resource.bitmap.Downsampler." +
                "BypassTransformationsForHardwareBitmaps"
        private val BYPASS_HARDWARE_TRANSFORMS_OPTION: CoreOption<Boolean> =
            CoreOption.memory(BYPASS_TRANSFORMATIONS_FOR_HARDWARE_BITMAPS_KEY, false)

        /** Default immutable [RequestConfig] instance. */
        public val DEFAULT: RequestConfig = Builder().build()

        /** Returns a fresh [Builder] initialized with default values. */
        public fun builder(): Builder = Builder()
    }
}

/** DSL helper for creating an immutable [RequestConfig]. */
public fun requestConfig(block: RequestConfig.Builder.() -> Unit): RequestConfig =
    RequestConfig.Builder().apply(block).build()
