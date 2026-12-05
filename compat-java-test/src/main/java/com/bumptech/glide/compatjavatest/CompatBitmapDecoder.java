package com.bumptech.glide.compatjavatest;

import android.graphics.Bitmap;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceDecoder;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.resource.bitmap.BitmapResource;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Custom {@link ResourceDecoder} decoding {@link CompatPayload} into a {@link Bitmap}. */
public final class CompatBitmapDecoder implements ResourceDecoder<CompatPayload, Bitmap> {
  private static final AtomicReference<String> LAST_DECODED_TAG = new AtomicReference<>();
  private static final AtomicBoolean LAST_DECODED_COMPAT_BITMAP_MARKER = new AtomicBoolean(false);
  private static final AtomicBoolean LAST_DECODED_MODULE_APPLIED = new AtomicBoolean(false);

  private final BitmapPool bitmapPool;

  /** Creates a decoder allocating {@link Bitmap} instances from {@code bitmapPool}. */
  public CompatBitmapDecoder(@NonNull BitmapPool bitmapPool) {
    this.bitmapPool = Objects.requireNonNull(bitmapPool, "bitmapPool");
  }

  /** Resets captured decode option telemetry before each test. */
  public static void resetLastSeenOptions() {
    LAST_DECODED_TAG.set(null);
    LAST_DECODED_COMPAT_BITMAP_MARKER.set(false);
    LAST_DECODED_MODULE_APPLIED.set(false);
  }

  /** Returns the last {@link CompatJavaGlideExtension#COMPAT_TAG} value observed during decode. */
  @Nullable
  public static String getLastDecodedTag() {
    return LAST_DECODED_TAG.get();
  }

  /** Returns whether {@link CompatJavaGlideExtension#COMPAT_BITMAP_MARKER} was true on decode. */
  public static boolean wasLastDecodedCompatBitmapMarker() {
    return LAST_DECODED_COMPAT_BITMAP_MARKER.get();
  }

  /** Returns whether {@link CompatJavaAppGlideModule#MODULE_APPLIED_OPTION} was true on decode. */
  public static boolean wasLastDecodedModuleApplied() {
    return LAST_DECODED_MODULE_APPLIED.get();
  }

  @Override
  public boolean handles(@NonNull CompatPayload source, @NonNull Options options) {
    return source.getWidth() > 0 && source.getHeight() > 0;
  }

  @Nullable
  @Override
  public Resource<Bitmap> decode(
      @NonNull CompatPayload source, int width, int height, @NonNull Options options) {
    LAST_DECODED_TAG.set(options.get(CompatJavaGlideExtension.COMPAT_TAG));
    LAST_DECODED_COMPAT_BITMAP_MARKER.set(
        Boolean.TRUE.equals(options.get(CompatJavaGlideExtension.COMPAT_BITMAP_MARKER)));
    LAST_DECODED_MODULE_APPLIED.set(
        Boolean.TRUE.equals(options.get(CompatJavaAppGlideModule.MODULE_APPLIED_OPTION)));

    Bitmap bitmap =
        bitmapPool.get(source.getWidth(), source.getHeight(), Bitmap.Config.ARGB_8888);
    bitmap.eraseColor(source.getColor());
    return BitmapResource.obtain(bitmap, bitmapPool);
  }
}
