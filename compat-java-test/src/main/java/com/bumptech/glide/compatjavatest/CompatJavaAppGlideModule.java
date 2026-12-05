package com.bumptech.glide.compatjavatest;

import android.content.Context;
import android.graphics.Bitmap;
import androidx.annotation.NonNull;
import com.bumptech.glide.Glide;
import com.bumptech.glide.GlideBuilder;
import com.bumptech.glide.Registry;
import com.bumptech.glide.annotation.GlideModule;
import com.bumptech.glide.load.DecodeFormat;
import com.bumptech.glide.load.Option;
import com.bumptech.glide.load.engine.bitmap_recycle.LruBitmapPool;
import com.bumptech.glide.module.AppGlideModule;
import com.bumptech.glide.request.RequestOptions;

/**
 * Pure Java 8 {@link AppGlideModule} exercising {@code applyOptions} and {@code
 * registerComponents}.
 */
@GlideModule
public final class CompatJavaAppGlideModule extends AppGlideModule {
  /** Custom bitmap pool capacity configured in {@link #applyOptions(Context, GlideBuilder)}. */
  public static final long CUSTOM_BITMAP_POOL_BYTES = 2L * 1024L * 1024L;

  /** Default option set in {@link #applyOptions(Context, GlideBuilder)} to verify invocation. */
  public static final Option<Boolean> MODULE_APPLIED_OPTION =
      Option.memory("com.bumptech.glide.compatjavatest.ModuleApplied", Boolean.FALSE);

  @Override
  public void applyOptions(@NonNull Context context, @NonNull GlideBuilder builder) {
    builder.setBitmapPool(new LruBitmapPool(CUSTOM_BITMAP_POOL_BYTES));
    builder.setDefaultRequestOptions(
        new RequestOptions()
            .format(DecodeFormat.PREFER_ARGB_8888)
            .set(MODULE_APPLIED_OPTION, Boolean.TRUE));
  }

  @Override
  public void registerComponents(
      @NonNull Context context, @NonNull Glide glide, @NonNull Registry registry) {
    registry.prepend(
        CompatImageModel.class, CompatPayload.class, new CompatModelLoader.Factory());
    registry.prepend(
        CompatPayload.class, Bitmap.class, new CompatBitmapDecoder(glide.getBitmapPool()));
  }

  @Override
  public boolean isManifestParsingEnabled() {
    return false;
  }
}
