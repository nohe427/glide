package com.bumptech.glide.platform.android;

import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.engine.DecodePlatformPolicy;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.resource.bitmap.Downsampler;

/**
 * Android {@link DecodePlatformPolicy.Backend} implementing API 26+ hardware bitmap configuration
 * and transformation-bypass checks.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class AndroidDecodePlatformPolicy implements DecodePlatformPolicy.Backend {
  private AndroidDecodePlatformPolicy() {
    // Instantiated via tryCreate().
  }

  /**
   * Attempts to create an Android decode policy backend. Returns {@code null} on non-Android JVMs
   * or when running against unmocked {@code android.jar} stubs.
   */
  @Nullable
  public static DecodePlatformPolicy.Backend tryCreate() {
    try {
      if (Build.VERSION.SDK_INT <= 0) {
        return null;
      }
      return new AndroidDecodePlatformPolicy();
    } catch (RuntimeException | LinkageError ignored) {
      // Android runtime is unavailable or unmocked on this JVM.
      return null;
    }
  }

  @NonNull
  @Override
  public Options getOptionsWithHardwareConfig(
      @NonNull Options options,
      @NonNull DataSource dataSource,
      boolean isScaleOnlyOrNoTransform) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
      return options;
    }

    boolean isHardwareConfigSafe =
        dataSource == DataSource.RESOURCE_DISK_CACHE || isScaleOnlyOrNoTransform;
    Boolean isHardwareConfigAllowed = options.get(Downsampler.ALLOW_HARDWARE_CONFIG);

    // If allow hardware config is defined, we can use it if it's set to false or if it's safe to
    // use the hardware config for the request.
    if (isHardwareConfigAllowed != null && (!isHardwareConfigAllowed || isHardwareConfigSafe)) {
      return options;
    }

    // If allow hardware config is undefined or is set to true but it's unsafe for us to use the
    // hardware config for this request, we need to override the config.
    Options updated = new Options();
    updated.putAll(options);
    updated.set(Downsampler.ALLOW_HARDWARE_CONFIG, isHardwareConfigSafe);

    return updated;
  }

  @Override
  public boolean isHardwareBitmap(@NonNull Resource<?> resource) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
      return false;
    }
    Object content = resource.get();
    Bitmap bitmap = null;
    if (content instanceof Bitmap) {
      bitmap = (Bitmap) content;
    } else if (content instanceof BitmapDrawable) {
      bitmap = ((BitmapDrawable) content).getBitmap();
    }
    return bitmap != null && bitmap.getConfig() == Bitmap.Config.HARDWARE;
  }

  @Override
  public boolean shouldBypassSoftwareTransformation(
      @NonNull Resource<?> decoded, @NonNull Options options) {
    Boolean bypassOption = options.get(Downsampler.BYPASS_TRANSFORMATIONS_FOR_HARDWARE_BITMAPS);
    if (bypassOption == null || !bypassOption) {
      return false;
    }

    Boolean allowHardware = options.get(Downsampler.ALLOW_HARDWARE_CONFIG);
    if (allowHardware == null || !allowHardware) {
      return false;
    }

    return isHardwareBitmap(decoded);
  }
}
