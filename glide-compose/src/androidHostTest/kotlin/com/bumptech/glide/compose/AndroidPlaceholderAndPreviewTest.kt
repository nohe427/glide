package com.bumptech.glide.compose

import android.content.ComponentCallbacks
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.ColorFilter as AndroidColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.view.View
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.core.AndroidPlatformImage
import com.bumptech.glide.core.GlideCore
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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

    @Test
    fun glideSubcompositionLocalInspectionModeRendersWithoutInitializingGlideCore() {
        val strictContext = StrictNoGlideCoreContext(ApplicationProvider.getApplicationContext())
        var observedState: RequestState? = null
        var observedPainter: Painter? = null
        var observedDirection: LayoutDirection? = null

        val semanticsNodes = renderInComposeView {
            CompositionLocalProvider(
                LocalContext provides strictContext,
                LocalInspectionMode provides true,
                LocalLayoutDirection provides LayoutDirection.Rtl,
                LocalGlideRequestManager provides null,
            ) {
                GlideSubcomposition(
                    model = "https://example.invalid/never-fetched-subcomposition.png",
                    modifier = Modifier.size(VIEW_SIZE_DP.dp).testTag(SUB_PREVIEW_CONTAINER_TAG),
                    requestBuilderTransform = {
                        error("requestBuilderTransform must not run in LocalInspectionMode")
                    },
                    onState = { error("onState must not run in LocalInspectionMode") },
                    onSuccess = { error("onSuccess must not run in LocalInspectionMode") },
                    onError = { error("onError must not run in LocalInspectionMode") },
                ) {
                    observedState = state
                    observedPainter = painter
                    observedDirection = LocalLayoutDirection.current
                    Box(modifier = Modifier.fillMaxSize()) {
                        Image(
                            painter = painter,
                            contentDescription = "Subcomposition preview image",
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (state is RequestState.Loading) {
                            Box(modifier = Modifier.fillMaxSize().testTag(SUB_PREVIEW_LOADING_TAG))
                        }
                    }
                }
            }
        }

        assertEquals(RequestState.Loading, observedState)
        assertEquals(LayoutDirection.Rtl, observedDirection)
        val painter = assertNotNull(observedPainter)
        assertFalse(painter is GlidePainter)
        assertIs<EmptyPlatformImagePainter>(painter)
        assertEquals(Size.Unspecified, painter.intrinsicSize)
        assertNotNull(
            semanticsNodes.firstOrNull {
                it.config.getOrNull(SemanticsProperties.TestTag) == SUB_PREVIEW_CONTAINER_TAG
            }
        )
        assertNotNull(
            semanticsNodes.firstOrNull {
                it.config.getOrNull(SemanticsProperties.TestTag) == SUB_PREVIEW_LOADING_TAG
            }
        )
    }

    @Test
    fun rememberGlidePainterLocalInspectionModeRendersWithoutInitializingGlideCore() {
        val strictContext = StrictNoGlideCoreContext(ApplicationProvider.getApplicationContext())
        val loadingDrawable = RecordingDrawable(BMP_W, BMP_H)
        val failureDrawable = RecordingDrawable(BMP_W, BMP_H)
        lateinit var loadingGlidePainter: GlidePainter
        lateinit var failureGlidePainter: GlidePainter

        renderInComposeView {
            CompositionLocalProvider(
                LocalContext provides strictContext,
                LocalInspectionMode provides true,
                LocalLayoutDirection provides LayoutDirection.Rtl,
                LocalGlideRequestManager provides null,
            ) {
                Column {
                    loadingGlidePainter =
                        rememberGlidePainter(
                            model = "https://example.invalid/never-fetched-painter.png",
                            loading =
                                AndroidPlatformImage.DrawableImage(loadingDrawable).toPainter(),
                            failure =
                                AndroidPlatformImage.DrawableImage(failureDrawable).toPainter(),
                            requestBuilderTransform = {
                                error("requestBuilderTransform must not run in LocalInspectionMode")
                            },
                            onState = { error("onState must not run in LocalInspectionMode") },
                            onSuccess = { error("onSuccess must not run in LocalInspectionMode") },
                            onError = { error("onError must not run in LocalInspectionMode") },
                        )
                    Image(
                        painter = loadingGlidePainter,
                        contentDescription = "Preview painter loading",
                        modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    )
                    failureGlidePainter =
                        rememberGlidePainter(
                            model = "https://example.invalid/never-fetched-painter-failure.png",
                            loading = null,
                            failure =
                                AndroidPlatformImage.DrawableImage(failureDrawable).toPainter(),
                        )
                    Image(
                        painter = failureGlidePainter,
                        contentDescription = "Preview painter failure",
                        modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    )
                }
            }
        }

        assertEquals(GlidePainterStatus.CLEARED, loadingGlidePainter.status)
        assertEquals(RequestState.Loading, loadingGlidePainter.requestState)
        assertNull(loadingGlidePainter.currentImage)
        assertTrue(loadingDrawable.drawCount > 0, "Expected preview loading drawable to draw")
        assertEquals(View.LAYOUT_DIRECTION_RTL, loadingDrawable.layoutDirection)
        assertTrue(failureDrawable.drawCount > 0, "Expected preview failure drawable to draw")
        assertEquals(View.LAYOUT_DIRECTION_RTL, failureDrawable.layoutDirection)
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

    @OptIn(ExperimentalTestApi::class)
    private fun renderInComposeView(
        idleMainLooper: Boolean = false,
        content: @androidx.compose.runtime.Composable () -> Unit,
    ): List<SemanticsNode> {
        var semanticsNodes: List<SemanticsNode> = emptyList()
        runComposeUiTest {
            lateinit var hostView: View
            setContent {
                hostView = LocalView.current
                content()
            }
            waitForIdle()
            if (idleMainLooper) {
                mainClock.advanceTimeByFrame()
                waitForIdle()
            }
            val drawW = hostView.width.coerceAtLeast(CANVAS_DIM)
            val drawH = hostView.height.coerceAtLeast(CANVAS_DIM)
            if (hostView.width == 0 || hostView.height == 0) {
                hostView.measure(
                    View.MeasureSpec.makeMeasureSpec(drawW, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(drawH, View.MeasureSpec.EXACTLY),
                )
                hostView.layout(0, 0, drawW, drawH)
            }
            val bitmap = Bitmap.createBitmap(drawW, drawH, Bitmap.Config.ARGB_8888)
            hostView.draw(Canvas(bitmap))
            semanticsNodes =
                collectSemanticsNodes(onRoot(useUnmergedTree = true).fetchSemanticsNode())
        }
        return semanticsNodes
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

    private class StrictNoGlideCoreContext(base: Context) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun getCacheDir(): File =
            throw AssertionError("GlideCore disk cache must not be created in LocalInspectionMode")

        override fun registerComponentCallbacks(callback: ComponentCallbacks) {
            throw AssertionError(
                "GlideCore memory pressure bridge must not be registered in LocalInspectionMode"
            )
        }
    }

    private companion object {
        private const val BMP_W = 24
        private const val BMP_H = 16
        private const val VIEW_SIZE_DP = 40
        private const val CANVAS_DIM = 400
        private const val INVALID_RES_ID = 0x7f999999
        private const val EMPTY_PREVIEW_TAG = "empty-preview"
        private const val SUB_PREVIEW_CONTAINER_TAG = "sub-preview-container"
        private const val SUB_PREVIEW_LOADING_TAG = "sub-preview-loading"
    }
}
