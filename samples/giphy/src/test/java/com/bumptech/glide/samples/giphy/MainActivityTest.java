package com.bumptech.glide.samples.giphy;

import static com.google.common.truth.Truth.assertThat;

import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.Glide;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;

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
