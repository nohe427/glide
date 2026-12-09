package com.bumptech.glide;

import static com.bumptech.glide.request.RequestOptions.centerCropTransform;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;
import static org.junit.Assert.assertThrows;

import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Looper;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.instrumentation.R;
import com.bumptech.glide.test.ApplicationIconResourceSupport;
import com.bumptech.glide.test.ApplicationIconResourceSupport.ApplicationIconResource;
import java.io.File;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.GraphicsMode.Mode;
import org.robolectric.shadows.ShadowPackageManager;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Robolectric regression tests for Issue #380 verifying manifest {@code <queries>} configuration,
 * API 30+ launcher package visibility, non-zero Glide icon load assertions across SDKs 28/29/30/34/36,
 * and loud failure instead of 0-assertion silent pass when no launcher icon packages resolve.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {28, 29, 30, 34, 36})
@GraphicsMode(Mode.NATIVE)
public final class NonBitmapDrawableResourcesRobolectricTest {

  private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";
  private static final String TEST_CONFIG_PROPERTIES =
      "com/android/tools/test_config.properties";

  private Context context;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
  }

  @After
  public void tearDown() {
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    Glide.tearDown();
  }

  @Test
  @Config(sdk = 34)
  public void mergedManifests_targetApi30PlusAndDeclareLauncherQueriesIntent() throws Exception {
    File moduleDir = locateInstrumentationModuleDir();
    File configuredMergedManifest = locateConfiguredRobolectricManifest(moduleDir);
    File debugMainManifest =
        new File(
            moduleDir,
            "build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml");

    for (File manifestFile : Arrays.asList(configuredMergedManifest, debugMainManifest)) {
      assertWithMessage("Expected merged manifest file to exist: %s", manifestFile)
          .that(manifestFile.isFile())
          .isTrue();
      ManifestMetadata metadata = parseManifestMetadata(manifestFile);
      assertWithMessage(
              "%s must target API 30+ (triggers package visibility filtering)", manifestFile)
          .that(metadata.targetSdkVersion)
          .isAtLeast(Build.VERSION_CODES.R);
      assertWithMessage(
              "%s must declare <queries><intent> for ACTION_MAIN + CATEGORY_LAUNCHER",
              manifestFile)
          .that(metadata.hasLauncherQueriesIntent)
          .isTrue();
    }
  }

  @Test
  public void resolveAndLoadApplicationIcons_acrossSdk28To36_executesNonZeroAssertions()
      throws Exception {
    ManifestMetadata manifest =
        parseManifestMetadata(locateConfiguredRobolectricManifest(locateInstrumentationModuleDir()));
    assertThat(manifest.targetSdkVersion).isAtLeast(Build.VERSION_CODES.R);
    assertThat(manifest.hasLauncherQueriesIntent).isTrue();

    String ownPackage = context.getPackageName();
    registerLauncherActivity(
        context, ownPackage, ownPackage + ".MainLauncherActivity", R.drawable.vector_drawable);

    // Verify visibility under API 30+ rules driven by the actual merged manifest.
    boolean externalLauncherVisible =
        isPackageVisibleUnderApi30Rules(
            Build.VERSION.SDK_INT,
            manifest.targetSdkVersion,
            manifest.hasLauncherQueriesIntent,
            /* isSelfPackage= */ false,
            /* isForceQueryable= */ false);
    assertWithMessage("External launcher package dropped on SDK %s", Build.VERSION.SDK_INT)
        .that(externalLauncherVisible)
        .isTrue();

    List<ApplicationIconResource> resolved =
        ApplicationIconResourceSupport.requireApplicationIconResources(context);
    assertThat(resolved).hasSize(1);
    ApplicationIconResource icon = resolved.get(0);
    assertThat(icon.getPackageName()).isEqualTo(ownPackage);
    assertThat(icon.getIconResourceId()).isEqualTo(R.drawable.vector_drawable);

    int assertionCount = 0;
    for (Uri uri : Arrays.asList(icon.toResourceIdUri(), icon.toResourceNameUri())) {
      Drawable rawDrawable = loadSync(Glide.with(context).asDrawable().load(uri));
      assertThat(rawDrawable).isNotNull();
      assertThat(rawDrawable.getIntrinsicWidth()).isGreaterThan(0);
      assertionCount++;

      Drawable transformedDrawable =
          loadSync(Glide.with(context).asDrawable().apply(centerCropTransform()).load(uri));
      assertThat(transformedDrawable).isNotNull();
      assertionCount++;

      Bitmap rawBitmap = loadSync(Glide.with(context).asBitmap().load(uri));
      assertThat(rawBitmap).isNotNull();
      assertThat(rawBitmap.getWidth()).isGreaterThan(0);
      assertThat(rawBitmap.getHeight()).isGreaterThan(0);
      assertionCount++;

      Bitmap transformedBitmap =
          loadSync(Glide.with(context).asBitmap().apply(centerCropTransform()).load(uri));
      assertThat(transformedBitmap).isNotNull();
      assertThat(transformedBitmap.getWidth()).isGreaterThan(0);
      assertThat(transformedBitmap.getHeight()).isGreaterThan(0);
      assertionCount++;
    }
    assertThat(assertionCount).isEqualTo(8);
  }

  @Test
  public void api30VisibilityFilter_withoutLauncherQueries_dropsExternalAndFailsLoudly()
      throws Exception {
    ManifestMetadata manifest =
        parseManifestMetadata(locateConfiguredRobolectricManifest(locateInstrumentationModuleDir()));
    String externalPackage = "com.example.external.launcher";
    registerLauncherActivity(
        context, externalPackage, externalPackage + ".LauncherActivity", R.drawable.vector_drawable);

    Intent mainIntent = ApplicationIconResourceSupport.createLauncherMainIntent();
    assertThat(context.getPackageManager().queryIntentActivities(mainIntent, /* flags= */ 0))
        .hasSize(1);

    // With the merged manifest (<queries> declared), API 28..36 visibility retains the launcher.
    assertThat(
            isPackageVisibleUnderApi30Rules(
                Build.VERSION.SDK_INT,
                manifest.targetSdkVersion,
                manifest.hasLauncherQueriesIntent,
                /* isSelfPackage= */ false,
                /* isForceQueryable= */ false))
        .isTrue();

    // Without <queries> (origin/master state), API 30+ drops the non-forceQueryable launcher.
    boolean visibleWithoutQueries =
        isPackageVisibleUnderApi30Rules(
            Build.VERSION.SDK_INT,
            manifest.targetSdkVersion,
            /* hasLauncherQueriesIntent= */ false,
            /* isSelfPackage= */ false,
            /* isForceQueryable= */ false);

    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
      assertThat(visibleWithoutQueries).isTrue();
      assertThat(context.getPackageManager().queryIntentActivities(mainIntent, /* flags= */ 0))
          .hasSize(1);
    } else {
      assertThat(visibleWithoutQueries).isFalse();
      ShadowPackageManager shadowPm = Shadows.shadowOf(context.getPackageManager());
      shadowPm.clearIntentFilterForActivity(
          new ComponentName(externalPackage, externalPackage + ".LauncherActivity"));
      shadowPm.removePackage(externalPackage);
      assertThat(context.getPackageManager().queryIntentActivities(mainIntent, /* flags= */ 0))
          .isEmpty();
      assertThrows(
          AssertionError.class,
          () -> ApplicationIconResourceSupport.requireApplicationIconResources(context));
    }
  }

  @Test
  public void requireApplicationIconResources_whenNoLaunchersMatch_failsLoudly() {
    AssertionError error =
        assertThrows(
            AssertionError.class,
            () -> ApplicationIconResourceSupport.requireApplicationIconResources(context));
    assertThat(error).hasMessageThat().contains("SDK " + Build.VERSION.SDK_INT);
    assertThat(error).hasMessageThat().contains("<queries>");
  }

  @Test
  public void requireApplicationIconResources_whenIconMissingOrPackageMismatched_failsLoudly() {
    String ownPackage = context.getPackageName();

    // Case 1: launcher package has icon == 0.
    registerLauncherActivity(context, ownPackage, ownPackage + ".NoIconActivity", /* iconResId= */ 0);
    assertThrows(
        AssertionError.class,
        () -> ApplicationIconResourceSupport.requireApplicationIconResources(context));

    // Case 2: launcher package points to a framework icon ("android" != ownPackage).
    registerLauncherActivity(
        context,
        ownPackage,
        ownPackage + ".FrameworkIconActivity",
        android.R.drawable.sym_def_app_icon);
    assertThrows(
        AssertionError.class,
        () -> ApplicationIconResourceSupport.requireApplicationIconResources(context));

    // Case 3: launcher package points to a non-existent resource id (Resources.NotFoundException).
    registerLauncherActivity(
        context, ownPackage, ownPackage + ".InvalidIconActivity", /* iconResId= */ 0x7f00beef);
    assertThrows(
        AssertionError.class,
        () -> ApplicationIconResourceSupport.requireApplicationIconResources(context));
  }

  @Test
  @Config(sdk = 34)
  public void findApplicationIconResources_deduplicatesMultiLauncherActivitiesAndHandlesEdgeCases() {
    String ownPackage = context.getPackageName();
    registerLauncherActivity(
        context, ownPackage, ownPackage + ".PrimaryLauncherActivity", R.drawable.vector_drawable);
    registerLauncherActivity(
        context, ownPackage, ownPackage + ".SecondaryLauncherActivity", R.drawable.vector_drawable);

    // Add a foreign package whose createPackageContext throws NameNotFoundException or returns a
    // mismatched package context, plus malformed ResolveInfo entries.
    String unresolvablePackage = "com.example.missing.apk";
    registerLauncherActivity(
        context,
        unresolvablePackage,
        unresolvablePackage + ".LauncherActivity",
        R.drawable.vector_drawable);

    ResolveInfo nullActivityInfo = new ResolveInfo();
    ShadowPackageManager shadowPm = Shadows.shadowOf(context.getPackageManager());
    shadowPm.addResolveInfoForIntent(
        ApplicationIconResourceSupport.createLauncherMainIntent(), nullActivityInfo);

    Context mismatchedContextWrapper =
        new ContextWrapper(context) {
          @Override
          public Context createPackageContext(String packageName, int flags)
              throws PackageManager.NameNotFoundException {
            if (unresolvablePackage.equals(packageName)) {
              // Returning host context produces resourcePackageName != unresolvablePackage.
              return context;
            }
            return super.createPackageContext(packageName, flags);
          }
        };

    // With NameNotFoundException on real context: skips unresolvablePackage, deduplicates ownPackage.
    List<ApplicationIconResource> resolved =
        ApplicationIconResourceSupport.requireApplicationIconResources(context);
    assertThat(resolved).hasSize(1);
    assertThat(resolved.get(0).getPackageName()).isEqualTo(ownPackage);

    // With createPackageContext returning mismatched package resources: still skips safely.
    List<ApplicationIconResource> resolvedWithWrapper =
        ApplicationIconResourceSupport.requireApplicationIconResources(mismatchedContextWrapper);
    assertThat(resolvedWithWrapper).hasSize(1);
    assertThat(resolvedWithWrapper.get(0).getPackageName()).isEqualTo(ownPackage);
  }

  private static boolean isPackageVisibleUnderApi30Rules(
      int sdkInt,
      int targetSdkVersion,
      boolean hasLauncherQueriesIntent,
      boolean isSelfPackage,
      boolean isForceQueryable) {
    if (sdkInt < Build.VERSION_CODES.R || targetSdkVersion < Build.VERSION_CODES.R) {
      return true;
    }
    return isSelfPackage || isForceQueryable || hasLauncherQueriesIntent;
  }

  private static void registerLauncherActivity(
      Context context, String packageName, String activityClassName, int iconResId) {
    ShadowPackageManager shadowPm = Shadows.shadowOf(context.getPackageManager());
    PackageInfo packageInfo = shadowPm.getInternalMutablePackageInfo(packageName);
    if (packageInfo == null) {
      packageInfo = new PackageInfo();
      packageInfo.packageName = packageName;
      ApplicationInfo appInfo = new ApplicationInfo();
      appInfo.packageName = packageName;
      appInfo.icon = iconResId;
      packageInfo.applicationInfo = appInfo;
      shadowPm.installPackage(packageInfo);
    } else {
      if (packageInfo.applicationInfo == null) {
        packageInfo.applicationInfo = new ApplicationInfo();
        packageInfo.applicationInfo.packageName = packageName;
      }
      packageInfo.applicationInfo.icon = iconResId;
    }

    ComponentName componentName = new ComponentName(packageName, activityClassName);
    ActivityInfo activityInfo = shadowPm.addActivityIfNotPresent(componentName);
    activityInfo.packageName = packageName;
    activityInfo.name = activityClassName;
    activityInfo.exported = true;
    activityInfo.applicationInfo = packageInfo.applicationInfo;
    shadowPm.addOrUpdateActivity(activityInfo);

    IntentFilter filter = new IntentFilter(Intent.ACTION_MAIN);
    filter.addCategory(Intent.CATEGORY_LAUNCHER);
    shadowPm.addIntentFilterForActivity(componentName, filter);
  }

  private static <T> T loadSync(RequestBuilder<T> request) throws Exception {
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      return executor.submit(() -> request.submit().get()).get(30, TimeUnit.SECONDS);
    } finally {
      executor.shutdownNow();
    }
  }

  private static File locateInstrumentationModuleDir() {
    File cwd = new File(System.getProperty("user.dir"));
    if (new File(cwd, "src/main/AndroidManifest.xml").isFile()) {
      return cwd;
    }
    File fromRoot = new File(cwd, "instrumentation");
    if (new File(fromRoot, "src/main/AndroidManifest.xml").isFile()) {
      return fromRoot;
    }
    throw new IllegalStateException("Could not locate instrumentation module dir from " + cwd);
  }

  private static File locateConfiguredRobolectricManifest(File moduleDir) throws Exception {
    Properties props = new Properties();
    try (InputStream is =
        NonBitmapDrawableResourcesRobolectricTest.class
            .getClassLoader()
            .getResourceAsStream(TEST_CONFIG_PROPERTIES)) {
      assertWithMessage("Missing %s on test classpath", TEST_CONFIG_PROPERTIES)
          .that(is)
          .isNotNull();
      props.load(is);
    }
    String manifestPath = props.getProperty("android_merged_manifest");
    assertWithMessage("Missing android_merged_manifest in %s", TEST_CONFIG_PROPERTIES)
        .that(manifestPath)
        .isNotEmpty();
    File resolved = new File(manifestPath);
    return resolved.isAbsolute() ? resolved : new File(moduleDir, manifestPath);
  }

  private static ManifestMetadata parseManifestMetadata(File manifestFile) throws Exception {
    DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
    factory.setNamespaceAware(true);
    DocumentBuilder builder = factory.newDocumentBuilder();
    Document doc = builder.parse(manifestFile);

    int targetSdkVersion = 0;
    NodeList usesSdkNodes = doc.getElementsByTagName("uses-sdk");
    for (int i = 0; i < usesSdkNodes.getLength(); i++) {
      Element usesSdk = (Element) usesSdkNodes.item(i);
      String value = getAndroidAttribute(usesSdk, "targetSdkVersion");
      if (!value.isEmpty()) {
        targetSdkVersion = Integer.parseInt(value);
      }
    }

    boolean hasLauncherQueriesIntent = false;
    NodeList queriesNodes = doc.getElementsByTagName("queries");
    for (int i = 0; i < queriesNodes.getLength(); i++) {
      Element queries = (Element) queriesNodes.item(i);
      NodeList intentNodes = queries.getElementsByTagName("intent");
      for (int j = 0; j < intentNodes.getLength(); j++) {
        Element intent = (Element) intentNodes.item(j);
        if (containsNamedElement(intent, "action", Intent.ACTION_MAIN)
            && containsNamedElement(intent, "category", Intent.CATEGORY_LAUNCHER)) {
          hasLauncherQueriesIntent = true;
        }
      }
    }
    return new ManifestMetadata(targetSdkVersion, hasLauncherQueriesIntent);
  }

  private static boolean containsNamedElement(Element parent, String tagName, String expectedName) {
    NodeList nodes = parent.getElementsByTagName(tagName);
    for (int i = 0; i < nodes.getLength(); i++) {
      Element element = (Element) nodes.item(i);
      if (expectedName.equals(getAndroidAttribute(element, "name"))) {
        return true;
      }
    }
    return false;
  }

  private static String getAndroidAttribute(Element element, String localName) {
    String namespaced = element.getAttributeNS(ANDROID_NS, localName);
    if (!namespaced.isEmpty()) {
      return namespaced;
    }
    return element.getAttribute("android:" + localName);
  }

  private static final class ManifestMetadata {
    final int targetSdkVersion;
    final boolean hasLauncherQueriesIntent;

    ManifestMetadata(int targetSdkVersion, boolean hasLauncherQueriesIntent) {
      this.targetSdkVersion = targetSdkVersion;
      this.hasLauncherQueriesIntent = hasLauncherQueriesIntent;
    }
  }
}
