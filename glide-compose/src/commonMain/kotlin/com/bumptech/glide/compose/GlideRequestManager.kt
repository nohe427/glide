package com.bumptech.glide.compose

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreKey
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import com.bumptech.glide.core.request.RequestConfig
import com.bumptech.glide.core.request.target.CoreTarget

/** Transforms a [GlideRequestBuilder] to configure options for a [GlideImage] load. */
public typealias GlideRequestBuilderTransform = (GlideRequestBuilder) -> GlideRequestBuilder

/**
 * Multiplatform request manager entry point for `:glide-compose`, wrapping a [GlideCore] instance
 * and an optional [defaultConfig] applied to all requests created via [load].
 */
@Stable
public class GlideRequestManager(
    /** The underlying [GlideCore] pipeline used to execute image requests. */
    public val glideCore: GlideCore,
    /** Default [RequestConfig] applied to requests built by [load]. */
    public val defaultConfig: RequestConfig = RequestConfig.DEFAULT,
) {
    /** Starts a new immutable [GlideRequestBuilder] for loading [model]. */
    public fun load(model: Any?): GlideRequestBuilder =
        GlideRequestBuilder(
            glideCore = glideCore,
            model = model,
            config = defaultConfig,
            clearOnStop = false,
            hasExplicitOverride =
                defaultConfig.overrideWidth != CoreTarget.SIZE_ORIGINAL ||
                    defaultConfig.overrideHeight != CoreTarget.SIZE_ORIGINAL,
        )

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is GlideRequestManager &&
                glideCore === other.glideCore &&
                defaultConfig == other.defaultConfig)

    override fun hashCode(): Int {
        var result = glideCore.hashCode()
        result = HASH_MULTIPLIER * result + defaultConfig.hashCode()
        return result
    }

    override fun toString(): String =
        "GlideRequestManager(glideCore=$glideCore, defaultConfig=$defaultConfig)"

    private companion object {
        private const val HASH_MULTIPLIER = 31
    }
}

/**
 * Immutable, Compose-stable request builder backed strictly by `:glide-core`'s [GlideCore],
 * [RequestConfig], and [ImageRequest].
 *
 * Each builder method returns a new [GlideRequestBuilder] snapshot so instances can be safely
 * compared and remembered across Compose recompositions without shared mutable state.
 */
@Immutable
@Suppress("TooManyFunctions")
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
    internal val hasExplicitOverride: Boolean = false,
) {
    /** Returns a copy of this builder targeting [model]. */
    public fun load(model: Any?): GlideRequestBuilder = copyWith(model = model)

    /** Overrides the target load dimensions to [width] x [height] pixels. */
    public fun override(width: Int, height: Int): GlideRequestBuilder =
        copyWith(config = config.copy { override(width, height) }, hasExplicitOverride = true)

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
        copyWith(config = config.copy { diskCacheStrategy(strategy) })

    /** Sets the scheduling [CorePriority] for this request. */
    public fun priority(priority: CorePriority): GlideRequestBuilder =
        copyWith(config = config.copy { priority(priority) })

    /** Sets a cache invalidation [signature] mixed into engine and disk cache keys. */
    public fun signature(signature: CoreKey): GlideRequestBuilder =
        copyWith(config = config.copy { signature(signature) })

    /** Controls whether memory caching is skipped for this request. */
    public fun skipMemoryCache(skip: Boolean): GlideRequestBuilder =
        copyWith(config = config.copy { skipMemoryCache(skip) })

    /** When `true`, skips source fetches and only loads from memory or disk caches. */
    public fun onlyRetrieveFromCache(flag: Boolean): GlideRequestBuilder =
        copyWith(config = config.copy { onlyRetrieveFromCache(flag) })

    /** Sets the dimension [multiplier] in `[0f, 1f]` applied to target dimensions. */
    public fun sizeMultiplier(multiplier: Float): GlideRequestBuilder =
        copyWith(config = config.copy { sizeMultiplier(multiplier) })

    /**
     * Configures whether [GlidePainter] cancels and clears this request when [GlideLifecycleState]
     * stops.
     */
    public fun clearOnStop(enabled: Boolean): GlideRequestBuilder = copyWith(clearOnStop = enabled)

    /** Disables transformations and resets downsampling to [CoreDownsampleStrategy.NONE]. */
    public fun dontTransform(): GlideRequestBuilder =
        copyWith(
            config =
                config.copy {
                    dontTransform()
                    option(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.NONE)
                }
        )

    /** Sets a custom [CoreOption] value on the underlying [RequestConfig]. */
    public fun <T : Any> option(option: CoreOption<T>, value: T): GlideRequestBuilder =
        copyWith(config = config.copy { option(option, value) })

    /** Customizes the underlying [RequestConfig] using a [RequestConfig.Builder] DSL block. */
    public fun requestConfig(block: RequestConfig.Builder.() -> Unit): GlideRequestBuilder {
        val updated = config.copy(block)
        val overrideChanged =
            updated.overrideWidth != config.overrideWidth ||
                updated.overrideHeight != config.overrideHeight ||
                updated.overrideWidth > 0 ||
                updated.overrideHeight > 0
        return copyWith(
            config = updated,
            hasExplicitOverride = hasExplicitOverride || overrideChanged,
        )
    }

    /**
     * Builds an immutable `:glide-core` [ImageRequest] targeting [PlatformImage], optionally
     * applying [resolvedSize] as the request's target dimensions.
     */
    public fun buildImageRequest(resolvedSize: GlideSize? = null): ImageRequest<PlatformImage> {
        val finalConfig =
            if (resolvedSize != null) {
                config.copy { override(resolvedSize.width, resolvedSize.height) }
            } else {
                config
            }
        return ImageRequest(
            model = model,
            transcodeClass = PlatformImage::class,
            config = finalConfig,
        )
    }

    private fun copyWith(
        model: Any? = this.model,
        config: RequestConfig = this.config,
        clearOnStop: Boolean = this.clearOnStop,
        hasExplicitOverride: Boolean = this.hasExplicitOverride,
    ): GlideRequestBuilder =
        GlideRequestBuilder(
            glideCore = glideCore,
            model = model,
            config = config,
            clearOnStop = clearOnStop,
            hasExplicitOverride = hasExplicitOverride,
        )

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is GlideRequestBuilder &&
                glideCore === other.glideCore &&
                model == other.model &&
                config == other.config &&
                clearOnStop == other.clearOnStop &&
                hasExplicitOverride == other.hasExplicitOverride)

    override fun hashCode(): Int {
        var result = glideCore.hashCode()
        result = HASH_MULTIPLIER * result + (model?.hashCode() ?: 0)
        result = HASH_MULTIPLIER * result + config.hashCode()
        result = HASH_MULTIPLIER * result + clearOnStop.hashCode()
        result = HASH_MULTIPLIER * result + hasExplicitOverride.hashCode()
        return result
    }

    override fun toString(): String =
        "GlideRequestBuilder(model=$model, config=$config, clearOnStop=$clearOnStop, " +
            "hasExplicitOverride=$hasExplicitOverride)"

    private companion object {
        private const val HASH_MULTIPLIER = 31
    }
}
