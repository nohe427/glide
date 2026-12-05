package com.bumptech.glide.compatjavatest;

import android.content.Context;
import android.graphics.Bitmap;
import androidx.annotation.NonNull;
import com.bumptech.glide.Glide;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.RequestOptions;
import com.bumptech.glide.request.target.CustomTarget;

/** Pure Java 8 consumer entry points exercising Glide and generated GlideApp APIs. */
public final class CompatJavaGlideConsumer {

  private CompatJavaGlideConsumer() {
    // Utility class.
  }

  /** Returns the generated {@link GlideRequests} manager via {@link GlideApp#with(Context)}. */
  @NonNull
  public static GlideRequests requests(@NonNull Context context) {
    return GlideApp.with(context);
  }

  /** Builds a {@link GlideOptions} instance using the generated static extension method. */
  @NonNull
  public static GlideOptions tagOptions(@NonNull String tag) {
    return GlideOptions.compatTagOf(tag);
  }

  /** Loads a {@link CompatImageModel} via {@link Glide#with(Context)} and {@link RequestOptions}. */
  @NonNull
  public static <T extends CustomTarget<Bitmap>> T loadWithGlide(
      @NonNull Context context,
      @NonNull CompatImageModel model,
      @NonNull RequestOptions options,
      @NonNull RequestListener<Bitmap> listener,
      @NonNull T target) {
    return Glide.with(context)
        .asBitmap()
        .load(model)
        .apply(options)
        .listener(listener)
        .into(target);
  }

  /**
   * Loads a {@link CompatImageModel} via {@link GlideApp#with(Context)}, generated {@link
   * GlideRequests#asCompatBitmap()}, and generated {@link GlideRequest#compatTag(String)}.
   */
  @NonNull
  public static <T extends CustomTarget<Bitmap>> T loadWithGlideApp(
      @NonNull Context context,
      @NonNull CompatImageModel model,
      @NonNull String tag,
      @NonNull RequestListener<Bitmap> listener,
      @NonNull T target) {
    GlideRequests glideRequests = GlideApp.with(context);
    GlideRequest<Bitmap> request =
        glideRequests.asCompatBitmap().compatTag(tag).listener(listener).load(model);
    return request.into(target);
  }

  /**
   * Loads a {@link CompatImageModel} using {@link GlideApp#with(Context)} and {@link
   * GlideOptions#compatTagOf(String)}.
   */
  @NonNull
  public static <T extends CustomTarget<Bitmap>> T loadWithGlideOptions(
      @NonNull Context context,
      @NonNull CompatImageModel model,
      @NonNull String tag,
      @NonNull RequestListener<Bitmap> listener,
      @NonNull T target) {
    return GlideApp.with(context)
        .asCompatBitmap()
        .apply(tagOptions(tag))
        .listener(listener)
        .load(model)
        .into(target);
  }
}
