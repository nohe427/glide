package com.bumptech.glide.compose

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreTransformation
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.request.target.CoreTarget
import kotlin.reflect.KClass

/**
 * Transforms a [GlideRequestBuilder] to configure options for a [GlideImage] load.
 *
 * @sample com.bumptech.glide.compose.samples.glideRequestBuilderSample
 */
public typealias GlideRequestBuilderTransform = (GlideRequestBuilder) -> GlideRequestBuilder

/**
 * Multiplatform request manager entry point for `:glide-compose`, wrapping a [GlideCore] instance
 * and an optional [defaultConfig] applied to all requests created via [load].
 *
 * @sample com.bumptech.glide.compose.samples.glideRequestManagerSample
 */
@Stable
public class GlideRequestManager
internal constructor(
    /** The underlying [GlideCore] pipeline used to execute image requests. */
    public val glideCore: GlideCore,
    /** Default [RequestConfig] applied to requests built by [load]. */
    public val defaultConfig: RequestConfig = RequestConfig.DEFAULT,
    private val modelOptionsKey: Any? = null,
    private val modelOptionsProvider: ((model: Any?) -> GlideExtraOptions)? = null,
) {
    /**
     * Creates a [GlideRequestManager] backed by [glideCore] and an optional [defaultConfig] applied
     * to all requests created via [load].
     */
    public constructor(
        glideCore: GlideCore,
        defaultConfig: RequestConfig = RequestConfig.DEFAULT,
    ) : this(
        glideCore = glideCore,
        defaultConfig = defaultConfig,
        modelOptionsKey = null,
        modelOptionsProvider = null,
    )

    /**
     * Returns a [GlideRequestManager] sharing [glideCore] and [defaultConfig] that supplies
     * model-specific [GlideExtraOptions] via [optionsProvider] (keyed by [key] for structural
     * equality in Compose) without mutating [defaultConfig] for unrelated models.
     */
    public fun withModelOptions(
        key: Any,
        optionsProvider: (model: Any?) -> GlideExtraOptions,
    ): GlideRequestManager {
        val existingKey = modelOptionsKey
        val existingProvider = modelOptionsProvider
        val combinedKey = if (existingKey == null) key else existingKey to key
        val combinedProvider: (Any?) -> GlideExtraOptions =
            if (existingProvider == null) {
                optionsProvider
            } else {
                { model -> mergeExtraOptions(existingProvider(model), optionsProvider(model)) }
            }
        return GlideRequestManager(
            glideCore = glideCore,
            defaultConfig = defaultConfig,
            modelOptionsKey = combinedKey,
            modelOptionsProvider = combinedProvider,
        )
    }

    private val effectiveDefaultConfig: RequestConfig
        get() =
            if (defaultConfig === RequestConfig.DEFAULT) {
                glideCore.defaultRequestConfig
            } else {
                defaultConfig
            }

    /** Starts a new immutable [GlideRequestBuilder] for loading [model]. */
    public fun load(model: Any?): GlideRequestBuilder {
        val baseDefault = effectiveDefaultConfig
        val hasExplicitDiskCache =
            baseDefault.diskCacheStrategy != RequestConfig.DEFAULT.diskCacheStrategy
        val hasExplicitMemoryCache =
            baseDefault.isMemoryCacheable != RequestConfig.DEFAULT.isMemoryCacheable
        val resolvedBase =
            resolveModelCacheDefaults(
                config = baseDefault,
                defaultConfig = baseDefault,
                model = model,
                hasExplicitDiskCacheStrategy = hasExplicitDiskCache,
                hasExplicitMemoryCacheable = hasExplicitMemoryCache,
            )
        return GlideRequestBuilder(
            glideCore = glideCore,
            model = model,
            config = applyModelOptions(resolvedBase, model, modelOptionsProvider),
            clearOnStop = false,
            hasExplicitOverride =
                baseDefault.overrideWidth != CoreTarget.SIZE_ORIGINAL ||
                    baseDefault.overrideHeight != CoreTarget.SIZE_ORIGINAL,
            hasExplicitPriority = baseDefault.priority != RequestConfig.DEFAULT.priority,
            defaultConfig = baseDefault,
            hasExplicitDiskCacheStrategy = hasExplicitDiskCache,
            hasExplicitMemoryCacheable = hasExplicitMemoryCache,
            baseConfig = resolvedBase,
            modelOptionsProvider = modelOptionsProvider,
        )
    }

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is GlideRequestManager &&
                glideCore === other.glideCore &&
                defaultConfig == other.defaultConfig &&
                modelOptionsKey == other.modelOptionsKey)

    override fun hashCode(): Int {
        var result = glideCore.hashCode()
        result = HASH_MULTIPLIER * result + defaultConfig.hashCode()
        result = HASH_MULTIPLIER * result + (modelOptionsKey?.hashCode() ?: 0)
        return result
    }

    override fun toString(): String =
        if (modelOptionsKey == null) {
            "GlideRequestManager(glideCore=$glideCore, defaultConfig=$defaultConfig)"
        } else {
            "GlideRequestManager(glideCore=$glideCore, defaultConfig=$defaultConfig, " +
                "modelOptionsKey=$modelOptionsKey)"
        }

    private companion object {
        private const val HASH_MULTIPLIER = 31
    }
}

/**
 * Immutable, Compose-stable request builder backed strictly by `:glide-core`'s [GlideCore],
 * [RequestConfig], and [ImageRequest], with declarative support for progressive [thumbnail]
 * chaining, [error] fallback requests, and `null`-model [fallback] requests.
 *
 * Each builder method returns a new [GlideRequestBuilder] snapshot so instances can be safely
 * compared and remembered across Compose recompositions without shared mutable state.
 *
 * @sample com.bumptech.glide.compose.samples.glideRequestBuilderSample
 */
@Immutable
@Suppress("TooManyFunctions", "LongParameterList")
public class GlideRequestBuilder
internal constructor(
    /** The [GlideCore] pipeline that will execute this request. */
    public val glideCore: GlideCore,
    /** The model to load (for example a URL string, `CoreGlideUrl`, or custom model), or `null`. */
    public val model: Any?,
    /** Immutable `:glide-core` [RequestConfig] snapshot for this request. */
    public val config: RequestConfig,
    /**
     * When `true`, [GlidePainter] cancels and clears its loaded image whenever
     * [GlideLifecycleState] transitions to [GlideLifecycleStatus.STOPPED], and reloads when started
     * again.
     */
    public val clearOnStop: Boolean = false,
    /**
     * Progressive thumbnail [GlideRequestBuilder] chained via `CoreThumbnailRequestCoordinator`.
     */
    public val thumbnailBuilder: GlideRequestBuilder? = null,
    /** Progressive thumbnail dimension multiplier in `[0f, 1f]`, or `null` if unset. */
    public val thumbnailSizeMultiplier: Float? = null,
    /** Error fallback [GlideRequestBuilder] chained via `CoreErrorRequestCoordinator`. */
    public val errorBuilder: GlideRequestBuilder? = null,
    /** Null-model fallback [GlideRequestBuilder] chained via `CoreErrorRequestCoordinator`. */
    public val fallbackBuilder: GlideRequestBuilder? = null,
    internal val hasExplicitOverride: Boolean = false,
    internal val hasExplicitPriority: Boolean = false,
    internal val defaultConfig: RequestConfig = RequestConfig.DEFAULT,
    internal val hasExplicitDiskCacheStrategy: Boolean = false,
    internal val hasExplicitMemoryCacheable: Boolean = false,
    internal val baseConfig: RequestConfig = config,
    internal val modelOptionsProvider: ((model: Any?) -> GlideExtraOptions)? = null,
) {
    /** Returns a copy of this builder targeting [model]. */
    public fun load(model: Any?): GlideRequestBuilder {
        val resolvedBase =
            resolveModelCacheDefaults(
                config = baseConfig,
                defaultConfig = defaultConfig,
                model = model,
                hasExplicitDiskCacheStrategy = hasExplicitDiskCacheStrategy,
                hasExplicitMemoryCacheable = hasExplicitMemoryCacheable,
            )
        return copyWith(
            model = model,
            config = applyModelOptions(resolvedBase, model, modelOptionsProvider),
            baseConfig = resolvedBase,
        )
    }

    /** Applies all settings from [options] on top of this builder. */
    public fun apply(options: GlideRequestOptions): GlideRequestBuilder = applyOptions(options)

    internal fun applyOptions(options: GlideRequestOptions): GlideRequestBuilder =
        if (options.explicitMask == 0) {
            this
        } else {
            applyOptionsInternal(
                options = options,
                targetModel = model,
                targetBase = baseConfig,
                clearChildren = false,
            )
        }

    /** Overrides the target load dimensions to [width] x [height] pixels. */
    public fun override(width: Int, height: Int): GlideRequestBuilder =
        applyBaseConfig(
            updatedBase = RequestConfig.Builder(baseConfig).override(width, height).build(),
            explicitOverride = true,
            explicitPriority = hasExplicitPriority,
            explicitDiskCache = hasExplicitDiskCacheStrategy,
            explicitMemoryCache = hasExplicitMemoryCacheable,
        )

    /** Overrides the target load dimensions to [size] x [size] pixels. */
    public fun override(size: Int): GlideRequestBuilder = override(size, size)

    /** Applies [CoreDownsampleStrategy.CENTER_OUTSIDE] downsampling suitable for center-crop. */
    public fun centerCrop(): GlideRequestBuilder = downsample(CoreDownsampleStrategy.CENTER_OUTSIDE)

    /** Applies [CoreDownsampleStrategy.CENTER_INSIDE] downsampling (never upscales). */
    public fun centerInside(): GlideRequestBuilder =
        downsample(CoreDownsampleStrategy.CENTER_INSIDE)

    /** Applies [CoreDownsampleStrategy.FIT_CENTER] downsampling. */
    public fun fitCenter(): GlideRequestBuilder = downsample(CoreDownsampleStrategy.FIT_CENTER)

    /** Sets the [CoreDownsampleStrategy] option for decoding this request. */
    public fun downsample(strategy: CoreDownsampleStrategy): GlideRequestBuilder =
        option(CoreDownsampleStrategy.OPTION, strategy)

    /** Sets the [CoreDiskCacheStrategy] for this request. */
    public fun diskCacheStrategy(strategy: CoreDiskCacheStrategy): GlideRequestBuilder =
        applyBaseConfig(
            updatedBase = RequestConfig.Builder(baseConfig).diskCacheStrategy(strategy).build(),
            explicitOverride = hasExplicitOverride,
            explicitPriority = hasExplicitPriority,
            explicitDiskCache = true,
            explicitMemoryCache = hasExplicitMemoryCacheable,
        )

    /** Sets the scheduling [CorePriority] for this request. */
    public fun priority(priority: CorePriority): GlideRequestBuilder =
        applyBaseConfig(
            updatedBase = RequestConfig.Builder(baseConfig).priority(priority).build(),
            explicitOverride = hasExplicitOverride,
            explicitPriority = true,
            explicitDiskCache = hasExplicitDiskCacheStrategy,
            explicitMemoryCache = hasExplicitMemoryCacheable,
        )

    /** Sets a cache invalidation [signature] mixed into engine and disk cache keys. */
    public fun signature(signature: CoreKey): GlideRequestBuilder =
        withBaseConfig(RequestConfig.Builder(baseConfig).signature(signature).build())

    /** Controls whether memory caching is skipped for this request. */
    public fun skipMemoryCache(skip: Boolean): GlideRequestBuilder =
        applyBaseConfig(
            updatedBase = RequestConfig.Builder(baseConfig).skipMemoryCache(skip).build(),
            explicitOverride = hasExplicitOverride,
            explicitPriority = hasExplicitPriority,
            explicitDiskCache = hasExplicitDiskCacheStrategy,
            explicitMemoryCache = true,
        )

    /** When `true`, skips source fetches and only loads from memory or disk caches. */
    public fun onlyRetrieveFromCache(flag: Boolean): GlideRequestBuilder =
        withBaseConfig(RequestConfig.Builder(baseConfig).onlyRetrieveFromCache(flag).build())

    /** Sets the dimension [multiplier] in `[0f, 1f]` applied to target dimensions. */
    public fun sizeMultiplier(multiplier: Float): GlideRequestBuilder =
        withBaseConfig(RequestConfig.Builder(baseConfig).sizeMultiplier(multiplier).build())

    /** Sets the HTTP/fetch timeout in milliseconds (`>= 0`). */
    public fun timeout(timeoutMillis: Int): GlideRequestBuilder {
        require(timeoutMillis >= 0) {
            "timeoutMillis must be >= 0 when specified, got $timeoutMillis"
        }
        return option(GLIDE_TIMEOUT_OPTION, timeoutMillis)
    }

    /**
     * Configures whether [GlidePainter] cancels and clears this request when [GlideLifecycleState]
     * stops.
     */
    public fun clearOnStop(enabled: Boolean): GlideRequestBuilder = copyWith(clearOnStop = enabled)

    /** Registers a required [transformation] for [resourceClass]. */
    public fun <T : Any> transform(
        resourceClass: KClass<T>,
        transformation: CoreTransformation<T>,
        isScaleOnly: Boolean = false,
    ): GlideRequestBuilder =
        withBaseConfig(
            RequestConfig.Builder(baseConfig)
                .transform(resourceClass, transformation, isScaleOnly)
                .build()
        )

    /** Registers an optional [transformation] for [resourceClass]. */
    public fun <T : Any> optionalTransform(
        resourceClass: KClass<T>,
        transformation: CoreTransformation<T>,
        isScaleOnly: Boolean = false,
    ): GlideRequestBuilder =
        withBaseConfig(
            RequestConfig.Builder(baseConfig)
                .optionalTransform(resourceClass, transformation, isScaleOnly)
                .build()
        )

    /** Applies all transformation entries and policy flags from [transformations]. */
    public fun transformations(transformations: GlideTransformations): GlideRequestBuilder {
        val builder = RequestConfig.Builder(baseConfig)
        if (!transformations.isAllowed) {
            builder.dontTransform()
            builder.option(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.NONE)
        } else {
            builder.transformations(
                transformations = transformations.asMap(),
                isRequired = transformations.isRequired,
                isScaleOnly = transformations.isScaleOnlyOrNoTransform,
            )
        }
        return withBaseConfig(builder.build())
    }

    /** Disables transformations and resets downsampling to [CoreDownsampleStrategy.NONE]. */
    public fun dontTransform(): GlideRequestBuilder =
        withBaseConfig(
            RequestConfig.Builder(baseConfig)
                .dontTransform()
                .option(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.NONE)
                .build()
        )

    /** Sets a custom [CoreOption] value on the underlying [RequestConfig]. */
    public fun <T : Any> option(option: CoreOption<T>, value: T): GlideRequestBuilder =
        withBaseConfig(RequestConfig.Builder(baseConfig).option(option, value).build())

    /** Customizes the underlying [RequestConfig] using a [RequestConfig.Builder] DSL block. */
    public fun requestConfig(block: RequestConfig.Builder.() -> Unit): GlideRequestBuilder {
        val updatedBase = baseConfig.copy(block)
        val overrideChanged =
            updatedBase.overrideWidth != baseConfig.overrideWidth ||
                updatedBase.overrideHeight != baseConfig.overrideHeight ||
                updatedBase.overrideWidth > 0 ||
                updatedBase.overrideHeight > 0
        val priorityChanged = updatedBase.priority != baseConfig.priority
        val diskCacheChanged = updatedBase.diskCacheStrategy != baseConfig.diskCacheStrategy
        val memoryCacheChanged = updatedBase.isMemoryCacheable != baseConfig.isMemoryCacheable
        return copyWith(
            config = applyModelOptions(updatedBase, model, modelOptionsProvider),
            hasExplicitOverride = hasExplicitOverride || overrideChanged,
            hasExplicitPriority = hasExplicitPriority || priorityChanged,
            hasExplicitDiskCacheStrategy = hasExplicitDiskCacheStrategy || diskCacheChanged,
            hasExplicitMemoryCacheable = hasExplicitMemoryCacheable || memoryCacheChanged,
            baseConfig = updatedBase,
        )
    }

    /**
     * Configures a progressive [thumbnailBuilder] wired to `:glide-core`'s
     * [com.bumptech.glide.core.request.CoreThumbnailRequestCoordinator].
     */
    public fun thumbnail(thumbnailBuilder: GlideRequestBuilder): GlideRequestBuilder =
        copyWith(thumbnailBuilder = thumbnailBuilder, thumbnailSizeMultiplier = null)

    /**
     * Configures a progressive thumbnail loading the primary model at [sizeMultiplier] times the
     * target dimensions (within `[0f, 1f]`).
     */
    public fun thumbnail(sizeMultiplier: Float): GlideRequestBuilder {
        require(sizeMultiplier in 0f..1f) {
            "sizeMultiplier must be between 0 and 1, got $sizeMultiplier"
        }
        return copyWith(thumbnailBuilder = null, thumbnailSizeMultiplier = sizeMultiplier)
    }

    /**
     * Configures a progressive thumbnail loading [model] (cloning this builder's options without
     * thumbnail/error/fallback chains), applies a [GlideRequestBuilder] / [GlideThumbnail], or
     * clears any thumbnail when `null`.
     */
    public fun thumbnail(model: Any?): GlideRequestBuilder =
        when (model) {
            null -> copyWith(thumbnailBuilder = null, thumbnailSizeMultiplier = null)
            is GlideRequestBuilder -> thumbnail(model)
            is GlideThumbnail -> applyThumbnailSpec(model)
            else -> thumbnail(createChildRequestBuilder(childModel = model, childOptions = null))
        }

    /** Chains [thumbnails] recursively in priority order (index `0` highest priority). */
    public fun thumbnail(vararg thumbnails: GlideRequestBuilder?): GlideRequestBuilder =
        thumbnail(thumbnails.toList())

    /** Chains [thumbnails] recursively in priority order (index `0` highest priority). */
    public fun thumbnail(thumbnails: List<GlideRequestBuilder?>): GlideRequestBuilder {
        var chained: GlideRequestBuilder? = null
        for (i in thumbnails.indices.reversed()) {
            val current = thumbnails[i] ?: continue
            chained = if (chained == null) current else current.thumbnail(chained)
        }
        return if (chained == null) {
            copyWith(thumbnailBuilder = null, thumbnailSizeMultiplier = null)
        } else {
            thumbnail(chained)
        }
    }

    /**
     * Configures an [errorBuilder] executed via `:glide-core`'s
     * [com.bumptech.glide.core.request.CoreErrorRequestCoordinator] if the primary request fails.
     */
    public fun error(errorBuilder: GlideRequestBuilder): GlideRequestBuilder =
        copyWith(errorBuilder = errorBuilder)

    /**
     * Configures an error fallback request loading [model] (cloning this builder's options without
     * thumbnail/error/fallback chains), applies a [GlideRequestBuilder] / [GlideErrorRequest], or
     * clears any configured error request when `null`.
     */
    public fun error(model: Any?): GlideRequestBuilder =
        when (model) {
            null -> copyWith(errorBuilder = null)
            is GlideRequestBuilder -> error(model)
            is GlideErrorRequest ->
                error(
                    createChildRequestBuilder(
                        childModel = model.model,
                        childOptions = model.options,
                    )
                )
            else -> error(createChildRequestBuilder(childModel = model, childOptions = null))
        }

    /**
     * Configures a [fallbackBuilder] executed via `:glide-core`'s
     * [com.bumptech.glide.core.request.CoreErrorRequestCoordinator] when this request's [model] is
     * `null`.
     */
    public fun fallback(fallbackBuilder: GlideRequestBuilder): GlideRequestBuilder =
        copyWith(fallbackBuilder = fallbackBuilder)

    /**
     * Configures a `null`-model fallback request loading [model] (cloning this builder's options
     * without thumbnail/error/fallback chains), applies a [GlideRequestBuilder], or clears any
     * configured fallback request when `null`.
     */
    public fun fallback(model: Any?): GlideRequestBuilder =
        when (model) {
            null -> copyWith(fallbackBuilder = null)
            is GlideRequestBuilder -> fallback(model)
            else -> fallback(createChildRequestBuilder(childModel = model, childOptions = null))
        }

    /**
     * Returns `true` if this request builder is equivalent to [other] under Glide's `#2663`
     * contract across primary configuration, thumbnail chain, error request, and `null`-model
     * fallback.
     */
    public fun isEquivalentTo(other: GlideRequestBuilder?): Boolean =
        when {
            this === other -> true
            other == null -> false
            else ->
                hasSamePrimaryEquivalence(other) &&
                    buildersAreEquivalent(thumbnailBuilder, other.thumbnailBuilder) &&
                    buildersAreEquivalent(errorBuilder, other.errorBuilder) &&
                    buildersAreEquivalent(fallbackBuilder, other.fallbackBuilder)
        }

    /**
     * Builds an immutable `:glide-core` [ImageRequest] targeting [PlatformImage], optionally
     * applying [resolvedSize] as the request's target dimensions.
     */
    public fun buildImageRequest(resolvedSize: GlideSize? = null): ImageRequest<PlatformImage> {
        val finalConfig =
            if (resolvedSize != null) {
                RequestConfig.Builder(config)
                    .override(resolvedSize.width, resolvedSize.height)
                    .build()
            } else {
                config
            }
        return ImageRequest(
            model = model,
            transcodeClass = PlatformImage::class,
            config = finalConfig,
        )
    }

    private fun applyOptionsInternal(
        options: GlideRequestOptions,
        targetModel: Any?,
        targetBase: RequestConfig,
        clearChildren: Boolean,
    ): GlideRequestBuilder {
        val mask = options.explicitMask
        val updatedBase = options.applyConfigTo(targetBase)
        val updatedConfig =
            if (targetModel === model && updatedBase === baseConfig) {
                config
            } else {
                applyModelOptions(updatedBase, targetModel, modelOptionsProvider)
            }
        val source = if (clearChildren) null else this
        val nextThumb: GlideRequestBuilder?
        val nextMult: Float?
        if ((mask and BIT_THUMBNAIL) != 0) {
            nextThumb = null
            nextMult = (options.thumbnail as? GlideThumbnail.SizeMultiplier)?.sizeMultiplier
        } else {
            nextThumb = source?.thumbnailBuilder
            nextMult = source?.thumbnailSizeMultiplier
        }
        val template =
            copyWith(
                model = targetModel,
                config = updatedConfig,
                clearOnStop =
                    if ((mask and BIT_CLEAR_ON_STOP) != 0) options.clearOnStop else clearOnStop,
                thumbnailBuilder = nextThumb,
                thumbnailSizeMultiplier = nextMult,
                errorBuilder =
                    if ((mask and BIT_ERROR_REQUEST) != 0) null else source?.errorBuilder,
                fallbackBuilder =
                    if ((mask and BIT_FALLBACK_MODEL) != 0) null else source?.fallbackBuilder,
                hasExplicitOverride =
                    if ((mask and BIT_OVERRIDE_SIZE) != 0) {
                        options.overrideSize != null
                    } else {
                        hasExplicitOverride
                    },
                hasExplicitPriority = hasExplicitPriority || (mask and BIT_PRIORITY) != 0,
                hasExplicitDiskCacheStrategy =
                    hasExplicitDiskCacheStrategy || (mask and BIT_DISK_CACHE_STRATEGY) != 0,
                hasExplicitMemoryCacheable =
                    hasExplicitMemoryCacheable || (mask and BIT_SKIP_MEMORY_CACHE) != 0,
                baseConfig = updatedBase,
            )
        return if (options.hasChildRequestBuilders) {
            template.resolveChildRequests(options)
        } else {
            template
        }
    }

    private fun resolveChildRequests(options: GlideRequestOptions): GlideRequestBuilder {
        val thumbSpec = options.thumbnail
        val errReq = options.errorRequest
        val fbModel = options.fallbackModel
        return copyWith(
            thumbnailBuilder =
                if (thumbSpec != null && thumbSpec !is GlideThumbnail.SizeMultiplier) {
                    resolveChildThumbnailBuilder(thumbSpec)
                } else {
                    thumbnailBuilder
                },
            errorBuilder =
                if (errReq != null) {
                    createChildRequestBuilder(errReq.model, errReq.options)
                } else {
                    errorBuilder
                },
            fallbackBuilder =
                if (fbModel != null) createChildRequestBuilder(fbModel, null) else fallbackBuilder,
        )
    }

    private fun createChildRequestBuilder(
        childModel: Any?,
        childOptions: GlideRequestOptions?,
    ): GlideRequestBuilder {
        val resolvedBase =
            resolveModelCacheDefaults(
                config = baseConfig,
                defaultConfig = defaultConfig,
                model = childModel,
                hasExplicitDiskCacheStrategy = hasExplicitDiskCacheStrategy,
                hasExplicitMemoryCacheable = hasExplicitMemoryCacheable,
            )
        return if (childOptions != null && childOptions.explicitMask != 0) {
            applyOptionsInternal(
                options = childOptions,
                targetModel = childModel,
                targetBase = resolvedBase,
                clearChildren = true,
            )
        } else {
            copyWith(
                model = childModel,
                config = applyModelOptions(resolvedBase, childModel, modelOptionsProvider),
                thumbnailBuilder = null,
                thumbnailSizeMultiplier = null,
                errorBuilder = null,
                fallbackBuilder = null,
                baseConfig = resolvedBase,
            )
        }
    }

    private fun applyThumbnailSpec(spec: GlideThumbnail): GlideRequestBuilder =
        if (spec is GlideThumbnail.SizeMultiplier) {
            thumbnail(spec.sizeMultiplier)
        } else {
            val resolved = resolveChildThumbnailBuilder(spec)
            if (resolved == null) {
                copyWith(thumbnailBuilder = null, thumbnailSizeMultiplier = null)
            } else {
                thumbnail(resolved)
            }
        }

    private fun resolveChildThumbnailBuilder(spec: GlideThumbnail): GlideRequestBuilder? =
        when (spec) {
            is GlideThumbnail.Request -> createChildRequestBuilder(spec.model, spec.options)
            is GlideThumbnail.Chain -> buildThumbnailChainBuilder(spec)
            is GlideThumbnail.SizeMultiplier -> null
        }

    private fun buildThumbnailChainBuilder(chain: GlideThumbnail.Chain): GlideRequestBuilder? {
        var chained: GlideRequestBuilder? = null
        val items = chain.thumbnails
        for (i in items.indices.reversed()) {
            val entryBuilder = resolveThumbnailEntryBuilder(items[i]) ?: continue
            chained = if (chained == null) entryBuilder else entryBuilder.thumbnail(chained)
        }
        return chained
    }

    private fun resolveThumbnailEntryBuilder(entry: GlideThumbnail): GlideRequestBuilder? =
        when (entry) {
            is GlideThumbnail.Request ->
                createChildRequestBuilder(childModel = entry.model, childOptions = entry.options)
            is GlideThumbnail.SizeMultiplier ->
                copyWith(
                        thumbnailBuilder = null,
                        thumbnailSizeMultiplier = null,
                        errorBuilder = null,
                        fallbackBuilder = null,
                    )
                    .sizeMultiplier(entry.sizeMultiplier)
            is GlideThumbnail.Chain -> buildThumbnailChainBuilder(entry)
        }

    private fun withBaseConfig(updatedBase: RequestConfig): GlideRequestBuilder =
        applyBaseConfig(
            updatedBase = updatedBase,
            explicitOverride = hasExplicitOverride,
            explicitPriority = hasExplicitPriority,
            explicitDiskCache = hasExplicitDiskCacheStrategy,
            explicitMemoryCache = hasExplicitMemoryCacheable,
        )

    private fun applyBaseConfig(
        updatedBase: RequestConfig,
        explicitOverride: Boolean,
        explicitPriority: Boolean,
        explicitDiskCache: Boolean,
        explicitMemoryCache: Boolean,
    ): GlideRequestBuilder =
        copyWith(
            config = applyModelOptions(updatedBase, model, modelOptionsProvider),
            hasExplicitOverride = explicitOverride,
            hasExplicitPriority = explicitPriority,
            hasExplicitDiskCacheStrategy = explicitDiskCache,
            hasExplicitMemoryCacheable = explicitMemoryCache,
            baseConfig = updatedBase,
        )

    private fun copyWith(
        model: Any? = this.model,
        config: RequestConfig = this.config,
        clearOnStop: Boolean = this.clearOnStop,
        thumbnailBuilder: GlideRequestBuilder? = this.thumbnailBuilder,
        thumbnailSizeMultiplier: Float? = this.thumbnailSizeMultiplier,
        errorBuilder: GlideRequestBuilder? = this.errorBuilder,
        fallbackBuilder: GlideRequestBuilder? = this.fallbackBuilder,
        hasExplicitOverride: Boolean = this.hasExplicitOverride,
        hasExplicitPriority: Boolean = this.hasExplicitPriority,
        hasExplicitDiskCacheStrategy: Boolean = this.hasExplicitDiskCacheStrategy,
        hasExplicitMemoryCacheable: Boolean = this.hasExplicitMemoryCacheable,
        baseConfig: RequestConfig = this.baseConfig,
    ): GlideRequestBuilder =
        GlideRequestBuilder(
            glideCore = glideCore,
            model = model,
            config = config,
            clearOnStop = clearOnStop,
            thumbnailBuilder = thumbnailBuilder,
            thumbnailSizeMultiplier = thumbnailSizeMultiplier,
            errorBuilder = errorBuilder,
            fallbackBuilder = fallbackBuilder,
            hasExplicitOverride = hasExplicitOverride,
            hasExplicitPriority = hasExplicitPriority,
            defaultConfig = defaultConfig,
            hasExplicitDiskCacheStrategy = hasExplicitDiskCacheStrategy,
            hasExplicitMemoryCacheable = hasExplicitMemoryCacheable,
            baseConfig = baseConfig,
            modelOptionsProvider = modelOptionsProvider,
        )

    private fun hasSamePrimaryEquivalence(other: GlideRequestBuilder): Boolean =
        glideCore === other.glideCore &&
            modelsAreEquivalent(model, other.model) &&
            config.isEquivalentTo(other.config) &&
            clearOnStop == other.clearOnStop &&
            hasExplicitOverride == other.hasExplicitOverride &&
            thumbnailSizeMultiplier == other.thumbnailSizeMultiplier

    private fun hasSamePrimaryEquality(other: GlideRequestBuilder): Boolean =
        glideCore === other.glideCore &&
            model == other.model &&
            config == other.config &&
            clearOnStop == other.clearOnStop &&
            hasExplicitOverride == other.hasExplicitOverride &&
            thumbnailSizeMultiplier == other.thumbnailSizeMultiplier &&
            defaultConfig == other.defaultConfig

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is GlideRequestBuilder &&
                hasSamePrimaryEquality(other) &&
                thumbnailBuilder == other.thumbnailBuilder &&
                errorBuilder == other.errorBuilder &&
                fallbackBuilder == other.fallbackBuilder)

    override fun hashCode(): Int {
        var result = glideCore.hashCode()
        result = HASH_MULTIPLIER * result + (model?.hashCode() ?: 0)
        result = HASH_MULTIPLIER * result + config.hashCode()
        result = HASH_MULTIPLIER * result + clearOnStop.hashCode()
        result = HASH_MULTIPLIER * result + hasExplicitOverride.hashCode()
        result = HASH_MULTIPLIER * result + (thumbnailSizeMultiplier?.hashCode() ?: 0)
        result = HASH_MULTIPLIER * result + (thumbnailBuilder?.hashCode() ?: 0)
        result = HASH_MULTIPLIER * result + (errorBuilder?.hashCode() ?: 0)
        result = HASH_MULTIPLIER * result + (fallbackBuilder?.hashCode() ?: 0)
        result = HASH_MULTIPLIER * result + defaultConfig.hashCode()
        return result
    }

    override fun toString(): String =
        "GlideRequestBuilder(model=$model, config=$config, clearOnStop=$clearOnStop, " +
            "hasExplicitOverride=$hasExplicitOverride, " +
            "thumbnailSizeMultiplier=$thumbnailSizeMultiplier, " +
            "hasThumbnail=${thumbnailBuilder != null}, " +
            "hasError=${errorBuilder != null}, " +
            "hasFallback=${fallbackBuilder != null})"

    private companion object {
        private const val HASH_MULTIPLIER = 31

        private fun buildersAreEquivalent(
            a: GlideRequestBuilder?,
            b: GlideRequestBuilder?,
        ): Boolean = if (a == null) b == null else a.isEquivalentTo(b)
    }
}

private fun mergeExtraOptions(
    first: GlideExtraOptions,
    second: GlideExtraOptions,
): GlideExtraOptions =
    when {
        first.isEmpty -> second
        second.isEmpty -> first
        else -> GlideExtraOptions.of(LinkedHashMap(first.asMap()).apply { putAll(second.asMap()) })
    }

private fun applyModelOptions(
    config: RequestConfig,
    model: Any?,
    modelOptionsProvider: ((model: Any?) -> GlideExtraOptions)?,
): RequestConfig {
    val candidateOptions = modelOptionsProvider?.invoke(model)
    if (candidateOptions == null || candidateOptions.isEmpty) {
        return config
    }
    val existingOptions = config.options
    var builder: RequestConfig.Builder? = null
    for ((option, value) in candidateOptions.asMap()) {
        if (existingOptions.get(option) == option.defaultValue) {
            val target = builder ?: RequestConfig.Builder(config).also { builder = it }
            @Suppress("UNCHECKED_CAST") target.option(option as CoreOption<Any>, value)
        }
    }
    return builder?.build() ?: config
}

private fun resolveModelCacheDefaults(
    config: RequestConfig,
    defaultConfig: RequestConfig,
    model: Any?,
    hasExplicitDiskCacheStrategy: Boolean,
    hasExplicitMemoryCacheable: Boolean,
): RequestConfig {
    if (hasExplicitDiskCacheStrategy && hasExplicitMemoryCacheable) {
        return config
    }
    val targetDiskCacheStrategy =
        if (!hasExplicitDiskCacheStrategy) {
            if (model is ByteArray) CoreDiskCacheStrategy.NONE else defaultConfig.diskCacheStrategy
        } else {
            config.diskCacheStrategy
        }
    val targetMemoryCacheable =
        if (!hasExplicitMemoryCacheable) {
            if (model is ByteArray) false else defaultConfig.isMemoryCacheable
        } else {
            config.isMemoryCacheable
        }
    return if (
        config.diskCacheStrategy == targetDiskCacheStrategy &&
            config.isMemoryCacheable == targetMemoryCacheable
    ) {
        config
    } else {
        RequestConfig.Builder(config)
            .apply {
                if (!hasExplicitDiskCacheStrategy) {
                    diskCacheStrategy(targetDiskCacheStrategy)
                }
                if (!hasExplicitMemoryCacheable) {
                    skipMemoryCache(!targetMemoryCacheable)
                }
            }
            .build()
    }
}
