package com.bumptech.glide.samples.giphy;

import static com.google.common.truth.Truth.assertThat;

import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.widget.ImageView;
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

/** Unit tests for {@link FullscreenActivity} intent and null-safety regressions (#197). */
@RunWith(RobolectricTestRunner.class)
public final class FullscreenActivityTest {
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
  public void onCreate_withMissingOrNullOrMalformedExtras_finishesGracefully() {
    Intent noExtras = new Intent(context, FullscreenActivity.class);
    assertFinishesGracefully(noExtras);

    Intent nullResult = FullscreenActivity.getIntent(context, null);
    assertFinishesGracefully(nullResult);

    Intent malformedJson =
        new Intent(context, FullscreenActivity.class).putExtra("result_json", "{not-json");
    assertFinishesGracefully(malformedJson);

    Intent literalNullJson =
        new Intent(context, FullscreenActivity.class).putExtra("result_json", "null");
    assertFinishesGracefully(literalNullJson);
  }

  @Test
  public void onCreate_withMissingImagesOrAllEmptyUrls_finishesGracefully() {
    Api.GifResult missingImages = new Api.GifResult();
    missingImages.id = "missing-images";
    assertFinishesGracefully(FullscreenActivity.getIntent(context, missingImages));

    Api.GifResult emptyUrls = new Api.GifResult();
    emptyUrls.id = "empty-urls";
    emptyUrls.images = new Api.GifUrlSet();
    emptyUrls.images.original = gifImage("");
    assertFinishesGracefully(FullscreenActivity.getIntent(context, emptyUrls));
  }

  @Test
  public void onCreate_withMissingOriginal_fallsBackToAvailableRenditionAndCopiesOnClick() {
    Api.GifResult missingOriginal = new Api.GifResult();
    missingOriginal.id = "missing-original";
    missingOriginal.images = new Api.GifUrlSet();
    missingOriginal.images.fixed_height = gifImage("https://media.giphy.test/fh.gif");

    ActivityController<FullscreenActivity> controller =
        Robolectric.buildActivity(
            FullscreenActivity.class, FullscreenActivity.getIntent(context, missingOriginal));
    FullscreenActivity activity = controller.create().start().resume().get();

    assertThat(activity.isFinishing()).isFalse();
    ImageView gifView = activity.findViewById(R.id.fullscreen_gif);
    assertThat(gifView).isNotNull();
    gifView.performClick();

    ClipboardManager clipboard =
        (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
    assertThat(clipboard.getPrimaryClip()).isNotNull();
    assertThat(clipboard.getPrimaryClip().getItemAt(0).getText().toString())
        .isEqualTo("https://media.giphy.test/fh.gif");
  }

  @Test
  public void onClick_whenClipboardServiceIsNull_doesNotCrash() {
    Api.GifResult valid = new Api.GifResult();
    valid.id = "valid";
    valid.images = new Api.GifUrlSet();
    valid.images.original = gifImage("https://media.giphy.test/orig.gif");

    ActivityController<NullClipboardFullscreenActivity> controller =
        Robolectric.buildActivity(
            NullClipboardFullscreenActivity.class, FullscreenActivity.getIntent(context, valid));
    NullClipboardFullscreenActivity activity = controller.create().start().resume().get();

    assertThat(activity.isFinishing()).isFalse();
    ImageView gifView = activity.findViewById(R.id.fullscreen_gif);
    assertThat(gifView).isNotNull();
    gifView.performClick();
  }

  private static void assertFinishesGracefully(Intent intent) {
    ActivityController<FullscreenActivity> controller =
        Robolectric.buildActivity(FullscreenActivity.class, intent);
    FullscreenActivity activity = controller.create().get();
    assertThat(activity.isFinishing()).isTrue();
  }

  private static Api.GifImage gifImage(String url) {
    Api.GifImage image = new Api.GifImage();
    image.url = url;
    image.width = 200;
    image.height = 200;
    return image;
  }

  /** Test activity simulating a missing {@link ClipboardManager} system service. */
  public static final class NullClipboardFullscreenActivity extends FullscreenActivity {
    @Override
    public Object getSystemService(String name) {
      if (CLIPBOARD_SERVICE.equals(name)) {
        return null;
      }
      return super.getSystemService(name);
    }
  }
}
