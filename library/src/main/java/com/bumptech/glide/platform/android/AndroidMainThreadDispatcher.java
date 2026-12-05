package com.bumptech.glide.platform.android;

import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.util.MainThreadDispatcher;

/**
 * Android {@link MainThreadDispatcher.Backend} backed by {@link Handler} and {@link
 * Looper#getMainLooper()}.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class AndroidMainThreadDispatcher implements MainThreadDispatcher.Backend {
  @Nullable private volatile Handler mainThreadHandler;

  private AndroidMainThreadDispatcher() {
    // Instantiated via tryCreate().
  }

  /**
   * Attempts to create an Android main-thread dispatcher backend. Returns {@code null} on
   * non-Android JVMs or when running against unmocked {@code android.jar} stubs.
   */
  @Nullable
  public static MainThreadDispatcher.Backend tryCreate() {
    try {
      if (Build.VERSION.SDK_INT <= 0) {
        return null;
      }
      // Probe Looper.getMainLooper() to guard against unmocked unit-test android.jar stubs.
      if (Looper.getMainLooper() == null) {
        return null;
      }
      return new AndroidMainThreadDispatcher();
    } catch (RuntimeException | LinkageError ignored) {
      // Android Looper/Handler is unavailable or unmocked on this JVM.
      return null;
    }
  }

  @Override
  public void post(@NonNull Runnable runnable) {
    getHandler().post(runnable);
  }

  @Override
  public void postAtFrontOfQueue(@NonNull Runnable runnable) {
    getHandler().postAtFrontOfQueue(runnable);
  }

  @Override
  public void removeCallbacks(@NonNull Runnable runnable) {
    getHandler().removeCallbacks(runnable);
  }

  @Override
  public boolean isOnMainThread() {
    return Looper.myLooper() == Looper.getMainLooper();
  }

  private Handler getHandler() {
    Looper mainLooper = Looper.getMainLooper();
    Handler handler = mainThreadHandler;
    if (handler == null || handler.getLooper() != mainLooper) {
      synchronized (this) {
        handler = mainThreadHandler;
        if (handler == null || handler.getLooper() != mainLooper) {
          handler = new Handler(mainLooper);
          mainThreadHandler = handler;
        }
      }
    }
    return handler;
  }
}
