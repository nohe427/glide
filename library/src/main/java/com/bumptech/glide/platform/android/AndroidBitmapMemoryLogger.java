package com.bumptech.glide.platform.android;

import android.graphics.Bitmap;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.util.GlideLogger;
import com.bumptech.glide.util.Util;

/**
 * Internal Android delegate for {@link Util#logMemoryTracking} that isolates {@link Bitmap} and
 * {@link Build#DEVICE} references from {@link Util}.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class AndroidBitmapMemoryLogger {
  private AndroidBitmapMemoryLogger() {
    // Utility class.
  }

  /** Logs detailed memory tracking information for a Bitmap allocation or scaling operation. */
  public static void logMemoryTracking(
      String tag,
      String context,
      @Nullable String strategyName,
      @NonNull Bitmap downsampled,
      int sourceWidth,
      int sourceHeight) {
    int decodedWidth = downsampled.getWidth();
    int decodedHeight = downsampled.getHeight();
    Bitmap.Config config = downsampled.getConfig();
    int originalMemory = Util.getBitmapByteSize(sourceWidth, sourceHeight, config);
    int expectedDecodedMemory = Util.getBitmapByteSize(decodedWidth, decodedHeight, config);
    int actualAllocatedMemory = Util.getBitmapByteSize(downsampled);
    int bitmapIdentity = System.identityHashCode(downsampled);
    String message =
        formatMemoryTrackingMessage(
            context,
            getDeviceName(),
            strategyName,
            bitmapIdentity,
            sourceWidth,
            sourceHeight,
            decodedWidth,
            decodedHeight,
            originalMemory,
            expectedDecodedMemory,
            actualAllocatedMemory);
    GlideLogger.d(tag, message);
  }

  /** Formats the memory tracking log message from pure primitive and string parameters. */
  @NonNull
  public static String formatMemoryTrackingMessage(
      String context,
      @Nullable String deviceName,
      @Nullable String strategyName,
      int bitmapIdentity,
      int sourceWidth,
      int sourceHeight,
      int decodedWidth,
      int decodedHeight,
      int originalMemory,
      int expectedDecodedMemory,
      int actualAllocatedMemory) {
    int trueCost = expectedDecodedMemory - originalMemory;
    int poolOverhead = actualAllocatedMemory - expectedDecodedMemory;
    int decodedArea = decodedWidth * decodedHeight;
    int sourceArea = sourceWidth * sourceHeight;
    String scaleAction = "no scaling";
    if (decodedArea > sourceArea) {
      scaleAction = "upscaled";
    } else if (decodedArea < sourceArea) {
      scaleAction = "downscaled";
    }
    String strategyClause = strategyName == null ? "" : " (Strategy: " + strategyName + ")";
    String poolInfo =
        poolOverhead > 0 ? " [Pooled: +" + poolOverhead + " bytes buffer overhead]" : "";
    return context
        + " [Device: "
        + deviceName
        + "]: Decoded bitmap [ID: "
        + bitmapIdentity
        + "] "
        + scaleAction
        + strategyClause
        + " from ["
        + sourceWidth
        + "x"
        + sourceHeight
        + "] ("
        + originalMemory
        + " bytes) to ["
        + decodedWidth
        + "x"
        + decodedHeight
        + "] ("
        + expectedDecodedMemory
        + " bytes). True cost: "
        + trueCost
        + " bytes"
        + poolInfo;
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
