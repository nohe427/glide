package com.bumptech.glide.core

import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.request.RequestConfig
import kotlin.reflect.KClass
import kotlinx.coroutines.CoroutineScope

/**
 * Idempotent handle for releasing a [com.bumptech.glide.core.load.engine.CoreEngineResource]
 * acquired by [GlideCore.execute] once the caller finishes using the returned value.
 */
public class ResourceReleaseHandle internal constructor(private val onRelease: () -> Unit) :
    AutoCloseable {
    private val released = AtomicBoolean(false)

    /** Returns `true` if [release] or [close] has already been invoked. */
    public val isReleased: Boolean
        get() = released.value

    /** Releases the underlying engine resource at most once. Subsequent calls are safe no-ops. */
    public fun release() {
        if (released.compareAndSet(false, true)) {
            onRelease()
        }
    }

    /** Equivalent to [release], enabling structured cleanup via `use { ... }`. */
    override fun close() {
        release()
    }
}

/** Outcome of a coroutines-first [GlideCore.execute] image load. */
public sealed interface GlideResult<out R : Any> {
    /**
     * Successful load result carrying the transcoded [value].
     *
     * Call [release] (or [close] via `use { ... }`) once done using [value] so the underlying
     * engine resource can return to memory cache or pool cleanly.
     */
    public class Success<out R : Any>(
        /** The loaded and transcoded resource value. */
        public val value: R,
        /** Where [value] was obtained from (memory cache, disk cache, local, or remote). */
        public val dataSource: CoreDataSource,
        /** `true` if this is the first resource delivered for the request. */
        public val isFirstResource: Boolean = true,
        /** Optional handle to release the underlying reference-counted engine resource. */
        public val releaseHandle: ResourceReleaseHandle? = null,
    ) : GlideResult<R>, AutoCloseable {
        /** Releases [releaseHandle] if present (idempotent). */
        public fun release() {
            releaseHandle?.release()
        }

        override fun close() {
            release()
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Success<*>) return false
            return value == other.value &&
                dataSource == other.dataSource &&
                isFirstResource == other.isFirstResource
        }

        override fun hashCode(): Int {
            var result = value.hashCode()
            result = HASH_MULTIPLIER * result + dataSource.hashCode()
            result = HASH_MULTIPLIER * result + isFirstResource.hashCode()
            return result
        }

        override fun toString(): String =
            "GlideResult.Success(value=$value, dataSource=$dataSource, " +
                "isFirstResource=$isFirstResource)"

        private companion object {
            private const val HASH_MULTIPLIER = 31
        }
    }

    /** Failed load result carrying the aggregated [CoreGlideException]. */
    public data class Failure(public val exception: CoreGlideException) : GlideResult<Nothing>
}

/** Reactive load state emitted by [GlideCore.loadFlow]. */
public sealed interface LoadState<out R : Any> {
    /** Load is in progress, optionally carrying the configured [placeholderToken]. */
    public data class Loading(public val placeholderToken: Any? = null) : LoadState<Nothing>

    /** Load succeeded with [value] obtained from [dataSource]. */
    public data class Success<out R : Any>(
        public val value: R,
        public val dataSource: CoreDataSource,
        public val isFirstResource: Boolean = true,
    ) : LoadState<R>

    /** Load failed with [exception] and optional resolved [errorToken]. */
    public data class Failure(
        public val exception: CoreGlideException,
        public val errorToken: Any? = null,
    ) : LoadState<Nothing>
}

/**
 * Immutable descriptor for a coroutines-first load submitted to [GlideCore.execute],
 * [GlideCore.loadFlow], [GlideCore.preload], or [GlideCore.enqueuePreload].
 *
 * @param R The desired transcoded output type.
 */
public class ImageRequest<R : Any>(
    /** Model object to load (such as a URL string, [CoreGlideUrl], or custom model), or `null`. */
    public val model: Any?,
    /** Target transcoded output [KClass]. */
    public val transcodeClass: KClass<R>,
    /** Intermediate decoded resource [KClass] (defaults to `Any::class`). */
    public val resourceClass: KClass<*> = Any::class,
    /** Immutable request configuration (defaults to [RequestConfig.DEFAULT]). */
    public val config: RequestConfig = RequestConfig.DEFAULT,
    /** Optional [CoroutineScope] for executing background decode jobs. */
    public val scope: CoroutineScope? = null,
) {
    /** Returns a new [ImageRequest] derived from this instance via a [Builder] DSL block. */
    public fun copy(block: Builder<R>.() -> Unit): ImageRequest<R> =
        Builder(this).apply(block).build()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ImageRequest<*>) return false
        return model == other.model &&
            transcodeClass == other.transcodeClass &&
            resourceClass == other.resourceClass &&
            config == other.config &&
            scope == other.scope
    }

    override fun hashCode(): Int {
        var result = model?.hashCode() ?: 0
        result = HASH_MULTIPLIER * result + transcodeClass.hashCode()
        result = HASH_MULTIPLIER * result + resourceClass.hashCode()
        result = HASH_MULTIPLIER * result + config.hashCode()
        result = HASH_MULTIPLIER * result + (scope?.hashCode() ?: 0)
        return result
    }

    override fun toString(): String =
        "ImageRequest(model=$model, transcodeClass=$transcodeClass, " +
            "resourceClass=$resourceClass, config=$config)"

    /** Mutable builder for constructing an immutable [ImageRequest]. */
    public class Builder<R : Any>(
        /** Model object to load, or `null`. */
        public var model: Any?,
        /** Target transcoded output [KClass]. */
        public val transcodeClass: KClass<R>,
    ) {
        /** Intermediate decoded resource [KClass]. */
        public var resourceClass: KClass<*> = Any::class

        /** Request configuration applied to this load. */
        public var config: RequestConfig = RequestConfig.DEFAULT

        /** Optional [CoroutineScope] for executing background decode work. */
        public var scope: CoroutineScope? = null

        internal constructor(source: ImageRequest<R>) : this(source.model, source.transcodeClass) {
            resourceClass = source.resourceClass
            config = source.config
            scope = source.scope
        }

        /** Sets [model]. */
        public fun model(model: Any?): Builder<R> = apply { this.model = model }

        /** Sets [resourceClass]. */
        public fun resourceClass(resourceClass: KClass<*>): Builder<R> = apply {
            this.resourceClass = resourceClass
        }

        /** Replaces [config]. */
        public fun config(config: RequestConfig): Builder<R> = apply { this.config = config }

        /** Modifies [config] using a [RequestConfig.Builder] DSL block. */
        public fun config(block: RequestConfig.Builder.() -> Unit): Builder<R> = apply {
            this.config = this.config.copy(block)
        }

        /** Sets [scope]. */
        public fun scope(scope: CoroutineScope?): Builder<R> = apply { this.scope = scope }

        /** Builds an immutable [ImageRequest]. */
        public fun build(): ImageRequest<R> =
            ImageRequest(
                model = model,
                transcodeClass = transcodeClass,
                resourceClass = resourceClass,
                config = config,
                scope = scope,
            )
    }

    public companion object {
        private const val HASH_MULTIPLIER = 31

        /** Creates a [Builder] for an [ImageRequest] targeting [transcodeClass]. */
        public fun <R : Any> builder(model: Any?, transcodeClass: KClass<R>): Builder<R> =
            Builder(model, transcodeClass)
    }
}

/** Convenience reified factory for creating an immutable [ImageRequest]. */
public inline fun <reified R : Any> imageRequest(
    model: Any?,
    block: ImageRequest.Builder<R>.() -> Unit = {},
): ImageRequest<R> = ImageRequest.Builder(model, R::class).apply(block).build()
