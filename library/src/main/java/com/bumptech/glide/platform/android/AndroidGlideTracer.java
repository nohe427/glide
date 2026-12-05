package com.bumptech.glide.platform.android;

import android.os.Build;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import androidx.tracing.Trace;
import com.bumptech.glide.util.pool.GlideTracer;

/** Android {@link GlideTracer.Backend} backed by {@link androidx.tracing.Trace}. */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class AndroidGlideTracer implements GlideTracer.Backend {
  private AndroidGlideTracer() {
    // Instantiated via tryCreate().
  }

  /**
   * Attempts to create an Android tracing backend. Returns {@code null} on non-Android JVMs or when
   * running against unmocked {@code android.jar} stubs.
   */
  @Nullable
  public static GlideTracer.Backend tryCreate() {
    try {
      if (Build.VERSION.SDK_INT <= 0) {
        return null;
      }
      // Probe an actual Trace call to guard against unmocked unit-test android.jar stubs.
      Trace.isEnabled();
      return new AndroidGlideTracer();
    } catch (RuntimeException | LinkageError ignored) {
      // Android Trace is unavailable or unmocked on this JVM.
      return null;
    }
  }

  @Override
  public void beginSection(@NonNull String tag) {
    Trace.beginSection(tag);
  }

  @Override
  public void beginAsyncSection(@NonNull String tag, int cookie) {
    Trace.beginAsyncSection(tag, cookie);
  }

  @Override
  public void endAsyncSection(@NonNull String tag, int cookie) {
    Trace.endAsyncSection(tag, cookie);
  }

  @Override
  public void endSection() {
    Trace.endSection();
  }
}
