package com.bumptech.glide.test;

import static com.bumptech.glide.testutil.BitmapSubject.assertThat;
import static org.junit.Assume.assumeTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Bitmap.CompressFormat;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.os.Environment;
import androidx.annotation.Nullable;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.platform.app.InstrumentationRegistry;
import com.bumptech.glide.RequestBuilder;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.util.concurrent.ExecutionException;
import org.junit.rules.TestName;

/**
 * Checks for regressions for a given Glide load by comparing the result of a load to a previously
 * saved Bitmap.
 *
 * <p>Can be used to generate or re-generate expected {@link Bitmap}s by placing a file named
 * "regenerate" in {@code /sdcard/DCIM/test_files} (or the app-specific external Pictures {@code
 * test_files} directory on API 30+ scoped storage). Resources can be split by SDK by adding {@link
 * SplitBySdk} to test methods or classes. If {@link SplitBySdk} is added to both a test class and a
 * particular method, the values from the method will be used.
 *
 * <p>Pass {@code -Pandroid.testInstrumentationRunnerArguments.glide_fail_on_missing_golden=true} to
 * fail with an {@link AssertionError} instead of silently skipping via JUnit assumptions when a
 * golden resource is missing.
 *
 * <p>This class only handles exactly one Bitmap comparison per test method because the resource
 * names it expects and generates are based on the method name.
 */
public final class BitmapRegressionTester {
  private static final int RESOURCE_ID_NOT_FOUND = 0;

  private final Class<?> testClass;
  private final TestName testName;
  private final Context context = ApplicationProvider.getApplicationContext();

  public static AssumeCanRun newInstance(Class<?> testClass, TestName testName) {
    return new AssumeCanRun(new BitmapRegressionTester(testClass, testName));
  }

  private BitmapRegressionTester(Class<?> testClass, TestName testName) {
    this.testClass = testClass;
    this.testName = testName;

    if (testClass.getAnnotation(RegressionTest.class) == null) {
      throw new IllegalArgumentException(
          testClass + " must be annotated with " + RegressionTest.class);
    }
  }

  public static final class AssumeCanRun {

    private final BitmapRegressionTester regressionTester;

    private AssumeCanRun(BitmapRegressionTester regressionTester) {
      this.regressionTester = regressionTester;
    }

    public BitmapRegressionTester assumeShouldRun() {
      boolean shouldRun =
          BitmapRegressionSupport.checkShouldRunOrThrow(
              regressionTester.shouldRun(),
              regressionTester.isFailOnMissingGolden(),
              regressionTester.getResourceName());
      assumeTrue(shouldRun);
      return regressionTester;
    }
  }

  public Bitmap test(RequestBuilder<Bitmap> request)
      throws ExecutionException, InterruptedException {
    Bitmap result = request.submit().get();
    if (writeNewExpected()) {
      writeBitmap(result);
    }
    Bitmap expected = decodeExpected();
    assertThat(result).sameAs(expected);
    return result;
  }

  private String getResourceName() {
    SplitBySdk splitBySdk = getSplitBySdkValues();
    return BitmapRegressionSupport.buildResourceName(
        testClass.getSimpleName(),
        testName.getMethodName(),
        splitBySdk != null ? splitBySdk.value() : null,
        Build.VERSION.SDK_INT,
        splitByCpu(),
        Build.SUPPORTED_ABIS);
  }

  @Nullable
  private SplitBySdk getSplitBySdkValues() {
    SplitBySdk result;
    try {
      Method method =
          testClass.getMethod(testName.getMethodName(), /* parameterTypes...= */ (Class[]) null);
      result = method.getAnnotation(SplitBySdk.class);
    } catch (NoSuchMethodException e) {
      throw new RuntimeException(e);
    }

    if (result == null) {
      result = testClass.getAnnotation(SplitBySdk.class);
    }
    return result;
  }

  private boolean splitByCpu() {
    return testClass.getAnnotation(SplitByCpu.class) != null;
  }

  private boolean isFailOnMissingGolden() {
    try {
      return BitmapRegressionSupport.isFailOnMissingGolden(InstrumentationRegistry.getArguments());
    } catch (IllegalStateException e) {
      return false;
    }
  }

  @SuppressWarnings("deprecation")
  private File getTestFilesDir() {
    File publicDcimDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM);
    File appExternalPicturesDir = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES);
    return BitmapRegressionSupport.resolveTestFilesDir(publicDcimDir, appExternalPicturesDir);
  }

  private void writeBitmap(Bitmap bitmap) {
    File testFilesDir = getTestFilesDir();
    File subdirectory = new File(testFilesDir, BitmapRegressionSupport.RESOURCE_TYPE);
    if (!subdirectory.exists() && !subdirectory.mkdirs()) {
      throw new IllegalArgumentException("Failed to make directory: " + subdirectory);
    }

    File file = new File(subdirectory, getResourceName() + BitmapRegressionSupport.EXTENSION);
    if (file.exists() && !file.delete()) {
      throw new IllegalStateException("Failed to remove existing file: " + file);
    }

    OutputStream os = null;
    try {
      os = new BufferedOutputStream(new FileOutputStream(file));
      bitmap.compress(CompressFormat.PNG, /* quality= */ 100, os);
      os.close();
    } catch (IOException e) {
      throw new RuntimeException(e);
    } finally {
      if (os != null) {
        try {
          os.close();
        } catch (IOException e) {
          // Ignored.
        }
      }
    }
  }

  private boolean shouldRun() {
    return writeNewExpected() || getResourceId() != RESOURCE_ID_NOT_FOUND;
  }

  private boolean writeNewExpected() {
    File testFiles = getTestFilesDir();
    return new File(testFiles, BitmapRegressionSupport.REGENERATE_SIGNAL_FILE_NAME).exists();
  }

  private int getResourceId() {
    return context
        .getResources()
        .getIdentifier(
            getResourceName(), BitmapRegressionSupport.RESOURCE_TYPE, context.getPackageName());
  }

  private Bitmap decodeExpected() {
    int resourceId = getResourceId();
    if (resourceId == RESOURCE_ID_NOT_FOUND) {
      throw new IllegalArgumentException(
          "Failed to find resource for: "
              + getResourceName()
              + " with type: "
              + BitmapRegressionSupport.RESOURCE_TYPE
              + " and package: "
              + context.getPackageName());
    }
    BitmapFactory.Options options = new BitmapFactory.Options();
    options.inScaled = false;
    return BitmapFactory.decodeResource(context.getResources(), resourceId, options);
  }
}
