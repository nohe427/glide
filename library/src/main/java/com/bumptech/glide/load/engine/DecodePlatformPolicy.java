package com.bumptech.glide.load.engine;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.platform.android.AndroidDecodePlatformPolicy;
import com.bumptech.glide.util.Synthetic;

/**
 * Internal SPI for platform-specific decode policies (such as Android O+ hardware bitmap options
 * and transformation bypassing) that decouples {@link DecodeJob} from Android APIs.
 *
 * <p>On Android (and Robolectric), delegates to {@link AndroidDecodePlatformPolicy}. On pure JVM
 * environments without an Android runtime, returns options unchanged and reports {@code false} for
 * hardware bitmap checks unless a custom {@link Backend} is installed.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class DecodePlatformPolicy {
  private static final Backend NO_OP_BACKEND = new NoOpBackend();
  private static final Backend DEFAULT_BACKEND = resolveDefaultBackend();
  @NonNull private static volatile Backend backend = DEFAULT_BACKEND;

  private DecodePlatformPolicy() {
    // Utility class.
  }

  /** Platform decode policy backend implementation. */
  @RestrictTo(Scope.LIBRARY_GROUP)
  public interface Backend {
    @NonNull
    Options getOptionsWithHardwareConfig(
        @NonNull Options options,
        @NonNull DataSource dataSource,
        boolean isScaleOnlyOrNoTransform);

    boolean isHardwareBitmap(@NonNull Resource<?> resource);

    boolean shouldBypassSoftwareTransformation(
        @NonNull Resource<?> decoded, @NonNull Options options);
  }

  private static Backend resolveDefaultBackend() {
    try {
      Backend androidBackend = AndroidDecodePlatformPolicy.tryCreate();
      if (androidBackend != null) {
        return androidBackend;
      }
    } catch (RuntimeException | LinkageError ignored) {
      // Fall back to pure-JVM no-op policy when Android runtime APIs are unavailable or unmocked.
    }
    return NO_OP_BACKEND;
  }

  /** Installs a custom decode policy backend, or restores the default if {@code null}. */
  public static void setBackend(@Nullable Backend newBackend) {
    backend = newBackend != null ? newBackend : DEFAULT_BACKEND;
  }

  /** Restores the default platform decode policy backend. */
  public static void resetBackend() {
    backend = DEFAULT_BACKEND;
  }

  @NonNull
  public static Options getOptionsWithHardwareConfig(
      @NonNull Options options,
      @NonNull DataSource dataSource,
      boolean isScaleOnlyOrNoTransform) {
    return backend.getOptionsWithHardwareConfig(options, dataSource, isScaleOnlyOrNoTransform);
  }

  public static boolean isHardwareBitmap(@NonNull Resource<?> resource) {
    return backend.isHardwareBitmap(resource);
  }

  public static boolean shouldBypassSoftwareTransformation(
      @NonNull Resource<?> decoded, @NonNull Options options) {
    return backend.shouldBypassSoftwareTransformation(decoded, options);
  }

  private static final class NoOpBackend implements Backend {
    @Synthetic
    NoOpBackend() {}

    @NonNull
    @Override
    public Options getOptionsWithHardwareConfig(
        @NonNull Options options,
        @NonNull DataSource dataSource,
        boolean isScaleOnlyOrNoTransform) {
      return options;
    }

    @Override
    public boolean isHardwareBitmap(@NonNull Resource<?> resource) {
      return false;
    }

    @Override
    public boolean shouldBypassSoftwareTransformation(
        @NonNull Resource<?> decoded, @NonNull Options options) {
      return false;
    }
  }
}
