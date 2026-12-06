package com.bumptech.glide.core.coroutines

import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.LoadState
import com.bumptech.glide.core.load.engine.CoreGlideException
import com.bumptech.glide.core.request.RequestConfig
import kotlin.coroutines.cancellation.CancellationException
import kotlin.reflect.KClass
import kotlinx.coroutines.flow.Flow

/**
 * Returns a cold [Flow] emitting [LoadState.Loading], followed by [LoadState.Success] or
 * [LoadState.Failure] for this [ImageRequest].
 *
 * Delegates directly to [GlideCore.loadFlow]. Collecting cancellation cancels any in-flight load
 * and releases any acquired resource cleanly.
 */
public fun <R : Any> ImageRequest<R>.flow(glideCore: GlideCore): Flow<LoadState<R>> =
    glideCore.loadFlow(this)

/**
 * Executes this [ImageRequest] on [glideCore] and returns [GlideResult.Success], or throws
 * [CoreGlideException] if the load fails.
 *
 * Cancellation is preserved: if the caller coroutine is cancelled, the in-flight load is cancelled
 * and any concurrently delivered resource is released before rethrowing [CancellationException].
 *
 * **Resource lifecycle:** Callers MUST call [GlideResult.Success.release] (or
 * [GlideResult.Success.close] via Kotlin's `use { ... }`) when finished using
 * [GlideResult.Success.value] so the underlying reference-counted resource can return to the memory
 * cache or pool cleanly. Prefer [use] when the value is only needed within a scoped block.
 */
@Throws(CoreGlideException::class, CancellationException::class)
public suspend fun <R : Any> ImageRequest<R>.await(glideCore: GlideCore): GlideResult.Success<R> =
    when (val result = glideCore.execute(this)) {
        is GlideResult.Success -> result
        is GlideResult.Failure -> throw result.exception
    }

/**
 * Executes this [ImageRequest] on [glideCore], invokes [block] with the loaded resource value, and
 * guarantees the underlying [GlideResult.Success] handle is released in a `finally` block even if
 * [block] throws an exception or the coroutine is cancelled.
 *
 * Throws [CoreGlideException] without invoking [block] if the load fails, or
 * [CancellationException] if cancelled.
 */
@Throws(CoreGlideException::class, CancellationException::class)
public suspend fun <R : Any, T> ImageRequest<R>.use(
    glideCore: GlideCore,
    block: suspend (R) -> T,
): T {
    val success = await(glideCore)
    return try {
        block(success.value)
    } finally {
        success.release()
    }
}

/**
 * Suspends until this [ImageRequest] finishes loading on [glideCore] and releases the decoded
 * resource back into [GlideCore.memoryCache] so subsequent loads hit memory synchronously.
 */
@Throws(CoreGlideException::class, CancellationException::class)
public suspend fun ImageRequest<*>.preload(glideCore: GlideCore) {
    glideCore.preload(this)
}

/**
 * Returns a cold [Flow] of [LoadState] for loading [model] as [transcodeClass] with [config].
 *
 * Non-inline overload designed for both Kotlin and Swift/Objective-C interoperability.
 */
public fun <R : Any> GlideCore.flow(
    model: Any?,
    transcodeClass: KClass<R>,
    config: RequestConfig = RequestConfig.DEFAULT,
): Flow<LoadState<R>> =
    loadFlow(ImageRequest(model = model, transcodeClass = transcodeClass, config = config))

/**
 * Convenience reified overload returning a cold [Flow] of [LoadState] for loading [model] as [R].
 */
public inline fun <reified R : Any> GlideCore.flow(
    model: Any?,
    block: ImageRequest.Builder<R>.() -> Unit = {},
): Flow<LoadState<R>> = ImageRequest.Builder(model, R::class).apply(block).build().flow(this)

/**
 * Loads [model] as [transcodeClass] with [config], returning [GlideResult.Success] or throwing
 * [CoreGlideException] on failure.
 *
 * Callers MUST call [GlideResult.Success.release] (or `close()` / `use { ... }`) once done using
 * [GlideResult.Success.value].
 */
@Throws(CoreGlideException::class, CancellationException::class)
public suspend fun <R : Any> GlideCore.await(
    model: Any?,
    transcodeClass: KClass<R>,
    config: RequestConfig = RequestConfig.DEFAULT,
): GlideResult.Success<R> =
    ImageRequest(model = model, transcodeClass = transcodeClass, config = config).await(this)

/**
 * Convenience reified overload loading [model] as [R], returning [GlideResult.Success] or throwing
 * [CoreGlideException] on failure.
 *
 * Callers MUST call [GlideResult.Success.release] (or `close()` / `use { ... }`) once done using
 * [GlideResult.Success.value].
 */
public suspend inline fun <reified R : Any> GlideCore.await(
    model: Any?,
    block: ImageRequest.Builder<R>.() -> Unit = {},
): GlideResult.Success<R> = ImageRequest.Builder(model, R::class).apply(block).build().await(this)

/**
 * Loads [model] as [transcodeClass] with [config], passes the decoded value to [block], and always
 * releases the underlying resource handle when [block] completes, throws, or cancels.
 */
@Throws(CoreGlideException::class, CancellationException::class)
public suspend fun <R : Any, T> GlideCore.use(
    model: Any?,
    transcodeClass: KClass<R>,
    config: RequestConfig = RequestConfig.DEFAULT,
    block: suspend (R) -> T,
): T =
    ImageRequest(model = model, transcodeClass = transcodeClass, config = config).use(this, block)

/**
 * Convenience reified overload loading [model] as [R], passing the decoded value to [block], and
 * always releasing the underlying resource handle when [block] completes, throws, or cancels.
 */
public suspend inline fun <reified R : Any, T> GlideCore.use(
    model: Any?,
    configure: ImageRequest.Builder<R>.() -> Unit = {},
    noinline block: suspend (R) -> T,
): T = ImageRequest.Builder(model, R::class).apply(configure).build().use(this, block)
