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
import com.bumptech.glide.core.signature.CoreEmptySignature
import kotlin.reflect.KClass

private const val HASH_MULTIPLIER = 31
private const val DEFAULT_HTTP_TIMEOUT_MS = 2500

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
@Suppress("LongParameterList")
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

    /**
     * Converts this snapshot into an immutable `:glide-core` [RequestConfig].
     *
     * Note that [thumbnail], [errorRequest], [fallbackModel], and [clearOnStop] are coordinator/
     * lifecycle properties applied on [GlideRequestBuilder] by [applyTo].
     */
    public fun toRequestConfig(): RequestConfig =
        RequestConfig.builder().apply { applyFieldsToConfigBuilder(this) }.build()

    /**
     * Applies these options on top of [builder], returning a new immutable [GlideRequestBuilder].
     *
     * Preserves [builder]'s existing [com.bumptech.glide.core.load.CoreOptions] (for example
     * `ContentScale`-derived downsampling or `:glide-compose-resources` qualifiers) unless
     * explicitly overridden here, and preserves [builder]'s override dimensions when [overrideSize]
     * is `null`.
     */
    public fun applyTo(builder: GlideRequestBuilder): GlideRequestBuilder {
        if (this == DEFAULT) {
            return builder
        }
        val updatedConfig =
            builder.config.copy {
                applyFieldsToConfigBuilder(this, overrideDefaultIfMatchingDefault = false)
            }
        val explicitDiskCache =
            builder.hasExplicitDiskCacheStrategy || diskCacheStrategy != DEFAULT.diskCacheStrategy
        val explicitMemoryCache =
            builder.hasExplicitMemoryCacheable || skipMemoryCache != DEFAULT.skipMemoryCache
        var updated =
            builder.copyInternal(
                config = updatedConfig,
                clearOnStop = builder.clearOnStop || clearOnStop,
                hasExplicitOverride = builder.hasExplicitOverride || overrideSize != null,
                hasExplicitPriority = builder.hasExplicitPriority || priority != DEFAULT.priority,
                hasExplicitDiskCacheStrategy = explicitDiskCache,
                hasExplicitMemoryCacheable = explicitMemoryCache,
            )
        if (thumbnail != null) {
            updated = updated.applyThumbnailSpec(thumbnail)
        }
        if (errorRequest != null) {
            updated =
                updated.error(
                    updated.createChildRequestBuilder(
                        childModel = errorRequest.model,
                        childOptions = errorRequest.options,
                    )
                )
        }
        if (fallbackModel != null) {
            updated =
                updated.fallback(
                    updated.createChildRequestBuilder(
                        childModel = fallbackModel,
                        childOptions = null,
                    )
                )
        }
        return updated
    }

    /**
     * Returns `true` if this options snapshot is structurally equivalent to [other], including
     * [CoreModel.isEquivalentTo] checks across [thumbnail], [errorRequest], and [fallbackModel].
     */
    public fun isEquivalentTo(other: GlideRequestOptions?): Boolean =
        when {
            this === other -> true
            other == null -> false
            else ->
                hasSamePrimaryFields(other) &&
                    hasSameAuxiliaryFields(other) &&
                    thumbnailsAreEquivalent(thumbnail, other.thumbnail) &&
                    errorsAreEquivalent(errorRequest, other.errorRequest) &&
                    modelsAreEquivalent(fallbackModel, other.fallbackModel)
        }

    /** Returns a derived [GlideRequestOptions] configured by applying [block] to a builder copy. */
    public fun copy(block: GlideRequestOptionsBuilder.() -> Unit): GlideRequestOptions =
        GlideRequestOptionsBuilder(this).apply(block).build()

    private fun hasSamePrimaryFields(other: GlideRequestOptions): Boolean =
        overrideSize == other.overrideSize &&
            diskCacheStrategy == other.diskCacheStrategy &&
            priority == other.priority &&
            signature == other.signature &&
            transformations == other.transformations &&
            onlyRetrieveFromCache == other.onlyRetrieveFromCache &&
            skipMemoryCache == other.skipMemoryCache &&
            sizeMultiplier.compareTo(other.sizeMultiplier) == 0

    private fun hasSameAuxiliaryFields(other: GlideRequestOptions): Boolean =
        timeoutMillis == other.timeoutMillis &&
            downsampleStrategy == other.downsampleStrategy &&
            clearOnStop == other.clearOnStop &&
            extraOptions == other.extraOptions

    private fun applyFieldsToConfigBuilder(
        builder: RequestConfig.Builder,
        overrideDefaultIfMatchingDefault: Boolean = true,
    ) {
        applySizeAndCacheFields(builder, overrideDefaultIfMatchingDefault)
        applyTransformationsToConfigBuilder(builder, overrideDefaultIfMatchingDefault)
        applyOptionsAndStrategies(builder)
    }

    private fun applySizeAndCacheFields(builder: RequestConfig.Builder, forceDefaults: Boolean) {
        if (overrideSize != null) {
            builder.override(overrideSize.width, overrideSize.height)
        }
        if (forceDefaults || diskCacheStrategy != DEFAULT.diskCacheStrategy) {
            builder.diskCacheStrategy(diskCacheStrategy)
        }
        if (forceDefaults || priority != DEFAULT.priority) {
            builder.priority(priority)
        }
        if (forceDefaults || signature != DEFAULT.signature) {
            builder.signature(signature)
        }
        if (forceDefaults || onlyRetrieveFromCache != DEFAULT.onlyRetrieveFromCache) {
            builder.onlyRetrieveFromCache(onlyRetrieveFromCache)
        }
        if (forceDefaults || skipMemoryCache != DEFAULT.skipMemoryCache) {
            builder.skipMemoryCache(skipMemoryCache)
        }
        if (forceDefaults || sizeMultiplier.compareTo(DEFAULT.sizeMultiplier) != 0) {
            builder.sizeMultiplier(sizeMultiplier)
        }
    }

    private fun applyOptionsAndStrategies(builder: RequestConfig.Builder) {
        extraOptions.applyTo(builder)
        if (downsampleStrategy != null) {
            builder.option(CoreDownsampleStrategy.OPTION, downsampleStrategy)
        } else if (!transformations.isAllowed) {
            builder.option(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.NONE)
        }
        if (timeoutMillis != null) {
            builder.option(GLIDE_TIMEOUT_OPTION, timeoutMillis)
        }
    }

    private fun applyTransformationsToConfigBuilder(
        builder: RequestConfig.Builder,
        overrideDefaultIfMatchingDefault: Boolean,
    ) {
        if (!transformations.isAllowed) {
            builder.dontTransform()
        } else if (!transformations.isEmpty || overrideDefaultIfMatchingDefault) {
            builder.transformations(
                transformations = transformations.asMap(),
                isRequired = transformations.isRequired,
                isScaleOnly = transformations.isScaleOnlyOrNoTransform,
            )
        }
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
    /** Explicit target pixel dimensions, or `null` to resolve from layout constraints. */
    public var overrideSize: GlideSize? = null

    /** Strategy controlling source and decoded-resource disk caching. */
    public var diskCacheStrategy: CoreDiskCacheStrategy = CoreDiskCacheStrategy.AUTOMATIC

    /** Scheduling priority for this request. */
    public var priority: CorePriority = CorePriority.NORMAL

    /** Cache invalidation key mixed into memory and disk cache keys. */
    public var signature: CoreKey = CoreEmptySignature

    /** Resource transformations and transformation policy flags. */
    public var transformations: GlideTransformations = GlideTransformations.EMPTY

    /** When `true`, skips source fetches and only retrieves from caches. */
    public var onlyRetrieveFromCache: Boolean = false

    /** When `true`, bypasses reading from and writing to the memory cache. */
    public var skipMemoryCache: Boolean = false

    /** Multiplier in `[0f, 1f]` applied to target dimensions. */
    public var sizeMultiplier: Float = 1f
        set(value) {
            require(value in 0f..1f) { "sizeMultiplier must be between 0 and 1, got $value" }
            field = value
        }

    /** Optional HTTP/load timeout in milliseconds (`>= 0`), or `null`. */
    public var timeoutMillis: Int? = null
        set(value) {
            require(value == null || value >= 0) {
                "timeoutMillis must be >= 0 when specified, got $value"
            }
            field = value
        }

    /** Optional progressive thumbnail specification. */
    public var thumbnail: GlideThumbnail? = null

    /** Optional error fallback request run when the primary load fails. */
    public var errorRequest: GlideErrorRequest? = null

    /** Optional fallback model loaded when `model == null`. */
    public var fallbackModel: Any? = null

    /** Optional downsampling strategy override. */
    public var downsampleStrategy: CoreDownsampleStrategy? = null

    /** When `true`, clears the loaded image whenever lifecycle stops. */
    public var clearOnStop: Boolean = false

    /** Additional custom [CoreOption] entries. */
    public var extraOptions: GlideExtraOptions = GlideExtraOptions.EMPTY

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
            modelsAreEquivalent(a.model, b.model) && optionsAreEquivalent(a.options, b.options)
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
            modelsAreEquivalent(a.model, b.model) && optionsAreEquivalent(a.options, b.options)
        else -> false
    }

private fun optionsAreEquivalent(a: GlideRequestOptions?, b: GlideRequestOptions?): Boolean =
    if (a == null) b == null else a.isEquivalentTo(b)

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
