package com.bumptech.glide.compose

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.ColorFilter as AndroidColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Looper
import android.view.View
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.testing.TestLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.GlideCore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidPlaceholderAndPreviewTest {
    @Test
    fun placeholderDrawableConvertsColorBitmapCustomAndNullWithoutGlideCore() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val colorPlaceholder = placeholder(ColorDrawable(AndroidColor.BLUE))
        val colorPainter = assertIs<ColorPainter>(colorPlaceholder.maybePainter())
        assertEquals(Color.Blue, colorPainter.color)

        val bitmap = Bitmap.createBitmap(BMP_W, BMP_H, Bitmap.Config.ARGB_8888)
        val bitmapPlaceholder = placeholder(BitmapDrawable(context.resources, bitmap))
        val bitmapPainter = assertIs<BitmapPainter>(bitmapPlaceholder.maybePainter())
        assertEquals(BMP_W.toFloat(), bitmapPainter.intrinsicSize.width)
        assertEquals(BMP_H.toFloat(), bitmapPainter.intrinsicSize.height)

        val customDrawable = RecordingDrawable(BMP_W, BMP_H)
        val drawablePlaceholder = placeholder(customDrawable)
        assertIs<AndroidDrawablePainter>(drawablePlaceholder.maybePainter())

        val nullPlaceholder = placeholder(null as Drawable?)
        assertNull(nullPlaceholder.maybePainter())
    }

    @Test
    fun placeholderResourceIdResolvesInCompositionAndHandlesZeroOrMissingSafely() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val recomposer = Recomposer(Dispatchers.Unconfined + ImmediateFrameClock)
        val composition = Composition(UnitApplier(), recomposer)
        try {
            var validPainter: Painter? = null
            var zeroPainter: Painter? = ColorPainter(Color.Red)
            var missingPainter: Painter? = ColorPainter(Color.Red)

            val validPlaceholder = placeholder(android.R.drawable.star_big_on)
            val zeroPlaceholder = placeholder(0)
            val missingPlaceholder = placeholder(INVALID_RES_ID)

            composition.setContent {
                CompositionLocalProvider(LocalContext provides context) {
                    validPainter = validPlaceholder.resolvePainter()
                    zeroPainter = zeroPlaceholder.resolvePainter()
                    missingPainter = missingPlaceholder.resolvePainter()
                }
            }
            Snapshot.sendApplyNotifications()

            val resolved = assertNotNull(validPainter)
            assertTrue(resolved.intrinsicSize.width > 0f)
            assertTrue(resolved.intrinsicSize.height > 0f)
            assertNull(zeroPainter)
            assertNull(missingPainter)
        } finally {
            composition.dispose()
            recomposer.cancel()
        }
    }

    @Test
    fun glideImageLocalInspectionModeRendersAndroidPlaceholdersSemanticsAndRtlWithoutGlideCore() {
        val drawable = RecordingDrawable(BMP_W, BMP_H)
        var composableRendered = false
        var fallbackRendered = false

        val semanticsNodes = renderInComposeView {
            CompositionLocalProvider(
                LocalInspectionMode provides true,
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                Column {
                    GlideImage(
                        model = "https://example.invalid/never-fetched.png",
                        contentDescription = "Preview drawable",
                        modifier = Modifier.size(VIEW_SIZE_DP.dp),
                        alignment = Alignment.CenterStart,
                        loading = placeholder(drawable),
                        requestBuilderTransform = {
                            error("requestBuilderTransform must not run in LocalInspectionMode")
                        },
                    )
                    GlideImage(
                        model = "https://example.invalid/never-fetched-res.png",
                        contentDescription = "Preview resource",
                        modifier = Modifier.size(VIEW_SIZE_DP.dp),
                        loading = placeholder(android.R.drawable.star_big_on),
                    )
                    GlideImage(
                        model = "https://example.invalid/never-fetched-composable.png",
                        contentDescription = "Preview composable",
                        modifier = Modifier.size(VIEW_SIZE_DP.dp),
                        loading = placeholder { composableRendered = true },
                    )
                    GlideImage(
                        model = "https://example.invalid/never-fetched-failure.png",
                        contentDescription = "Preview failure fallback",
                        modifier = Modifier.size(VIEW_SIZE_DP.dp),
                        loading = null,
                        failure = placeholder { fallbackRendered = true },
                    )
                    GlideImage(
                        model = "https://example.invalid/never-fetched-empty.png",
                        contentDescription = null,
                        modifier = Modifier.size(VIEW_SIZE_DP.dp).testTag(EMPTY_PREVIEW_TAG),
                    )
                }
            }
        }

        assertTrue(drawable.drawCount > 0, "Expected preview drawable to be drawn")
        assertEquals(View.LAYOUT_DIRECTION_RTL, drawable.layoutDirection)
        assertTrue(composableRendered, "Expected composable loading placeholder to render")
        assertTrue(fallbackRendered, "Expected failure fallback composable to render")
        assertPreviewSemanticsNodes(semanticsNodes)
    }

    private fun assertPreviewSemanticsNodes(semanticsNodes: List<SemanticsNode>) {
        val expectedDescriptions =
            listOf(
                "Preview drawable",
                "Preview resource",
                "Preview composable",
                "Preview failure fallback",
            )
        for (desc in expectedDescriptions) {
            val node =
                assertNotNull(
                    semanticsNodes.firstOrNull {
                        it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(desc)
                    },
                    "Expected semantics node for '$desc'",
                )
            assertEquals(Role.Image, node.config[SemanticsProperties.Role])
            assertNull(node.config[DisplayedImageKey].value)
            assertIs<RequestState.Loading>(node.config[GlideRequestStateKey].value)
        }

        val emptyNode =
            assertNotNull(
                semanticsNodes.firstOrNull {
                    it.config.getOrNull(SemanticsProperties.TestTag) == EMPTY_PREVIEW_TAG
                },
                "Expected semantics node for empty preview fallback",
            )
        assertEquals(Role.Image, emptyNode.config[SemanticsProperties.Role])
        assertFalse(emptyNode.config.contains(SemanticsProperties.ContentDescription))
        assertNull(emptyNode.config[DisplayedImageKey].value)
        assertIs<RequestState.Loading>(emptyNode.config[GlideRequestStateKey].value)
    }

    @Test
    fun glideImageRuntimeForwardsRtlLayoutDirectionToAndroidDrawablePlaceholder() {
        val core = GlideCore.builder().build()
        try {
            val manager = GlideRequestManager(core)
            val drawable = RecordingDrawable(BMP_W, BMP_H)

            val semanticsNodes =
                renderInComposeView(idleMainLooper = true) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                        GlideImage(
                            model = null,
                            contentDescription = "Runtime RTL drawable",
                            modifier = Modifier.size(VIEW_SIZE_DP.dp),
                            loading = placeholder(drawable),
                            requestManager = manager,
                        )
                    }
                }

            assertTrue(drawable.drawCount > 0, "Expected runtime drawable placeholder to draw")
            assertEquals(View.LAYOUT_DIRECTION_RTL, drawable.layoutDirection)

            val node =
                assertNotNull(
                    semanticsNodes.firstOrNull {
                        it.config.getOrNull(SemanticsProperties.ContentDescription) ==
                            listOf("Runtime RTL drawable")
                    }
                )
            assertEquals(Role.Image, node.config[SemanticsProperties.Role])
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun glideImageRuntimeResolvesAndroidResourceIdLoadingAndFailurePlaceholders() {
        val core = GlideCore.builder().build()
        try {
            val manager = GlideRequestManager(core)
            val semanticsNodes =
                renderInComposeView(idleMainLooper = true) {
                    GlideImage(
                        model = null,
                        contentDescription = "Runtime res placeholder",
                        modifier = Modifier.size(VIEW_SIZE_DP.dp),
                        loading = placeholder(android.R.drawable.star_big_on),
                        failure = placeholder(android.R.drawable.star_big_off),
                        requestManager = manager,
                    )
                }

            val node =
                assertNotNull(
                    semanticsNodes.firstOrNull {
                        it.config.getOrNull(SemanticsProperties.ContentDescription) ==
                            listOf("Runtime res placeholder")
                    }
                )
            assertEquals(Role.Image, node.config[SemanticsProperties.Role])
            assertNotNull(node.config[GlideRequestStateKey].value)
        } finally {
            core.shutdown()
        }
    }

    private fun renderInComposeView(
        idleMainLooper: Boolean = false,
        content: @androidx.compose.runtime.Composable () -> Unit,
    ): List<SemanticsNode> {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val lifecycleOwner =
            TestLifecycleOwner(
                initialState = Lifecycle.State.INITIALIZED,
                coroutineDispatcher = Dispatchers.Unconfined,
            )
        val savedStateOwner = TestSavedStateRegistryOwner(lifecycleOwner)
        lifecycleOwner.currentState = Lifecycle.State.RESUMED
        val decorView = activity.window.decorView
        decorView.setViewTreeLifecycleOwner(lifecycleOwner)
        decorView.setViewTreeSavedStateRegistryOwner(savedStateOwner)

        val composeView = ComposeView(activity)
        composeView.setContent(content)
        activity.setContentView(composeView)

        val widthSpec = View.MeasureSpec.makeMeasureSpec(CANVAS_DIM, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(CANVAS_DIM, View.MeasureSpec.EXACTLY)
        val bitmap = Bitmap.createBitmap(CANVAS_DIM, CANVAS_DIM, Bitmap.Config.ARGB_8888)
        composeView.measure(widthSpec, heightSpec)
        composeView.layout(0, 0, CANVAS_DIM, CANVAS_DIM)
        composeView.draw(Canvas(bitmap))

        if (idleMainLooper) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idle()
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idle()
            composeView.measure(widthSpec, heightSpec)
            composeView.layout(0, 0, CANVAS_DIM, CANVAS_DIM)
            composeView.draw(Canvas(bitmap))
        }

        val rootForTest = composeView.getChildAt(0) as RootForTest
        return collectSemanticsNodes(rootForTest.semanticsOwner.unmergedRootSemanticsNode)
    }

    private fun collectSemanticsNodes(root: SemanticsNode): List<SemanticsNode> {
        val result = mutableListOf<SemanticsNode>()
        fun visit(node: SemanticsNode) {
            result.add(node)
            for (child in node.children) {
                visit(child)
            }
        }
        visit(root)
        return result
    }

    private fun <T> androidx.compose.ui.semantics.SemanticsConfiguration.getOrNull(
        key: androidx.compose.ui.semantics.SemanticsPropertyKey<T>
    ): T? = getOrElseNullable(key) { null }

    private class TestSavedStateRegistryOwner(private val lifecycleOwner: TestLifecycleOwner) :
        SavedStateRegistryOwner {
        private val registryController = SavedStateRegistryController.create(this)

        init {
            registryController.performRestore(null)
        }

        override val lifecycle: Lifecycle
            get() = lifecycleOwner.lifecycle

        override val savedStateRegistry: SavedStateRegistry
            get() = registryController.savedStateRegistry
    }

    private class RecordingDrawable(private val width: Int, private val height: Int) : Drawable() {
        var drawCount: Int = 0

        override fun getIntrinsicWidth(): Int = width

        override fun getIntrinsicHeight(): Int = height

        override fun draw(canvas: Canvas) {
            drawCount++
        }

        override fun setAlpha(alpha: Int) = Unit

        override fun setColorFilter(colorFilter: AndroidColorFilter?) = Unit

        @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        override fun mutate(): Drawable = this
    }

    private class UnitApplier : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit

        override fun insertBottomUp(index: Int, instance: Unit) = Unit

        override fun remove(index: Int, count: Int) = Unit

        override fun move(from: Int, to: Int, count: Int) = Unit

        override fun onClear() = Unit
    }

    private object ImmediateFrameClock : MonotonicFrameClock {
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = onFrame(0L)
    }

    private companion object {
        private const val BMP_W = 24
        private const val BMP_H = 16
        private const val VIEW_SIZE_DP = 40
        private const val CANVAS_DIM = 400
        private const val INVALID_RES_ID = 0x7f999999
        private const val EMPTY_PREVIEW_TAG = "empty-preview"
    }
}
