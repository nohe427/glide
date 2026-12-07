package com.bumptech.glide.compose

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class GlideSemanticsAndPreviewTest {
    @Test
    fun glideSemantics_attachesRoleImageContentDescriptionAndMutableStateHolders() {
        val imageState = mutableStateOf<PlatformImage?>(null)
        val requestState = mutableStateOf<RequestState>(RequestState.Loading)

        val modifier =
            Modifier.glideSemantics(
                contentDescription = "Profile avatar",
                displayedImageState = imageState,
                requestState = requestState,
            )

        val config = collectSemantics(modifier)
        assertEquals(Role.Image, config[SemanticsProperties.Role])
        assertEquals(listOf("Profile avatar"), config[SemanticsProperties.ContentDescription])
        assertSame(imageState, config[DisplayedImageKey])
        assertSame(requestState, config[GlideRequestStateKey])

        // Mutating the state holders reflects immediately through the semantics keys.
        val fakeImage = FakePlatformImage(width = 64, height = 48)
        imageState.value = fakeImage
        val loadedState =
            RequestState.Success(
                painter = ColorPainter(Color.Green),
                dataSource = CoreDataSource.LOCAL,
            )
        requestState.value = loadedState

        assertSame(fakeImage, config[DisplayedImageKey].value)
        assertSame(loadedState, config[GlideRequestStateKey].value)
    }

    @Test
    fun glideSemantics_omitsContentDescriptionWhenNullWhilePreservingRoleAndStates() {
        val imageState = mutableStateOf<PlatformImage?>(null)
        val requestState = mutableStateOf<RequestState>(RequestState.Loading)

        val modifier =
            Modifier.glideSemantics(
                contentDescription = null,
                displayedImageState = imageState,
                requestState = requestState,
            )

        val config = collectSemantics(modifier)
        assertEquals(Role.Image, config[SemanticsProperties.Role])
        assertFalse(config.contains(SemanticsProperties.ContentDescription))
        assertSame(imageState, config[DisplayedImageKey])
        assertSame(requestState, config[GlideRequestStateKey])
    }

    @Test
    fun glideSemantics_doesNotReadMutableStateDuringModifierConstruction() {
        val imageState = mutableStateOf<PlatformImage?>(null)
        val requestState = mutableStateOf<RequestState>(RequestState.Loading)

        val observedReads = mutableSetOf<Any>()
        val readSnapshot = Snapshot.takeSnapshot(readObserver = { observedReads.add(it) })
        try {
            readSnapshot.enter {
                Modifier.glideSemantics(
                    contentDescription = "Hero banner",
                    displayedImageState = imageState,
                    requestState = requestState,
                )
            }
        } finally {
            readSnapshot.dispose()
        }

        assertTrue(
            observedReads.isEmpty(),
            "Expected zero snapshot reads during glideSemantics creation, saw $observedReads",
        )
    }

    @Test
    fun previewPlaceholderResolution_respectsLoadingAndFailureFallbackPrecedence() {
        val loadingColor = placeholder(Color.Blue)
        val failureColor = placeholder(Color.Red)
        val emptyLoading = placeholder(null as Painter?)
        val composableLoading = placeholder {}
        val composablePainter =
            Placeholder.OfComposablePainter(key = KEY_ALPHA) { ColorPainter(Color.Cyan) }

        assertSame(loadingColor, resolvePreviewPlaceholder(loadingColor, failureColor))
        assertSame(emptyLoading, resolvePreviewPlaceholder(emptyLoading, failureColor))
        assertSame(composableLoading, resolvePreviewPlaceholder(composableLoading, failureColor))
        assertSame(composablePainter, resolvePreviewPlaceholder(composablePainter, failureColor))
        assertSame(failureColor, resolvePreviewPlaceholder(null, failureColor))
        assertNull(resolvePreviewPlaceholder(null, null))
    }

    @Test
    fun ofComposablePainter_equalityAndBridgeMethodsBehaveConsistently() {
        val keyedA1 = Placeholder.OfComposablePainter(key = KEY_ALPHA) { ColorPainter(Color.Cyan) }
        val keyedA2 = Placeholder.OfComposablePainter(key = KEY_ALPHA) { ColorPainter(Color.Black) }
        val keyedB = Placeholder.OfComposablePainter(key = KEY_BETA) { ColorPainter(Color.Black) }
        val unkeyed1 = Placeholder.OfComposablePainter { ColorPainter(Color.White) }
        val unkeyed2 = Placeholder.OfComposablePainter { ColorPainter(Color.White) }

        assertEquals(keyedA1, keyedA2)
        assertEquals(keyedA1.hashCode(), keyedA2.hashCode())
        assertNotEquals(keyedA1, keyedB)
        assertNotEquals(unkeyed1, unkeyed2)
        assertNull(keyedA1.maybePainter())
        assertNull(keyedA1.maybeComposable())
        assertNotNull(keyedA1.resolvePainter)
    }

    @Test
    fun layoutDirection_alignmentMirrorsProperlyForRtlAndLtr() {
        val childSize = IntSize(CHILD_WIDTH, CHILD_HEIGHT)
        val containerSize = IntSize(CONTAINER_WIDTH, CONTAINER_HEIGHT)

        val ltrStart = Alignment.CenterStart.align(childSize, containerSize, LayoutDirection.Ltr)
        val rtlStart = Alignment.CenterStart.align(childSize, containerSize, LayoutDirection.Rtl)
        assertEquals(IntOffset(0, EXPECTED_CENTER_Y), ltrStart)
        assertEquals(IntOffset(EXPECTED_RIGHT_X, EXPECTED_CENTER_Y), rtlStart)

        val ltrEnd = Alignment.TopEnd.align(childSize, containerSize, LayoutDirection.Ltr)
        val rtlEnd = Alignment.TopEnd.align(childSize, containerSize, LayoutDirection.Rtl)
        assertEquals(IntOffset(EXPECTED_RIGHT_X, 0), ltrEnd)
        assertEquals(IntOffset(0, 0), rtlEnd)
    }

    private fun collectSemantics(modifier: Modifier): SemanticsConfiguration {
        val config = SemanticsConfiguration()
        modifier.foldIn(Unit) { _, element ->
            if (element is ModifierNodeElement<*>) {
                val node = element.create()
                if (node is SemanticsModifierNode) {
                    with(node) { config.applySemantics() }
                }
            }
        }
        return config
    }

    private data class FakePlatformImage(
        override val width: Int,
        override val height: Int,
        override val byteSize: Int = width * height * 4,
    ) : PlatformImage

    private companion object {
        private const val KEY_ALPHA = 101
        private const val KEY_BETA = 202
        private const val CHILD_WIDTH = 20
        private const val CHILD_HEIGHT = 20
        private const val CONTAINER_WIDTH = 100
        private const val CONTAINER_HEIGHT = 100
        private const val EXPECTED_CENTER_Y = 40
        private const val EXPECTED_RIGHT_X = 80
    }
}
