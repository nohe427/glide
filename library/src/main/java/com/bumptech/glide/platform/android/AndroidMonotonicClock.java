package com.bumptech.glide.platform.android;

import android.os.Build;
import android.os.SystemClock;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.util.MonotonicClock;

/** Android {@link MonotonicClock.Backend} backed by {@link SystemClock#elapsedRealtimeNanos()}. */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class AndroidMonotonicClock implements MonotonicClock.Backend {
  private AndroidMonotonicClock() {
    // Instantiated via tryCreate().
  }

  /**
   * Attempts to create an Android monotonic clock backend. Returns {@code null} on non-Android JVMs
   * or when running against unmocked {@code android.jar} stubs.
   */
  @Nullable
  public static MonotonicClock.Backend tryCreate() {
    try {
      if (Build.VERSION.SDK_INT <= 0) {
        return null;
      }
      // Probe an actual SystemClock call to guard against unmocked unit-test android.jar stubs.
      SystemClock.elapsedRealtimeNanos();
      return new AndroidMonotonicClock();
    } catch (RuntimeException | LinkageError ignored) {
      // Android SystemClock is unavailable or unmocked on this JVM.
      return null;
    }
  }

  @Override
  public long elapsedRealtimeNanos() {
    return SystemClock.elapsedRealtimeNanos();
  }
}
