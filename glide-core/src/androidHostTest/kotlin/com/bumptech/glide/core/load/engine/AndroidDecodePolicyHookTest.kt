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
    fun prepareDecodeOptionsPreApi28ReturnsOptionsUnchanged() {
        for (sdk in
            listOf(Build.VERSION_CODES.N_MR1, Build.VERSION_CODES.O, Build.VERSION_CODES.O_MR1)) {
            val hook =
                AndroidDecodePolicyHook(
                    sdkInt = sdk,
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
    }

    @Test
    fun prepareDecodeOptionsApi28BlocksPreQUntilGlContextReady() {
        var preQUnblocked = false
        val api28Hook =
            AndroidDecodePolicyHook(
                sdkInt = Build.VERSION_CODES.P,
                getThreadPriority = { 0 },
                setThreadPriority = {},
                isPreQHardwareBitmapsUnblocked = { preQUnblocked },
            )

        // Pre-Q blocked (default): unset becomes false, explicit true overridden to false.
        val blockedUnset =
            api28Hook.prepareDecodeOptions(
                options = CoreOptions(),
                dataSource = CoreDataSource.REMOTE,
                isScaleOnlyOrNoTransform = true,
            )
        assertEquals(false, blockedUnset.get(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG))

        val blockedExplicitTrue =
            api28Hook.prepareDecodeOptions(
                options = CoreOptions().set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, true),
                dataSource = CoreDataSource.RESOURCE_DISK_CACHE,
                isScaleOnlyOrNoTransform = true,
            )
        assertEquals(false, blockedExplicitTrue.get(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG))

        // After pre-Q GL context unblock, safe decodes enable HARDWARE.
        preQUnblocked = true
        val unblockedSafe =
            api28Hook.prepareDecodeOptions(
                options = CoreOptions(),
                dataSource = CoreDataSource.REMOTE,
                isScaleOnlyOrNoTransform = true,
            )
        assertEquals(true, unblockedSafe.get(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG))
    }

    @Test
    fun prepareDecodeOptionsApi29PlusSetsHardwareConfigAccordingToSafetyAndOverrides() {
        // API 29+ (Q) does not wait for pre-Q GL unblock.
        val hook =
            AndroidDecodePolicyHook(
                sdkInt = Build.VERSION_CODES.Q,
                getThreadPriority = { 0 },
                setThreadPriority = {},
                isPreQHardwareBitmapsUnblocked = { false },
            )

        val resourceCache =
            hook.prepareDecodeOptions(CoreOptions(), CoreDataSource.RESOURCE_DISK_CACHE, false)
        assertEquals(true, resourceCache.get(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG))

        val scaleOnly = hook.prepareDecodeOptions(CoreOptions(), CoreDataSource.REMOTE, true)
        assertEquals(true, scaleOnly.get(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG))

        val unsafeDataCache =
            hook.prepareDecodeOptions(CoreOptions(), CoreDataSource.DATA_DISK_CACHE, false)
        assertEquals(false, unsafeDataCache.get(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG))

        // Explicit false is always preserved without copying.
        val explicitFalse = CoreOptions().set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, false)
        assertSame(
            explicitFalse,
            hook.prepareDecodeOptions(explicitFalse, CoreDataSource.RESOURCE_DISK_CACHE, true),
        )

        // Explicit true is preserved when safe, overridden to false when unsafe.
        val explicitTrue = CoreOptions().set(AndroidDecodePolicyHook.ALLOW_HARDWARE_CONFIG, true)
        assertSame(
            explicitTrue,
            hook.prepareDecodeOptions(explicitTrue, CoreDataSource.REMOTE, true),
        )
        val overriddenUnsafe =
            hook.prepareDecodeOptions(explicitTrue, CoreDataSource.DATA_DISK_CACHE, false)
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
