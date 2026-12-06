package com.bumptech.glide.platform.android;

import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.load.engine.Engine;
import com.bumptech.glide.load.engine.EngineCacheHitLogger;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.util.GlideLogger;
import com.bumptech.glide.util.Util;

/**
 * Android {@link EngineCacheHitLogger.Backend} that inspects {@link Bitmap} and {@link
 * BitmapDrawable} cache hits and emits {@link Engine#GLIDE_MEMORY_TRACKING_TAG} logs.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class AndroidEngineCacheHitLogger implements EngineCacheHitLogger.Backend {
  private AndroidEngineCacheHitLogger() {
    // Instantiated via tryCreate().
  }

  /**
   * Attempts to create an Android cache-hit logger backend. Returns {@code null} on non-Android
   * JVMs or when running against unmocked {@code android.jar} stubs.
   */
  @Nullable
  public static EngineCacheHitLogger.Backend tryCreate() {
    try {
      if (Build.VERSION.SDK_INT <= 0) {
        return null;
      }
      return new AndroidEngineCacheHitLogger();
    } catch (RuntimeException | LinkageError ignored) {
      // Android runtime is unavailable or unmocked on this JVM.
      return null;
    }
  }

  @Override
  public void logCacheHit(@NonNull String source, @NonNull Resource<?> resource) {
    if (!GlideLogger.isLoggable(Engine.GLIDE_MEMORY_TRACKING_TAG, GlideLogger.DEBUG)) {
      return;
    }

    Object data = resource.get();
    Bitmap bitmap = null;
    if (data instanceof Bitmap) {
      bitmap = (Bitmap) data;
    } else if (data instanceof BitmapDrawable) {
      bitmap = ((BitmapDrawable) data).getBitmap();
    }
    if (bitmap == null) {
      return;
    }

    int bitmapIdentity = System.identityHashCode(bitmap);
    GlideLogger.d(
        Engine.GLIDE_MEMORY_TRACKING_TAG,
        formatCacheHitMessage(
            getDeviceName(),
            bitmapIdentity,
            source,
            bitmap.getWidth(),
            bitmap.getHeight(),
            Util.getBitmapByteSize(bitmap)));
  }

  /** Formats the memory cache-hit log message from primitive and string parameters. */
  @NonNull
  public static String formatCacheHitMessage(
      @Nullable String deviceName,
      int bitmapIdentity,
      @NonNull String source,
      int width,
      int height,
      int byteSize) {
    return "Engine [Device: "
        + deviceName
        + "]: Loaded bitmap [ID: "
        + bitmapIdentity
        + "] from memory cache ("
        + source
        + "). Size: ["
        + width
        + "x"
        + height
        + "] ("
        + byteSize
        + " bytes)";
  }

  @Nullable
  private static String getDeviceName() {
    try {
      return Build.DEVICE;
    } catch (RuntimeException | LinkageError ignored) {
      // Fall back safely when android.os.Build is unavailable on a pure JVM.
      return null;
    }
  }
}
