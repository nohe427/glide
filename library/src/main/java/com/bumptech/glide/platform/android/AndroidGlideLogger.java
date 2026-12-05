package com.bumptech.glide.platform.android;

import android.os.Build;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.util.GlideLogger;

/** Android {@link GlideLogger.Backend} backed by {@link android.util.Log}. */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class AndroidGlideLogger implements GlideLogger.Backend {
  private static final String PROBE_TAG = "Glide";

  private AndroidGlideLogger() {
    // Instantiated via tryCreate().
  }

  /**
   * Attempts to create an Android logger backend. Returns {@code null} on non-Android JVMs or when
   * running against unmocked {@code android.jar} stubs.
   */
  @Nullable
  public static GlideLogger.Backend tryCreate() {
    try {
      if (Build.VERSION.SDK_INT <= 0) {
        return null;
      }
      // Probe an actual Android Log call to guard against unmocked unit-test android.jar stubs.
      Log.isLoggable(PROBE_TAG, Log.ERROR);
      return new AndroidGlideLogger();
    } catch (RuntimeException | LinkageError ignored) {
      // Android Log is unavailable or unmocked on this JVM.
      return null;
    }
  }

  @Override
  public boolean isLoggable(@NonNull String tag, int level) {
    return Log.isLoggable(tag, level);
  }

  @Override
  public void v(@NonNull String tag, @NonNull String message) {
    Log.v(tag, message);
  }

  @Override
  public void v(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
    Log.v(tag, message, throwable);
  }

  @Override
  public void d(@NonNull String tag, @NonNull String message) {
    Log.d(tag, message);
  }

  @Override
  public void d(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
    Log.d(tag, message, throwable);
  }

  @Override
  public void i(@NonNull String tag, @NonNull String message) {
    Log.i(tag, message);
  }

  @Override
  public void i(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
    Log.i(tag, message, throwable);
  }

  @Override
  public void w(@NonNull String tag, @NonNull String message) {
    Log.w(tag, message);
  }

  @Override
  public void w(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
    Log.w(tag, message, throwable);
  }

  @Override
  public void e(@NonNull String tag, @NonNull String message) {
    Log.e(tag, message);
  }

  @Override
  public void e(@NonNull String tag, @NonNull String message, @Nullable Throwable throwable) {
    Log.e(tag, message, throwable);
  }
}
