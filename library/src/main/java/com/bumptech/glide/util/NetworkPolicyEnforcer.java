package com.bumptech.glide.util;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.platform.android.AndroidNetworkPolicyEnforcer;

/**
 * Internal SPI that decouples Glide's executor threads from {@code android.os.StrictMode} network
 * policy enforcement.
 *
 * <p>On Android (and Robolectric), delegates to {@link AndroidNetworkPolicyEnforcer}. On pure JVM
 * environments without an Android runtime, safely no-ops unless a custom {@link Backend} is
 * installed.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class NetworkPolicyEnforcer {
  private static final Backend NO_OP_BACKEND = new NoOpBackend();
  private static final Backend DEFAULT_BACKEND = resolveDefaultBackend();
  @NonNull private static volatile Backend backend = DEFAULT_BACKEND;

  private NetworkPolicyEnforcer() {
    // Utility class.
  }

  /** Platform network-policy enforcement backend implementation. */
  @RestrictTo(Scope.LIBRARY_GROUP)
  public interface Backend {
    void enforceNoNetworkOnThread();
  }

  private static Backend resolveDefaultBackend() {
    try {
      Backend androidBackend = AndroidNetworkPolicyEnforcer.tryCreate();
      if (androidBackend != null) {
        return androidBackend;
      }
    } catch (RuntimeException | LinkageError ignored) {
      // Fall back to pure-JVM no-op when Android StrictMode is unavailable or unmocked.
    }
    return NO_OP_BACKEND;
  }

  /** Installs a custom network-policy backend, or restores the default if {@code null}. */
  public static void setBackend(@Nullable Backend newBackend) {
    backend = newBackend != null ? newBackend : DEFAULT_BACKEND;
  }

  /** Restores the default platform network-policy backend. */
  public static void resetBackend() {
    backend = DEFAULT_BACKEND;
  }

  /** Prevents network operations on the calling thread on platforms that support enforcement. */
  public static void enforceNoNetworkOnThread() {
    backend.enforceNoNetworkOnThread();
  }

  private static final class NoOpBackend implements Backend {
    @Synthetic
    NoOpBackend() {}

    @Override
    public void enforceNoNetworkOnThread() {
      // No-op on pure JVM unless a custom Backend is installed.
    }
  }
}
