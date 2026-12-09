package com.bumptech.glide.samples.giphy;

import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;

import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.Glide;
import com.bumptech.glide.GlideBuilder;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.request.target.ViewTarget;
import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okio.Buffer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

/** Unit tests for {@link MainActivity} null-safety and click-handling regressions (#197, #199). */
@RunWith(RobolectricTestRunner.class)
public final class MainActivityTest {
  private Context context;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    Glide.tearDown();
  }

  @After
  public void tearDown() {
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    Glide.tearDown();
  }

  @Test
  public void onSearchComplete_withNullResult_clearsAdapterWithoutNpe() {
    ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class);
    MainActivity activity = controller.setup().get();
    RecyclerView recyclerView = activity.findViewById(R.id.gif_list);
    RecyclerView.Adapter<?> adapter = recyclerView.getAdapter();
    assertThat(adapter).isNotNull();

    Api.SearchResult nonEmpty = new Api.SearchResult();
    nonEmpty.data = new Api.GifResult[] {createResult("id-1", "https://media.giphy.test/fh.gif", null, null)};
    activity.onSearchComplete(nonEmpty);
    assertThat(adapter.getItemCount()).isEqualTo(1);

    activity.onSearchComplete(null);
    assertThat(adapter.getItemCount()).isEqualTo(0);
  }

  @Test
  public void clickingItemWithMissingFixedHeight_copiesFallbackUrlAndLaunchesFullscreen() {
    ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class);
    MainActivity activity = controller.setup().get();
    RecyclerView recyclerView = activity.findViewById(R.id.gif_list);
    layoutRecyclerView(recyclerView);

    Api.GifResult missingFixedHeight =
        createResult("id-fallback", null, "https://media.giphy.test/fw.gif", null);
    Api.SearchResult searchResult = new Api.SearchResult();
    searchResult.data = new Api.GifResult[] {missingFixedHeight};
    activity.onSearchComplete(searchResult);
    layoutRecyclerView(recyclerView);

    RecyclerView.ViewHolder holder = recyclerView.findViewHolderForAdapterPosition(0);
    assertThat(holder).isNotNull();
    holder.itemView.performClick();

    ClipboardManager clipboard =
        (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
    assertThat(clipboard.getPrimaryClip()).isNotNull();
    assertThat(clipboard.getPrimaryClip().getItemAt(0).getText().toString())
        .isEqualTo("https://media.giphy.test/fw.gif");

    Intent started = Shadows.shadowOf(activity).getNextStartedActivity();
    assertThat(started).isNotNull();
    assertThat(started.getComponent().getClassName())
        .isEqualTo(FullscreenActivity.class.getName());
  }

  @Test
  public void clickingItemWithNullImagesOrNullSlot_doesNotCrashOrLaunchFullscreen() {
    ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class);
    MainActivity activity = controller.setup().get();
    RecyclerView recyclerView = activity.findViewById(R.id.gif_list);
    layoutRecyclerView(recyclerView);

    Api.GifResult noImages = new Api.GifResult();
    noImages.id = "no-images";
    Api.SearchResult searchResult = new Api.SearchResult();
    searchResult.data = new Api.GifResult[] {noImages, null};
    activity.onSearchComplete(searchResult);
    layoutRecyclerView(recyclerView);

    RecyclerView.ViewHolder holder0 = recyclerView.findViewHolderForAdapterPosition(0);
    RecyclerView.ViewHolder holder1 = recyclerView.findViewHolderForAdapterPosition(1);
    assertThat(holder0).isNotNull();
    assertThat(holder1).isNotNull();
    holder0.itemView.performClick();
    holder1.itemView.performClick();

    assertThat(Shadows.shadowOf(activity).getNextStartedActivity()).isNull();
  }

  @Test
  public void clickingValidItem_whenClipboardServiceIsNull_launchesFullscreenWithoutNpe() {
    ActivityController<NullClipboardMainActivity> controller =
        Robolectric.buildActivity(NullClipboardMainActivity.class);
    NullClipboardMainActivity activity = controller.setup().get();
    RecyclerView recyclerView = activity.findViewById(R.id.gif_list);
    layoutRecyclerView(recyclerView);

    Api.SearchResult searchResult = new Api.SearchResult();
    searchResult.data =
        new Api.GifResult[] {
          createResult("id-valid", "https://media.giphy.test/fh.gif", null, null)
        };
    activity.onSearchComplete(searchResult);
    layoutRecyclerView(recyclerView);

    RecyclerView.ViewHolder holder = recyclerView.findViewHolderForAdapterPosition(0);
    assertThat(holder).isNotNull();
    holder.itemView.performClick();

    Intent started = Shadows.shadowOf(activity).getNextStartedActivity();
    assertThat(started).isNotNull();
    assertThat(started.getComponent().getClassName())
        .isEqualTo(FullscreenActivity.class.getName());
  }

  @Test
  @Config(qualifiers = "w432dp-h400dp")
  public void recyclerViewPreloader_hitsMemoryCacheWhenPreloadedItemsBind()
      throws IOException, InterruptedException {
    byte[] gifBytes = createMinimalValidGifBytes();
    MockWebServer server = new MockWebServer();
    server.setDispatcher(
        new Dispatcher() {
          @NonNull
          @Override
          public MockResponse dispatch(@NonNull RecordedRequest request) {
            return new MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "image/gif")
                .setBody(new Buffer().write(gifBytes));
          }
        });
    server.start();

    Set<String> preloadedIds = Collections.synchronizedSet(new LinkedHashSet<>());
    Map<String, DataSource> boundSources = new ConcurrentHashMap<>();
    ActivityController<MainActivity> controller = null;
    try {
      Glide.init(
          context,
          new GlideBuilder()
              .addGlobalRequestListener(
                  new RequestListener<Object>() {
                    @Override
                    public boolean onLoadFailed(
                        @Nullable GlideException e,
                        @Nullable Object model,
                        @NonNull Target<Object> target,
                        boolean isFirstResource) {
                      return false;
                    }

                    @Override
                    public boolean onResourceReady(
                        @NonNull Object resource,
                        @NonNull Object model,
                        @NonNull Target<Object> target,
                        @NonNull DataSource dataSource,
                        boolean isFirstResource) {
                      if (model instanceof Api.GifResult) {
                        Api.GifResult gifResult = (Api.GifResult) model;
                        if (target instanceof ViewTarget) {
                          boundSources.put(gifResult.id, dataSource);
                        } else {
                          preloadedIds.add(gifResult.id);
                        }
                      }
                      return false;
                    }
                  }));

      controller = Robolectric.buildActivity(MainActivity.class).setup();
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      MainActivity activity = controller.get();
      RecyclerView recyclerView = activity.findViewById(R.id.gif_list);

      int itemCount = 16;
      Api.GifResult[] items = new Api.GifResult[itemCount];
      for (int i = 0; i < itemCount; i++) {
        String id = "item-" + i;
        items[i] =
            createSizedResult(
                id,
                server.url("/" + id + "/fh.gif").toString(),
                server.url("/" + id + "/fw.gif").toString(),
                server.url("/" + id + "/orig.gif").toString());
      }
      Api.SearchResult searchResult = new Api.SearchResult();
      searchResult.data = items;
      activity.onSearchComplete(searchResult);
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      View firstGifView =
          recyclerView.getChildCount() > 0
              ? recyclerView.getChildAt(0).findViewById(R.id.gif_view)
              : null;
      if (firstGifView != null) {
        firstGifView.getViewTreeObserver().dispatchOnPreDraw();
      }
      recyclerView.getViewTreeObserver().dispatchOnPreDraw();
      Shadows.shadowOf(Looper.getMainLooper()).idle();

      awaitCondition(
          () -> boundSources.size() >= 3,
          "Initial visible items did not finish loading: bound=" + boundSources);

      // Scroll through items 1..4 so RecyclerViewPreloader preloads ahead items 7..10 before they
      // become visible.
      for (int step = 0; step < 4; step++) {
        recyclerView.scrollBy(0, 125);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
      }
      awaitCondition(
          () -> preloadedIds.size() >= 4,
          "Preloader did not preload 4 ahead items: preloaded="
              + preloadedIds
              + ", bound="
              + boundSources);

      Set<String> targetPreloadedIds = new LinkedHashSet<>(preloadedIds);
      targetPreloadedIds.removeAll(boundSources.keySet());
      assertThat(targetPreloadedIds).hasSize(4);

      for (int step = 0; step < 8 && !boundSources.keySet().containsAll(targetPreloadedIds); step++) {
        recyclerView.scrollBy(0, 125);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
      }
      awaitCondition(
          () -> boundSources.keySet().containsAll(targetPreloadedIds),
          "Preloaded items were not all bound: bound=" + boundSources.keySet());

      int memoryCacheHits = 0;
      for (String id : targetPreloadedIds) {
        if (boundSources.get(id) == DataSource.MEMORY_CACHE) {
          memoryCacheHits++;
        }
      }
      double hitRatePct = (100.0 * memoryCacheHits) / targetPreloadedIds.size();
      System.out.println(
          "PRELOAD_MEMORY_CACHE_MEASUREMENT preloaded="
              + targetPreloadedIds
              + " hits="
              + memoryCacheHits
              + "/"
              + targetPreloadedIds.size()
              + " ("
              + hitRatePct
              + "%) boundSources="
              + boundSources);
      assertWithMessage(
              "Expected 100% MEMORY_CACHE hits for preloaded items %s, got %s/%s (boundSources=%s)",
              targetPreloadedIds, memoryCacheHits, targetPreloadedIds.size(), boundSources)
          .that(memoryCacheHits)
          .isEqualTo(targetPreloadedIds.size());
    } finally {
      if (controller != null) {
        controller.pause().stop().destroy();
      }
      server.shutdown();
    }
  }

  private static void awaitCondition(CheckCondition condition, String failureMessage)
      throws InterruptedException {
    long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < deadlineNanos) {
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      if (condition.isSatisfied()) {
        return;
      }
      Thread.sleep(10L);
    }
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertWithMessage(failureMessage).that(condition.isSatisfied()).isTrue();
  }

  private interface CheckCondition {
    boolean isSatisfied();
  }

  private static void layoutRecyclerView(RecyclerView recyclerView) {
    recyclerView.measure(
        android.view.View.MeasureSpec.makeMeasureSpec(400, android.view.View.MeasureSpec.EXACTLY),
        android.view.View.MeasureSpec.makeMeasureSpec(800, android.view.View.MeasureSpec.EXACTLY));
    recyclerView.layout(0, 0, 400, 800);
  }

  private static Api.GifResult createResult(
      String id, String fixedHeightUrl, String fixedWidthUrl, String originalUrl) {
    Api.GifResult result = new Api.GifResult();
    result.id = id;
    result.images = new Api.GifUrlSet();
    if (fixedHeightUrl != null) {
      result.images.fixed_height = new Api.GifImage();
      result.images.fixed_height.url = fixedHeightUrl;
    }
    if (fixedWidthUrl != null) {
      result.images.fixed_width = new Api.GifImage();
      result.images.fixed_width.url = fixedWidthUrl;
    }
    if (originalUrl != null) {
      result.images.original = new Api.GifImage();
      result.images.original.url = originalUrl;
    }
    return result;
  }

  private static Api.GifResult createSizedResult(
      String id, String fixedHeightUrl, String fixedWidthUrl, String originalUrl) {
    Api.GifResult result = createResult(id, fixedHeightUrl, fixedWidthUrl, originalUrl);
    result.images.fixed_height.width = 100;
    result.images.fixed_height.height = 200;
    result.images.fixed_width.width = 200;
    result.images.fixed_width.height = 100;
    result.images.original.width = 400;
    result.images.original.height = 300;
    return result;
  }

  private static byte[] createMinimalValidGifBytes() {
    Buffer out = new Buffer();
    out.writeUtf8("GIF89a");
    out.writeShortLe(2);
    out.writeShortLe(2);
    out.writeByte(0xA1);
    out.writeByte(0);
    out.writeByte(0);
    int[] palette = new int[] {0x000000, 0x38BDF8, 0xF43F5E, 0x000000};
    for (int rgb : palette) {
      out.writeByte((rgb >> 16) & 0xFF);
      out.writeByte((rgb >> 8) & 0xFF);
      out.writeByte(rgb & 0xFF);
    }
    out.writeByte(0x21);
    out.writeByte(0xF9);
    out.writeByte(0x04);
    out.writeByte(0x00);
    out.writeShortLe(10);
    out.writeByte(0);
    out.writeByte(0);
    out.writeByte(0x2C);
    out.writeShortLe(0);
    out.writeShortLe(0);
    out.writeShortLe(2);
    out.writeShortLe(2);
    out.writeByte(0);
    out.writeByte(2);
    int[] codes = new int[] {4, 1, 1, 4, 1, 1, 5};
    int bitAcc = 0;
    int bitCount = 0;
    Buffer encoded = new Buffer();
    for (int code : codes) {
      bitAcc |= code << bitCount;
      bitCount += 3;
      while (bitCount >= 8) {
        encoded.writeByte(bitAcc & 0xFF);
        bitAcc >>>= 8;
        bitCount -= 8;
      }
    }
    if (bitCount > 0) {
      encoded.writeByte(bitAcc & 0xFF);
    }
    byte[] payload = encoded.readByteArray();
    out.writeByte(payload.length);
    out.write(payload);
    out.writeByte(0);
    out.writeByte(0x3B);
    return out.readByteArray();
  }

  /** Test activity simulating a missing {@link ClipboardManager} system service. */
  public static final class NullClipboardMainActivity extends MainActivity {
    @Override
    public Object getSystemService(String name) {
      if (CLIPBOARD_SERVICE.equals(name)) {
        return null;
      }
      return super.getSystemService(name);
    }
  }
}
