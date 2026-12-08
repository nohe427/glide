package com.bumptech.glide.core.load.engine

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.Process
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOption
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.resource.bitmap.AndroidBitmapDecoder
import com.bumptech.glide.core.util.CoreLogger

/**
 * Android implementation of [DecodePolicyHook] preserving Glide's `DecodeJob` platform policies:
 * - Android P+ (`API 28+`) hardware bitmap option derivation ([ALLOW_HARDWARE_CONFIG]) with pre-Q
 *   (`API < 29`) GL-context initialization gating (`b/126573603`).
 * - Android O+ software transformation bypassing for decoded `Bitmap.Config.HARDWARE` bitmaps
 *   ([BYPASS_TRANSFORMATIONS_FOR_HARDWARE_BITMAPS]).
 * - Scoped OS thread priority override and restoration ([GLIDE_THREAD_PRIORITY_OVERRIDE]).
 */
public class AndroidDecodePolicyHook
internal constructor(
    private val sdkInt: Int,
    private val getThreadPriority: () -> Int,
    private val setThreadPriority: (Int) -> Unit,
    private val isPreQHardwareBitmapsUnblocked: () -> Boolean = {
        AndroidBitmapDecoder.isPreQHardwareBitmapsUnblocked()
    },
) : DecodePolicyHook {
    public constructor() :
        this(
            sdkInt = Build.VERSION.SDK_INT,
            getThreadPriority = ::currentThreadPriority,
            setThreadPriority = ::setCurrentThreadPriority,
        )

    override fun prepareDecodeOptions(
        options: CoreOptions,
        dataSource: CoreDataSource,
        isScaleOnlyOrNoTransform: Boolean,
    ): CoreOptions {
        if (sdkInt < Build.VERSION_CODES.P) {
            return options
        }

        val isGlContextReady = sdkInt >= Build.VERSION_CODES.Q || isPreQHardwareBitmapsUnblocked()
        val isHardwareConfigSafe =
            isGlContextReady &&
                (dataSource == CoreDataSource.RESOURCE_DISK_CACHE || isScaleOnlyOrNoTransform)
        val isHardwareConfigAllowed = options.get(ALLOW_HARDWARE_CONFIG)

        // If ALLOW_HARDWARE_CONFIG is already defined and either explicitly disabled or safe for
        // this decode, preserve options without copying.
        return if (
            isHardwareConfigAllowed != null && (!isHardwareConfigAllowed || isHardwareConfigSafe)
        ) {
            options
        } else {
            CoreOptions().apply {
                putAll(options)
                set(ALLOW_HARDWARE_CONFIG, isHardwareConfigSafe)
            }
        }
    }

    override fun shouldBypassTransformation(
        decoded: CoreResource<*>,
        options: CoreOptions,
    ): Boolean {
        val enabled =
            sdkInt >= Build.VERSION_CODES.O &&
                options.get(BYPASS_TRANSFORMATIONS_FOR_HARDWARE_BITMAPS) == true &&
                options.get(ALLOW_HARDWARE_CONFIG) != false
        val bitmap = if (enabled) extractBitmap(decoded.get()) else null
        return bitmap != null && isHardwareConfig(bitmap)
    }

    @Suppress("ReturnCount", "TooGenericExceptionCaught")
    override fun enterDecodeScope(options: CoreOptions): Any? {
        val overridePriority = options.get(GLIDE_THREAD_PRIORITY_OVERRIDE) ?: return null
        val previousPriority =
            try {
                getThreadPriority()
            } catch (e: RuntimeException) {
                logPriorityFailure("Failed to read current thread priority", e)
                return null
            } catch (e: LinkageError) {
                logPriorityFailure("Thread priority API unavailable", e)
                return null
            }

        return try {
            setThreadPriority(overridePriority)
            PriorityRestoreToken(previousPriority)
        } catch (e: IllegalArgumentException) {
            logPriorityFailure("Failed to apply thread priority override $overridePriority", e)
            null
        } catch (e: SecurityException) {
            logPriorityFailure("Insufficient permission to override thread priority", e)
            null
        } catch (e: RuntimeException) {
            logPriorityFailure("Failed to apply thread priority override", e)
            null
        } catch (e: LinkageError) {
            logPriorityFailure("Thread priority API unavailable", e)
            null
        }
    }

    @Suppress("TooGenericExceptionCaught")
    override fun exitDecodeScope(token: Any?) {
        if (token !is PriorityRestoreToken) {
            return
        }
        try {
            setThreadPriority(token.previousPriority)
        } catch (e: IllegalArgumentException) {
            logPriorityFailure("Failed to restore thread priority ${token.previousPriority}", e)
        } catch (e: SecurityException) {
            logPriorityFailure("Insufficient permission to restore thread priority", e)
        } catch (e: RuntimeException) {
            logPriorityFailure("Failed to restore thread priority", e)
        } catch (e: LinkageError) {
            logPriorityFailure("Thread priority API unavailable during restore", e)
        }
    }

    private fun extractBitmap(content: Any): Bitmap? =
        when (content) {
            is Bitmap -> content
            is BitmapDrawable -> content.bitmap
            is AndroidPlatformImage.BitmapImage -> content.bitmap
            is AndroidPlatformImage.DrawableImage -> (content.drawable as? BitmapDrawable)?.bitmap
            else -> null
        }

    private fun isHardwareConfig(bitmap: Bitmap): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || bitmap.isRecycled) {
            return false
        }
        return bitmap.config == Bitmap.Config.HARDWARE
    }

    private fun logPriorityFailure(message: String, cause: Throwable) {
        if (CoreLogger.isLoggable(TAG, CoreLogger.VERBOSE)) {
            CoreLogger.v(TAG, message, cause)
        }
    }

    private class PriorityRestoreToken(val previousPriority: Int)

    public companion object {
        private const val TAG = "AndroidDecodePolicyHook"

        /** Key matching `Downsampler.ALLOW_HARDWARE_CONFIG`. */
        public const val ALLOW_HARDWARE_CONFIG_KEY: String =
            "com.bumptech.glide.load.resource.bitmap.Downsampler.AllowHardwareDecode"

        /** Key matching `Downsampler.BYPASS_TRANSFORMATIONS_FOR_HARDWARE_BITMAPS`. */
        public const val BYPASS_TRANSFORMATIONS_FOR_HARDWARE_BITMAPS_KEY: String =
            "com.bumptech.glide.load.resource.bitmap.Downsampler." +
                "BypassTransformationsForHardwareBitmaps"

        /** Key matching `DecodeJob.GLIDE_THREAD_PRIORITY_OVERRIDE`. */
        public const val GLIDE_THREAD_PRIORITY_OVERRIDE_KEY: String =
            "glide_thread_priority_override"

        /**
         * Indicates whether decoding with `Bitmap.Config.HARDWARE` is allowed on Android O+.
         *
         * Defaults to `null` (unset) so [AndroidDecodePolicyHook.prepareDecodeOptions] can derive a
         * safe per-request setting while honoring explicit user overrides (`false` to disallow,
         * `true` when safe).
         */
        public val ALLOW_HARDWARE_CONFIG: CoreOption<Boolean> =
            CoreOption.memory(ALLOW_HARDWARE_CONFIG_KEY)

        /**
         * Indicates that software transformations should be bypassed when the decoded bitmap uses
         * `Bitmap.Config.HARDWARE` on Android O+.
         */
        public val BYPASS_TRANSFORMATIONS_FOR_HARDWARE_BITMAPS: CoreOption<Boolean> =
            CoreOption.memory(BYPASS_TRANSFORMATIONS_FOR_HARDWARE_BITMAPS_KEY, false)

        /**
         * Optional Android `Process` thread priority applied during decode and restored afterward.
         */
        public val GLIDE_THREAD_PRIORITY_OVERRIDE: CoreOption<Int> =
            CoreOption.memory(GLIDE_THREAD_PRIORITY_OVERRIDE_KEY)

        private fun currentThreadPriority(): Int = Process.getThreadPriority(Process.myTid())

        private fun setCurrentThreadPriority(priority: Int) {
            Process.setThreadPriority(Process.myTid(), priority)
        }
    }
}
