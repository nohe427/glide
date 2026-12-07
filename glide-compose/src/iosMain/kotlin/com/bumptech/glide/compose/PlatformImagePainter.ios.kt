@file:OptIn(ExperimentalForeignApi::class)

package com.bumptech.glide.compose

import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import com.bumptech.glide.core.concurrent.AtomicBoolean
import com.bumptech.glide.core.concurrent.ReentrantLock
import com.bumptech.glide.core.concurrent.withLock
import kotlin.math.roundToInt
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.cValue
import kotlinx.cinterop.convert
import kotlinx.cinterop.useContents
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNotificationName
import platform.Foundation.NSOperatingSystemVersion
import platform.Foundation.NSProcessInfo
import platform.UIKit.UIApplicationDidReceiveMemoryWarningNotification
import platform.UIKit.UIImage
import platform.darwin.NSObjectProtocol

private object DefaultIosPainterMemoryWarningRegistry {
    private val initialized = AtomicBoolean(false)
    private val observer = IosPainterMemoryWarningObserver()

    fun ensureRegistered() {
        if (initialized.compareAndSet(false, true)) {
            observer.register()
        }
    }
}

private const val IOS_ACCURATE_GIF_LOOP_COUNT_MAJOR_VERSION = 14

internal actual fun ensurePlatformPainterMemoryWarningRegistered() {
    DefaultIosPainterMemoryWarningRegistry.ensureRegistered()
}

internal actual fun imageIoGifLoopCountIncludesInitialPlay(): Boolean =
    NSProcessInfo.processInfo.isOperatingSystemAtLeastVersion(
        cValue<NSOperatingSystemVersion> {
            majorVersion = IOS_ACCURATE_GIF_LOOP_COUNT_MAJOR_VERSION.convert()
            minorVersion = 0.convert()
            patchVersion = 0.convert()
        }
    )

/**
 * Converts this UIKit [UIImage] into a Compose [Painter], preserving full pixel resolution in the
 * underlying `ImageBitmap` while scaling `intrinsicSize` by `1 / scale` for `@2x`/`@3x` Retina
 * assets (returning [BitmapPainter] directly at `@1x`, or [RetinaScaledPainter] when `scale >
 * 1.0`).
 */
internal fun UIImage.toPainter(
    filterQuality: FilterQuality = DrawScope.DefaultFilterQuality
): Painter {
    ensurePlatformPainterMemoryWarningRegistered()
    val (fallbackWidth, fallbackHeight) =
        size.useContents {
            width.roundToInt().coerceAtLeast(0) to height.roundToInt().coerceAtLeast(0)
        }
    val cgImg = CGImage
    val imageBitmap = if (cgImg != null) cgImageToComposeImageBitmap(cgImg) else null
    if (imageBitmap == null) {
        return EmptyPlatformImagePainter(fallbackWidth, fallbackHeight)
    }
    val scaleFactor = scale.toFloat()
    return if (scaleFactor > 1.0f && scaleFactor.isFinite()) {
        RetinaScaledPainter(
            imageBitmap = imageBitmap,
            scale = scaleFactor,
            filterQuality = filterQuality,
        )
    } else {
        BitmapPainter(imageBitmap, filterQuality = filterQuality)
    }
}

/**
 * iOS [NSNotificationCenter] observer subscribing to
 * [UIApplicationDidReceiveMemoryWarningNotification] to purge idle painter scratch buffers via
 * [purgeApplePainterScratchBuffers] without touching active Compose [Painter] bitmaps.
 */
internal class IosPainterMemoryWarningObserver(
    private val notificationCenter: NSNotificationCenter = NSNotificationCenter.defaultCenter,
    private val notificationName: NSNotificationName =
        UIApplicationDidReceiveMemoryWarningNotification,
    private val onMemoryWarning: () -> Unit = { purgeApplePainterScratchBuffers() },
) {
    private val registrationLock = ReentrantLock()
    private var observerToken: NSObjectProtocol? = null
    private var registered: Boolean = false

    internal val isRegistered: Boolean
        get() = registrationLock.withLock { registered }

    internal fun register() {
        registrationLock.withLock {
            if (registered) {
                return
            }
            registered = true
            observerToken =
                notificationCenter.addObserverForName(
                    name = notificationName,
                    `object` = null,
                    queue = null,
                ) { _ ->
                    onMemoryWarning()
                }
        }
    }

    internal fun unregister() {
        val tokenToRemove =
            registrationLock.withLock {
                if (!registered) {
                    return
                }
                registered = false
                val existing = observerToken
                observerToken = null
                existing
            }
        if (tokenToRemove != null) {
            notificationCenter.removeObserver(tokenToRemove)
        }
    }
}
