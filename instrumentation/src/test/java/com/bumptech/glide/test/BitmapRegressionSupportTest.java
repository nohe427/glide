package com.bumptech.glide.test;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.junit.Assume.assumeTrue;

import android.os.Bundle;
import java.io.File;
import org.junit.AssumptionViolatedException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class BitmapRegressionSupportTest {
  @Rule public final TemporaryFolder tempFolder = new TemporaryFolder();

  @Test
  public void selectPrimaryAbi_normalizesArm64V8aAndPicksFirstEntry() {
    assertThat(
            BitmapRegressionSupport.selectPrimaryAbi(new String[] {"arm64-v8a", "armeabi-v7a"}))
        .isEqualTo("arm64_v8a");
    assertThat(BitmapRegressionSupport.getCpuString(true, new String[] {"arm64-v8a", "x86_64"}))
        .isEqualTo("_arm64_v8a");
  }

  @Test
  public void selectPrimaryAbi_preservesX86AndX8664() {
    assertThat(BitmapRegressionSupport.selectPrimaryAbi(new String[] {"x86_64", "x86"}))
        .isEqualTo("x86_64");
    assertThat(BitmapRegressionSupport.getCpuString(true, new String[] {"x86_64", "x86"}))
        .isEqualTo("_x86_64");
    assertThat(BitmapRegressionSupport.getCpuString(true, new String[] {"x86"}))
        .isEqualTo("_x86");
  }

  @Test
  public void selectPrimaryAbi_handlesNullEmptyAndBlankEntriesSafely() {
    assertThat(BitmapRegressionSupport.selectPrimaryAbi(null)).isEmpty();
    assertThat(BitmapRegressionSupport.selectPrimaryAbi(new String[0])).isEmpty();
    assertThat(BitmapRegressionSupport.selectPrimaryAbi(new String[] {null, ""})).isEmpty();
    assertThat(BitmapRegressionSupport.selectPrimaryAbi(new String[] {null, "", "arm64-v8a"}))
        .isEqualTo("arm64_v8a");
    assertThat(BitmapRegressionSupport.getCpuString(true, null)).isEmpty();
    assertThat(BitmapRegressionSupport.getCpuString(true, new String[0])).isEmpty();
    assertThat(BitmapRegressionSupport.getCpuString(false, new String[] {"arm64-v8a"})).isEmpty();
  }

  @Test
  public void resolveSdkIntString_picksLargestSupportedSdkAtOrBelowCurrentWithoutMutatingInput() {
    int[] values = new int[] {34, 26, 24, 21, 16};
    assertThat(BitmapRegressionSupport.resolveSdkIntString(values, 34)).isEqualTo("_34");
    assertThat(BitmapRegressionSupport.resolveSdkIntString(values, 35)).isEqualTo("_34");
    assertThat(BitmapRegressionSupport.resolveSdkIntString(values, 26)).isEqualTo("_26");
    assertThat(BitmapRegressionSupport.resolveSdkIntString(values, 25)).isEqualTo("_24");
    assertThat(BitmapRegressionSupport.resolveSdkIntString(values, 15)).isEmpty();
    assertThat(values).isEqualTo(new int[] {34, 26, 24, 21, 16});
    assertThat(BitmapRegressionSupport.resolveSdkIntString(null, 34)).isEmpty();
    assertThat(BitmapRegressionSupport.resolveSdkIntString(new int[0], 34)).isEmpty();
  }

  @Test
  public void buildResourceName_matchesExpectedNamingConvention() {
    String name =
        BitmapRegressionSupport.buildResourceName(
            "CenterCropRegressionTest",
            "centerCrop_withSquareSmallerThanImage_returnsSquareImage",
            new int[] {34, 24, 21, 16},
            34,
            true,
            new String[] {"arm64-v8a", "armeabi-v7a"});
    assertThat(name)
        .isEqualTo("ccrt_centercrop_withsquaresmallerthanimage_returnssquareimage_34_arm64_v8a");
  }

  @Test
  public void failOnMissingGolden_whenTrue_throwsAssertionErrorContainingResourceName() {
    Bundle args = new Bundle();
    args.putString(BitmapRegressionSupport.FAIL_ON_MISSING_GOLDEN_ARG, "true");
    assertThat(BitmapRegressionSupport.isFailOnMissingGolden(args)).isTrue();

    String missingResource = "ccrt_centercrop_missing_34_x86_64";
    AssertionError error =
        assertThrows(
            AssertionError.class,
            () ->
                BitmapRegressionSupport.checkShouldRunOrThrow(
                    /* shouldRun= */ false,
                    BitmapRegressionSupport.isFailOnMissingGolden(args),
                    missingResource));
    assertThat(error).hasMessageThat().contains(missingResource);
    assertThat(error).hasMessageThat().contains(BitmapRegressionSupport.FAIL_ON_MISSING_GOLDEN_ARG);
  }

  @Test
  public void failOnMissingGolden_whenFalseOrUnset_skipsWithAssumptionViolatedException() {
    Bundle falseArgs = new Bundle();
    falseArgs.putString(BitmapRegressionSupport.FAIL_ON_MISSING_GOLDEN_ARG, "false");
    Bundle emptyArgs = new Bundle();

    assertThat(BitmapRegressionSupport.isFailOnMissingGolden(falseArgs)).isFalse();
    assertThat(BitmapRegressionSupport.isFailOnMissingGolden(emptyArgs)).isFalse();
    assertThat(BitmapRegressionSupport.isFailOnMissingGolden(null)).isFalse();

    assertThrows(
        AssumptionViolatedException.class,
        () ->
            assumeTrue(
                BitmapRegressionSupport.checkShouldRunOrThrow(
                    /* shouldRun= */ false,
                    BitmapRegressionSupport.isFailOnMissingGolden(falseArgs),
                    "ccrt_missing")));

    assertThrows(
        AssumptionViolatedException.class,
        () ->
            assumeTrue(
                BitmapRegressionSupport.checkShouldRunOrThrow(
                    /* shouldRun= */ false,
                    BitmapRegressionSupport.isFailOnMissingGolden(null),
                    "ccrt_missing")));
  }

  @Test
  public void checkShouldRunOrThrow_whenGoldenPresent_returnsTrueEvenWhenFailFastEnabled() {
    assertThat(
            BitmapRegressionSupport.checkShouldRunOrThrow(
                /* shouldRun= */ true, /* failOnMissingGolden= */ true, "existing_golden"))
        .isTrue();
  }

  @Test
  public void resolveTestFilesDir_usesPublicDcimWhenWritable() throws Exception {
    File publicDcim = tempFolder.newFolder("dcim");
    File appPictures = tempFolder.newFolder("app_pictures");

    File resolved = BitmapRegressionSupport.resolveTestFilesDir(publicDcim, appPictures);
    assertThat(resolved).isEqualTo(new File(publicDcim, "test_files"));
  }

  @Test
  public void resolveTestFilesDir_fallsBackToAppExternalPicturesWhenPublicDcimUnwritableOrMissing()
      throws Exception {
    File appPictures = tempFolder.newFolder("app_pictures");

    // Case 1: public DCIM is null.
    assertThat(BitmapRegressionSupport.resolveTestFilesDir(null, appPictures))
        .isEqualTo(new File(appPictures, "test_files"));

    // Case 2: public DCIM does not exist.
    File missingPublicDcim = new File(tempFolder.getRoot(), "nonexistent_dcim");
    assertThat(BitmapRegressionSupport.resolveTestFilesDir(missingPublicDcim, appPictures))
        .isEqualTo(new File(appPictures, "test_files"));

    // Case 3: public DCIM exists but is read-only (API 30+ scoped storage simulation).
    File readOnlyDcim = tempFolder.newFolder("readonly_dcim");
    assertThat(readOnlyDcim.setWritable(false)).isTrue();
    try {
      assertThat(BitmapRegressionSupport.resolveTestFilesDir(readOnlyDcim, appPictures))
          .isEqualTo(new File(appPictures, "test_files"));
    } finally {
      readOnlyDcim.setWritable(true);
    }
  }

  @Test
  public void resolveTestFilesDir_honorsRegenerateSignalInAppExternalPicturesDir()
      throws Exception {
    File publicDcim = tempFolder.newFolder("dcim_with_app_signal");
    File appPictures = tempFolder.newFolder("app_pictures_with_signal");
    File appTestFiles = new File(appPictures, BitmapRegressionSupport.GENERATED_FILES_DIR);
    assertThat(appTestFiles.mkdirs()).isTrue();
    File signal = new File(appTestFiles, BitmapRegressionSupport.REGENERATE_SIGNAL_FILE_NAME);
    assertThat(signal.createNewFile()).isTrue();

    File resolved = BitmapRegressionSupport.resolveTestFilesDir(publicDcim, appPictures);
    assertThat(resolved).isEqualTo(appTestFiles);
  }
}
