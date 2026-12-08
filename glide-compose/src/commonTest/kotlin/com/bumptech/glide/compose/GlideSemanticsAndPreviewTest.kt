@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.compose

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.test.TestPlatformImageFactory
import com.bumptech.glide.compose.test.runGlideComposeTest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

abstract class GlideSemanticsAndPreviewTest {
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

    @Test
    fun glideSubcompositionLocalInspectionMode_rendersLoadingScopeWithoutRequestsOrCallbacks() =
        runGlideComposeTest {
            var recomposeTick by mutableIntStateOf(0)
            val observedStates = mutableListOf<RequestState>()
            val observedPainters = mutableListOf<Painter>()

            setContentWithLocals(inspectionMode = true) {
                Column {
                    BasicText(
                        text = "tick=$recomposeTick",
                        modifier = Modifier.testTag(PREVIEW_SUB_TICK_TAG),
                    )
                    GlideSubcomposition(
                        model = MODEL_PREVIEW_SUB,
                        modifier = Modifier.size(PREVIEW_BOX_DP.dp).testTag(PREVIEW_SUB_BOX_TAG),
                        requestBuilderTransform = {
                            error("requestBuilderTransform must not run in LocalInspectionMode")
                        },
                        onState = { error("onState must not run in LocalInspectionMode") },
                        onSuccess = { error("onSuccess must not run in LocalInspectionMode") },
                        onError = { error("onError must not run in LocalInspectionMode") },
                    ) {
                        observedStates.add(state)
                        observedPainters.add(painter)
                        Box(modifier = Modifier.fillMaxSize()) {
                            Image(
                                painter = painter,
                                contentDescription = null,
                                modifier = Modifier.fillMaxSize().testTag(PREVIEW_SUB_IMAGE_TAG),
                            )
                            if (state is RequestState.Loading) {
                                BasicText(
                                    text = "preview-loading",
                                    modifier = Modifier.testTag(PREVIEW_SUB_LOADING_TAG),
                                )
                            }
                        }
                    }
                }
            }

            awaitIdle()
            assertTrue(fakeRequestManager.recordedRequests.isEmpty())
            assertEquals(listOf<RequestState>(RequestState.Loading), observedStates)
            val firstPainter = observedPainters.single()
            assertFalse(firstPainter is GlidePainter)
            assertIs<EmptyPlatformImagePainter>(firstPainter)
            assertEquals(Size.Unspecified, firstPainter.intrinsicSize)
            onNodeWithTag(PREVIEW_SUB_BOX_TAG).assertIsDisplayed()
            onNodeWithTag(PREVIEW_SUB_IMAGE_TAG).assertIsDisplayed()
            onNodeWithTag(PREVIEW_SUB_LOADING_TAG).assertIsDisplayed()

            recomposeTick++
            awaitIdle()
            onNodeWithTag(PREVIEW_SUB_TICK_TAG).assertTextEquals("tick=1")
            assertSame(firstPainter, observedPainters.last())
            assertTrue(fakeRequestManager.recordedRequests.isEmpty())
        }

    @Test
    fun glideSubcomposition_transitionsCleanlyFromInspectionModeToLiveLoad() = runGlideComposeTest {
        val gate = fakeRequestManager.gate(MODEL_PREVIEW_TO_LIVE, CoreDataSource.REMOTE)
        val loaded = TestPlatformImageFactory.createSolid(IMAGE_DIM, IMAGE_DIM, COLOR_GREEN)
        var inspectionMode by mutableStateOf(true)
        var latestState: RequestState? = null

        setContentWithLocals(inspectionMode = false) {
            CompositionLocalProvider(LocalInspectionMode provides inspectionMode) {
                GlideSubcomposition(
                    model = MODEL_PREVIEW_TO_LIVE,
                    modifier = Modifier.size(PREVIEW_BOX_DP.dp).testTag(PREVIEW_SUB_BOX_TAG),
                    requestBuilderTransform = { builder ->
                        if (inspectionMode) {
                            error("requestBuilderTransform must not run in LocalInspectionMode")
                        }
                        builder
                    },
                ) {
                    latestState = state
                    when (state) {
                        RequestState.Loading ->
                            Box(modifier = Modifier.fillMaxSize().testTag(PREVIEW_SUB_LOADING_TAG))
                        is RequestState.Success ->
                            Image(
                                painter = painter,
                                contentDescription = PREVIEW_TO_LIVE_DESC,
                                modifier = Modifier.fillMaxSize().testTag(PREVIEW_SUB_SUCCESS_TAG),
                            )
                        is RequestState.Failure ->
                            Box(modifier = Modifier.fillMaxSize().testTag(PREVIEW_SUB_FAILURE_TAG))
                    }
                }
            }
        }

        advanceUntilRequestIdle()
        assertTrue(fakeRequestManager.recordedRequests.isEmpty())
        assertEquals(RequestState.Loading, latestState)
        onNodeWithTag(PREVIEW_SUB_LOADING_TAG).assertIsDisplayed()

        inspectionMode = false
        advanceUntilRequestIdle()
        gate.awaitStarted()
        assertEquals(1, fakeRequestManager.requestsFor(MODEL_PREVIEW_TO_LIVE).size)

        gate.complete(loaded, CoreDataSource.REMOTE)
        advanceUntilRequestIdle()
        val success = assertIs<RequestState.Success>(latestState)
        assertEquals(CoreDataSource.REMOTE, success.dataSource)
        onNodeWithTag(PREVIEW_SUB_SUCCESS_TAG).assertIsDisplayed()
    }

    @Test
    fun rememberGlidePainterLocalInspectionMode_rendersPlaceholdersWithoutRequestsOrCallbacks() =
        runGlideComposeTest {
            var recomposeTick by mutableIntStateOf(0)
            var currentModel by mutableStateOf(MODEL_PREVIEW_PAINTER)
            val loadingPainter =
                PreviewObserverPainter(Size(PREVIEW_PAINTER_DIM, PREVIEW_PAINTER_DIM))
            val failurePainter = ColorPainter(Color.Red)
            val observedLoadingPainters = mutableListOf<GlidePainter>()
            val extraPainters = mutableListOf<GlidePainter>()

            setContentWithLocals(inspectionMode = true) {
                PreviewGlidePainterScene(
                    tick = recomposeTick,
                    model = currentModel,
                    loadingPainter = loadingPainter,
                    failurePainter = failurePainter,
                    onObserved = { loading, failureOnly, empty ->
                        observedLoadingPainters.add(loading)
                        extraPainters.clear()
                        extraPainters.add(failureOnly)
                        extraPainters.add(empty)
                    },
                )
            }

            awaitIdle()
            assertTrue(fakeRequestManager.recordedRequests.isEmpty())
            val firstPainter = observedLoadingPainters.single()
            assertEquals(GlidePainterStatus.CLEARED, firstPainter.status)
            assertEquals(RequestState.Loading, firstPainter.requestState)
            assertNull(firstPainter.currentImage)
            assertEquals(Size(PREVIEW_PAINTER_DIM, PREVIEW_PAINTER_DIM), firstPainter.intrinsicSize)
            assertSame(loadingPainter, firstPainter.activeDelegatePainter)
            assertEquals(0, loadingPainter.rememberedCount)
            assertSame(failurePainter, extraPainters[0].activeDelegatePainter)
            assertEquals(Size.Unspecified, extraPainters[1].intrinsicSize)
            assertNull(extraPainters[1].activeDelegatePainter)
            onNodeWithTag(PREVIEW_PAINTER_IMG_TAG).assertIsDisplayed()

            recomposeTick++
            currentModel = "$MODEL_PREVIEW_PAINTER-updated"
            awaitIdle()
            onNodeWithTag(PREVIEW_PAINTER_TICK_TAG).assertTextEquals("tick=1")
            assertSame(firstPainter, observedLoadingPainters.last())
            assertTrue(fakeRequestManager.recordedRequests.isEmpty())
        }

    @androidx.compose.runtime.Composable
    private fun PreviewGlidePainterScene(
        tick: Int,
        model: String,
        loadingPainter: Painter,
        failurePainter: Painter,
        onObserved: (GlidePainter, GlidePainter, GlidePainter) -> Unit,
    ) {
        Column {
            BasicText(text = "tick=$tick", modifier = Modifier.testTag(PREVIEW_PAINTER_TICK_TAG))
            val painterWithLoading =
                rememberGlidePainter(
                    model = model,
                    loading = loadingPainter,
                    failure = failurePainter,
                    requestManager = null,
                    requestBuilderTransform = { error("transform forbidden in preview") },
                    onState = { error("onState must not run in LocalInspectionMode") },
                    onSuccess = { error("onSuccess must not run in LocalInspectionMode") },
                    onError = { error("onError must not run in LocalInspectionMode") },
                )
            val imgMod = Modifier.size(PREVIEW_BOX_DP.dp).testTag(PREVIEW_PAINTER_IMG_TAG)
            Image(painter = painterWithLoading, contentDescription = null, modifier = imgMod)
            val failureOnly =
                rememberGlidePainter(
                    model = MODEL_PREVIEW_PAINTER,
                    loading = null,
                    failure = failurePainter,
                    requestManager = null,
                )
            val empty =
                rememberGlidePainter(
                    model = MODEL_PREVIEW_PAINTER,
                    loading = null,
                    failure = null,
                    requestManager = null,
                )
            onObserved(painterWithLoading, failureOnly, empty)
        }
    }

    @Test
    fun rememberGlidePainter_transitionsCleanlyFromInspectionModeToLiveLoad() =
        runGlideComposeTest {
            val gate = fakeRequestManager.gate(MODEL_PREVIEW_PAINTER_LIVE, CoreDataSource.REMOTE)
            val loaded = TestPlatformImageFactory.createSolid(IMAGE_DIM, IMAGE_DIM, COLOR_GREEN)
            val loadingPainter =
                PreviewObserverPainter(Size(PREVIEW_PAINTER_DIM, PREVIEW_PAINTER_DIM))
            var inspectionMode by mutableStateOf(true)
            lateinit var activePainter: GlidePainter

            setContentWithLocals(inspectionMode = false) {
                CompositionLocalProvider(LocalInspectionMode provides inspectionMode) {
                    activePainter =
                        rememberGlidePainter(
                            model = MODEL_PREVIEW_PAINTER_LIVE,
                            loading = loadingPainter,
                            requestBuilderTransform = { builder ->
                                if (inspectionMode) {
                                    error("transform forbidden in preview")
                                }
                                builder
                            },
                        )
                    Image(
                        painter = activePainter,
                        contentDescription = PREVIEW_TO_LIVE_DESC,
                        modifier =
                            Modifier.size(PREVIEW_BOX_DP.dp).testTag(PREVIEW_PAINTER_LIVE_TAG),
                    )
                }
            }

            advanceUntilRequestIdle()
            assertTrue(fakeRequestManager.recordedRequests.isEmpty())
            assertEquals(GlidePainterStatus.CLEARED, activePainter.status)
            assertEquals(0, loadingPainter.rememberedCount)
            assertEquals(0, loadingPainter.forgottenCount)
            assertFalse(loadingPainter.isDisposed)

            inspectionMode = false
            advanceUntilRequestIdle()
            gate.awaitStarted()
            assertEquals(1, fakeRequestManager.requestsFor(MODEL_PREVIEW_PAINTER_LIVE).size)
            assertEquals(1, loadingPainter.rememberedCount)
            assertFalse(loadingPainter.isDisposed)

            gate.complete(loaded, CoreDataSource.REMOTE)
            advanceUntilRequestIdle()
            val success = assertIs<RequestState.Success>(activePainter.requestState)
            assertEquals(CoreDataSource.REMOTE, success.dataSource)
            assertTrue(loadingPainter.isDisposed)
            assertEquals(1, loadingPainter.forgottenCount)
            onNodeWithTag(PREVIEW_PAINTER_LIVE_TAG).assertIsDisplayed()
        }

    private class PreviewObserverPainter(override val intrinsicSize: Size) :
        Painter(), RememberObserver {
        var rememberedCount: Int = 0
        var forgottenCount: Int = 0
        var isDisposed: Boolean = false

        override fun DrawScope.onDraw() = Unit

        override fun onRemembered() {
            assertFalse(isDisposed)
            rememberedCount++
        }

        override fun onForgotten() {
            isDisposed = true
            forgottenCount++
        }

        override fun onAbandoned() {
            isDisposed = true
        }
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
        private const val PREVIEW_BOX_DP = 48
        private const val PREVIEW_PAINTER_DIM = 24f
        private const val IMAGE_DIM = 32
        private const val COLOR_GREEN = 0xFF00FF00.toInt()
        private const val MODEL_PREVIEW_SUB = "preview://subcomposition-never-loaded"
        private const val MODEL_PREVIEW_TO_LIVE = "preview://subcomposition-to-live"
        private const val MODEL_PREVIEW_PAINTER = "preview://painter-never-loaded"
        private const val MODEL_PREVIEW_PAINTER_LIVE = "preview://painter-to-live"
        private const val PREVIEW_SUB_TICK_TAG = "preview_sub_tick"
        private const val PREVIEW_SUB_BOX_TAG = "preview_sub_box"
        private const val PREVIEW_SUB_IMAGE_TAG = "preview_sub_image"
        private const val PREVIEW_SUB_LOADING_TAG = "preview_sub_loading"
        private const val PREVIEW_SUB_SUCCESS_TAG = "preview_sub_success"
        private const val PREVIEW_SUB_FAILURE_TAG = "preview_sub_failure"
        private const val PREVIEW_PAINTER_TICK_TAG = "preview_painter_tick"
        private const val PREVIEW_PAINTER_IMG_TAG = "preview_painter_img"
        private const val PREVIEW_PAINTER_LIVE_TAG = "preview_painter_live"
        private const val PREVIEW_TO_LIVE_DESC = "preview_to_live_image"
    }
}
