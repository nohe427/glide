package com.bumptech.glide.samples.equivalence.flickr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.Glide
import com.bumptech.glide.compose.GlideImage
import com.bumptech.glide.compose.GlidePainter
import com.bumptech.glide.compose.GlideSubcomposition
import com.bumptech.glide.compose.LocalGlideRequestManager
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.compose.glideRequestOptions
import com.bumptech.glide.compose.placeholder
import com.bumptech.glide.core.GlideResult
import com.bumptech.glide.core.ImageRequest
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.load.resource.bitmap.CoreDownsampleStrategy
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.request.transition.Transition
import com.bumptech.glide.samples.equivalence.EquivalenceGlide
import com.bumptech.glide.samples.equivalence.EquivalencePixels.asAndroidBitmap
import com.bumptech.glide.samples.equivalence.EquivalencePixels.assertBitmapParity
import com.bumptech.glide.samples.equivalence.EquivalencePixels.assertColorNear
import com.bumptech.glide.samples.equivalence.EquivalencePixels.toPixelBuffer
import com.bumptech.glide.samples.kmpflickr.FlickrSampleClient
import com.bumptech.glide.samples.kmpflickr.api.FlickrApi as KmpFlickrApi
import com.bumptech.glide.samples.kmpflickr.api.FlickrFixtures
import com.bumptech.glide.samples.kmpflickr.api.FlickrPhoto
import com.bumptech.glide.samples.kmpflickr.api.FlickrRequestTracker
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Side-by-side Robolectric equivalence tests comparing progressive thumbnail resolution, preloading
 * + memory cache eviction, and error/placeholder/fallback handling between `:samples:flickr` and
 *   `:samples:kmp-flickr:shared`.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [PROGRESSIVE_TEST_SDK])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FlickrProgressiveAndErrorEquivalenceTest {
    private lateinit var context: Context
    private val clientsToDispose = mutableListOf<Pair<FlickrSampleClient, String>>()

    @BeforeTest
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        KmpFlickrApi.clearUrlCache()
    }

    @AfterTest
    fun tearDown() {
        EquivalenceGlide.tearDownLegacyGlide(context)
        clientsToDispose.forEach { (client, cacheDir) ->
            client.shutdown()
            cleanupKmpFlickrCache(context, cacheDir)
        }
        clientsToDispose.clear()
        KmpFlickrApi.clearUrlCache()
    }

    @Test
    fun progressiveThumbnailResolvesBeforeFullResUnderGatingInBothPipelines() {
        val kmpPhoto = FlickrFixtures.PRIMARY_PHOTO
        assertLegacyGatedProgressive(kmpPhoto)
        assertKmpGatedProgressive(kmpPhoto)
    }

    @Test
    fun preloadingWarmsMemoryCacheAndClearMemoryFallsBackToDiskCache() = runBlocking {
        val kmpPhoto = FlickrFixtures.PRIMARY_PHOTO
        val legacyPhoto = LegacyFlickrBridge.toLegacyPhoto(kmpPhoto)
        val legacyFactory = LegacyFlickrUrlLoaderFactory()
        val tracker = FlickrRequestTracker()
        val glide = initLegacyFlickrGlide(context, legacyFactory)
        val kmpClient = createManagedKmpClient(KmpFlickrOfflineConfig(tracker = tracker))

        val legacyMemPixels = preloadLegacyAndReadMemoryHit(legacyPhoto, legacyFactory)
        val kmpReq =
            ImageRequest.Builder(kmpPhoto, PlatformImage::class)
                .config {
                    override(THUMB_OVERRIDE_PX, THUMB_OVERRIDE_PX)
                    option(CoreDownsampleStrategy.OPTION, CoreDownsampleStrategy.CENTER_INSIDE)
                    diskCacheStrategy(CoreDiskCacheStrategy.DATA)
                }
                .build()
        kmpClient.requestManager.glideCore.preload(kmpReq)
        assertEquals(1, tracker.thumbnailRequests)
        assertTrue(kmpClient.cacheStats().memoryCacheCurrentSizeBytes > 0L)
        assertIs<GlideResult.Success<PlatformImage>>(
                kmpClient.requestManager.glideCore.execute(kmpReq)
            )
            .use { success ->
                assertEquals(CoreDataSource.MEMORY_CACHE, success.dataSource)
                assertBitmapParity(
                    expected = legacyMemPixels,
                    actual = success.value.asAndroidBitmap().toPixelBuffer(),
                    maxChannelDiff = 0,
                )
            }

        glide.clearMemory()
        EquivalenceGlide.drainMainLooper()
        kmpClient.clearMemory()
        assertEquals(0L, kmpClient.cacheStats().memoryCacheCurrentSizeBytes)

        assertDiskFallbackAfterClearMemory(legacyPhoto, legacyFactory, kmpClient, kmpReq, tracker)
    }

    private fun preloadLegacyAndReadMemoryHit(
        legacyPhoto: com.bumptech.glide.samples.flickr.api.Photo,
        legacyFactory: LegacyFlickrUrlLoaderFactory,
    ) = run {
        val builder =
            Glide.with(context)
                .asBitmap()
                .load(legacyPhoto)
                .diskCacheStrategy(DiskCacheStrategy.DATA)
                .downsample(DownsampleStrategy.CENTER_INSIDE)
                .dontTransform()
        val preloadDone = CountDownLatch(1)
        builder
            .clone()
            .addListener(
                object : RequestListener<Bitmap> {
                    override fun onLoadFailed(
                        e: GlideException?,
                        model: Any?,
                        target: Target<Bitmap>,
                        isFirstResource: Boolean,
                    ): Boolean {
                        preloadDone.countDown()
                        return false
                    }

                    override fun onResourceReady(
                        resource: Bitmap,
                        model: Any,
                        target: Target<Bitmap>,
                        dataSource: DataSource,
                        isFirstResource: Boolean,
                    ): Boolean {
                        preloadDone.countDown()
                        return false
                    }
                }
            )
            .preload(THUMB_OVERRIDE_PX, THUMB_OVERRIDE_PX)
        EquivalenceGlide.awaitCondition {
            preloadDone.count == 0L && legacyFactory.records.size == 1
        }
        EquivalenceGlide.drainMainLooper()
        val memHit =
            awaitLegacyBitmap(
                context = context,
                requestBuilder = builder,
                width = THUMB_OVERRIDE_PX,
                height = THUMB_OVERRIDE_PX,
                clearTarget = true,
            )
        assertEquals(DataSource.MEMORY_CACHE, memHit.dataSource)
        assertNotNull(memHit.pixels)
    }

    private suspend fun assertDiskFallbackAfterClearMemory(
        legacyPhoto: com.bumptech.glide.samples.flickr.api.Photo,
        legacyFactory: LegacyFlickrUrlLoaderFactory,
        kmpClient: FlickrSampleClient,
        kmpReq: ImageRequest<PlatformImage>,
        tracker: FlickrRequestTracker,
    ) {
        val legacyAfterClear =
            awaitLegacyBitmap(
                context = context,
                requestBuilder =
                    Glide.with(context)
                        .asBitmap()
                        .load(legacyPhoto)
                        .diskCacheStrategy(DiskCacheStrategy.DATA)
                        .downsample(DownsampleStrategy.CENTER_INSIDE)
                        .dontTransform(),
                width = THUMB_OVERRIDE_PX,
                height = THUMB_OVERRIDE_PX,
            )
        assertEquals(DataSource.DATA_DISK_CACHE, legacyAfterClear.dataSource)
        assertEquals(1, legacyFactory.records.size)
        assertIs<GlideResult.Success<PlatformImage>>(
                kmpClient.requestManager.glideCore.execute(kmpReq)
            )
            .use { assertEquals(CoreDataSource.DATA_DISK_CACHE, it.dataSource) }
        assertEquals(1, tracker.thumbnailRequests)
    }

    @Test
    fun errorPhotoAndNullModelTriggerFailuresPlaceholdersAndFallbacksConsistently() {
        initLegacyFlickrGlide(context, LegacyFlickrUrlLoaderFactory())
        assertLegacyPlaceholdersAndFallbacks()
        assertKmpComposePlaceholdersAndFallbacks()
    }

    private fun assertLegacyGatedProgressive(kmpPhoto: FlickrPhoto) {
        val legacyPhoto = LegacyFlickrBridge.toLegacyPhoto(kmpPhoto)
        val legacyFullGate = CountDownLatch(1)
        initLegacyFlickrGlide(
            context,
            LegacyFlickrUrlLoaderFactory(gateBySizeKey = mapOf("b" to legacyFullGate)),
        )
        val stages = Collections.synchronizedList(mutableListOf<Int>())
        val done = CountDownLatch(1)
        val target =
            object : CustomTarget<Bitmap>(FULL_OVERRIDE_PX, FULL_OVERRIDE_PX) {
                override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                    val marker = resource.getPixel(0, 0)
                    stages.add(marker)
                    if (marker == FlickrFixtures.FULL_RES_MARKER_ARGB) done.countDown()
                }

                override fun onLoadFailed(errorDrawable: Drawable?) = done.countDown()

                override fun onLoadCleared(placeholder: Drawable?) = Unit
            }
        try {
            val thumbBuilder =
                Glide.with(context)
                    .asBitmap()
                    .load(legacyPhoto)
                    .override(THUMB_OVERRIDE_PX, THUMB_OVERRIDE_PX)
                    .dontTransform()
            Glide.with(context)
                .asBitmap()
                .load(legacyPhoto)
                .dontTransform()
                .thumbnail(thumbBuilder)
                .into(target)

            EquivalenceGlide.awaitCondition {
                stages.contains(FlickrFixtures.THUMBNAIL_MARKER_ARGB)
            }
            assertFalse(stages.contains(FlickrFixtures.FULL_RES_MARKER_ARGB))
        } finally {
            legacyFullGate.countDown()
        }
        EquivalenceGlide.awaitCondition {
            done.count == 0L && stages.contains(FlickrFixtures.FULL_RES_MARKER_ARGB)
        }
        assertEquals(
            listOf(FlickrFixtures.THUMBNAIL_MARKER_ARGB, FlickrFixtures.FULL_RES_MARKER_ARGB),
            stages.toList(),
        )
    }

    private fun assertKmpGatedProgressive(kmpPhoto: FlickrPhoto) = runComposeUiTest {
        val kmpFullGate = CompletableDeferred<Unit>()
        val tracker = FlickrRequestTracker()
        val kmpClient =
            createManagedKmpClient(
                KmpFlickrOfflineConfig(
                    tracker = tracker,
                    onBeforeResponse = { req ->
                        if (FlickrFixtures.extractSizeKey(req.url.encodedPath) == "b") {
                            kmpFullGate.await()
                        }
                    },
                )
            )
        val observedState = AtomicReference<RequestState?>(null)
        val latestMarker = AtomicReference<Int?>(null)
        val options = glideRequestOptions {
            override(FULL_OVERRIDE_PX, FULL_OVERRIDE_PX)
            thumbnail(kmpPhoto) { override(THUMB_OVERRIDE_PX, THUMB_OVERRIDE_PX) }
        }
        try {
            setContent {
                GlideSubcomposition(
                    model = kmpPhoto,
                    modifier = Modifier.size(COMPOSE_BOX_DP.dp),
                    requestManager = kmpClient.requestManager,
                    options = options,
                    onState = { observedState.set(it) },
                ) {
                    observedState.set(state)
                    (painter as? GlidePainter)?.currentImage?.let {
                        latestMarker.set(it.asAndroidBitmap().getPixel(0, 0))
                    }
                    Image(
                        painter = painter,
                        contentDescription = "progressive",
                        modifier = Modifier.size(COMPOSE_BOX_DP.dp),
                    )
                }
            }
            waitUntil(timeoutMillis = COMPOSE_WAIT_TIMEOUT_MS) {
                observedState.get() == RequestState.Loading &&
                    latestMarker.get() == FlickrFixtures.THUMBNAIL_MARKER_ARGB
            }
            assertEquals(0, tracker.fullResRequests)
            assertTrue(tracker.thumbnailRequests > 0)
        } finally {
            kmpFullGate.complete(Unit)
        }
        waitUntil(timeoutMillis = COMPOSE_WAIT_TIMEOUT_MS) {
            observedState.get() is RequestState.Success &&
                latestMarker.get() == FlickrFixtures.FULL_RES_MARKER_ARGB
        }
        val success = assertIs<RequestState.Success>(observedState.get())
        assertEquals(CoreDataSource.REMOTE, success.dataSource)
    }

    private fun assertLegacyPlaceholdersAndFallbacks() {
        val legacyError = LegacyFlickrBridge.toLegacyPhoto(FlickrFixtures.ERROR_PHOTO)
        val legacyPrimary = LegacyFlickrBridge.toLegacyPhoto(FlickrFixtures.PRIMARY_PHOTO)
        val placeholderDrawable = ColorDrawable(AndroidColor.CYAN)
        val errorDrawable = ColorDrawable(AndroidColor.RED)
        val fallbackDrawable = ColorDrawable(AndroidColor.MAGENTA)

        val (started, failed) =
            captureLegacyPlaceholderAndFailure(legacyError, placeholderDrawable, errorDrawable)
        assertSame(placeholderDrawable, started)
        assertSame(errorDrawable, failed)
        assertSame(
            fallbackDrawable,
            captureLegacyPlaceholderAndFailure(
                    null,
                    placeholderDrawable,
                    errorDrawable,
                    fallbackDrawable,
                )
                .second,
        )

        val recovered =
            awaitLegacyBitmap(
                context = context,
                requestBuilder =
                    Glide.with(context)
                        .asBitmap()
                        .load(legacyError)
                        .dontTransform()
                        .error(
                            Glide.with(context)
                                .asBitmap()
                                .load(legacyPrimary)
                                .override(THUMB_OVERRIDE_PX, THUMB_OVERRIDE_PX)
                                .dontTransform()
                        ),
                width = THUMB_OVERRIDE_PX,
                height = THUMB_OVERRIDE_PX,
            )
        assertColorNear(
            FlickrFixtures.THUMBNAIL_MARKER_ARGB,
            assertNotNull(recovered.pixels).pixels[0],
            tolerance = 0,
        )
    }

    private fun captureLegacyPlaceholderAndFailure(
        model: Any?,
        placeholderDrawable: Drawable,
        errorDrawable: Drawable,
        fallbackDrawable: Drawable? = null,
    ): Pair<Drawable?, Drawable?> {
        val started = AtomicReference<Drawable?>()
        val failed = AtomicReference<Drawable?>()
        val done = CountDownLatch(1)
        val request =
            Glide.with(context)
                .asBitmap()
                .load(model)
                .placeholder(placeholderDrawable)
                .error(errorDrawable)
                .let { if (fallbackDrawable != null) it.fallback(fallbackDrawable) else it }
                .override(THUMB_OVERRIDE_PX, THUMB_OVERRIDE_PX)
        request.into(
            object : CustomTarget<Bitmap>(THUMB_OVERRIDE_PX, THUMB_OVERRIDE_PX) {
                override fun onLoadStarted(placeholder: Drawable?) {
                    started.set(placeholder)
                }

                override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                    done.countDown()
                }

                override fun onLoadFailed(error: Drawable?) {
                    failed.set(error)
                    done.countDown()
                }

                override fun onLoadCleared(placeholder: Drawable?) = Unit
            }
        )
        EquivalenceGlide.awaitCondition { done.count == 0L }
        return started.get() to failed.get()
    }

    private fun assertKmpComposePlaceholdersAndFallbacks() = runComposeUiTest {
        val tracker = FlickrRequestTracker()
        val kmpClient = createManagedKmpClient(KmpFlickrOfflineConfig(tracker = tracker))
        val errState = AtomicReference<RequestState?>(null)
        val nullState = AtomicReference<RequestState?>(null)
        val recoveredState = AtomicReference<RequestState?>(null)
        val recoveredMarker = AtomicReference<Int?>(null)
        setContent {
            CompositionLocalProvider(LocalGlideRequestManager provides kmpClient.requestManager) {
                ComposeFailureAndFallbackProbes(
                    errState,
                    nullState,
                    recoveredState,
                    recoveredMarker,
                )
            }
        }
        waitUntil(timeoutMillis = COMPOSE_WAIT_TIMEOUT_MS) {
            errState.get() is RequestState.Failure &&
                nullState.get() is RequestState.Failure &&
                recoveredState.get() is RequestState.Success
        }
        onNodeWithTag("kmp_failure").assertIsDisplayed()
        onNodeWithTag("kmp_null_fallback").assertIsDisplayed()
        assertEquals(FlickrFixtures.THUMBNAIL_MARKER_ARGB, recoveredMarker.get())
        assertTrue(tracker.failedRequests > 0)
    }

    @androidx.compose.runtime.Composable
    private fun ComposeFailureAndFallbackProbes(
        errState: AtomicReference<RequestState?>,
        nullState: AtomicReference<RequestState?>,
        recoveredState: AtomicReference<RequestState?>,
        recoveredMarker: AtomicReference<Int?>,
    ) {
        val opts = glideRequestOptions {
            override(THUMB_OVERRIDE_PX, THUMB_OVERRIDE_PX)
            error(FlickrFixtures.PRIMARY_PHOTO) { override(THUMB_OVERRIDE_PX, THUMB_OVERRIDE_PX) }
        }
        GlideImage(
            model = FlickrFixtures.ERROR_PHOTO,
            contentDescription = "error-photo",
            loading = placeholder(Color.Cyan),
            failure = placeholder { Box(Modifier.size(COMPOSE_BOX_DP.dp).testTag("kmp_failure")) },
            onState = { errState.set(it) },
            requestBuilderTransform = { it.override(THUMB_OVERRIDE_PX, THUMB_OVERRIDE_PX) },
            modifier = Modifier.size(COMPOSE_BOX_DP.dp),
        )
        GlideImage(
            model = null,
            contentDescription = "null-photo",
            loading = placeholder(Color.Cyan),
            failure =
                placeholder { Box(Modifier.size(COMPOSE_BOX_DP.dp).testTag("kmp_null_fallback")) },
            onState = { nullState.set(it) },
            requestBuilderTransform = { it.override(THUMB_OVERRIDE_PX, THUMB_OVERRIDE_PX) },
            modifier = Modifier.size(COMPOSE_BOX_DP.dp),
        )
        GlideSubcomposition(
            model = FlickrFixtures.ERROR_PHOTO,
            modifier = Modifier.size(COMPOSE_BOX_DP.dp),
            options = opts,
            onState = { recoveredState.set(it) },
        ) {
            (painter as? GlidePainter)?.currentImage?.let {
                recoveredMarker.set(it.asAndroidBitmap().getPixel(0, 0))
            }
            Image(
                painter,
                contentDescription = "recovered",
                modifier = Modifier.size(COMPOSE_BOX_DP.dp),
            )
        }
    }

    private fun createManagedKmpClient(config: KmpFlickrOfflineConfig): FlickrSampleClient {
        val cacheDir = "kmp_flickr_prog_${System.nanoTime()}"
        return createOfflineKmpFlickrClient(context, cacheDir, config).also {
            clientsToDispose.add(it to cacheDir)
        }
    }

    private companion object {
        private const val THUMB_OVERRIDE_PX = 75
        private const val FULL_OVERRIDE_PX = 1024
        private const val COMPOSE_BOX_DP = 75
        private const val COMPOSE_WAIT_TIMEOUT_MS = 10_000L
    }
}

private const val PROGRESSIVE_TEST_SDK = 34
