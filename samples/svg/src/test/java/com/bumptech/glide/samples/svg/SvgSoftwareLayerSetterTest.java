package com.bumptech.glide.samples.svg;

import static com.google.common.truth.Truth.assertThat;

import android.content.Context;
import android.graphics.Picture;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.PictureDrawable;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.target.CustomTarget;
import com.bumptech.glide.request.target.ImageViewTarget;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.request.transition.Transition;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Unit tests for {@link SvgSoftwareLayerSetter}. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class SvgSoftwareLayerSetterTest {
  private Context context;
  private SvgSoftwareLayerSetter listener;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    listener = new SvgSoftwareLayerSetter();
  }

  @Test
  public void onResourceReadyAndFailed_withImageViewTarget_updatesLayerType() {
    ImageView imageView = new ImageView(context);
    Target<PictureDrawable> target =
        new ImageViewTarget<PictureDrawable>(imageView) {
          @Override
          protected void setResource(@Nullable PictureDrawable resource) {
            setDrawable(resource);
          }
        };
    PictureDrawable drawable = new PictureDrawable(new Picture());

    boolean handledReady =
        listener.onResourceReady(drawable, new Object(), target, DataSource.LOCAL, true);
    assertThat(handledReady).isFalse();
    assertThat(imageView.getLayerType()).isEqualTo(ImageView.LAYER_TYPE_SOFTWARE);

    boolean handledFailure =
        listener.onLoadFailed(new GlideException("failed"), new Object(), target, true);
    assertThat(handledFailure).isFalse();
    assertThat(imageView.getLayerType()).isEqualTo(ImageView.LAYER_TYPE_NONE);
  }

  @Test
  public void onResourceReadyAndFailed_withNonImageViewTarget_doesNotThrowClassCastException() {
    CustomTarget<PictureDrawable> customTarget =
        new CustomTarget<PictureDrawable>() {
          @Override
          public void onResourceReady(
              @NonNull PictureDrawable resource,
              @Nullable Transition<? super PictureDrawable> transition) {}

          @Override
          public void onLoadCleared(@Nullable Drawable placeholder) {}
        };
    PictureDrawable drawable = new PictureDrawable(new Picture());

    assertThat(
            listener.onResourceReady(
                drawable, new Object(), customTarget, DataSource.DATA_DISK_CACHE, true))
        .isFalse();
    assertThat(
            listener.onLoadFailed(new GlideException("failed"), new Object(), customTarget, true))
        .isFalse();
  }
}
