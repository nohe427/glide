package com.bumptech.glide.core.load.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.AndroidPlatformImageResource
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import kotlin.reflect.KClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
class AndroidDecodePolicyHookTest {
    @Test
    fun prepareDecodeOptionsPreApi26ReturnsOptionsUnchanged() {
        val hook =
            AndroidDecodePolicyHook(
                sdkInt = Build.VERSION_CODES.N_MR1,
                getThreadPriority = { 0 },
                setThreadPriority = {},
            )
        val options = CoreOptions()
        val prepared =
            hook.prepareDecodeOptions(
                options = options,
                dataSource = CoreDataSource.RESOURCE_DISK_CACHE,
                isScaleOnlyOrNoTransform = true,
            )
        assertSame(options, prepared)
        assertNull(prepared.get(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG))
    }

    @Test
    fun prepareDecodeOptionsApi26PlusSetsHardwareConfigAccordingToSafetyAndUserOverrides() {
        val hook =
            AndroidDecodePolicyHook(
                sdkInt = Build.VERSION_CODES.O,
                getThreadPriority = { 0 },
                setThreadPriority = {},
            )

        // Unset + RESOURCE_DISK_CACHE -> true.
        val resourceCacheOptions =
            hook.prepareDecodeOptions(
                options = CoreOptions(),
                dataSource = CoreDataSource.RESOURCE_DISK_CACHE,
                isScaleOnlyOrNoTransform = false,
            )
        assertEquals(true, resourceCacheOptions.get(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG))

        // Unset + isScaleOnlyOrNoTransform -> true.
        val scaleOnlyOptions =
            hook.prepareDecodeOptions(
                options = CoreOptions(),
                dataSource = CoreDataSource.REMOTE,
                isScaleOnlyOrNoTransform = true,
            )
        assertEquals(true, scaleOnlyOptions.get(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG))

        // Unset + DATA_DISK_CACHE + transformed -> false.
        val transformedDataCacheOptions =
            hook.prepareDecodeOptions(
                options = CoreOptions(),
                dataSource = CoreDataSource.DATA_DISK_CACHE,
                isScaleOnlyOrNoTransform = false,
            )
        assertEquals(
            false,
            transformedDataCacheOptions.get(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG),
        )

        // Explicit false is always preserved without copying.
        val explicitFalse = CoreOptions().set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, false)
        assertSame(
            explicitFalse,
            hook.prepareDecodeOptions(
                options = explicitFalse,
                dataSource = CoreDataSource.RESOURCE_DISK_CACHE,
                isScaleOnlyOrNoTransform = true,
            ),
        )

        // Explicit true is preserved when safe, overridden to false when unsafe.
        val explicitTrue = CoreOptions().set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, true)
        assertSame(
            explicitTrue,
            hook.prepareDecodeOptions(
                options = explicitTrue,
                dataSource = CoreDataSource.REMOTE,
                isScaleOnlyOrNoTransform = true,
            ),
        )
        val overriddenUnsafe =
            hook.prepareDecodeOptions(
                options = explicitTrue,
                dataSource = CoreDataSource.DATA_DISK_CACHE,
                isScaleOnlyOrNoTransform = false,
            )
        assertEquals(false, overriddenUnsafe.get(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.LEGACY)
    fun shouldBypassTransformationChecksHardwareConfigBypassFlagAndWrapperTypes() {
        val hook =
            AndroidDecodePolicyHook(
                sdkInt = Build.VERSION_CODES.O,
                getThreadPriority = { 0 },
                setThreadPriority = {},
            )
        val context = ApplicationProvider.getApplicationContext<Context>()
        val softwareBitmap = Bitmap.createBitmap(BITMAP_DIM, BITMAP_DIM, Bitmap.Config.ARGB_8888)
        val hardwareBitmap = Bitmap.createBitmap(BITMAP_DIM, BITMAP_DIM, Bitmap.Config.HARDWARE)
        assertNotNull(hardwareBitmap)
        assertEquals(Bitmap.Config.HARDWARE, hardwareBitmap.config)

        val bypassEnabled =
            CoreOptions()
                .set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, true)
                .set(AndroidDecodePolicyHook.BYPASS_TRANSFORMATIONS_FOR_HARDWARE_BITMAPS, true)
        val bypassDisabled =
            CoreOptions()
                .set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, true)
                .set(AndroidDecodePolicyHook.BYPASS_TRANSFORMATIONS_FOR_HARDWARE_BITMAPS, false)
        val hardwareDisallowed =
            CoreOptions()
                .set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, false)
                .set(AndroidDecodePolicyHook.BYPASS_TRANSFORMATIONS_FOR_HARDWARE_BITMAPS, true)

        val rawHardwareResource = SimpleResource(hardwareBitmap, Bitmap::class)
        val rawSoftwareResource = SimpleResource(softwareBitmap, Bitmap::class)
        val platformHardwareResource =
            AndroidPlatformImageResource(AndroidPlatformImage.BitmapImage(hardwareBitmap))
        val drawableHardwareResource =
            AndroidPlatformImageResource(
                AndroidPlatformImage.DrawableImage(
                    BitmapDrawable(context.resources, hardwareBitmap)
                )
            )

        assertTrue(hook.shouldBypassTransformation(rawHardwareResource, bypassEnabled))
        assertTrue(hook.shouldBypassTransformation(platformHardwareResource, bypassEnabled))
        assertTrue(hook.shouldBypassTransformation(drawableHardwareResource, bypassEnabled))

        assertFalse(hook.shouldBypassTransformation(rawSoftwareResource, bypassEnabled))
        assertFalse(hook.shouldBypassTransformation(rawHardwareResource, bypassDisabled))
        assertFalse(hook.shouldBypassTransformation(rawHardwareResource, hardwareDisallowed))

        val preApi26Hook =
            AndroidDecodePolicyHook(
                sdkInt = Build.VERSION_CODES.N_MR1,
                getThreadPriority = { 0 },
                setThreadPriority = {},
            )
        assertFalse(preApi26Hook.shouldBypassTransformation(rawHardwareResource, bypassEnabled))

        softwareBitmap.recycle()
        hardwareBitmap.recycle()
    }

    @Test
    fun enterAndExitDecodeScopeAppliesAndRestoresThreadPriorityAndHandlesErrorsSafely() {
        var currentPriority = Process.THREAD_PRIORITY_DEFAULT
        val appliedPriorities = ArrayList<Int>()
        val hook =
            AndroidDecodePolicyHook(
                sdkInt = Build.VERSION_CODES.O,
                getThreadPriority = { currentPriority },
                setThreadPriority = { priority ->
                    appliedPriorities.add(priority)
                    currentPriority = priority
                },
            )

        val noOpToken = hook.enterDecodeScope(CoreOptions())
        assertNull(noOpToken)
        assertTrue(appliedPriorities.isEmpty())

        val options =
            CoreOptions()
                .set(
                    AndroidDecodePolicyHook.GLIDE_THREAD_PRIORITY_OVERRIDE,
                    Process.THREAD_PRIORITY_BACKGROUND,
                )
        val token = hook.enterDecodeScope(options)
        assertNotNull(token)
        assertEquals(Process.THREAD_PRIORITY_BACKGROUND, currentPriority)

        hook.exitDecodeScope(token)
        assertEquals(Process.THREAD_PRIORITY_DEFAULT, currentPriority)
        assertEquals(
            listOf(Process.THREAD_PRIORITY_BACKGROUND, Process.THREAD_PRIORITY_DEFAULT),
            appliedPriorities,
        )

        val throwingSecurityHook =
            AndroidDecodePolicyHook(
                sdkInt = Build.VERSION_CODES.O,
                getThreadPriority = { Process.THREAD_PRIORITY_DEFAULT },
                setThreadPriority = { throw SecurityException("denied") },
            )
        assertNull(throwingSecurityHook.enterDecodeScope(options))

        val throwingIllegalArgHook =
            AndroidDecodePolicyHook(
                sdkInt = Build.VERSION_CODES.O,
                getThreadPriority = { Process.THREAD_PRIORITY_DEFAULT },
                setThreadPriority = { throw IllegalArgumentException("invalid nice value") },
            )
        assertNull(throwingIllegalArgHook.enterDecodeScope(options))
    }

    private class SimpleResource<T : Any>(
        private val value: T,
        override val resourceClass: KClass<T>,
    ) : CoreResource<T> {
        override fun get(): T = value

        override val size: Int = 1

        override fun recycle() {
            // Managed by test.
        }
    }

    private companion object {
        private const val BITMAP_DIM = 4
    }
}
