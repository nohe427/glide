package com.bumptech.glide.core.load.engine

import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions

/**
 * Platform extension SPI for decode-time policies that depend on platform-specific runtime
 * capabilities (such as Android O+ hardware bitmap configuration, software transformation
 * bypassing, and OS thread priority overrides).
 *
 * Keeping these policies behind an SPI keeps `:glide-core` `commonMain` free of Android framework
 * APIs (`Build.VERSION`, `Bitmap.Config.HARDWARE`, `android.os.Process`).
 */
public interface DecodePolicyHook {
    /**
     * Returns the effective [CoreOptions] to pass into the decode pipeline for [dataSource].
     *
     * Platform implementations (for example Android O+ hardware bitmap policy) may return a copied
     * [CoreOptions] with platform-specific keys populated, or return [options] unchanged.
     */
    public fun prepareDecodeOptions(
        options: CoreOptions,
        dataSource: CoreDataSource,
        isScaleOnlyOrNoTransform: Boolean,
    ): CoreOptions = options

    /**
     * Returns `true` if software transformations should be bypassed for [decoded] under [options]
     * (for example when Android decoded an immutable hardware bitmap with bypass enabled).
     */
    public fun shouldBypassTransformation(decoded: CoreResource<*>, options: CoreOptions): Boolean =
        false

    /**
     * Called immediately before decoding retrieved data begins, returning an opaque token (or
     * `null`) that is passed back to [exitDecodeScope] in a `finally` block.
     *
     * Platform implementations may use this to apply and restore OS thread priority overrides.
     */
    public fun enterDecodeScope(options: CoreOptions): Any? = null

    /**
     * Called in a `finally` block after decoding finishes, fails, or is cancelled with the [token]
     * returned by [enterDecodeScope].
     */
    public fun exitDecodeScope(token: Any?) {}
}

/** Default [DecodePolicyHook] that leaves options unchanged and performs no platform overrides. */
public object NoOpDecodePolicyHook : DecodePolicyHook
