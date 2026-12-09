package com.bumptech.glide.samples.gallery

import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.rememberGlidePreloadingData
import com.bumptech.glide.signature.MediaStoreSignature

/** Displays media store data in a recycler view. */
@OptIn(ExperimentalGlideComposeApi::class, ExperimentalComposeUiApi::class)
class HorizontalGalleryFragment : Fragment() {

  private var galleryViewModel: GalleryViewModel? = null
  private var refreshOnResume = false

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    refreshOnResume = savedInstanceState?.getBoolean(STATE_REFRESH_ON_RESUME, false) ?: false
  }

  override fun onCreateView(
    inflater: LayoutInflater,
    container: ViewGroup?,
    savedInstanceState: Bundle?,
  ): View {
    val useBenchmarkFixtures = isBenchmarkFixtureMode()
    val viewModel =
      ViewModelProvider(
        this,
        GalleryViewModel.Factory(requireActivity().application, useBenchmarkFixtures),
      )[GalleryViewModel::class.java]
    galleryViewModel = viewModel
    return ComposeView(requireContext()).apply {
      setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
      setContent {
        val mediaStoreData = viewModel.mediaStoreData.collectAsState()
        DeviceMedia(mediaStoreData.value)
      }
    }
  }

  override fun onPause() {
    super.onPause()
    if (!isBenchmarkFixtureMode() && !requireActivity().isChangingConfigurations) {
      refreshOnResume = true
    }
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putBoolean(STATE_REFRESH_ON_RESUME, refreshOnResume)
  }

  override fun onResume() {
    super.onResume()
    if (refreshOnResume) {
      refreshMediaStoreData()
    }
  }

  override fun onDestroyView() {
    galleryViewModel = null
    super.onDestroyView()
  }

  internal fun refreshMediaStoreData() {
    refreshOnResume = false
    if (!isBenchmarkFixtureMode()) {
      galleryViewModel?.refresh()
    }
  }

  private fun isBenchmarkFixtureMode(): Boolean =
    arguments?.getBoolean(ARG_BENCHMARK_FIXTURE_MODE, false) ?: false

  @Composable
  fun DeviceMedia(mediaStoreData: List<MediaStoreData>) {
    val requestBuilderTransform =
      { item: MediaStoreData, requestBuilder: RequestBuilder<Drawable> ->
        requestBuilder.load(item.uri).signature(item.signature())
      }

    val preloadingData =
      rememberGlidePreloadingData(
        mediaStoreData,
        THUMBNAIL_SIZE,
        requestBuilderTransform = requestBuilderTransform,
      )

    Box(modifier = Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
      LazyRow(
        modifier = Modifier.fillMaxSize().testTag(GALLERY_LAZY_ROW_TEST_TAG),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        items(
          count = preloadingData.size,
          key = { index -> mediaStoreData[index].rowId },
        ) { index ->
          val (mediaStoreItem, preloadRequestBuilder) = preloadingData[index]
          MediaStoreView(mediaStoreItem, preloadRequestBuilder, Modifier.fillParentMaxSize())
        }
      }
    }
  }

  companion object {
    const val GALLERY_LAZY_ROW_TEST_TAG = "gallery_lazy_row"
    internal const val ARG_BENCHMARK_FIXTURE_MODE = "benchmark_fixture_mode"
    private const val STATE_REFRESH_ON_RESUME = "refresh_on_resume"
    private const val THUMBNAIL_DIMENSION = 50
    private val THUMBNAIL_SIZE = Size(THUMBNAIL_DIMENSION.toFloat(), THUMBNAIL_DIMENSION.toFloat())

    fun newInstance(useBenchmarkFixtures: Boolean): HorizontalGalleryFragment =
      HorizontalGalleryFragment().apply {
        arguments =
          Bundle().apply { putBoolean(ARG_BENCHMARK_FIXTURE_MODE, useBenchmarkFixtures) }
      }
  }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun MediaStoreView(
  item: MediaStoreData,
  preloadRequestBuilder: RequestBuilder<Drawable>,
  modifier: Modifier,
) =
  GlideImage(model = item.uri, contentDescription = item.displayName, modifier = modifier) {
    it.thumbnail(preloadRequestBuilder).signature(item.signature())
  }

private fun MediaStoreData.signature() = MediaStoreSignature(mimeType, dateModified, orientation)
