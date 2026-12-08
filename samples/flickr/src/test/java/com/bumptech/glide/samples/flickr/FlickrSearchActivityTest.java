package com.bumptech.glide.samples.flickr;

import static com.google.common.truth.Truth.assertThat;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.os.Bundle;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.Glide;
import com.bumptech.glide.Priority;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.model.ModelLoaderFactory;
import com.bumptech.glide.load.model.MultiModelLoaderFactory;
import com.bumptech.glide.samples.flickr.api.Api;
import com.bumptech.glide.samples.flickr.api.Photo;
import com.bumptech.glide.samples.flickr.api.Query;
import com.bumptech.glide.samples.flickr.api.SearchQuery;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;

/** Unit tests for {@link FlickrSearchActivity} HandlerThread cleanup and fetcher cancellation. */
@RunWith(RobolectricTestRunner.class)
public final class FlickrSearchActivityTest {

  private Context appContext;

  @Before
  public void setUp() {
    appContext = ApplicationProvider.getApplicationContext();
    Glide.tearDown();
  }

  @After
  public void tearDown() {
    Glide.with(appContext).onStop();
    Glide.with(appContext).onDestroy();
    shadowOf(Looper.getMainLooper()).idle();
    Glide.tearDown();
  }

  @Test
  public void onDestroy_beforeSearchCompletes_quitsAndClearsBackgroundThread()
      throws InterruptedException {
    ActivityController<FlickrSearchActivity> controller =
        Robolectric.buildActivity(FlickrSearchActivity.class).create();
    FlickrSearchActivity activity = controller.get();

    HandlerThread thread = activity.getBackgroundThreadForTest();
    assertThat(thread).isNotNull();
    assertThat(thread.isAlive()).isTrue();
    assertThat(activity.getBackgroundThumbnailFetcherForTest()).isNull();

    controller.destroy();

    assertThat(activity.getBackgroundThreadForTest()).isNull();
    thread.join(TimeUnit.SECONDS.toMillis(2));
    assertThat(thread.isAlive()).isFalse();
  }

  @Test
  public void onDestroy_afterSearchCompletes_cancelsFetcherAndQuitsThread()
      throws InterruptedException {
    ActivityController<FlickrSearchActivity> controller =
        Robolectric.buildActivity(FlickrSearchActivity.class).create();
    FlickrSearchActivity activity = controller.get();

    HandlerThread thread = activity.getBackgroundThreadForTest();
    assertThat(thread).isNotNull();

    activity
        .getQueryListenerForTest()
        .onSearchCompleted(
            new SearchQuery("airplane").requireSafeOverQuality(), Collections.emptyList());

    FlickrSearchActivity.BackgroundThumbnailFetcher fetcher =
        activity.getBackgroundThumbnailFetcherForTest();
    assertThat(fetcher).isNotNull();

    controller.destroy();

    assertThat(fetcher.isCancelled()).isTrue();
    assertThat(activity.getBackgroundThumbnailFetcherForTest()).isNull();
    assertThat(activity.getBackgroundThreadForTest()).isNull();
    thread.join(TimeUnit.SECONDS.toMillis(2));
    assertThat(thread.isAlive()).isFalse();
  }

  @Test
  public void backgroundThumbnailFetcher_isCancelledFieldIsVolatile() throws NoSuchFieldException {
    Field field =
        FlickrSearchActivity.BackgroundThumbnailFetcher.class.getDeclaredField("isCancelled");
    assertThat(Modifier.isVolatile(field.getModifiers())).isTrue();
  }

  @Test
  public void backgroundThumbnailFetcher_cancelFromAnotherThread_stopsBeforeSubsequentPhotos()
      throws JSONException, InterruptedException {
    CountDownLatch firstLoadStarted = new CountDownLatch(1);
    CountDownLatch releaseFirstLoad = new CountDownLatch(1);
    AtomicInteger loadCount = new AtomicInteger(0);

    Glide.get(appContext)
        .getRegistry()
        .replace(
            GlideUrl.class,
            InputStream.class,
            new ModelLoaderFactory<GlideUrl, InputStream>() {
              @NonNull
              @Override
              public ModelLoader<GlideUrl, InputStream> build(
                  @NonNull MultiModelLoaderFactory multiFactory) {
                return new ModelLoader<GlideUrl, InputStream>() {
                  @Override
                  public LoadData<InputStream> buildLoadData(
                      @NonNull GlideUrl model, int width, int height, @NonNull Options options) {
                    return new LoadData<>(
                        model,
                        new BlockingFailureFetcher(loadCount, firstLoadStarted, releaseFirstLoad));
                  }

                  @Override
                  public boolean handles(@NonNull GlideUrl model) {
                    return true;
                  }
                };
              }

              @Override
              public void teardown() {}
            });

    List<Photo> photos = Arrays.asList(newPhoto("1"), newPhoto("2"));
    FlickrSearchActivity.BackgroundThumbnailFetcher fetcher =
        new FlickrSearchActivity.BackgroundThumbnailFetcher(appContext, photos);

    Thread worker = new Thread(fetcher, "test-thumbnail-fetcher");
    worker.start();

    try {
      assertThat(firstLoadStarted.await(5, TimeUnit.SECONDS)).isTrue();
      fetcher.cancel();
      worker.join(TimeUnit.SECONDS.toMillis(5));
      assertThat(worker.isAlive()).isFalse();
      assertThat(fetcher.isCancelled()).isTrue();
      assertThat(loadCount.get()).isEqualTo(1);
    } finally {
      releaseFirstLoad.countDown();
      worker.join(TimeUnit.SECONDS.toMillis(1));
    }
  }

  @Test
  public void executeQuery_null_clearsResultsSearchingOverlayAndBackgroundFetcher()
      throws JSONException {
    ActivityController<FlickrSearchActivity> controller =
        Robolectric.buildActivity(FlickrSearchActivity.class).create();
    FlickrSearchActivity activity = controller.get();
    RecordingPhotoViewerFragment viewer = new RecordingPhotoViewerFragment();
    activity.getSupportFragmentManager().beginTransaction().add(viewer, "viewer").commitNow();
    try {
      List<Photo> initialPhotos = Arrays.asList(newPhoto("1"), newPhoto("2"));
      activity
          .getQueryListenerForTest()
          .onSearchCompleted(new SearchQuery("airplane").requireSafeOverQuality(), initialPhotos);
      assertThat(activity.getCurrentPhotosForTest()).isEqualTo(initialPhotos);
      assertThat(viewer.lastPhotos).isEqualTo(initialPhotos);
      assertThat(activity.getBackgroundThumbnailFetcherForTest()).isNotNull();
      assertThat(activity.findViewById(R.id.searching).getVisibility()).isEqualTo(View.INVISIBLE);

      activity.executeQuery(null);

      assertThat(activity.getCurrentQueryForTest()).isNull();
      assertThat(activity.getCurrentPhotosForTest()).isEmpty();
      assertThat(viewer.lastPhotos).isEmpty();
      assertThat(viewer.updateCount).isEqualTo(3);
      assertThat(activity.getBackgroundThumbnailFetcherForTest()).isNull();
      assertThat(activity.findViewById(R.id.searching).getVisibility()).isEqualTo(View.INVISIBLE);

      // Late results for an older query after clearing must still be ignored.
      activity.getQueryListenerForTest().onSearchCompleted(new SearchQuery("stale"), initialPhotos);
      assertThat(activity.getCurrentPhotosForTest()).isEmpty();
      assertThat(viewer.updateCount).isEqualTo(3);
    } finally {
      controller.destroy();
    }
  }

  @Test
  public void executeSearch_emptyString_clearsResultsAndIgnoresNullFailureCallback()
      throws JSONException {
    ActivityController<FlickrSearchActivity> controller =
        Robolectric.buildActivity(FlickrSearchActivity.class).create();
    FlickrSearchActivity activity = controller.get();
    try {
      List<Photo> initialPhotos = Collections.singletonList(newPhoto("99"));
      activity
          .getQueryListenerForTest()
          .onSearchCompleted(new SearchQuery("airplane").requireSafeOverQuality(), initialPhotos);
      assertThat(activity.getCurrentPhotosForTest()).hasSize(1);

      activity.executeSearch("");

      assertThat(activity.getCurrentQueryForTest()).isNull();
      assertThat(activity.getCurrentPhotosForTest()).isEmpty();
      assertThat(activity.findViewById(R.id.searching).getVisibility()).isEqualTo(View.INVISIBLE);

      // Calling onSearchFailed with a null query must not throw NPE.
      activity.getQueryListenerForTest().onSearchFailed(null, new RuntimeException("ignored"));
      assertThat(activity.findViewById(R.id.searching).getVisibility()).isEqualTo(View.INVISIBLE);
    } finally {
      controller.destroy();
    }
  }

  @Test
  public void saveAndRestoreInstanceState_preservesSafeSearchQuery() {
    ActivityController<FlickrSearchActivity> firstController =
        Robolectric.buildActivity(FlickrSearchActivity.class).create();
    Bundle savedState = new Bundle();
    try {
      firstController.saveInstanceState(savedState);
    } finally {
      firstController.destroy();
    }

    ActivityController<FlickrSearchActivity> restoredController =
        Robolectric.buildActivity(FlickrSearchActivity.class).create(savedState);
    try {
      Query restoredQuery = restoredController.get().getCurrentQueryForTest();
      assertThat(restoredQuery).isInstanceOf(SearchQuery.class);
      SearchQuery restoredSearch = (SearchQuery) restoredQuery;
      assertThat(restoredSearch.getDescription()).isEqualTo("airplane");
      assertThat(restoredSearch.isSafeOverQualityRequired()).isTrue();
      assertThat(restoredSearch.getUrl()).contains("&is_commons=1");
    } finally {
      restoredController.destroy();
    }
  }

  @Test
  public void onCreate_configuresApiKeyFromBuildConfigWithoutOverridingExplicitOverride() {
    Api.setApiKey("explicit-test-key");
    ActivityController<FlickrSearchActivity> controller =
        Robolectric.buildActivity(FlickrSearchActivity.class).create();
    try {
      assertThat(Api.getApiKey()).isEqualTo("explicit-test-key");
    } finally {
      controller.destroy();
      Api.resetApiKeyForTest();
    }
  }

  private static Photo newPhoto(String id) throws JSONException {
    return new Photo(
        new JSONObject()
            .put("id", id)
            .put("owner", "u1")
            .put("title", "Photo " + id)
            .put("server", "10")
            .put("farm", "66")
            .put("secret", "sec"));
  }

  private static final class BlockingFailureFetcher implements DataFetcher<InputStream> {
    private final AtomicInteger loadCount;
    private final CountDownLatch loadStarted;
    private final CountDownLatch releaseLoad;

    BlockingFailureFetcher(
        AtomicInteger loadCount, CountDownLatch loadStarted, CountDownLatch releaseLoad) {
      this.loadCount = loadCount;
      this.loadStarted = loadStarted;
      this.releaseLoad = releaseLoad;
    }

    @Override
    public void loadData(
        @NonNull Priority priority, @NonNull DataCallback<? super InputStream> callback) {
      loadCount.incrementAndGet();
      loadStarted.countDown();
      try {
        releaseLoad.await(5, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      callback.onDataReady(new ByteArrayInputStream(new byte[0]));
    }

    @Override
    public void cleanup() {}

    @Override
    public void cancel() {}

    @NonNull
    @Override
    public Class<InputStream> getDataClass() {
      return InputStream.class;
    }

    @NonNull
    @Override
    public DataSource getDataSource() {
      return DataSource.REMOTE;
    }
  }

  /** Recording {@link PhotoViewer} fragment used to verify photo list updates. */
  public static final class RecordingPhotoViewerFragment extends Fragment implements PhotoViewer {
    private List<Photo> lastPhotos = Collections.emptyList();
    private int updateCount;

    @Override
    public void onPhotosUpdated(List<Photo> photos) {
      lastPhotos = photos;
      updateCount++;
    }
  }
}
