package com.bumptech.glide.compose

import androidx.compose.runtime.Immutable
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.model.CoreModel
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.request.target.CoreTarget
import com.bumptech.glide.core.signature.CoreEmptySignature
import kotlin.reflect.KClass

private const val HASH_MULTIPLIER = 31
private const val DEFAULT_HTTP_TIMEOUT_MS = 2500

internal const val BIT_OVERRIDE_SIZE: Int = 1 shl 0
internal const val BIT_DISK_CACHE_STRATEGY: Int = 1 shl 1
internal const val BIT_PRIORITY: Int = 1 shl 2
private const val BIT_SIGNATURE: Int = 1 shl 3
private const val BIT_TRANSFORMATIONS: Int = 1 shl 4
private const val BIT_ONLY_RETRIEVE_FROM_CACHE: Int = 1 shl 5
internal const val BIT_SKIP_MEMORY_CACHE: Int = 1 shl 6
private const val BIT_SIZE_MULTIPLIER: Int = 1 shl 7
private const val BIT_TIMEOUT_MILLIS: Int = 1 shl 8
internal const val BIT_THUMBNAIL: Int = 1 shl 9
internal const val BIT_ERROR_REQUEST: Int = 1 shl 10
internal const val BIT_FALLBACK_MODEL: Int = 1 shl 11
private const val BIT_DOWNSAMPLE_STRATEGY: Int = 1 shl 12
internal const val BIT_CLEAR_ON_STOP: Int = 1 shl 13
private const val BIT_EXTRA_OPTIONS: Int = 1 shl 14

private const val CONFIG_EXPLICIT_MASK: Int =
    BIT_OVERRIDE_SIZE or
        BIT_DISK_CACHE_STRATEGY or
        BIT_PRIORITY or
        BIT_SIGNATURE or
        BIT_TRANSFORMATIONS or
        BIT_ONLY_RETRIEVE_FROM_CACHE or
        BIT_SKIP_MEMORY_CACHE or
        BIT_SIZE_MULTIPLIER or
        BIT_TIMEOUT_MILLIS or
        BIT_DOWNSAMPLE_STRATEGY or
        BIT_EXTRA_OPTIONS

/**
 * Shared [CoreOption] key matching `:glide-core`'s `HttpUrlConnectionModelLoader.TIMEOUT` /
 * `AppleUrlSessionModelLoader.TIMEOUT` (`HttpGlideUrlLoader.Timeout`).
 */
internal val GLIDE_TIMEOUT_OPTION: CoreOption<Int> =
    CoreOption.memory(
        "com.bumptech.glide.load.model.stream.HttpGlideUrlLoader.Timeout",
        DEFAULT_HTTP_TIMEOUT_MS,
    )

/**
 * Immutable, Compose-stable snapshot of [CoreTransformation]s keyed by resource [KClass] along with
 * `:glide-core` transformation policy flags.
 *
 * @sample com.bumptech.glide.compose.samples.glideTransformationsSample
 */
@Immutable
public class GlideTransformations
private constructor(
    private val entries: Map<KClass<*>, CoreTransformation<*>>,
    /** Whether a load must fail if a registered transformation cannot be applied. */
    public val isRequired: Boolean,
    /** Whether transformations are permitted (`false` after `dontTransform()`). */
    public val isAllowed: Boolean,
    /** Whether transformations are absent or scale-only (used by decode policy hooks). */
    public val isScaleOnlyOrNoTransform: Boolean,
) {
    /** Returns `true` when no resource transformations are registered. */
    public val isEmpty: Boolean
        get() = entries.isEmpty()

    /** Number of registered resource-class transformations. */
    public val size: Int
        get() = entries.size

    /** Returns an immutable [Map] view of the registered transformations. */
    public fun asMap(): Map<KClass<*>, CoreTransformation<*>> = entries

    /** Returns the [CoreTransformation] registered for [resourceClass], or `null`. */
    @Suppress("UNCHECKED_CAST")
    public operator fun <T : Any> get(resourceClass: KClass<T>): CoreTransformation<T>? =
        entries[resourceClass] as? CoreTransformation<T>

    /** Returns a copy registering a required [transformation] for [resourceClass]. */
    public fun <T : Any> withTransform(
        resourceClass: KClass<T>,
        transformation: CoreTransformation<T>,
        isScaleOnly: Boolean = false,
    ): GlideTransformations {
        val next = LinkedHashMap(entries)
        next[resourceClass] = transformation
        return GlideTransformations(
            entries = ImmutableMap.copyOf(next),
            isRequired = true,
            isAllowed = true,
            isScaleOnlyOrNoTransform = isScaleOnly && isScaleOnlyOrNoTransform,
        )
    }

    /** Returns a copy registering an optional [transformation] for [resourceClass]. */
    public fun <T : Any> withOptionalTransform(
        resourceClass: KClass<T>,
        transformation: CoreTransformation<T>,
        isScaleOnly: Boolean = false,
    ): GlideTransformations {
        val next = LinkedHashMap(entries)
        next[resourceClass] = transformation
        return GlideTransformations(
            entries = ImmutableMap.copyOf(next),
            isRequired = isRequired,
            isAllowed = true,
            isScaleOnlyOrNoTransform = isScaleOnly && isScaleOnlyOrNoTransform,
        )
    }

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is GlideTransformations &&
                entries == other.entries &&
                isRequired == other.isRequired &&
                isAllowed == other.isAllowed &&
                isScaleOnlyOrNoTransform == other.isScaleOnlyOrNoTransform)

    override fun hashCode(): Int {
        var result = entries.hashCode()
        result = HASH_MULTIPLIER * result + isRequired.hashCode()
        result = HASH_MULTIPLIER * result + isAllowed.hashCode()
        result = HASH_MULTIPLIER * result + isScaleOnlyOrNoTransform.hashCode()
        return result
    }

    override fun toString(): String =
        "GlideTransformations(entries=$entries, isRequired=$isRequired, " +
            "isAllowed=$isAllowed, isScaleOnlyOrNoTransform=$isScaleOnlyOrNoTransform)"

    public companion object {
        /** Empty transformation set with transformations permitted by default. */
        public val EMPTY: GlideTransformations =
            GlideTransformations(
                entries = ImmutableMap.empty(),
                isRequired = false,
                isAllowed = true,
                isScaleOnlyOrNoTransform = true,
            )

        /** Transformation set produced by `dontTransform()`, disabling all transformations. */
        public val DISABLED: GlideTransformations =
            GlideTransformations(
                entries = ImmutableMap.empty(),
                isRequired = false,
                isAllowed = false,
                isScaleOnlyOrNoTransform = true,
            )

        /** Creates an immutable [GlideTransformations] snapshot defensively copying [entries]. */
        public fun of(
            entries: Map<KClass<*>, CoreTransformation<*>>,
            isRequired: Boolean = entries.isNotEmpty(),
            isAllowed: Boolean = true,
            isScaleOnlyOrNoTransform: Boolean = entries.isEmpty(),
        ): GlideTransformations =
            if (!isAllowed) {
                DISABLED
            } else if (entries.isEmpty() && !isRequired && isScaleOnlyOrNoTransform) {
                EMPTY
            } else {
                GlideTransformations(
                    entries = ImmutableMap.copyOf(entries),
                    isRequired = isRequired,
                    isAllowed = true,
                    isScaleOnlyOrNoTransform = isScaleOnlyOrNoTransform,
                )
            }

        /** Creates a [GlideTransformations] snapshot with a single [transformation]. */
        public fun <T : Any> of(
            resourceClass: KClass<T>,
            transformation: CoreTransformation<T>,
            isRequired: Boolean = true,
            isScaleOnly: Boolean = false,
        ): GlideTransformations =
            GlideTransformations(
                entries = ImmutableMap.copyOf(mapOf(resourceClass to transformation)),
                isRequired = isRequired,
                isAllowed = true,
                isScaleOnlyOrNoTransform = isScaleOnly,
            )
    }
}

/**
 * Immutable, Compose-stable snapshot of custom [CoreOption] key-value pairs for
 * [GlideRequestOptions].
 *
 * @sample com.bumptech.glide.compose.samples.glideExtraOptionsSample
 */
@Immutable
public class GlideExtraOptions private constructor(private val entries: Map<CoreOption<*>, Any>) {
    /** Returns `true` if no custom [CoreOption]s are configured. */
    public val isEmpty: Boolean
        get() = entries.isEmpty()

    /** Number of custom [CoreOption] entries configured. */
    public val size: Int
        get() = entries.size

    /** Returns an immutable [Map] view of configured custom options. */
    public fun asMap(): Map<CoreOption<*>, Any> = entries

    /** Returns the configured value for [option], or [CoreOption.defaultValue] if unset. */
    @Suppress("UNCHECKED_CAST")
    public operator fun <T : Any> get(option: CoreOption<T>): T? =
        (entries[option] as? T) ?: option.defaultValue

    /** Returns a copy associating [value] with [option]. */
    public fun <T : Any> withOption(option: CoreOption<T>, value: T): GlideExtraOptions {
        val next = LinkedHashMap(entries)
        next[option] = value
        return GlideExtraOptions(ImmutableMap.copyOf(next))
    }

    internal fun applyTo(builder: RequestConfig.Builder) {
        for ((option, value) in entries) {
            @Suppress("UNCHECKED_CAST") builder.option(option as CoreOption<Any>, value)
        }
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is GlideExtraOptions && entries == other.entries)

    override fun hashCode(): Int = entries.hashCode()

    override fun toString(): String = "GlideExtraOptions(entries=$entries)"

    public companion object {
        /** Empty custom option snapshot. */
        public val EMPTY: GlideExtraOptions = GlideExtraOptions(ImmutableMap.empty())

        /** Creates an immutable [GlideExtraOptions] snapshot defensively copying [entries]. */
        public fun of(entries: Map<CoreOption<*>, Any>): GlideExtraOptions =
            if (entries.isEmpty()) EMPTY else GlideExtraOptions(ImmutableMap.copyOf(entries))
    }
}

/**
 * Declarative thumbnail specification for progressive image loading wired to `:glide-core`'s
 * [com.bumptech.glide.core.request.CoreThumbnailRequestCoordinator].
 *
 * @sample com.bumptech.glide.compose.samples.glideThumbnailSample
 */
@Immutable
public sealed interface GlideThumbnail {
    /**
     * Loads the primary request's model at [sizeMultiplier] times the target dimensions
     * concurrently with the full-resolution load.
     */
    @Immutable
    public data class SizeMultiplier(
        /** Multiplier in `[0f, 1f]` applied to target dimensions for the thumbnail load. */
        public val sizeMultiplier: Float
    ) : GlideThumbnail {
        init {
            require(sizeMultiplier in 0f..1f) {
                "sizeMultiplier must be between 0 and 1, got $sizeMultiplier"
            }
        }
    }

    /**
     * Loads an explicit thumbnail [model] with optional [options] concurrently with the primary
     * request.
     */
    @Immutable
    public data class Request(
        /** Thumbnail model to load (for example a low-res URL), or `null`. */
        public val model: Any?,
        /** Optional [GlideRequestOptions] overriding defaults for this thumbnail request. */
        public val options: GlideRequestOptions? = null,
    ) : GlideThumbnail

    /**
     * Chains multiple [thumbnails] in priority order (index `0` highest priority, last index lowest
     * priority), matching Glide's `RequestBuilder.thumbnail(List)` chaining semantics.
     */
    @Immutable
    public class Chain private constructor(private val items: List<GlideThumbnail>) :
        GlideThumbnail {
        /** Immutable list of chained [GlideThumbnail] entries in priority order. */
        public val thumbnails: List<GlideThumbnail>
            get() = items

        override fun equals(other: Any?): Boolean =
            this === other || (other is Chain && items == other.items)

        override fun hashCode(): Int = items.hashCode()

        override fun toString(): String = "GlideThumbnail.Chain(thumbnails=$items)"

        public companion object {
            /** Creates an immutable [Chain] defensively copying [thumbnails]. */
            public fun of(thumbnails: List<GlideThumbnail>): Chain =
                Chain(ImmutableList.copyOf(thumbnails))
        }
    }

    public companion object {
        /** Creates a [SizeMultiplier] thumbnail with [sizeMultiplier] in `[0f, 1f]`. */
        public fun sizeMultiplier(sizeMultiplier: Float): GlideThumbnail =
            SizeMultiplier(sizeMultiplier)

        /** Creates a [Request] thumbnail for [model] with optional [options]. */
        public fun request(model: Any?, options: GlideRequestOptions? = null): GlideThumbnail =
            Request(model = model, options = options)

        /** Creates a [Request] thumbnail for [model] configured by [block]. */
        public fun request(
            model: Any?,
            block: GlideRequestOptionsBuilder.() -> Unit,
        ): GlideThumbnail = Request(model = model, options = glideRequestOptions(block))

        /** Chains [thumbnails] in priority order (first = highest priority thumbnail). */
        public fun chain(vararg thumbnails: GlideThumbnail): GlideThumbnail =
            Chain.of(thumbnails.toList())

        /** Chains [thumbnails] in priority order (first = highest priority thumbnail). */
        public fun chain(thumbnails: List<GlideThumbnail>): GlideThumbnail = Chain.of(thumbnails)
    }
}

/**
 * Declarative error fallback request executed via `:glide-core`'s
 * [com.bumptech.glide.core.request.CoreErrorRequestCoordinator] when the primary request fails.
 *
 * @sample com.bumptech.glide.compose.samples.glideErrorRequestSample
 */
@Immutable
public data class GlideErrorRequest(
    /** Model to load if the primary request fails, or `null`. */
    public val model: Any?,
    /** Optional [GlideRequestOptions] applied when executing the error fallback request. */
    public val options: GlideRequestOptions? = null,
) {
    public companion object {
        /** Creates a [GlideErrorRequest] for [model] configured by [block]. */
        public fun create(
            model: Any?,
            block: GlideRequestOptionsBuilder.() -> Unit = {},
        ): GlideErrorRequest =
            GlideErrorRequest(model = model, options = glideRequestOptions(block))
    }
}

/**
 * Immutable, non-`Cloneable`, Compose-stable request options snapshot backed cleanly by
 * `:glide-core`'s [RequestConfig] concepts alongside declarative [thumbnail], [errorRequest], and
 * `null`-model [fallbackModel] support.
 *
 * Recomposing [GlideImage], [GlideSubcomposition], or [rememberGlidePainter] with structurally
 * equal or equivalent [GlideRequestOptions] instances reuses the active request without tearing
 * down in-flight loads.
 *
 * @sample com.bumptech.glide.compose.samples.glideRequestOptionsSample
 */
@Immutable
@Suppress("LongParameterList", "TooManyFunctions")
public data class GlideRequestOptions(
    /** Explicit target pixel dimensions, or `null` to observe Compose layout constraints. */
    public val overrideSize: GlideSize? = null,
    /** Strategy controlling source and decoded-resource disk caching. */
    public val diskCacheStrategy: CoreDiskCacheStrategy = CoreDiskCacheStrategy.AUTOMATIC,
    /** Scheduling priority for this request. */
    public val priority: CorePriority = CorePriority.NORMAL,
    /** Cache invalidation key mixed into memory and disk cache keys. */
    public val signature: CoreKey = CoreEmptySignature,
    /** Immutable snapshot of resource transformations and transformation policy flags. */
    public val transformations: GlideTransformations = GlideTransformations.EMPTY,
    /** When `true`, skips source fetches and only retrieves from memory or disk caches. */
    public val onlyRetrieveFromCache: Boolean = false,
    /** When `true`, bypasses reading from and writing to the memory cache. */
    public val skipMemoryCache: Boolean = false,
    /** Multiplier in `[0f, 1f]` applied to target dimensions. */
    public val sizeMultiplier: Float = 1f,
    /** Optional HTTP/load timeout in milliseconds (`>= 0`), or `null` for pipeline default. */
    public val timeoutMillis: Int? = null,
    /** Optional progressive thumbnail specification wired via `CoreThumbnailRequestCoordinator`. */
    public val thumbnail: GlideThumbnail? = null,
    /** Optional fallback request run via `CoreErrorRequestCoordinator` when primary fails. */
    public val errorRequest: GlideErrorRequest? = null,
    /** Optional fallback model loaded via `CoreErrorRequestCoordinator` when `model == null`. */
    public val fallbackModel: Any? = null,
    /** Optional downsampling strategy override, or `null` to preserve `ContentScale` / default. */
    public val downsampleStrategy: CoreDownsampleStrategy? = null,
    /** When `true`, clears the loaded image whenever lifecycle transitions to stopped. */
    public val clearOnStop: Boolean = false,
    /** Immutable snapshot of additional custom [CoreOption] entries. */
    public val extraOptions: GlideExtraOptions = GlideExtraOptions.EMPTY,
) {
    init {
        require(sizeMultiplier in 0f..1f) {
            "sizeMultiplier must be between 0 and 1, got $sizeMultiplier"
        }
        require(timeoutMillis == null || timeoutMillis >= 0) {
            "timeoutMillis must be >= 0 when specified, got $timeoutMillis"
        }
    }

    internal val hasChildRequestBuilders: Boolean
        get() =
            (thumbnail != null && thumbnail !is GlideThumbnail.SizeMultiplier) ||
                errorRequest != null ||
                fallbackModel != null

    internal var explicitMask: Int = computeNonDefaultMask()

    private fun computeNonDefaultMask(): Int {
        var mask = computeCoreNonDefaultMask()
        if (timeoutMillis != null) mask = mask or BIT_TIMEOUT_MILLIS
        if (thumbnail != null) mask = mask or BIT_THUMBNAIL
        if (errorRequest != null) mask = mask or BIT_ERROR_REQUEST
        if (fallbackModel != null) mask = mask or BIT_FALLBACK_MODEL
        if (downsampleStrategy != null) mask = mask or BIT_DOWNSAMPLE_STRATEGY
        if (clearOnStop) mask = mask or BIT_CLEAR_ON_STOP
        if (!extraOptions.isEmpty) mask = mask or BIT_EXTRA_OPTIONS
        return mask
    }

    private fun computeCoreNonDefaultMask(): Int {
        var mask = 0
        if (overrideSize != null) mask = mask or BIT_OVERRIDE_SIZE
        if (diskCacheStrategy != CoreDiskCacheStrategy.AUTOMATIC) {
            mask = mask or BIT_DISK_CACHE_STRATEGY
        }
        if (priority != CorePriority.NORMAL) mask = mask or BIT_PRIORITY
        if (signature != CoreEmptySignature) mask = mask or BIT_SIGNATURE
        if (transformations != GlideTransformations.EMPTY) mask = mask or BIT_TRANSFORMATIONS
        if (onlyRetrieveFromCache) mask = mask or BIT_ONLY_RETRIEVE_FROM_CACHE
        if (skipMemoryCache) mask = mask or BIT_SKIP_MEMORY_CACHE
        if (sizeMultiplier != 1f) mask = mask or BIT_SIZE_MULTIPLIER
        return mask
    }

    /**
     * Converts this snapshot into an immutable `:glide-core` [RequestConfig].
     *
     * Note that [thumbnail], [errorRequest], [fallbackModel], and [clearOnStop] are coordinator/
     * lifecycle properties applied on [GlideRequestBuilder] by [applyTo].
     */
    public fun toRequestConfig(): RequestConfig = applyConfigTo(RequestConfig.DEFAULT)

    internal fun applyConfigTo(baseConfig: RequestConfig): RequestConfig =
        if ((explicitMask and CONFIG_EXPLICIT_MASK) == 0) {
            baseConfig
        } else {
            baseConfig.copy { applyFieldsToConfigBuilder(this, baseConfig) }
        }

    private fun applyFieldsToConfigBuilder(
        builder: RequestConfig.Builder,
        baseConfig: RequestConfig,
    ) {
        val mask = explicitMask
        if ((mask and BIT_OVERRIDE_SIZE) != 0) {
            val size = overrideSize
            if (size != null) {
                builder.override(size.width, size.height)
            } else if (
                baseConfig.overrideWidth != CoreTarget.SIZE_ORIGINAL ||
                    baseConfig.overrideHeight != CoreTarget.SIZE_ORIGINAL
            ) {
                builder.override(CoreTarget.SIZE_ORIGINAL, CoreTarget.SIZE_ORIGINAL)
            }
        }
        if ((mask and BIT_DISK_CACHE_STRATEGY) != 0) builder.diskCacheStrategy(diskCacheStrategy)
        if ((mask and BIT_PRIORITY) != 0) builder.priority(priority)
        if ((mask and BIT_SIGNATURE) != 0) builder.signature(signature)
        if ((mask and BIT_ONLY_RETRIEVE_FROM_CACHE) != 0) {
            builder.onlyRetrieveFromCache(onlyRetrieveFromCache)
        }
        if ((mask and BIT_SKIP_MEMORY_CACHE) != 0) builder.skipMemoryCache(skipMemoryCache)
        if ((mask and BIT_SIZE_MULTIPLIER) != 0) builder.sizeMultiplier(sizeMultiplier)
        applyTransformAndOptionFields(builder, mask)
    }

    private fun applyTransformAndOptionFields(builder: RequestConfig.Builder, mask: Int) {
        if ((mask and BIT_TRANSFORMATIONS) != 0) {
            if (!transformations.isAllowed) {
                builder.dontTransform()
            } else {
                builder.transformations(
                    transformations = transformations.asMap(),
                    isRequired = transformations.isRequired,
                    isScaleOnly = transformations.isScaleOnlyOrNoTransform,
                )
            }
        }
        if ((mask and BIT_EXTRA_OPTIONS) != 0 && !extraOptions.isEmpty) {
            extraOptions.applyTo(builder)
        }
        val strategy = downsampleStrategy
        if (strategy != null) {
            builder.option(CoreDownsampleStrategy.OPTION, strategy)
        } else if (!transformations.isAllowed) {
            builder.option(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.NONE)
        }
        val timeout = timeoutMillis
        if (timeout != null) {
            builder.option(GLIDE_TIMEOUT_OPTION, timeout)
        }
    }

    /**
     * Applies these options on top of [builder], returning a new immutable [GlideRequestBuilder].
     *
     * Preserves [builder]'s existing [com.bumptech.glide.core.load.CoreOptions] (for example
     * `ContentScale`-derived downsampling or `:glide-compose-resources` qualifiers) unless
     * explicitly overridden here, and preserves [builder]'s override dimensions when [overrideSize]
     * is `null` and unset.
     */
    public fun applyTo(builder: GlideRequestBuilder): GlideRequestBuilder =
        builder.applyOptions(this)

    /**
     * Returns `true` if this options snapshot is structurally equivalent to [other], including
     * [CoreModel.isEquivalentTo] checks across [thumbnail], [errorRequest], and [fallbackModel].
     */
    public fun isEquivalentTo(other: GlideRequestOptions?): Boolean =
        when {
            this === other -> true
            other == null -> false
            else ->
                hasSameConfigProperties(other) &&
                    thumbnailsAreEquivalent(thumbnail, other.thumbnail) &&
                    errorsAreEquivalent(errorRequest, other.errorRequest) &&
                    modelsAreEquivalent(fallbackModel, other.fallbackModel)
        }

    /** Returns a derived [GlideRequestOptions] configured by applying [block] to a builder copy. */
    public fun copy(block: GlideRequestOptionsBuilder.() -> Unit): GlideRequestOptions =
        GlideRequestOptionsBuilder(this).apply(block).build()

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is GlideRequestOptions &&
                hasSameConfigProperties(other) &&
                thumbnail == other.thumbnail &&
                errorRequest == other.errorRequest &&
                fallbackModel == other.fallbackModel)

    private fun hasSameConfigProperties(other: GlideRequestOptions): Boolean =
        explicitMask == other.explicitMask &&
            overrideSize == other.overrideSize &&
            diskCacheStrategy == other.diskCacheStrategy &&
            priority == other.priority &&
            signature == other.signature &&
            transformations == other.transformations &&
            onlyRetrieveFromCache == other.onlyRetrieveFromCache &&
            skipMemoryCache == other.skipMemoryCache &&
            sizeMultiplier.compareTo(other.sizeMultiplier) == 0 &&
            timeoutMillis == other.timeoutMillis &&
            downsampleStrategy == other.downsampleStrategy &&
            clearOnStop == other.clearOnStop &&
            extraOptions == other.extraOptions

    override fun hashCode(): Int {
        var result = explicitMask
        result = HASH_MULTIPLIER * result + (overrideSize?.hashCode() ?: 0)
        result = HASH_MULTIPLIER * result + diskCacheStrategy.hashCode()
        result = HASH_MULTIPLIER * result + priority.hashCode()
        result = HASH_MULTIPLIER * result + signature.hashCode()
        result = HASH_MULTIPLIER * result + transformations.hashCode()
        result = HASH_MULTIPLIER * result + onlyRetrieveFromCache.hashCode()
        result = HASH_MULTIPLIER * result + skipMemoryCache.hashCode()
        result = HASH_MULTIPLIER * result + sizeMultiplier.toBits()
        result = HASH_MULTIPLIER * result + (timeoutMillis ?: 0)
        result = HASH_MULTIPLIER * result + (thumbnail?.hashCode() ?: 0)
        result = HASH_MULTIPLIER * result + (errorRequest?.hashCode() ?: 0)
        result = HASH_MULTIPLIER * result + (fallbackModel?.hashCode() ?: 0)
        result = HASH_MULTIPLIER * result + (downsampleStrategy?.hashCode() ?: 0)
        result = HASH_MULTIPLIER * result + clearOnStop.hashCode()
        result = HASH_MULTIPLIER * result + extraOptions.hashCode()
        return result
    }

    public companion object {
        /** Default immutable [GlideRequestOptions] instance. */
        public val DEFAULT: GlideRequestOptions = GlideRequestOptions()

        /** Returns a fresh [GlideRequestOptionsBuilder] initialized with defaults. */
        public fun builder(): GlideRequestOptionsBuilder = GlideRequestOptionsBuilder()
    }
}

/**
 * Mutable DSL builder for constructing an immutable [GlideRequestOptions].
 *
 * @sample com.bumptech.glide.compose.samples.glideRequestOptionsSample
 */
@Suppress("TooManyFunctions")
public class GlideRequestOptionsBuilder {
    private var explicitMask: Int = 0

    /** Explicit target pixel dimensions, or `null` to resolve from layout constraints. */
    public var overrideSize: GlideSize? = null
        set(value) {
            field = value
            explicitMask = explicitMask or BIT_OVERRIDE_SIZE
        }

    /** Strategy controlling source and decoded-resource disk caching. */
    public var diskCacheStrategy: CoreDiskCacheStrategy = CoreDiskCacheStrategy.AUTOMATIC
        set(value) {
            field = value
            explicitMask = explicitMask or BIT_DISK_CACHE_STRATEGY
        }

    /** Scheduling priority for this request. */
    public var priority: CorePriority = CorePriority.NORMAL
        set(value) {
            field = value
            explicitMask = explicitMask or BIT_PRIORITY
        }

    /** Cache invalidation key mixed into memory and disk cache keys. */
    public var signature: CoreKey = CoreEmptySignature
        set(value) {
            field = value
            explicitMask = explicitMask or BIT_SIGNATURE
        }

    /** Resource transformations and transformation policy flags. */
    public var transformations: GlideTransformations = GlideTransformations.EMPTY
        set(value) {
            field = value
            explicitMask = explicitMask or BIT_TRANSFORMATIONS
        }

    /** When `true`, skips source fetches and only retrieves from caches. */
    public var onlyRetrieveFromCache: Boolean = false
        set(value) {
            field = value
            explicitMask = explicitMask or BIT_ONLY_RETRIEVE_FROM_CACHE
        }

    /** When `true`, bypasses reading from and writing to the memory cache. */
    public var skipMemoryCache: Boolean = false
        set(value) {
            field = value
            explicitMask = explicitMask or BIT_SKIP_MEMORY_CACHE
        }

    /** Multiplier in `[0f, 1f]` applied to target dimensions. */
    public var sizeMultiplier: Float = 1f
        set(value) {
            require(value in 0f..1f) { "sizeMultiplier must be between 0 and 1, got $value" }
            field = value
            explicitMask = explicitMask or BIT_SIZE_MULTIPLIER
        }

    /** Optional HTTP/load timeout in milliseconds (`>= 0`), or `null`. */
    public var timeoutMillis: Int? = null
        set(value) {
            require(value == null || value >= 0) {
                "timeoutMillis must be >= 0 when specified, got $value"
            }
            field = value
            explicitMask = explicitMask or BIT_TIMEOUT_MILLIS
        }

    /** Optional progressive thumbnail specification. */
    public var thumbnail: GlideThumbnail? = null
        set(value) {
            field = value
            explicitMask = explicitMask or BIT_THUMBNAIL
        }

    /** Optional error fallback request run when the primary load fails. */
    public var errorRequest: GlideErrorRequest? = null
        set(value) {
            field = value
            explicitMask = explicitMask or BIT_ERROR_REQUEST
        }

    /** Optional fallback model loaded when `model == null`. */
    public var fallbackModel: Any? = null
        set(value) {
            field = value
            explicitMask = explicitMask or BIT_FALLBACK_MODEL
        }

    /** Optional downsampling strategy override. */
    public var downsampleStrategy: CoreDownsampleStrategy? = null
        set(value) {
            field = value
            explicitMask = explicitMask or BIT_DOWNSAMPLE_STRATEGY
        }

    /** When `true`, clears the loaded image whenever lifecycle stops. */
    public var clearOnStop: Boolean = false
        set(value) {
            field = value
            explicitMask = explicitMask or BIT_CLEAR_ON_STOP
        }

    /** Additional custom [CoreOption] entries. */
    public var extraOptions: GlideExtraOptions = GlideExtraOptions.EMPTY
        set(value) {
            field = value
            explicitMask = explicitMask or BIT_EXTRA_OPTIONS
        }

    /** Creates a new [GlideRequestOptionsBuilder] populated with defaults. */
    public constructor()

    /** Creates a new [GlideRequestOptionsBuilder] initialized from [source]. */
    public constructor(source: GlideRequestOptions) {
        overrideSize = source.overrideSize
        diskCacheStrategy = source.diskCacheStrategy
        priority = source.priority
        signature = source.signature
        transformations = source.transformations
        onlyRetrieveFromCache = source.onlyRetrieveFromCache
        skipMemoryCache = source.skipMemoryCache
        sizeMultiplier = source.sizeMultiplier
        timeoutMillis = source.timeoutMillis
        thumbnail = source.thumbnail
        errorRequest = source.errorRequest
        fallbackModel = source.fallbackModel
        downsampleStrategy = source.downsampleStrategy
        clearOnStop = source.clearOnStop
        extraOptions = source.extraOptions
        explicitMask = source.explicitMask
    }

    /** Overrides target dimensions to [width] x [height] pixels. */
    public fun override(width: Int, height: Int): GlideRequestOptionsBuilder = apply {
        overrideSize = GlideSize(width, height)
    }

    /** Overrides target dimensions to [size] x [size] pixels. */
    public fun override(size: Int): GlideRequestOptionsBuilder = override(size, size)

    /** Sets [overrideSize] explicitly (or `null` to infer from layout). */
    public fun override(size: GlideSize?): GlideRequestOptionsBuilder = apply {
        overrideSize = size
    }

    /** Sets [sizeMultiplier] in `[0f, 1f]`. */
    public fun sizeMultiplier(multiplier: Float): GlideRequestOptionsBuilder = apply {
        sizeMultiplier = multiplier
    }

    /** Sets [diskCacheStrategy]. */
    public fun diskCacheStrategy(strategy: CoreDiskCacheStrategy): GlideRequestOptionsBuilder =
        apply {
            diskCacheStrategy = strategy
        }

    /** Sets [priority]. */
    public fun priority(priority: CorePriority): GlideRequestOptionsBuilder = apply {
        this.priority = priority
    }

    /** Sets cache invalidation [signature]. */
    public fun signature(signature: CoreKey): GlideRequestOptionsBuilder = apply {
        this.signature = signature
    }

    /** Sets [skipMemoryCache]. */
    public fun skipMemoryCache(skip: Boolean): GlideRequestOptionsBuilder = apply {
        skipMemoryCache = skip
    }

    /** Sets `skipMemoryCache = !cacheable`. */
    public fun memoryCacheable(cacheable: Boolean): GlideRequestOptionsBuilder = apply {
        skipMemoryCache = !cacheable
    }

    /** Sets [onlyRetrieveFromCache]. */
    public fun onlyRetrieveFromCache(flag: Boolean): GlideRequestOptionsBuilder = apply {
        onlyRetrieveFromCache = flag
    }

    /** Sets [timeoutMillis] (`>= 0`, or `null`). */
    public fun timeout(timeoutMillis: Int?): GlideRequestOptionsBuilder = apply {
        this.timeoutMillis = timeoutMillis
    }

    /** Sets [downsampleStrategy] to [CoreDownsampleStrategy.CENTER_OUTSIDE]. */
    public fun centerCrop(): GlideRequestOptionsBuilder =
        downsample(CoreDownsampleStrategy.CENTER_OUTSIDE)

    /** Sets [downsampleStrategy] to [CoreDownsampleStrategy.CENTER_INSIDE]. */
    public fun centerInside(): GlideRequestOptionsBuilder =
        downsample(CoreDownsampleStrategy.CENTER_INSIDE)

    /** Sets [downsampleStrategy] to [CoreDownsampleStrategy.FIT_CENTER]. */
    public fun fitCenter(): GlideRequestOptionsBuilder =
        downsample(CoreDownsampleStrategy.FIT_CENTER)

    /** Sets [downsampleStrategy]. */
    public fun downsample(strategy: CoreDownsampleStrategy?): GlideRequestOptionsBuilder = apply {
        downsampleStrategy = strategy
    }

    /** Registers a required [transformation] for [resourceClass]. */
    public fun <T : Any> transform(
        resourceClass: KClass<T>,
        transformation: CoreTransformation<T>,
        isScaleOnly: Boolean = false,
    ): GlideRequestOptionsBuilder = apply {
        transformations =
            transformations.withTransform(
                resourceClass = resourceClass,
                transformation = transformation,
                isScaleOnly = isScaleOnly,
            )
    }

    /** Registers an optional [transformation] for [resourceClass]. */
    public fun <T : Any> optionalTransform(
        resourceClass: KClass<T>,
        transformation: CoreTransformation<T>,
        isScaleOnly: Boolean = false,
    ): GlideRequestOptionsBuilder = apply {
        transformations =
            transformations.withOptionalTransform(
                resourceClass = resourceClass,
                transformation = transformation,
                isScaleOnly = isScaleOnly,
            )
    }

    /** Replaces [transformations] with [transformations]. */
    public fun transformations(transformations: GlideTransformations): GlideRequestOptionsBuilder =
        apply {
            this.transformations = transformations
        }

    /**
     * Disables transformations and resets [downsampleStrategy] to [CoreDownsampleStrategy.NONE].
     */
    public fun dontTransform(): GlideRequestOptionsBuilder = apply {
        transformations = GlideTransformations.DISABLED
        downsampleStrategy = CoreDownsampleStrategy.NONE
    }

    /** Sets [thumbnail] directly. */
    public fun thumbnail(thumbnail: GlideThumbnail): GlideRequestOptionsBuilder = apply {
        this.thumbnail = thumbnail
    }

    /** Configures a [GlideThumbnail.SizeMultiplier] thumbnail. */
    public fun thumbnail(sizeMultiplier: Float): GlideRequestOptionsBuilder =
        thumbnail(GlideThumbnail.SizeMultiplier(sizeMultiplier))

    /**
     * Configures a [GlideThumbnail.Request] thumbnail for [model], applies a [GlideThumbnail]
     * directly if passed, or clears any configured thumbnail if `null`.
     */
    public fun thumbnail(model: Any?): GlideRequestOptionsBuilder = apply {
        this.thumbnail =
            when (model) {
                null -> null
                is GlideThumbnail -> model
                else -> GlideThumbnail.Request(model = model)
            }
    }

    /** Configures a [GlideThumbnail.Request] thumbnail for [model] customized by [block]. */
    public fun thumbnail(
        model: Any?,
        block: GlideRequestOptionsBuilder.() -> Unit,
    ): GlideRequestOptionsBuilder =
        thumbnail(GlideThumbnail.Request(model = model, options = glideRequestOptions(block)))

    /** Configures a chained [GlideThumbnail] list in priority order. */
    public fun thumbnail(vararg thumbnails: GlideThumbnail): GlideRequestOptionsBuilder =
        thumbnail(thumbnails.toList())

    /** Configures a chained [GlideThumbnail] list in priority order. */
    public fun thumbnail(thumbnails: List<GlideThumbnail>): GlideRequestOptionsBuilder =
        when (thumbnails.size) {
            0 -> thumbnail(null)
            1 -> thumbnail(thumbnails.first())
            else -> thumbnail(GlideThumbnail.Chain.of(thumbnails))
        }

    /** Sets [errorRequest] directly. */
    public fun error(errorRequest: GlideErrorRequest): GlideRequestOptionsBuilder = apply {
        this.errorRequest = errorRequest
    }

    /**
     * Configures a [GlideErrorRequest] for [model], applies a [GlideErrorRequest] directly if
     * passed, or clears any configured error request if `null`.
     */
    public fun error(model: Any?): GlideRequestOptionsBuilder = apply {
        this.errorRequest =
            when (model) {
                null -> null
                is GlideErrorRequest -> model
                else -> GlideErrorRequest(model = model)
            }
    }

    /** Configures a [GlideErrorRequest] for [model] customized by [block]. */
    public fun error(
        model: Any?,
        block: GlideRequestOptionsBuilder.() -> Unit,
    ): GlideRequestOptionsBuilder =
        error(GlideErrorRequest(model = model, options = glideRequestOptions(block)))

    /** Sets [fallbackModel] used when the primary request's `model` is `null`. */
    public fun fallback(model: Any?): GlideRequestOptionsBuilder = apply { fallbackModel = model }

    /** Sets [clearOnStop]. */
    public fun clearOnStop(enabled: Boolean): GlideRequestOptionsBuilder = apply {
        clearOnStop = enabled
    }

    /** Sets a custom [CoreOption] value. */
    @Suppress("UNCHECKED_CAST")
    public fun <T : Any> option(option: CoreOption<T>, value: T): GlideRequestOptionsBuilder =
        apply {
            when (option) {
                CoreDownsampleStrategy.OPTION ->
                    downsampleStrategy = value as CoreDownsampleStrategy
                GLIDE_TIMEOUT_OPTION -> timeoutMillis = value as Int
                else -> extraOptions = extraOptions.withOption(option, value)
            }
        }

    /** Builds an immutable [GlideRequestOptions] snapshot from this builder's current state. */
    public fun build(): GlideRequestOptions =
        if (explicitMask == 0) {
            GlideRequestOptions.DEFAULT
        } else {
            GlideRequestOptions(
                    overrideSize = overrideSize,
                    diskCacheStrategy = diskCacheStrategy,
                    priority = priority,
                    signature = signature,
                    transformations = transformations,
                    onlyRetrieveFromCache = onlyRetrieveFromCache,
                    skipMemoryCache = skipMemoryCache,
                    sizeMultiplier = sizeMultiplier,
                    timeoutMillis = timeoutMillis,
                    thumbnail = thumbnail,
                    errorRequest = errorRequest,
                    fallbackModel = fallbackModel,
                    downsampleStrategy = downsampleStrategy,
                    clearOnStop = clearOnStop,
                    extraOptions = extraOptions,
                )
                .apply { explicitMask = this@GlideRequestOptionsBuilder.explicitMask }
        }
}

/**
 * DSL helper for constructing an immutable [GlideRequestOptions] snapshot.
 *
 * @sample com.bumptech.glide.compose.samples.glideRequestOptionsSample
 */
public fun glideRequestOptions(block: GlideRequestOptionsBuilder.() -> Unit): GlideRequestOptions =
    GlideRequestOptionsBuilder().apply(block).build()

internal fun modelsAreEquivalent(a: Any?, b: Any?): Boolean =
    when {
        a == null -> b == null
        a is CoreModel -> a.isEquivalentTo(b)
        else -> a == b
    }

internal fun thumbnailsAreEquivalent(a: GlideThumbnail?, b: GlideThumbnail?): Boolean =
    when {
        a === b -> true
        a is GlideThumbnail.SizeMultiplier && b is GlideThumbnail.SizeMultiplier ->
            a.sizeMultiplier.compareTo(b.sizeMultiplier) == 0
        a is GlideThumbnail.Request && b is GlideThumbnail.Request ->
            modelsAreEquivalent(a.model, b.model) &&
                (a.options?.isEquivalentTo(b.options) ?: (b.options == null))
        a is GlideThumbnail.Chain && b is GlideThumbnail.Chain ->
            a.thumbnails.size == b.thumbnails.size &&
                a.thumbnails.indices.all { i ->
                    thumbnailsAreEquivalent(a.thumbnails[i], b.thumbnails[i])
                }
        else -> false
    }

internal fun errorsAreEquivalent(a: GlideErrorRequest?, b: GlideErrorRequest?): Boolean =
    when {
        a === b -> true
        a != null && b != null ->
            modelsAreEquivalent(a.model, b.model) &&
                (a.options?.isEquivalentTo(b.options) ?: (b.options == null))
        else -> false
    }

private class ImmutableMap<K, V>(private val delegate: Map<K, V>) : Map<K, V> by delegate {
    override fun equals(other: Any?): Boolean = delegate == other

    override fun hashCode(): Int = delegate.hashCode()

    override fun toString(): String = delegate.toString()

    companion object {
        private val EMPTY = ImmutableMap<Any?, Any?>(emptyMap())

        @Suppress("UNCHECKED_CAST") fun <K, V> empty(): Map<K, V> = EMPTY as Map<K, V>

        fun <K, V> copyOf(source: Map<K, V>): Map<K, V> =
            if (source.isEmpty()) empty() else ImmutableMap(LinkedHashMap(source))
    }
}

private class ImmutableList<E>(private val delegate: List<E>) : List<E> by delegate {
    override fun equals(other: Any?): Boolean = delegate == other

    override fun hashCode(): Int = delegate.hashCode()

    override fun toString(): String = delegate.toString()

    companion object {
        private val EMPTY = ImmutableList<Any?>(emptyList())

        @Suppress("UNCHECKED_CAST") fun <E> empty(): List<E> = EMPTY as List<E>

        fun <E> copyOf(source: List<E>): List<E> =
            if (source.isEmpty()) empty() else ImmutableList(ArrayList(source))
    }
}
