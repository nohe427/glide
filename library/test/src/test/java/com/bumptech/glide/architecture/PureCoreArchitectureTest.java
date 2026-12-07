package com.bumptech.glide.architecture;

import static com.google.common.truth.Truth.assertWithMessage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * Pure-JVM ArchUnit boundary guardrails for Glide's Phase 1 KMP extraction target packages.
 *
 * <p>Enforces zero unapproved {@code android.*}, {@code androidx.*} (excluding {@code
 * androidx.annotation.*}), and {@code java.io.File} dependencies in pure core packages. Existing
 * platform-coupled classes are explicitly allowlisted so any new leak fails CI immediately, and
 * allowlists are strictly checked for tightness so entries must be removed as Phase 1/2 decouples
 * them.
 */
@RunWith(JUnit4.class)
public final class PureCoreArchitectureTest {

  private static final String[] PURE_CORE_PACKAGES = {
    "com.bumptech.glide.util.pool",
    "com.bumptech.glide.signature",
    "com.bumptech.glide.provider",
    "com.bumptech.glide.load.engine.cache",
    "com.bumptech.glide.load.engine.bitmap_recycle",
    "com.bumptech.glide.util",
  };

  /**
   * Top-level classes in pure-core packages that currently depend on {@code android.*} APIs.
   *
   * <p>Burn down toward empty as Phase 1 (#10-#13) and Phase 2 decouple pure core from Android.
   */
  private static final Set<String> ALLOWLISTED_ANDROID_DEPENDENCIES =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  // signature (Android-specific Key implementations)
                  "com.bumptech.glide.signature.AndroidResourceSignature",
                  "com.bumptech.glide.signature.ApplicationVersionSignature",
                  // load.engine.cache
                  "com.bumptech.glide.load.engine.cache.ExternalCacheDiskCacheFactory",
                  "com.bumptech.glide.load.engine.cache.ExternalPreferredCacheDiskCacheFactory",
                  "com.bumptech.glide.load.engine.cache.InternalCacheDiskCacheFactory",
                  "com.bumptech.glide.load.engine.cache.MemorySizeCalculator",
                  // load.engine.bitmap_recycle
                  "com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool",
                  "com.bumptech.glide.load.engine.bitmap_recycle.BitmapPoolAdapter",
                  "com.bumptech.glide.load.engine.bitmap_recycle.LruBitmapPool",
                  "com.bumptech.glide.load.engine.bitmap_recycle.LruPoolStrategy",
                  "com.bumptech.glide.load.engine.bitmap_recycle.SizeConfigStrategy",
                  "com.bumptech.glide.load.engine.bitmap_recycle.SizeStrategy",
                  // util
                  "com.bumptech.glide.util.Util",
                  "com.bumptech.glide.util.ViewPreloadSizeProvider")));

  /**
   * Top-level classes in pure-core packages that currently depend on {@code androidx.*} APIs
   * outside {@code androidx.annotation.*}.
   */
  private static final Set<String> ALLOWLISTED_ANDROIDX_DEPENDENCIES =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  // util.pool
                  "com.bumptech.glide.util.pool.FactoryPools",
                  // provider
                  "com.bumptech.glide.provider.LoadPathCache",
                  "com.bumptech.glide.provider.ModelToResourceClassCache",
                  // util
                  "com.bumptech.glide.util.CachedHashCodeArrayMap")));

  /**
   * Top-level classes in pure-core packages that currently depend on {@code java.io.File}.
   */
  private static final Set<String> ALLOWLISTED_JAVA_IO_FILE_DEPENDENCIES =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  // load.engine.cache
                  "com.bumptech.glide.load.engine.cache.DiskCache",
                  "com.bumptech.glide.load.engine.cache.DiskCacheAdapter",
                  "com.bumptech.glide.load.engine.cache.DiskLruCacheFactory",
                  "com.bumptech.glide.load.engine.cache.DiskLruCacheWrapper",
                  "com.bumptech.glide.load.engine.cache.ExternalCacheDiskCacheFactory",
                  "com.bumptech.glide.load.engine.cache.ExternalPreferredCacheDiskCacheFactory",
                  "com.bumptech.glide.load.engine.cache.InternalCacheDiskCacheFactory",
                  // util
                  "com.bumptech.glide.util.ByteBufferUtil")));

  private static final String[] PLATFORM_DECOUPLED_PACKAGES = {
    "com.bumptech.glide",
    "com.bumptech.glide.load",
    "com.bumptech.glide.load.data",
    "com.bumptech.glide.load.engine",
    "com.bumptech.glide.load.engine.bitmap_recycle",
    "com.bumptech.glide.load.engine.cache",
    "com.bumptech.glide.load.engine.executor",
    "com.bumptech.glide.load.model",
    "com.bumptech.glide.load.model.stream",
    "com.bumptech.glide.load.resource.bitmap",
    "com.bumptech.glide.load.resource.gif",
    "com.bumptech.glide.manager",
    "com.bumptech.glide.util",
    "com.bumptech.glide.util.pool",
  };

  private static final Set<String> NO_ANDROID_LOG_CLASSES =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  "com.bumptech.glide.load.engine.ActiveResources",
                  "com.bumptech.glide.load.engine.DecodeJob",
                  "com.bumptech.glide.load.engine.DecodePath",
                  "com.bumptech.glide.load.engine.DecodePlatformPolicy",
                  "com.bumptech.glide.load.engine.Engine",
                  "com.bumptech.glide.load.engine.EngineCacheHitLogger",
                  "com.bumptech.glide.load.engine.SourceGenerator",
                  "com.bumptech.glide.load.engine.GlideException",
                  "com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool",
                  "com.bumptech.glide.load.engine.cache.DiskLruCacheWrapper",
                  "com.bumptech.glide.load.engine.executor.GlideExecutor",
                  "com.bumptech.glide.load.data.HttpUrlFetcher",
                  "com.bumptech.glide.load.model.StreamEncoder",
                  "com.bumptech.glide.load.resource.bitmap.DefaultImageHeaderParser",
                  "com.bumptech.glide.load.resource.gif.StreamGifDecoder",
                  "com.bumptech.glide.manager.RequestTracker",
                  "com.bumptech.glide.util.ContentLengthInputStream",
                  "com.bumptech.glide.util.Util",
                  "com.bumptech.glide.util.pool.FactoryPools")));

  private static final Set<String> ENGINE_DECOUPLED_CLASSES =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  "com.bumptech.glide.load.engine.ActiveResources",
                  "com.bumptech.glide.load.engine.DecodeJob",
                  "com.bumptech.glide.load.engine.DecodePlatformPolicy",
                  "com.bumptech.glide.load.engine.Engine",
                  "com.bumptech.glide.load.engine.EngineCacheHitLogger",
                  "com.bumptech.glide.load.engine.executor.GlideExecutor")));

  private static final Set<String> NO_TEXT_UTILS_CLASSES =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  "com.bumptech.glide.util.Preconditions",
                  "com.bumptech.glide.util.ContentLengthInputStream",
                  "com.bumptech.glide.load.data.HttpUrlFetcher",
                  "com.bumptech.glide.load.model.LazyHeaders",
                  "com.bumptech.glide.load.model.stream.BaseGlideUrlLoader",
                  "com.bumptech.glide.load.model.GlideUrl",
                  "com.bumptech.glide.load.engine.executor.GlideExecutor")));

  private static final Set<String> NO_HANDLER_LOOPER_CLASSES =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  "com.bumptech.glide.load.engine.ResourceRecycler",
                  "com.bumptech.glide.util.Util")));

  private static final Set<String> NO_ANDROIDX_POOLS_CLASSES =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  "com.bumptech.glide.Registry",
                  "com.bumptech.glide.load.engine.Engine",
                  "com.bumptech.glide.load.engine.DecodeJob",
                  "com.bumptech.glide.load.engine.EngineJob",
                  "com.bumptech.glide.load.engine.LockedResource",
                  "com.bumptech.glide.load.engine.cache.SafeKeyGenerator",
                  "com.bumptech.glide.load.model.MultiModelLoader",
                  "com.bumptech.glide.util.pool.GlidePool",
                  "com.bumptech.glide.util.pool.SimpleGlidePool",
                  "com.bumptech.glide.util.pool.SynchronizedGlidePool")));

  private static final Set<String> TRANSFORMATION_SPI_CLASSES =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  "com.bumptech.glide.load.ContextFreeTransformation",
                  "com.bumptech.glide.load.ContextFreeTransformations",
                  "com.bumptech.glide.load.TransformServices")));

  private static final Set<String> URI_ENCODING_PURE_CLASSES =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  "com.bumptech.glide.load.model.GlideUrl",
                  "com.bumptech.glide.util.UriEncoder")));

  private static final String DEPRECATED_LIFECYCLE_EVENT_ANNOTATION =
      "androidx.lifecycle.On" + "LifecycleEvent";

  private static JavaClasses pureCoreClasses;
  private static JavaClasses platformDecoupledClasses;
  private static JavaClasses glideCoreClasses;

  @BeforeClass
  public static void importPureCoreClasses() {
    ImportOption excludeAndroidTestFixtures =
        location ->
            !location.contains("UnitTest")
                && !location.contains("/library/test/")
                && !location.contains("/testutil/")
                && !location.contains("/mocks/");
    pureCoreClasses =
        new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .withImportOption(excludeAndroidTestFixtures)
            .importPackages(PURE_CORE_PACKAGES);
    assertWithMessage("ArchUnit must import real classes from Glide pure-core packages")
        .that(pureCoreClasses.size())
        .isGreaterThan(30);

    platformDecoupledClasses =
        new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .withImportOption(excludeAndroidTestFixtures)
            .importPackages(PLATFORM_DECOUPLED_PACKAGES);
    glideCoreClasses =
        new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .withImportOption(excludeAndroidTestFixtures)
            .importPackages("com.bumptech.glide.core..");
    assertWithMessage("ArchUnit must import real classes from :glide-core")
        .that(glideCoreClasses.size())
        .isGreaterThan(20);
    assertAllTopLevelClassesPresent(platformDecoupledClasses, NO_ANDROID_LOG_CLASSES);
    assertAllTopLevelClassesPresent(platformDecoupledClasses, ENGINE_DECOUPLED_CLASSES);
    assertAllTopLevelClassesPresent(platformDecoupledClasses, NO_TEXT_UTILS_CLASSES);
    assertAllTopLevelClassesPresent(platformDecoupledClasses, NO_HANDLER_LOOPER_CLASSES);
    assertAllTopLevelClassesPresent(platformDecoupledClasses, NO_ANDROIDX_POOLS_CLASSES);
    assertAllTopLevelClassesPresent(platformDecoupledClasses, TRANSFORMATION_SPI_CLASSES);
    assertAllTopLevelClassesPresent(platformDecoupledClasses, URI_ENCODING_PURE_CLASSES);
    assertAllTopLevelClassesPresent(
        platformDecoupledClasses,
        Collections.singleton("com.bumptech.glide.manager.LifecycleLifecycle"));
  }

  @Test
  public void pureCorePackages_mustNotIntroduceNewAndroidDependencies() {
    noClasses()
        .that(notInTopLevelAllowlist(ALLOWLISTED_ANDROID_DEPENDENCIES))
        .should()
        .dependOnClassesThat()
        .resideInAPackage("android..")
        .allowEmptyShould(false)
        .because(
            "Pure-core KMP extraction packages must not introduce new android.* dependencies.")
        .check(pureCoreClasses);
  }

  @Test
  public void pureCorePackages_mustNotIntroduceNewNonAnnotationAndroidxDependencies() {
    noClasses()
        .that(notInTopLevelAllowlist(ALLOWLISTED_ANDROIDX_DEPENDENCIES))
        .should()
        .dependOnClassesThat(nonAnnotationAndroidxPackage())
        .allowEmptyShould(false)
        .because(
            "Pure-core KMP extraction packages must not introduce new androidx.* dependencies"
                + " outside androidx.annotation.*.")
        .check(pureCoreClasses);
  }

  @Test
  public void pureCorePackages_mustNotIntroduceNewJavaIoFileDependencies() {
    noClasses()
        .that(notInTopLevelAllowlist(ALLOWLISTED_JAVA_IO_FILE_DEPENDENCIES))
        .should()
        .dependOnClassesThat()
        .haveFullyQualifiedName("java.io.File")
        .allowEmptyShould(false)
        .because(
            "Pure-core KMP extraction packages must not introduce new java.io.File dependencies.")
        .check(pureCoreClasses);
  }

  @Test
  public void allowlists_mustRemainTightWithNoStaleEntries() {
    assertAllowlistIsTight(
        "ALLOWLISTED_ANDROID_DEPENDENCIES",
        ALLOWLISTED_ANDROID_DEPENDENCIES,
        target -> target.getPackageName().equals("android")
            || target.getPackageName().startsWith("android."));

    assertAllowlistIsTight(
        "ALLOWLISTED_ANDROIDX_DEPENDENCIES",
        ALLOWLISTED_ANDROIDX_DEPENDENCIES,
        target ->
            (target.getPackageName().equals("androidx")
                    || target.getPackageName().startsWith("androidx."))
                && !target.getPackageName().equals("androidx.annotation")
                && !target.getPackageName().startsWith("androidx.annotation."));

    assertAllowlistIsTight(
        "ALLOWLISTED_JAVA_IO_FILE_DEPENDENCIES",
        ALLOWLISTED_JAVA_IO_FILE_DEPENDENCIES,
        target -> target.getName().equals("java.io.File"));
  }

  @Test
  public void migratedCoreClasses_mustNotDependOnAndroidUtilLog() {
    noClasses()
        .that(inTopLevelSet(NO_ANDROID_LOG_CLASSES))
        .should()
        .dependOnClassesThat()
        .haveFullyQualifiedName("android.util.Log")
        .allowEmptyShould(false)
        .because("Migrated core classes must route logging through GlideLogger.")
        .check(platformDecoupledClasses);
  }

  @Test
  public void migratedCoreClasses_mustNotDependOnAndroidTextUtils() {
    noClasses()
        .that(inTopLevelSet(NO_TEXT_UTILS_CLASSES))
        .should()
        .dependOnClassesThat()
        .haveFullyQualifiedName("android.text.TextUtils")
        .allowEmptyShould(false)
        .because("Migrated core classes must use pure Java string checks instead of TextUtils.")
        .check(platformDecoupledClasses);
  }

  @Test
  public void logTime_mustNotDependOnSystemClock() {
    noClasses()
        .that(inTopLevelSet(Collections.singleton("com.bumptech.glide.util.LogTime")))
        .should()
        .dependOnClassesThat()
        .haveFullyQualifiedName("android.os.SystemClock")
        .allowEmptyShould(false)
        .because("LogTime must delegate to MonotonicClock instead of android.os.SystemClock.")
        .check(pureCoreClasses);
  }

  @Test
  public void glideTrace_mustNotDependOnAndroidxTrace() {
    noClasses()
        .that(inTopLevelSet(Collections.singleton("com.bumptech.glide.util.pool.GlideTrace")))
        .should()
        .dependOnClassesThat()
        .haveFullyQualifiedName("androidx.tracing.Trace")
        .allowEmptyShould(false)
        .because("GlideTrace must delegate to GlideTracer instead of androidx.tracing.Trace.")
        .check(pureCoreClasses);
  }

  @Test
  public void resourceRecyclerAndUtil_mustNotDependOnHandlerOrLooper() {
    noClasses()
        .that(inTopLevelSet(NO_HANDLER_LOOPER_CLASSES))
        .should()
        .dependOnClassesThat()
        .haveNameMatching("android\\.os\\.(Handler|Looper|Message)")
        .allowEmptyShould(false)
        .because(
            "ResourceRecycler and Util must delegate main-thread dispatch to MainThreadDispatcher.")
        .check(platformDecoupledClasses);
  }

  @Test
  public void util_mustNotDependOnAndroidOsBuild() {
    noClasses()
        .that(inTopLevelSet(Collections.singleton("com.bumptech.glide.util.Util")))
        .should()
        .dependOnClassesThat()
        .haveFullyQualifiedName("android.os.Build")
        .allowEmptyShould(false)
        .because(
            "Util must delegate memory tracking logging to AndroidBitmapMemoryLogger instead of"
                + " referencing android.os.Build.")
        .check(pureCoreClasses);
  }

  @Test
  public void migratedPoolClasses_mustNotDependOnAndroidxPools() {
    noClasses()
        .that(inTopLevelSet(NO_ANDROIDX_POOLS_CLASSES))
        .should()
        .dependOnClassesThat()
        .haveNameMatching("androidx\\.core\\.util\\.Pools(\\$.*)?")
        .allowEmptyShould(false)
        .because(
            "Migrated core pool classes must use GlidePool instead of androidx.core.util.Pools.")
        .check(platformDecoupledClasses);
  }

  @Test
  public void engineCoreClasses_mustNotDependOnAndroidRuntimeApis() {
    noClasses()
        .that(inTopLevelSet(ENGINE_DECOUPLED_CLASSES))
        .should()
        .dependOnClassesThat()
        .resideInAPackage("android..")
        .allowEmptyShould(false)
        .because(
            "Engine, DecodeJob, ActiveResources, GlideExecutor, and their SPI facades must not"
                + " depend directly on android.* APIs (Log, Process, StrictMode, Build, Bitmap,"
                + " BitmapDrawable).")
        .check(platformDecoupledClasses);
  }

  @Test
  public void transformationSpiClasses_mustNotDependOnAndroidRuntimeApis() {
    noClasses()
        .that(inTopLevelSet(TRANSFORMATION_SPI_CLASSES))
        .should()
        .dependOnClassesThat()
        .resideInAPackage("android..")
        .allowEmptyShould(false)
        .because(
            "Transformation SPI classes (TransformServices, ContextFreeTransformation,"
                + " ContextFreeTransformations) must remain pure-JVM safe without android.*"
                + " dependencies.")
        .check(platformDecoupledClasses);

    noClasses()
        .that(inTopLevelSet(TRANSFORMATION_SPI_CLASSES))
        .should()
        .dependOnClassesThat(nonAnnotationAndroidxPackage())
        .allowEmptyShould(false)
        .because(
            "Transformation SPI classes must not depend on androidx.* APIs outside"
                + " androidx.annotation.*.")
        .check(platformDecoupledClasses);
  }

  @Test
  public void glideUrlAndUriEncoder_mustNotDependOnAndroidOrNonAnnotationAndroidxApis() {
    noClasses()
        .that(inTopLevelSet(URI_ENCODING_PURE_CLASSES))
        .should()
        .dependOnClassesThat()
        .resideInAPackage("android..")
        .allowEmptyShould(false)
        .because(
            "GlideUrl and UriEncoder must remain pure-JVM safe without android.* dependencies"
                + " (such as android.net.Uri or android.text.TextUtils).")
        .check(platformDecoupledClasses);

    noClasses()
        .that(inTopLevelSet(URI_ENCODING_PURE_CLASSES))
        .should()
        .dependOnClassesThat(nonAnnotationAndroidxPackage())
        .allowEmptyShould(false)
        .because(
            "GlideUrl and UriEncoder must not depend on androidx.* APIs outside"
                + " androidx.annotation.*.")
        .check(platformDecoupledClasses);
  }

  @Test
  public void libraryClasses_mustNotDependOnDeprecatedLifecycleEventAnnotation() {
    noClasses()
        .should()
        .dependOnClassesThat()
        .haveFullyQualifiedName(DEPRECATED_LIFECYCLE_EVENT_ANNOTATION)
        .allowEmptyShould(false)
        .because(
            "Glide lifecycle observers must implement androidx.lifecycle.DefaultLifecycleObserver"
                + " instead of using deprecated reflection-based lifecycle annotations.")
        .check(platformDecoupledClasses);
  }

  @Test
  public void glideCore_mustNotDependOnLibraryIntegrationComposeOrAccompanist() {
    noClasses()
        .should()
        .dependOnClassesThat(forbiddenGlideComposeOrLibraryPackage())
        .allowEmptyShould(false)
        .because(
            ":glide-core must remain strictly isolated from :library, :glide-compose,"
                + " :integration.*, org.jetbrains.androidx.lifecycle, and Accompanist.")
        .check(glideCoreClasses);
  }

  @Test
  public void libraryClasses_mustNotDependOnGlideComposeIntegrationOrAccompanist() {
    noClasses()
        .should()
        .dependOnClassesThat(forbiddenComposeIntegrationOrAccompanistPackage())
        .allowEmptyShould(false)
        .because(
            ":library must not depend on :glide-compose, :integration.*,"
                + " org.jetbrains.androidx.lifecycle, or Accompanist.")
        .check(platformDecoupledClasses);
  }

  private interface TargetPredicate {
    boolean matches(JavaClass target);
  }

  private static void assertAllTopLevelClassesPresent(
      JavaClasses importedClasses, Set<String> expectedTopLevelClasses) {
    Set<String> present = new HashSet<>();
    for (JavaClass javaClass : importedClasses) {
      present.add(topLevelName(javaClass));
    }
    Set<String> missing = new HashSet<>(expectedTopLevelClasses);
    missing.removeAll(present);
    assertWithMessage("Expected ArchUnit to import all guarded classes").that(missing).isEmpty();
  }

  private static void assertAllowlistIsTight(
      String allowlistName, Set<String> allowlist, TargetPredicate targetPredicate) {
    Set<String> observedTopLevelClasses = new HashSet<>();
    for (JavaClass javaClass : pureCoreClasses) {
      String topLevel = topLevelName(javaClass);
      if (!allowlist.contains(topLevel)) {
        continue;
      }
      for (Dependency dep : javaClass.getDirectDependenciesFromSelf()) {
        if (targetPredicate.matches(dep.getTargetClass())) {
          observedTopLevelClasses.add(topLevel);
          break;
        }
      }
    }
    Set<String> stale = new HashSet<>(allowlist);
    stale.removeAll(observedTopLevelClasses);
    assertWithMessage(
            allowlistName
                + " contains stale entries that no longer have matching dependencies."
                + " Remove them to ratchet down the boundary!")
        .that(stale)
        .isEmpty();
  }

  private static DescribedPredicate<JavaClass> inTopLevelSet(final Set<String> targetClasses) {
    return new DescribedPredicate<JavaClass>("in guarded set of " + targetClasses.size() + " classes") {
      @Override
      public boolean test(JavaClass input) {
        return targetClasses.contains(topLevelName(input));
      }
    };
  }

  private static DescribedPredicate<JavaClass> notInTopLevelAllowlist(
      final Set<String> allowlist) {
    return new DescribedPredicate<JavaClass>("not in allowlist " + allowlist.size() + " classes") {
      @Override
      public boolean test(JavaClass input) {
        return !allowlist.contains(topLevelName(input));
      }
    };
  }

  private static DescribedPredicate<JavaClass> nonAnnotationAndroidxPackage() {
    return new DescribedPredicate<JavaClass>("reside in androidx.. excluding androidx.annotation..") {
      @Override
      public boolean test(JavaClass input) {
        String pkg = input.getPackageName();
        boolean isAndroidx = pkg.equals("androidx") || pkg.startsWith("androidx.");
        boolean isAnnotation =
            pkg.equals("androidx.annotation") || pkg.startsWith("androidx.annotation.");
        return isAndroidx && !isAnnotation;
      }
    };
  }

  private static DescribedPredicate<JavaClass> forbiddenComposeIntegrationOrAccompanistPackage() {
    return new DescribedPredicate<JavaClass>(
        "reside in :glide-compose, :integration.*, org.jetbrains.androidx.lifecycle, or"
            + " Accompanist") {
      @Override
      public boolean test(JavaClass input) {
        String pkg = input.getPackageName();
        return isPackageOrSubpackage(pkg, "com.bumptech.glide.compose")
            || isPackageOrSubpackage(pkg, "com.bumptech.glide.integration")
            || isPackageOrSubpackage(pkg, "com.google.accompanist")
            || isPackageOrSubpackage(pkg, "org.jetbrains.androidx.lifecycle");
      }
    };
  }

  private static DescribedPredicate<JavaClass> forbiddenGlideComposeOrLibraryPackage() {
    return new DescribedPredicate<JavaClass>(
        "reside in :library, :glide-compose, :integration.*, org.jetbrains.androidx.lifecycle,"
            + " or Accompanist") {
      @Override
      public boolean test(JavaClass input) {
        String pkg = input.getPackageName();
        boolean isLibraryRootOrSubpkg =
            pkg.equals("com.bumptech.glide")
                || isPackageOrSubpackage(pkg, "com.bumptech.glide.load")
                || isPackageOrSubpackage(pkg, "com.bumptech.glide.manager")
                || isPackageOrSubpackage(pkg, "com.bumptech.glide.module")
                || isPackageOrSubpackage(pkg, "com.bumptech.glide.request");
        return isLibraryRootOrSubpkg
            || isPackageOrSubpackage(pkg, "com.bumptech.glide.compose")
            || isPackageOrSubpackage(pkg, "com.bumptech.glide.integration")
            || isPackageOrSubpackage(pkg, "com.google.accompanist")
            || isPackageOrSubpackage(pkg, "org.jetbrains.androidx.lifecycle");
      }
    };
  }

  private static boolean isPackageOrSubpackage(String pkg, String prefix) {
    return pkg.equals(prefix) || pkg.startsWith(prefix + ".");
  }

  private static String topLevelName(JavaClass javaClass) {
    String name = javaClass.getName();
    int dollarIdx = name.indexOf('$');
    return dollarIdx >= 0 ? name.substring(0, dollarIdx) : name;
  }
}
