package com.bumptech.glide.test;

import static com.bumptech.glide.testutil.BitmapSubject.assertThat;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.Glide;
import com.bumptech.glide.RequestBuilder;
import com.bumptech.glide.load.resource.bitmap.RoundedCorners;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.GraphicsMode.Mode;

/**
 * Verifies golden completeness across all 5 {@code @RegressionTest} suites (20 {@code @Test}
 * methods total: 19 bitmap-comparison tests + 1 OOM test) for API 26 ({@code x86}, {@code x86_64},
 * {@code arm64_v8a}) and API 34 ({@code x86_64}, {@code arm64_v8a}), and validates live Glide
 * transformations under Robolectric NATIVE SDK 34 against the checked-in API 34 goldens.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(Mode.NATIVE)
public final class BitmapRegressionGoldenCompletenessTest {
  private static final byte[] PNG_MAGIC =
      new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};

  private static final List<String> REGRESSION_TEST_CLASSES =
      Arrays.asList(
          "CenterCropRegressionTest",
          "CenterInsideRegressionTest",
          "CircleCropRegressionTest",
          "FitCenterRegressionTest",
          "RoundedCornersRegressionTest");

  private static final String OOM_ONLY_TEST_METHOD = "fitCenter_withHugeRectangle_throwsOOM";

  private static final Pattern SPLIT_BY_SDK_PATTERN =
      Pattern.compile("@SplitBySdk\\s*\\(\\s*\\{([^}]*)\\}\\s*\\)");
  private static final Pattern TEST_METHOD_PATTERN =
      Pattern.compile("@Test\\s+(?:@[A-Za-z0-9_().\\s,={}]+\\s+)*public\\s+void\\s+([A-Za-z0-9_]+)\\s*\\(");

  @After
  public void tearDown() {
    Glide.tearDown();
  }

  @Test
  public void all20RegressionTestMethods_haveCompleteValidGoldensForApi26AndApi34()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    File moduleDir = locateInstrumentationModuleDir();
    File androidTestDir = new File(moduleDir, "src/androidTest/java/com/bumptech/glide");
    File rawDir = new File(moduleDir, "src/main/res/raw");

    int totalTestMethods = 0;
    int bitmapGoldenMethods = 0;
    int verifiedGoldenFiles = 0;

    int[][] sdkTargets = new int[][] {{26}, {34}};
    String[][] api26Abis = new String[][] {{"x86"}, {"x86_64"}, {"arm64-v8a"}};
    String[][] api34Abis = new String[][] {{"x86_64"}, {"arm64-v8a"}};

    for (String className : REGRESSION_TEST_CLASSES) {
      File javaFile = new File(androidTestDir, className + ".java");
      assertWithMessage("Missing regression test file: %s", javaFile).that(javaFile.isFile()).isTrue();
      String source = new String(Files.readAllBytes(javaFile.toPath()), StandardCharsets.UTF_8);

      assertWithMessage("%s must be annotated with @RegressionTest", className)
          .that(source)
          .contains("@RegressionTest");
      boolean splitByCpu = source.contains("@SplitByCpu");
      int[] splitBySdk = parseSplitBySdk(className, source);
      assertWithMessage("%s @SplitBySdk must include 34", className)
          .that(containsInt(splitBySdk, 34))
          .isTrue();

      List<String> testMethods = parseTestMethods(source);
      assertWithMessage("%s must declare @Test methods", className).that(testMethods).isNotEmpty();

      for (String methodName : testMethods) {
        totalTestMethods++;
        if (OOM_ONLY_TEST_METHOD.equals(methodName)) {
          // Verify FitCenterRegressionTest does not invoke assumeShouldRun in setUp(),
          // so fitCenter_withHugeRectangle_throwsOOM executes cleanly without requiring a golden.
          assertWithMessage(
                  "FitCenterRegressionTest must not call assumeShouldRun inside setUp()")
              .that(extractSetUpBody(source))
              .doesNotContain("assumeShouldRun");
          continue;
        }
        bitmapGoldenMethods++;

        for (int[] sdkWrapper : sdkTargets) {
          int sdk = sdkWrapper[0];
          String[][] abis = sdk == 26 ? api26Abis : api34Abis;
          for (String[] supportedAbis : abis) {
            String resourceName =
                BitmapRegressionSupport.buildResourceName(
                    className, methodName, splitBySdk, sdk, splitByCpu, supportedAbis);
            File pngFile = new File(rawDir, resourceName + ".png");
            assertWithMessage(
                    "Missing golden PNG for %s#%s (API %s, ABI %s): %s",
                    className, methodName, sdk, supportedAbis[0], pngFile)
                .that(pngFile.isFile())
                .isTrue();
            assertWithMessage("Golden PNG is empty: %s", pngFile)
                .that(pngFile.length())
                .isGreaterThan(0L);
            assertValidPngHeader(pngFile);

            int resId =
                context
                    .getResources()
                    .getIdentifier(resourceName, "raw", context.getPackageName());
            assertWithMessage(
                    "Android R.raw resource ID missing for %s (API %s, ABI %s)",
                    resourceName, sdk, supportedAbis[0])
                .that(resId)
                .isNotEqualTo(0);

            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inScaled = false;
            Bitmap decoded = BitmapFactory.decodeResource(context.getResources(), resId, options);
            assertWithMessage("Decoded golden bitmap was null for %s", resourceName)
                .that(decoded)
                .isNotNull();
            assertWithMessage("Decoded golden bitmap had invalid width for %s", resourceName)
                .that(decoded.getWidth())
                .isGreaterThan(0);
            assertWithMessage("Decoded golden bitmap had invalid height for %s", resourceName)
                .that(decoded.getHeight())
                .isGreaterThan(0);
            verifiedGoldenFiles++;
          }
        }
      }
    }

    assertThat(totalTestMethods).isEqualTo(20);
    assertThat(bitmapGoldenMethods).isEqualTo(19);
    assertThat(verifiedGoldenFiles).isEqualTo(19 * 5);
  }

  @Test
  public void all19GlideTransformations_matchApi34GoldensUnderRobolectricNative() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    Map<String, Bitmap> rendered = renderAll19Transformations(context);
    assertThat(rendered).hasSize(19);

    BitmapFactory.Options options = new BitmapFactory.Options();
    options.inScaled = false;

    for (Map.Entry<String, Bitmap> entry : rendered.entrySet()) {
      String baseName = entry.getKey();
      Bitmap actual = entry.getValue();
      for (String abiSuffix : new String[] {"34_x86_64", "34_arm64_v8a"}) {
        String resourceName = baseName + "_" + abiSuffix;
        int resId =
            context.getResources().getIdentifier(resourceName, "raw", context.getPackageName());
        assertWithMessage("Missing R.raw resource for %s", resourceName)
            .that(resId)
            .isNotEqualTo(0);
        Bitmap expected = BitmapFactory.decodeResource(context.getResources(), resId, options);
        assertThat(actual).sameAs(expected);
      }
    }
  }

  private static Map<String, Bitmap> renderAll19Transformations(Context context) throws Exception {
    Map<String, Bitmap> out = new LinkedHashMap<>();
    Bitmap canonical = decodeCanonical(context);
    int w = canonical.getWidth();
    int h = canonical.getHeight();

    // 1. CenterCropRegressionTest (4)
    out.put(
        "ccrt_centercrop_withsquaresmallerthanimage_returnssquareimage",
        loadSync(Glide.with(context).asBitmap().load(canonical).centerCrop().override(50)));
    out.put(
        "ccrt_centercrop_withrectanglesmallerthanimage_returnsrectangularimage",
        loadSync(Glide.with(context).asBitmap().load(canonical).centerCrop().override(60, 70)));
    out.put(
        "ccrt_centercrop_withsquarelargerthanimage_returnsupscaledrectangularimage",
        loadSync(Glide.with(context).asBitmap().load(canonical).centerCrop().override(w * 2)));
    out.put(
        "ccrt_centercrop_withrectanglelargerthanimage_returnsupscaledrectangularimage",
        loadSync(
            Glide.with(context).asBitmap().load(canonical).centerCrop().override(w * 2, h * 2)));

    // 2. CenterInsideRegressionTest (4)
    out.put(
        "cirt_centerinside_withsquaresmallerthanimage_returnsimagefitwithinsquare",
        loadSync(Glide.with(context).asBitmap().load(canonical).centerInside().override(50)));
    out.put(
        "cirt_centerinside_withsquarelargerthanimage_returnsoriginalimage",
        loadSync(
            Glide.with(context)
                .asBitmap()
                .load(canonical)
                .centerInside()
                .override((int) (w * 1.1f))));
    out.put(
        "cirt_centerinside_withnarrowrectangle_fitswithinmaintainingaspectratio",
        loadSync(
            Glide.with(context).asBitmap().load(canonical).centerInside().override(w / 10, h)));
    out.put(
        "cirt_centerinside_withshortrectangle_fitswithinmaintainingaspectratio",
        loadSync(Glide.with(context).asBitmap().load(canonical).centerInside().override(w, h / 2)));

    // 3. CircleCropRegressionTest (4)
    out.put(
        "ccrt_circlecrop_withsquaresmallerthanimage_returnssquaredimage",
        loadSync(Glide.with(context).asBitmap().load(canonical).circleCrop().override(50)));
    out.put(
        "ccrt_circlecrop_withsquarelargerthanimage_returnsupscaledfitimage",
        loadSync(
            Glide.with(context)
                .asBitmap()
                .load(canonical)
                .circleCrop()
                .override((int) (w * 1.1f))));
    out.put(
        "ccrt_circlecrop_withnarrowrectangle_cropswithin",
        loadSync(Glide.with(context).asBitmap().load(canonical).circleCrop().override(w / 10, h)));
    out.put(
        "ccrt_circlecrop_withshortrectangle_fitswithinmaintainingaspectratio",
        loadSync(Glide.with(context).asBitmap().load(canonical).circleCrop().override(w, h / 2)));

    // 4. FitCenterRegressionTest (4 bitmap-comparison methods)
    out.put(
        "fcrt_fitcenter_withsquaresmallerthanimage_returnsimagefitwithinsquare",
        loadSync(Glide.with(context).asBitmap().load(canonical).fitCenter().override(50)));
    out.put(
        "fcrt_fitcenter_withsquarelargerthanimage_returnsupscaledsquare",
        loadSync(
            Glide.with(context)
                .asBitmap()
                .load(canonical)
                .fitCenter()
                .override((int) (w * 1.1f))));
    out.put(
        "fcrt_fitcenter_withnarrowrectangle_fitswithinmaintainingaspectratio",
        loadSync(Glide.with(context).asBitmap().load(canonical).fitCenter().override(w / 10, h)));
    out.put(
        "fcrt_fitcenter_withshortrectangle_fitswithinmaintainingaspectratio",
        loadSync(Glide.with(context).asBitmap().load(canonical).fitCenter().override(w, h / 2)));

    // 5. RoundedCornersRegressionTest (3)
    out.put(
        "rcrt_roundedcorners",
        loadSync(
            Glide.with(context).asBitmap().load(canonical).transform(new RoundedCorners(5))));

    Bitmap scaled =
        Bitmap.createScaledBitmap(
            canonical, (int) (w * 0.1f), (int) (h * 0.1f), /* filter= */ false);
    Bitmap redRect =
        Bitmap.createBitmap(scaled.getWidth(), scaled.getHeight(), Bitmap.Config.ARGB_8888);
    new Canvas(redRect).drawColor(Color.RED);
    Glide.get(context).getBitmapPool().put(redRect);
    out.put(
        "rcrt_roundedcorners_usepool",
        loadSync(
            Glide.with(context)
                .asBitmap()
                .load(scaled)
                .override(scaled.getWidth(), scaled.getHeight())
                .transform(new RoundedCorners(5))));

    out.put(
        "rcrt_roundedcorners_overrounded",
        loadSync(
            Glide.with(context).asBitmap().load(canonical).transform(new RoundedCorners(20))));

    return out;
  }

  private static Bitmap loadSync(RequestBuilder<Bitmap> request) throws Exception {
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      return executor.submit(() -> request.submit().get()).get(30, TimeUnit.SECONDS);
    } finally {
      executor.shutdownNow();
    }
  }

  private static Bitmap decodeCanonical(Context context) {
    BitmapFactory.Options options = new BitmapFactory.Options();
    options.inScaled = false;
    int resId =
        context.getResources().getIdentifier("canonical", "raw", context.getPackageName());
    assertThat(resId).isNotEqualTo(0);
    return BitmapFactory.decodeResource(context.getResources(), resId, options);
  }

  private static File locateInstrumentationModuleDir() {
    File cwd = new File(System.getProperty("user.dir"));
    if (new File(cwd, "src/main/res/raw").isDirectory()) {
      return cwd;
    }
    File fromRoot = new File(cwd, "instrumentation");
    if (new File(fromRoot, "src/main/res/raw").isDirectory()) {
      return fromRoot;
    }
    throw new IllegalStateException("Could not locate instrumentation module dir from " + cwd);
  }

  private static int[] parseSplitBySdk(String className, String source) {
    Matcher matcher = SPLIT_BY_SDK_PATTERN.matcher(source);
    assertWithMessage("%s must declare @SplitBySdk({...})", className).that(matcher.find()).isTrue();
    String[] parts = matcher.group(1).split(",");
    int[] values = new int[parts.length];
    for (int i = 0; i < parts.length; i++) {
      values[i] = Integer.parseInt(parts[i].trim());
    }
    return values;
  }

  private static List<String> parseTestMethods(String source) {
    List<String> methods = new ArrayList<>();
    Matcher matcher = TEST_METHOD_PATTERN.matcher(source);
    while (matcher.find()) {
      methods.add(matcher.group(1));
    }
    return methods;
  }

  private static String extractSetUpBody(String source) {
    int idx = source.indexOf("void setUp()");
    if (idx < 0) {
      return "";
    }
    int openBrace = source.indexOf('{', idx);
    int closeBrace = source.indexOf('}', openBrace);
    if (openBrace < 0 || closeBrace < 0) {
      return "";
    }
    return source.substring(openBrace, closeBrace + 1);
  }

  private static boolean containsInt(int[] values, int target) {
    for (int value : values) {
      if (value == target) {
        return true;
      }
    }
    return false;
  }

  private static void assertValidPngHeader(File pngFile) throws IOException {
    byte[] bytes = Files.readAllBytes(pngFile.toPath());
    assertWithMessage("PNG file too short: %s", pngFile).that(bytes.length).isAtLeast(PNG_MAGIC.length);
    for (int i = 0; i < PNG_MAGIC.length; i++) {
      assertWithMessage("Invalid PNG header byte %s in %s", i, pngFile)
          .that(bytes[i])
          .isEqualTo(PNG_MAGIC[i]);
    }
  }
}
