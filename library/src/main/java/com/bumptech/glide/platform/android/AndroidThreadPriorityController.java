package com.bumptech.glide.platform.android;

import android.os.Build;
import android.os.Process;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.util.ThreadPriorityController;

/** Android {@link ThreadPriorityController.Backend} backed by {@link android.os.Process}. */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class AndroidThreadPriorityController implements ThreadPriorityController.Backend {
  private AndroidThreadPriorityController() {
    // Instantiated via tryCreate().
  }

  /**
   * Attempts to create an Android thread-priority backend. Returns {@code null} on non-Android JVMs
   * or when running against unmocked {@code android.jar} stubs.
   */
  @Nullable
  public static ThreadPriorityController.Backend tryCreate() {
    try {
      if (Build.VERSION.SDK_INT <= 0) {
        return null;
      }
      // Probe Process.myTid() to guard against unmocked unit-test android.jar stubs.
      Process.myTid();
      return new AndroidThreadPriorityController();
    } catch (RuntimeException | LinkageError ignored) {
      // Android Process APIs are unavailable or unmocked on this JVM.
      return null;
    }
  }

  @Override
  public void setThreadPriority(int priority) {
    Process.setThreadPriority(priority);
  }

  @Override
  public void setCurrentThreadPriority(int priority) {
    Process.setThreadPriority(Process.myTid(), priority);
  }
}
