package com.bumptech.glide.platform.android;

import android.os.Build;
import android.os.StrictMode;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.util.NetworkPolicyEnforcer;

/** Android {@link NetworkPolicyEnforcer.Backend} backed by {@link android.os.StrictMode}. */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class AndroidNetworkPolicyEnforcer implements NetworkPolicyEnforcer.Backend {
  private AndroidNetworkPolicyEnforcer() {
    // Instantiated via tryCreate().
  }

  /**
   * Attempts to create an Android network-policy backend. Returns {@code null} on non-Android JVMs
   * or when running against unmocked {@code android.jar} stubs.
   */
  @Nullable
  public static NetworkPolicyEnforcer.Backend tryCreate() {
    try {
      if (Build.VERSION.SDK_INT <= 0) {
        return null;
      }
      // Probe StrictMode to guard against unmocked unit-test android.jar stubs.
      StrictMode.getThreadPolicy();
      return new AndroidNetworkPolicyEnforcer();
    } catch (RuntimeException | LinkageError ignored) {
      // Android StrictMode is unavailable or unmocked on this JVM.
      return null;
    }
  }

  @Override
  public void enforceNoNetworkOnThread() {
    StrictMode.setThreadPolicy(
        new StrictMode.ThreadPolicy.Builder().detectNetwork().penaltyDeath().build());
  }
}
