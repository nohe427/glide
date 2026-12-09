package com.bumptech.glide.samples.svg;

import static com.google.common.truth.Truth.assertThat;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.PictureDrawable;
import android.graphics.drawable.TransitionDrawable;
import android.net.Uri;
import android.os.Looper;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.Glide;
import com.bumptech.glide.GlideBuilder;
import com.bumptech.glide.Priority;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.model.ModelLoaderFactory;
import com.bumptech.glide.load.model.MultiModelLoaderFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

/** Unit tests for {@link MainActivity} network SVG loading and HTTPS/cleartext compliance. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class MainActivityTest {
  private static final long WAIT_TIMEOUT_MS = 5000L;
  private static final long POLL_SLEEP_MS = 10L;

  private Context context;
  private String previousSaxFactoryProperty;

  @Before
  public void setUp() {
    previousSaxFactoryProperty = NamespaceAwareSaxParserFactory.install();
    context = ApplicationProvider.getApplicationContext();
    Glide.tearDown();
  }

  @After
  public void tearDown() {
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    Glide.tearDown();
    NamespaceAwareSaxParserFactory.restore(previousSaxFactoryProperty);
  }

  @Test
  @Config(sdk = {23, 27, 34})
  public void netSvgUrl_usesHttpsInsteadOfCleartextHttp() {
    Uri netUri = Uri.parse(MainActivity.NET_SVG_URL);
    assertThat(netUri.getScheme()).isEqualTo("https");
    assertThat(netUri.getHost()).isEqualTo("www.clker.com");
    assertThat(context.getApplicationInfo().flags & ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC)
        .isEqualTo(0);
  }

  @Test
  public void onStart_requestsHttpsNetSvgUrlAndDecodesBothImageViews() throws IOException {
    byte[] toySvgBytes = readRawResourceBytes(R.raw.android_toy_h);
    RecordingGlideUrlLoaderFactory urlLoaderFactory =
        new RecordingGlideUrlLoaderFactory(toySvgBytes);

    Glide.init(context, new GlideBuilder());
    Glide.get(context)
        .getRegistry()
        .replace(GlideUrl.class, InputStream.class, urlLoaderFactory);

    ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class);
    MainActivity activity = controller.setup().get();
    ImageView resView = activity.findViewById(R.id.svg_image_view1);
    ImageView netView = activity.findViewById(R.id.svg_image_view2);

    long deadlineNanos = System.nanoTime() + WAIT_TIMEOUT_MS * 1_000_000L;
    while (System.nanoTime() < deadlineNanos) {
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      if (!urlLoaderFactory.requestedUrls.isEmpty()
          && extractPictureDrawable(resView.getDrawable()) != null
          && extractPictureDrawable(netView.getDrawable()) != null) {
        break;
      }
      try {
        Thread.sleep(POLL_SLEEP_MS);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new AssertionError("Interrupted waiting for MainActivity Glide loads", interrupted);
      }
    }
    Shadows.shadowOf(Looper.getMainLooper()).idle();

    assertThat(urlLoaderFactory.requestedUrls).containsExactly(MainActivity.NET_SVG_URL);
    for (String requestedUrl : urlLoaderFactory.requestedUrls) {
      assertThat(requestedUrl).startsWith("https://");
    }
    PictureDrawable resDrawable = extractPictureDrawable(resView.getDrawable());
    PictureDrawable netDrawable = extractPictureDrawable(netView.getDrawable());
    assertThat(resDrawable).isNotNull();
    assertThat(netDrawable).isNotNull();
    assertThat(resDrawable.getIntrinsicWidth()).isGreaterThan(0);
    assertThat(resDrawable.getIntrinsicHeight()).isGreaterThan(0);
    assertThat(netDrawable.getIntrinsicWidth()).isGreaterThan(0);
    assertThat(netDrawable.getIntrinsicHeight()).isGreaterThan(0);

    controller.pause().stop().destroy();
  }

  @Test
  public void clearCache_runsDiskClearOffMainThreadAndReloads() throws Exception {
    byte[] toySvgBytes = readRawResourceBytes(R.raw.android_toy_h);
    RecordingGlideUrlLoaderFactory urlLoaderFactory =
        new RecordingGlideUrlLoaderFactory(toySvgBytes);

    Glide.init(context, new GlideBuilder());
    Glide.get(context)
        .getRegistry()
        .replace(GlideUrl.class, InputStream.class, urlLoaderFactory);

    ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class);
    MainActivity activity = controller.setup().get();
    ImageView resView = activity.findViewById(R.id.svg_image_view1);
    ImageView netView = activity.findViewById(R.id.svg_image_view2);
    awaitBothImagesLoaded(urlLoaderFactory, resView, netView, 1);

    File cacheDir = Glide.getPhotoCacheDir(context);
    assertThat(cacheDir).isNotNull();
    File[] filesBefore = cacheDir.listFiles();
    assertThat(filesBefore).isNotNull();
    assertThat(filesBefore.length).isGreaterThan(0);

    AtomicReference<Thread> diskClearThread = new AtomicReference<>();
    CountDownLatch startClearGate = new CountDownLatch(1);
    CountDownLatch clearFinished = new CountDownLatch(1);
    activity.setDiskCacheClearExecutorForTest(
        task ->
            MainActivity.getDefaultDiskCacheClearExecutorForTest()
                .execute(
                    () -> {
                      try {
                        startClearGate.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                      } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                      }
                      diskClearThread.set(Thread.currentThread());
                      task.run();
                      clearFinished.countDown();
                    }));

    activity.clearCache(null);
    assertThat(extractPictureDrawable(resView.getDrawable())).isNull();
    assertThat(extractPictureDrawable(netView.getDrawable())).isNull();
    assertThat(urlLoaderFactory.requestedUrls).hasSize(1);
    assertThat(clearFinished.getCount()).isEqualTo(1);

    startClearGate.countDown();
    assertThat(clearFinished.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)).isTrue();
    Shadows.shadowOf(Looper.getMainLooper()).idle();

    assertThat(diskClearThread.get()).isNotNull();
    assertThat(diskClearThread.get()).isNotSameInstanceAs(Looper.getMainLooper().getThread());

    awaitBothImagesLoaded(urlLoaderFactory, resView, netView, 2);
    assertThat(extractPictureDrawable(resView.getDrawable())).isNotNull();
    assertThat(extractPictureDrawable(netView.getDrawable())).isNotNull();

    controller.pause().stop().destroy();
  }

  @Test
  public void clearCache_whenDestroyedBeforeBackgroundClearCompletes_doesNotCrash()
      throws Exception {
    byte[] toySvgBytes = readRawResourceBytes(R.raw.android_toy_h);
    RecordingGlideUrlLoaderFactory urlLoaderFactory =
        new RecordingGlideUrlLoaderFactory(toySvgBytes);

    Glide.init(context, new GlideBuilder());
    Glide.get(context)
        .getRegistry()
        .replace(GlideUrl.class, InputStream.class, urlLoaderFactory);

    ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class);
    MainActivity activity = controller.setup().get();
    ImageView resView = activity.findViewById(R.id.svg_image_view1);
    ImageView netView = activity.findViewById(R.id.svg_image_view2);
    awaitBothImagesLoaded(urlLoaderFactory, resView, netView, 1);

    List<Runnable> queuedTasks = Collections.synchronizedList(new ArrayList<>());
    activity.setDiskCacheClearExecutorForTest(queuedTasks::add);

    activity.clearCache(null);
    assertThat(queuedTasks).hasSize(1);

    controller.pause().stop().destroy();

    CountDownLatch backgroundDone = new CountDownLatch(1);
    MainActivity.getDefaultDiskCacheClearExecutorForTest()
        .execute(
            () -> {
              queuedTasks.get(0).run();
              backgroundDone.countDown();
            });
    assertThat(backgroundDone.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)).isTrue();
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertThat(urlLoaderFactory.requestedUrls).hasSize(1);
  }

  @Test
  public void clearCache_rapidRepeatedCalls_reloadsOnlyOnceForLatestClear() throws Exception {
    byte[] toySvgBytes = readRawResourceBytes(R.raw.android_toy_h);
    RecordingGlideUrlLoaderFactory urlLoaderFactory =
        new RecordingGlideUrlLoaderFactory(toySvgBytes);

    Glide.init(context, new GlideBuilder());
    Glide.get(context)
        .getRegistry()
        .replace(GlideUrl.class, InputStream.class, urlLoaderFactory);

    ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class);
    MainActivity activity = controller.setup().get();
    ImageView resView = activity.findViewById(R.id.svg_image_view1);
    ImageView netView = activity.findViewById(R.id.svg_image_view2);
    awaitBothImagesLoaded(urlLoaderFactory, resView, netView, 1);

    List<Runnable> queuedTasks = Collections.synchronizedList(new ArrayList<>());
    activity.setDiskCacheClearExecutorForTest(queuedTasks::add);

    activity.clearCache(null);
    activity.clearCache(null);
    assertThat(queuedTasks).hasSize(2);

    CountDownLatch backgroundDone = new CountDownLatch(1);
    MainActivity.getDefaultDiskCacheClearExecutorForTest()
        .execute(
            () -> {
              queuedTasks.get(0).run();
              queuedTasks.get(1).run();
              backgroundDone.countDown();
            });
    assertThat(backgroundDone.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)).isTrue();

    awaitBothImagesLoaded(urlLoaderFactory, resView, netView, 2);
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertThat(urlLoaderFactory.requestedUrls).hasSize(2);

    controller.pause().stop().destroy();
  }

  @Test
  public void clearCache_whenCacheDirDeletedOrUnpopulated_doesNotThrowNpe() throws Exception {
    byte[] toySvgBytes = readRawResourceBytes(R.raw.android_toy_h);
    RecordingGlideUrlLoaderFactory urlLoaderFactory =
        new RecordingGlideUrlLoaderFactory(toySvgBytes);

    Glide.init(context, new GlideBuilder());
    Glide.get(context)
        .getRegistry()
        .replace(GlideUrl.class, InputStream.class, urlLoaderFactory);

    ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class);
    MainActivity activity = controller.create().get();

    File cacheDir = Glide.getPhotoCacheDir(context);
    if (cacheDir != null && cacheDir.exists()) {
      File[] children = cacheDir.listFiles();
      if (children != null) {
        for (File child : children) {
          child.delete();
        }
      }
      cacheDir.delete();
    }

    CountDownLatch clearDone = new CountDownLatch(1);
    activity.setDiskCacheClearExecutorForTest(
        task ->
            MainActivity.getDefaultDiskCacheClearExecutorForTest()
                .execute(
                    () -> {
                      task.run();
                      clearDone.countDown();
                    }));

    activity.clearCache(null);
    assertThat(clearDone.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)).isTrue();
    Shadows.shadowOf(Looper.getMainLooper()).idle();

    controller.destroy();
  }

  private static void awaitBothImagesLoaded(
      RecordingGlideUrlLoaderFactory urlLoaderFactory,
      ImageView resView,
      ImageView netView,
      int expectedUrlCount) {
    long deadlineNanos = System.nanoTime() + WAIT_TIMEOUT_MS * 1_000_000L;
    while (System.nanoTime() < deadlineNanos) {
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      if (urlLoaderFactory.requestedUrls.size() >= expectedUrlCount
          && extractPictureDrawable(resView.getDrawable()) != null
          && extractPictureDrawable(netView.getDrawable()) != null) {
        break;
      }
      try {
        Thread.sleep(POLL_SLEEP_MS);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new AssertionError("Interrupted waiting for MainActivity Glide loads", interrupted);
      }
    }
    Shadows.shadowOf(Looper.getMainLooper()).idle();
  }

  private static PictureDrawable extractPictureDrawable(Drawable drawable) {
    if (drawable instanceof PictureDrawable) {
      return (PictureDrawable) drawable;
    }
    if (drawable instanceof TransitionDrawable) {
      TransitionDrawable transition = (TransitionDrawable) drawable;
      if (transition.getNumberOfLayers() > 0) {
        Drawable target = transition.getDrawable(transition.getNumberOfLayers() - 1);
        if (target instanceof PictureDrawable) {
          return (PictureDrawable) target;
        }
      }
    }
    return null;
  }

  private byte[] readRawResourceBytes(int resId) throws IOException {
    try (InputStream input = context.getResources().openRawResource(resId);
        ByteArrayOutputStream output = new ByteArrayOutputStream()) {
      byte[] buffer = new byte[4096];
      int read;
      while ((read = input.read(buffer)) != -1) {
        output.write(buffer, 0, read);
      }
      return output.toByteArray();
    }
  }

  private static final class RecordingGlideUrlLoaderFactory
      implements ModelLoaderFactory<GlideUrl, InputStream> {
    final List<String> requestedUrls = Collections.synchronizedList(new ArrayList<>());
    private final byte[] payload;

    RecordingGlideUrlLoaderFactory(byte[] payload) {
      this.payload = payload;
    }

    @NonNull
    @Override
    public ModelLoader<GlideUrl, InputStream> build(@NonNull MultiModelLoaderFactory multiFactory) {
      return new ModelLoader<GlideUrl, InputStream>() {
        @Override
        public LoadData<InputStream> buildLoadData(
            @NonNull GlideUrl model, int width, int height, @NonNull Options options) {
          return new LoadData<>(model, new InMemoryStreamFetcher(model.toStringUrl()));
        }

        @Override
        public boolean handles(@NonNull GlideUrl model) {
          return true;
        }
      };
    }

    @Override
    public void teardown() {}

    private final class InMemoryStreamFetcher implements DataFetcher<InputStream> {
      private final String url;
      private InputStream stream;

      InMemoryStreamFetcher(String url) {
        this.url = url;
      }

      @Override
      public void loadData(
          @NonNull Priority priority, @NonNull DataCallback<? super InputStream> callback) {
        requestedUrls.add(url);
        stream = new ByteArrayInputStream(payload);
        callback.onDataReady(stream);
      }

      @Override
      public void cleanup() {
        if (stream != null) {
          try {
            stream.close();
          } catch (IOException ignored) {
            // Best-effort cleanup in test fetcher.
          }
          stream = null;
        }
      }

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
  }
}
