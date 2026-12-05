package com.bumptech.glide.compatjavatest;

import android.graphics.Bitmap;
import androidx.annotation.NonNull;
import com.bumptech.glide.RequestBuilder;
import com.bumptech.glide.annotation.GlideExtension;
import com.bumptech.glide.annotation.GlideOption;
import com.bumptech.glide.annotation.GlideType;
import com.bumptech.glide.load.Option;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.request.BaseRequestOptions;
import com.bumptech.glide.request.RequestOptions;

/** Glide extension defining custom {@link GlideOption} and {@link GlideType} helpers. */
@GlideExtension
public final class CompatJavaGlideExtension {
  /** Custom string option recorded by {@link CompatBitmapDecoder} during decode. */
  public static final Option<String> COMPAT_TAG =
      Option.memory("com.bumptech.glide.compatjavatest.CompatTag", "default");

  /** Marker option applied by {@link #asCompatBitmap(RequestBuilder)}. */
  public static final Option<Boolean> COMPAT_BITMAP_MARKER =
      Option.memory("com.bumptech.glide.compatjavatest.AsCompatBitmap", Boolean.FALSE);

  private CompatJavaGlideExtension() {
    // Utility class.
  }

  /**
   * Attaches a {@link #COMPAT_TAG} value and disables disk caching for deterministic unit tests.
   */
  @NonNull
  @GlideOption
  public static BaseRequestOptions<?> compatTag(
      @NonNull BaseRequestOptions<?> options, @NonNull String tag) {
    return options.set(COMPAT_TAG, tag).diskCacheStrategy(DiskCacheStrategy.NONE);
  }

  /** Configures a {@link RequestBuilder} for deterministic custom {@link Bitmap} decoding. */
  @NonNull
  @GlideType(Bitmap.class)
  public static RequestBuilder<Bitmap> asCompatBitmap(
      @NonNull RequestBuilder<Bitmap> requestBuilder) {
    return requestBuilder.apply(
        new RequestOptions()
            .set(COMPAT_BITMAP_MARKER, Boolean.TRUE)
            .diskCacheStrategy(DiskCacheStrategy.NONE));
  }
}
