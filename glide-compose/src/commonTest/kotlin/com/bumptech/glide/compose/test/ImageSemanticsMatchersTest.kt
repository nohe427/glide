@file:OptIn(ExperimentalTestApi::class)
@file:Suppress("TooManyFunctions")

package com.bumptech.glide.compose.test

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.GlideImage
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.GlideSize
import com.bumptech.glide.compose.LocalGlideRequestManager
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.compose.glideSemantics
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.CoreResourceDecoder
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.CoreResource
import com.bumptech.glide.core.load.engine.executor.GlideDispatchers
import com.bumptech.glide.core.load.model.CoreModelLoader
import com.bumptech.glide.core.load.model.CoreModelLoaderFactory
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.registry.MutableTypeHierarchy
import com.bumptech.glide.core.signature.CoreObjectKey
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers

abstract class ImageSemanticsMatchersTest {
    @Test
    fun defaultDescriptionAndFinder_locateImageAndSupportUnmergedTree() = runComposeUiTest {
        assertEquals("test", Constants.DEFAULT_DESCRIPTION)

        val imageState = mutableStateOf<PlatformImage?>(FakePlatformImage(IMG_W, IMG_H))
        val requestState =
            mutableStateOf<RequestState>(
                RequestState.Success(
                    painter = ColorPainter(Color.Blue),
                    dataSource = CoreDataSource.LOCAL,
                )
            )

        setContent {
            Box(
                modifier =
                    Modifier.testTag(MERGED_PARENT_TAG)
                        .clickable {}
                        .semantics { contentDescription = "outer-clickable" }
            ) {
                Box(
                    modifier =
                        Modifier.glideSemantics(
                            contentDescription = Constants.DEFAULT_DESCRIPTION,
                            displayedImageState = imageState,
                            requestState = requestState,
                        )
                )
            }
        }

        // Merged clickable parent absorbs child ContentDescription unless useUnmergedTree = true.
        onNodeWithDefaultContentDescription(useUnmergedTree = true)
            .assertExists()
            .assertHasImageRole()
            .assertDisplaysImageSize(IMG_W, IMG_H)
    }

    @Test
    fun expectDisplayedImageSize_matchesExactDimensionsAndUpdatesWithState() = runComposeUiTest {
        val imageState = mutableStateOf<PlatformImage?>(null)
        val requestState = mutableStateOf<RequestState>(RequestState.Loading)

        setContent {
            Box(
                modifier =
                    Modifier.glideSemantics(
                        contentDescription = Constants.DEFAULT_DESCRIPTION,
                        displayedImageState = imageState,
                        requestState = requestState,
                    )
            )
        }

        val target = onNodeWithDefaultContentDescription()
        target.assertNoImage()
        assertFalse(expectDisplayedImageSize(IMG_W, IMG_H).matches(target.fetchSemanticsNode()))

        imageState.value = FakePlatformImage(IMG_W, IMG_H)
        waitForIdle()

        target
            .assert(expectDisplayedImageSize(IMG_W, IMG_H))
            .assert(expectDisplayedImageSize(GlideSize(IMG_W, IMG_H)))
            .assertDisplaysImageSize(IMG_W, IMG_H)
            .assertDisplaysImageSize(GlideSize(IMG_W, IMG_H))

        imageState.value = FakePlatformImage(ALT_W, ALT_H)
        waitForIdle()

        target.assertDisplaysImageSize(GlideSize(ALT_W, ALT_H))
    }

    @Test
    fun expectDisplayedImageSize_failsOnMissingKeyOrNullImage() = runComposeUiTest {
        val nullImageState = mutableStateOf<PlatformImage?>(null)
        val loadingState = mutableStateOf<RequestState>(RequestState.Loading)

        setContent {
            Box(modifier = Modifier.testTag(MISSING_KEY_TAG))
            Box(
                modifier =
                    Modifier.testTag(NULL_IMAGE_TAG)
                        .glideSemantics(
                            contentDescription = "null-image",
                            displayedImageState = nullImageState,
                            requestState = loadingState,
                        )
            )
        }

        val missingKeyNode = onNodeWithTag(MISSING_KEY_TAG)
        assertFalse(
            expectDisplayedImageSize(IMG_W, IMG_H).matches(missingKeyNode.fetchSemanticsNode())
        )
        assertFailsWith<AssertionError> {
            missingKeyNode.assert(expectDisplayedImageSize(IMG_W, IMG_H))
        }
        val missingErr =
            assertFailsWith<AssertionError> { missingKeyNode.assertDisplaysImageSize(IMG_W, IMG_H) }
        assertTrue(missingErr.message.orEmpty().contains("DisplayedImage"))

        val nullNode = onNodeWithTag(NULL_IMAGE_TAG)
        assertFalse(expectDisplayedImageSize(IMG_W, IMG_H).matches(nullNode.fetchSemanticsNode()))
        assertFailsWith<AssertionError> { nullNode.assert(expectDisplayedImageSize(IMG_W, IMG_H)) }
        val nullErr =
            assertFailsWith<AssertionError> { nullNode.assertDisplaysImageSize(IMG_W, IMG_H) }
        assertTrue(nullErr.message.orEmpty().contains("null"))
    }

    @Test
    fun expectDisplayedImageSize_failsOnDimensionMismatch() = runComposeUiTest {
        val sizedImageState = mutableStateOf<PlatformImage?>(FakePlatformImage(IMG_W, IMG_H))
        val loadingState = mutableStateOf<RequestState>(RequestState.Loading)

        setContent {
            Box(
                modifier =
                    Modifier.testTag(MISMATCH_TAG)
                        .glideSemantics(
                            contentDescription = "sized-image",
                            displayedImageState = sizedImageState,
                            requestState = loadingState,
                        )
            )
        }

        val mismatchNode = onNodeWithTag(MISMATCH_TAG)
        assertFalse(
            expectDisplayedImageSize(ALT_W, IMG_H).matches(mismatchNode.fetchSemanticsNode())
        )
        assertFalse(
            expectDisplayedImageSize(IMG_W, ALT_H).matches(mismatchNode.fetchSemanticsNode())
        )
        assertFailsWith<AssertionError> {
            mismatchNode.assert(expectDisplayedImageSize(GlideSize(ALT_W, ALT_H)))
        }
        val mismatchErr =
            assertFailsWith<AssertionError> {
                mismatchNode.assertDisplaysImageSize(GlideSize(ALT_W, ALT_H))
            }
        assertTrue(mismatchErr.message.orEmpty().contains("${ALT_W}x$ALT_H"))
        assertTrue(mismatchErr.message.orEmpty().contains("${IMG_W}x$IMG_H"))
    }

    @Test
    fun expectNoImage_passesWhenKeyAbsentOrNullAndFailsWhenImagePresent() = runComposeUiTest {
        val nullImageState = mutableStateOf<PlatformImage?>(null)
        val presentImageState = mutableStateOf<PlatformImage?>(FakePlatformImage(IMG_W, IMG_H))
        val requestState = mutableStateOf<RequestState>(RequestState.Loading)

        setContent {
            Box(modifier = Modifier.testTag(MISSING_KEY_TAG))
            Box(
                modifier =
                    Modifier.testTag(NULL_IMAGE_TAG)
                        .glideSemantics(
                            contentDescription = "null-image",
                            displayedImageState = nullImageState,
                            requestState = requestState,
                        )
            )
            Box(
                modifier =
                    Modifier.testTag(PRESENT_IMAGE_TAG)
                        .glideSemantics(
                            contentDescription = "present-image",
                            displayedImageState = presentImageState,
                            requestState = requestState,
                        )
            )
        }

        onNodeWithTag(MISSING_KEY_TAG).assert(expectNoImage()).assertNoImage()
        onNodeWithTag(NULL_IMAGE_TAG).assert(expectNoImage()).assertNoImage()

        val presentNode = onNodeWithTag(PRESENT_IMAGE_TAG)
        assertFalse(expectNoImage().matches(presentNode.fetchSemanticsNode()))
        assertFailsWith<AssertionError> { presentNode.assert(expectNoImage()) }
        assertFailsWith<AssertionError> { presentNode.assertNoImage() }
    }

    @Test
    fun expectRequestState_matchesLoadingAndSuccessStates() = runComposeUiTest {
        val painter = ColorPainter(Color.Green)
        val otherPainter = ColorPainter(Color.Yellow)
        val imageState = mutableStateOf<PlatformImage?>(null)
        val requestState = mutableStateOf<RequestState>(RequestState.Loading)

        setContent {
            Box(modifier = Modifier.testTag(MISSING_KEY_TAG))
            Box(
                modifier =
                    Modifier.glideSemantics(
                        contentDescription = Constants.DEFAULT_DESCRIPTION,
                        displayedImageState = imageState,
                        requestState = requestState,
                    )
            )
        }

        val missingNode = onNodeWithTag(MISSING_KEY_TAG).fetchSemanticsNode()
        assertFalse(expectLoadingRequestState().matches(missingNode))
        assertFalse(expectSuccessRequestState().matches(missingNode))
        assertFalse(expectFailureRequestState().matches(missingNode))
        assertFailsWith<AssertionError> {
            onNodeWithTag(MISSING_KEY_TAG).assertRequestState(RequestState.Loading)
        }

        val target = onNodeWithDefaultContentDescription()
        target
            .assert(expectLoadingRequestState())
            .assert(expectRequestState(RequestState.Loading))
            .assertRequestState(RequestState.Loading)
            .assertLoadingRequestState()
        assertFalse(expectSuccessRequestState().matches(target.fetchSemanticsNode()))
        assertFalse(expectFailureRequestState().matches(target.fetchSemanticsNode()))

        requestState.value =
            RequestState.Success(painter = painter, dataSource = CoreDataSource.REMOTE)
        waitForIdle()

        target
            .assert(expectSuccessRequestState())
            .assert(expectRequestState(RequestState.Success(painter, CoreDataSource.REMOTE)))
            .assertRequestState(RequestState.Success(painter, CoreDataSource.REMOTE))
            .assertSuccessRequestState()
        assertFalse(
            expectRequestState(RequestState.Success(painter, CoreDataSource.LOCAL))
                .matches(target.fetchSemanticsNode())
        )
        assertFalse(
            expectRequestState(RequestState.Success(otherPainter, CoreDataSource.REMOTE))
                .matches(target.fetchSemanticsNode())
        )
    }

    @Test
    fun expectRequestState_matchesFailureAndCustomPredicate() = runComposeUiTest {
        val failureCause = IllegalStateException("boom")
        val otherCause = IllegalStateException("other")
        val imageState = mutableStateOf<PlatformImage?>(null)
        val requestState = mutableStateOf<RequestState>(RequestState.Failure(failureCause))

        setContent {
            Box(
                modifier =
                    Modifier.glideSemantics(
                        contentDescription = Constants.DEFAULT_DESCRIPTION,
                        displayedImageState = imageState,
                        requestState = requestState,
                    )
            )
        }

        val target = onNodeWithDefaultContentDescription()
        target
            .assert(expectFailureRequestState())
            .assert(expectRequestState(RequestState.Failure(failureCause)))
            .assertRequestState(RequestState.Failure(failureCause))
            .assertFailureRequestState()
            .assert(
                expectRequestState(
                    predicate = { it is RequestState.Failure && it.throwable?.message == "boom" },
                    description = "failure with boom",
                )
            )
            .assertRequestState(
                predicate = { it is RequestState.Failure && it.throwable?.message == "boom" },
                description = "failure with boom",
            )

        assertFalse(
            expectRequestState(RequestState.Failure(otherCause))
                .matches(target.fetchSemanticsNode())
        )
        val predicateErr =
            assertFailsWith<AssertionError> {
                target.assert(
                    expectRequestState(
                        predicate = { it is RequestState.Success },
                        description = "custom success predicate",
                    )
                )
            }
        assertTrue(predicateErr.message.orEmpty().contains("custom success predicate"))
    }

    @Test
    fun expectDataSource_verifiesSuccessAndDataSourceMatch() = runComposeUiTest {
        val imageState = mutableStateOf<PlatformImage?>(null)
        val requestState = mutableStateOf<RequestState>(RequestState.Loading)

        setContent {
            Box(modifier = Modifier.testTag(MISSING_KEY_TAG))
            Box(
                modifier =
                    Modifier.glideSemantics(
                        contentDescription = Constants.DEFAULT_DESCRIPTION,
                        displayedImageState = imageState,
                        requestState = requestState,
                    )
            )
        }

        val target = onNodeWithDefaultContentDescription()
        assertFalse(
            expectDataSource(CoreDataSource.MEMORY_CACHE).matches(target.fetchSemanticsNode())
        )
        assertFailsWith<AssertionError> { target.assertDataSource(CoreDataSource.MEMORY_CACHE) }
        assertFailsWith<AssertionError> {
            onNodeWithTag(MISSING_KEY_TAG).assertDataSource(CoreDataSource.MEMORY_CACHE)
        }

        requestState.value = RequestState.Failure(IllegalStateException("err"))
        waitForIdle()
        assertFalse(expectDataSource(CoreDataSource.REMOTE).matches(target.fetchSemanticsNode()))

        requestState.value =
            RequestState.Success(
                painter = ColorPainter(Color.Cyan),
                dataSource = CoreDataSource.MEMORY_CACHE,
            )
        waitForIdle()

        target
            .assert(expectDataSource(CoreDataSource.MEMORY_CACHE))
            .assertDataSource(CoreDataSource.MEMORY_CACHE)

        for (otherSource in CoreDataSource.entries) {
            if (otherSource != CoreDataSource.MEMORY_CACHE) {
                assertFalse(
                    expectDataSource(otherSource).matches(target.fetchSemanticsNode()),
                    "Expected $otherSource not to match MEMORY_CACHE",
                )
            }
        }
        assertFailsWith<AssertionError> { target.assertDataSource(CoreDataSource.REMOTE) }
    }

    @Test
    fun expectSamePainterInstance_checksReferentialIdentityNotEquality() = runComposeUiTest {
        val painterA = ColorPainter(Color.Red)
        val painterB = ColorPainter(Color.Red)
        assertEquals(painterA, painterB)
        assertNotSame(painterA, painterB)

        val imageState = mutableStateOf<PlatformImage?>(null)
        val requestState = mutableStateOf<RequestState>(RequestState.Loading)

        setContent {
            Box(modifier = Modifier.testTag(MISSING_KEY_TAG))
            Box(
                modifier =
                    Modifier.glideSemantics(
                        contentDescription = Constants.DEFAULT_DESCRIPTION,
                        displayedImageState = imageState,
                        requestState = requestState,
                    )
            )
        }

        val target = onNodeWithDefaultContentDescription()
        assertFalse(expectSamePainterInstance(painterA).matches(target.fetchSemanticsNode()))
        assertFailsWith<AssertionError> { target.assertDisplaysSamePainterInstance(painterA) }
        assertFailsWith<AssertionError> {
            onNodeWithTag(MISSING_KEY_TAG).assertDisplaysSamePainterInstance(painterA)
        }

        requestState.value = RequestState.Failure(null)
        waitForIdle()
        assertFalse(expectSamePainterInstance(painterA).matches(target.fetchSemanticsNode()))

        requestState.value =
            RequestState.Success(painter = painterA, dataSource = CoreDataSource.LOCAL)
        waitForIdle()

        target
            .assert(expectSamePainterInstance(painterA))
            .assertDisplaysSamePainterInstance(painterA)

        assertFalse(expectSamePainterInstance(painterB).matches(target.fetchSemanticsNode()))
        assertFailsWith<AssertionError> { target.assert(expectSamePainterInstance(painterB)) }
        assertFailsWith<AssertionError> { target.assertDisplaysSamePainterInstance(painterB) }
    }

    @Test
    fun assertHasImageRole_passesForImageRoleAndFailsOtherwise() = runComposeUiTest {
        val imageState = mutableStateOf<PlatformImage?>(null)
        val requestState = mutableStateOf<RequestState>(RequestState.Loading)

        setContent {
            Box(modifier = Modifier.testTag(MISSING_KEY_TAG))
            Box(modifier = Modifier.testTag(BUTTON_ROLE_TAG).semantics { role = Role.Button })
            Box(
                modifier =
                    Modifier.glideSemantics(
                        contentDescription = Constants.DEFAULT_DESCRIPTION,
                        displayedImageState = imageState,
                        requestState = requestState,
                    )
            )
        }

        onNodeWithDefaultContentDescription().assertHasImageRole()
        assertFailsWith<AssertionError> { onNodeWithTag(MISSING_KEY_TAG).assertHasImageRole() }
        assertFailsWith<AssertionError> { onNodeWithTag(BUTTON_ROLE_TAG).assertHasImageRole() }
    }

    @Test
    fun glideImageIntegration_matchesPreviewAndLoadedSemantics() = runComposeUiTest {
        val core = createImmediateGlideCore()
        try {
            val manager = GlideRequestManager(core)
            setContent {
                CompositionLocalProvider(LocalInspectionMode provides true) {
                    GlideImage(
                        model = FakeModel("preview", IMG_W, IMG_H),
                        contentDescription = "preview-image",
                        modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    )
                }
                CompositionLocalProvider(LocalGlideRequestManager provides manager) {
                    GlideImage(
                        model = FakeModel("live", IMG_W, IMG_H),
                        contentDescription = Constants.DEFAULT_DESCRIPTION,
                        modifier = Modifier.size(VIEW_SIZE_DP.dp),
                    )
                }
            }

            waitForIdle()

            onNodeWithContentDescription("preview-image")
                .assertHasImageRole()
                .assertNoImage()
                .assertLoadingRequestState()

            onNodeWithDefaultContentDescription()
                .assertHasImageRole()
                .assertDisplaysImageSize(IMG_W, IMG_H)
                .assertSuccessRequestState()
                .assertDataSource(CoreDataSource.LOCAL)
        } finally {
            core.shutdown()
        }
    }

    private data class FakeModel(val id: String, val width: Int, val height: Int)

    private data class FakePlatformImage(
        override val width: Int,
        override val height: Int,
        override val byteSize: Int = width * height * BYTES_PER_PIXEL,
    ) : PlatformImage

    private fun createImmediateGlideCore(): GlideCore =
        GlideCore.builder()
            .dispatchers(
                GlideDispatchers(
                    diskDispatcher = Dispatchers.Unconfined,
                    sourceDispatcher = Dispatchers.Unconfined,
                    sourceUnlimitedDispatcher = Dispatchers.Unconfined,
                    animationDispatcher = Dispatchers.Unconfined,
                )
            )
            .mainFrameScheduler { action -> action() }
            .components {
                (typeHierarchy as? MutableTypeHierarchy)?.registerSubtype(
                    FakePlatformImage::class,
                    PlatformImage::class,
                )
                append(
                    FakeModel::class,
                    FakeModel::class,
                    object : CoreModelLoaderFactory<FakeModel, FakeModel> {
                        override fun build(
                            multiFactory: CoreMultiModelLoaderFactory
                        ): CoreModelLoader<FakeModel, FakeModel> =
                            object : CoreModelLoader<FakeModel, FakeModel> {
                                override fun handles(model: FakeModel): Boolean = true

                                override fun buildLoadData(
                                    model: FakeModel,
                                    width: Int,
                                    height: Int,
                                    options: CoreOptions,
                                ): CoreModelLoader.LoadData<FakeModel> =
                                    CoreModelLoader.LoadData(
                                        sourceKey = CoreObjectKey(model.id),
                                        fetcher =
                                            object : CoreDataFetcher<FakeModel> {
                                                override val dataClass: KClass<FakeModel> =
                                                    FakeModel::class
                                                override val dataSource: CoreDataSource =
                                                    CoreDataSource.LOCAL

                                                override fun loadData(
                                                    priority: CorePriority,
                                                    callback:
                                                        CoreDataFetcher.DataCallback<in FakeModel>,
                                                ) {
                                                    callback.onDataReady(model)
                                                }

                                                override fun cleanup() = Unit

                                                override fun cancel() = Unit
                                            },
                                    )
                            }

                        override fun teardown() = Unit
                    },
                )
                append(
                    FakeModel::class,
                    FakePlatformImage::class,
                    object : CoreResourceDecoder<FakeModel, FakePlatformImage> {
                        override fun handles(source: FakeModel, options: CoreOptions): Boolean =
                            true

                        override fun decode(
                            source: FakeModel,
                            width: Int,
                            height: Int,
                            options: CoreOptions,
                        ): CoreResource<FakePlatformImage> {
                            val image = FakePlatformImage(source.width, source.height)
                            return object : CoreResource<FakePlatformImage> {
                                override val resourceClass: KClass<FakePlatformImage> =
                                    FakePlatformImage::class
                                override val size: Int = image.byteSize

                                override fun get(): FakePlatformImage = image

                                override fun recycle() = Unit
                            }
                        }
                    },
                )
            }
            .build()

    private companion object {
        private const val IMG_W = 64
        private const val IMG_H = 48
        private const val ALT_W = 128
        private const val ALT_H = 96
        private const val VIEW_SIZE_DP = 40
        private const val BYTES_PER_PIXEL = 4
        private const val MERGED_PARENT_TAG = "merged_parent"
        private const val MISSING_KEY_TAG = "missing_key"
        private const val NULL_IMAGE_TAG = "null_image"
        private const val MISMATCH_TAG = "mismatch_image"
        private const val PRESENT_IMAGE_TAG = "present_image"
        private const val BUTTON_ROLE_TAG = "button_role"
    }
}
