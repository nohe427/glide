package com.bumptech.glide.test;

import android.os.Bundle;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.File;
import java.util.Arrays;
import java.util.Locale;

/**
 * Shared pure helper logic for {@code BitmapRegressionTester} so both Android instrumentation tests
 * and JVM/Robolectric unit tests execute the exact same resource naming, ABI selection, fail-fast
 * golden enforcement, and scoped-storage fallback code.
 */
public final class BitmapRegressionSupport {
  public static final String RESOURCE_TYPE = "raw";
  public static final String EXTENSION = ".png";
  public static final String REGENERATE_SIGNAL_FILE_NAME = "regenerate";
  public static final String GENERATED_FILES_DIR = "test_files";
  public static final String SEPARATOR = "_";
  public static final String FAIL_ON_MISSING_GOLDEN_ARG = "glide_fail_on_missing_golden";

  private BitmapRegressionSupport() {
    // Utility class.
  }

  @NonNull
  public static String selectPrimaryAbi(@Nullable String[] supportedAbis) {
    if (supportedAbis == null) {
      return "";
    }
    for (String abi : supportedAbis) {
      if (abi != null && !abi.isEmpty()) {
        return abi.replace("-", "_");
      }
    }
    return "";
  }

  @NonNull
  public static String getCpuString(boolean splitByCpu, @Nullable String[] supportedAbis) {
    if (!splitByCpu) {
      return "";
    }
    String primaryAbi = selectPrimaryAbi(supportedAbis);
    return primaryAbi.isEmpty() ? "" : SEPARATOR + primaryAbi;
  }

  @NonNull
  public static String getClassNameString(@NonNull String simpleClassName) {
    StringBuilder result = new StringBuilder();
    for (char c : simpleClassName.toCharArray()) {
      if (Character.isUpperCase(c)) {
        result.append(Character.toLowerCase(c));
      }
    }
    return result.toString();
  }

  @NonNull
  public static String resolveSdkIntString(@Nullable int[] splitBySdkValues, int currentSdkInt) {
    if (splitBySdkValues == null || splitBySdkValues.length == 0) {
      return "";
    }
    int[] sorted = Arrays.copyOf(splitBySdkValues, splitBySdkValues.length);
    Arrays.sort(sorted);
    int targetSdk = -1;
    for (int value : sorted) {
      if (value > currentSdkInt) {
        break;
      }
      targetSdk = value;
    }
    if (targetSdk == -1) {
      return "";
    }
    return SEPARATOR + targetSdk;
  }

  @NonNull
  public static String buildResourceName(
      @NonNull String simpleClassName,
      @NonNull String methodName,
      @Nullable int[] splitBySdkValues,
      int currentSdkInt,
      boolean splitByCpu,
      @Nullable String[] supportedAbis) {
    return getClassNameString(simpleClassName)
        + SEPARATOR
        + methodName.toLowerCase(Locale.ROOT)
        + resolveSdkIntString(splitBySdkValues, currentSdkInt)
        + getCpuString(splitByCpu, supportedAbis);
  }

  public static boolean isFailOnMissingGolden(@Nullable Bundle instrumentationArgs) {
    if (instrumentationArgs == null) {
      return false;
    }
    return Boolean.parseBoolean(instrumentationArgs.getString(FAIL_ON_MISSING_GOLDEN_ARG));
  }

  /**
   * Returns {@code true} if the regression test should proceed, throws {@link AssertionError} if a
   * golden is missing while {@code failOnMissingGolden} is enabled, or returns {@code false} to
   * allow callers to skip via JUnit assumptions when fail-on-missing-golden is disabled.
   */
  public static boolean checkShouldRunOrThrow(
      boolean shouldRun, boolean failOnMissingGolden, @NonNull String resourceName) {
    if (shouldRun) {
      return true;
    }
    if (failOnMissingGolden) {
      throw new AssertionError(
          "Missing bitmap regression golden resource '"
              + resourceName
              + "' (enforced via "
              + FAIL_ON_MISSING_GOLDEN_ARG
              + "=true)");
    }
    return false;
  }

  /**
   * Resolves the {@code test_files} directory used for golden regeneration. Prefers the legacy
   * public DCIM directory when writable (preserving backwards compatibility on older API levels),
   * and falls back to the app-specific external pictures directory on API 30+ scoped storage when
   * public DCIM is unavailable or unwritable (or when the regenerate signal file is placed there).
   */
  @NonNull
  public static File resolveTestFilesDir(
      @Nullable File publicDcimDir, @Nullable File appExternalPicturesDir) {
    File publicTestFiles =
        publicDcimDir != null ? new File(publicDcimDir, GENERATED_FILES_DIR) : null;
    File appTestFiles =
        appExternalPicturesDir != null
            ? new File(appExternalPicturesDir, GENERATED_FILES_DIR)
            : null;

    if (publicTestFiles != null
        && new File(publicTestFiles, REGENERATE_SIGNAL_FILE_NAME).exists()
        && isUsableDir(publicDcimDir, publicTestFiles)) {
      return publicTestFiles;
    }
    if (appTestFiles != null && new File(appTestFiles, REGENERATE_SIGNAL_FILE_NAME).exists()) {
      return appTestFiles;
    }
    if (publicTestFiles != null && isUsableDir(publicDcimDir, publicTestFiles)) {
      return publicTestFiles;
    }
    if (appTestFiles != null) {
      return appTestFiles;
    }
    if (publicTestFiles != null) {
      return publicTestFiles;
    }
    throw new IllegalStateException(
        "No writable directory available for bitmap regression test_files");
  }

  private static boolean isUsableDir(File baseDir, File testFilesDir) {
    if (testFilesDir.exists()) {
      return testFilesDir.isDirectory() && testFilesDir.canWrite();
    }
    return baseDir.exists() && baseDir.isDirectory() && baseDir.canWrite();
  }
}
