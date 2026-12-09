package com.bumptech.glide.test;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageManager.NameNotFoundException;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Shared package-icon resolution helpers for {@code NonBitmapDrawableResourcesTest} and Robolectric
 * regression tests so both exercise identical launcher discovery, resource-package matching, URI
 * construction, and fail-loudly non-empty enforcement.
 */
public final class ApplicationIconResourceSupport {

  private ApplicationIconResourceSupport() {
    // Utility class.
  }

  /** Immutable metadata describing a launcher package's resolvable application icon resource. */
  public static final class ApplicationIconResource {
    private final String packageName;
    private final int iconResourceId;
    private final String resourceTypeName;
    private final String resourceEntryName;

    public ApplicationIconResource(
        @NonNull String packageName,
        int iconResourceId,
        @NonNull String resourceTypeName,
        @NonNull String resourceEntryName) {
      this.packageName = packageName;
      this.iconResourceId = iconResourceId;
      this.resourceTypeName = resourceTypeName;
      this.resourceEntryName = resourceEntryName;
    }

    @NonNull
    public String getPackageName() {
      return packageName;
    }

    public int getIconResourceId() {
      return iconResourceId;
    }

    @NonNull
    public String getResourceTypeName() {
      return resourceTypeName;
    }

    @NonNull
    public String getResourceEntryName() {
      return resourceEntryName;
    }

    @NonNull
    public Uri toResourceIdUri() {
      return new Uri.Builder()
          .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
          .authority(packageName)
          .path(String.valueOf(iconResourceId))
          .build();
    }

    @NonNull
    public Uri toResourceNameUri() {
      return new Uri.Builder()
          .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
          .authority(packageName)
          .appendPath(resourceTypeName)
          .appendPath(resourceEntryName)
          .build();
    }

    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof ApplicationIconResource)) {
        return false;
      }
      ApplicationIconResource that = (ApplicationIconResource) other;
      return iconResourceId == that.iconResourceId
          && packageName.equals(that.packageName)
          && resourceTypeName.equals(that.resourceTypeName)
          && resourceEntryName.equals(that.resourceEntryName);
    }

    @Override
    public int hashCode() {
      return Objects.hash(packageName, iconResourceId, resourceTypeName, resourceEntryName);
    }

    @NonNull
    @Override
    public String toString() {
      return "ApplicationIconResource{"
          + "packageName='"
          + packageName
          + '\''
          + ", iconResourceId="
          + iconResourceId
          + ", resourceTypeName='"
          + resourceTypeName
          + '\''
          + ", resourceEntryName='"
          + resourceEntryName
          + '\''
          + '}';
    }
  }

  @NonNull
  public static Intent createLauncherMainIntent() {
    Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
    mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
    return mainIntent;
  }

  /**
   * Resolves all visible launcher packages with an application icon whose resource package matches
   * the application package name. Returns an empty list if none match.
   */
  @NonNull
  public static List<ApplicationIconResource> findApplicationIconResources(
      @NonNull Context context) {
    PackageManager packageManager = context.getPackageManager();
    if (packageManager == null) {
      return Collections.emptyList();
    }
    List<ResolveInfo> pkgAppsList =
        packageManager.queryIntentActivities(createLauncherMainIntent(), /* flags= */ 0);
    if (pkgAppsList == null || pkgAppsList.isEmpty()) {
      return Collections.emptyList();
    }

    String ownPackageName = context.getPackageName();
    Set<String> seenPackages = new HashSet<>();
    List<ApplicationIconResource> result = new ArrayList<>();
    for (ResolveInfo info : pkgAppsList) {
      if (info == null || info.activityInfo == null) {
        continue;
      }
      String packageName = info.activityInfo.packageName;
      if (TextUtils.isEmpty(packageName) || !seenPackages.add(packageName)) {
        continue;
      }
      int iconResourceId =
          getApplicationIconResourceId(
              packageManager, packageName, info.activityInfo.applicationInfo);
      if (iconResourceId == 0) {
        continue;
      }
      ApplicationIconResource resolved =
          resolvePackageIconResource(context, ownPackageName, packageName, iconResourceId);
      if (resolved != null) {
        result.add(resolved);
      }
    }
    return Collections.unmodifiableList(result);
  }

  /**
   * Resolves launcher application icon resources and throws an {@link AssertionError} if empty so
   * tests never silently pass with 0 assertions when package visibility filtering hides launchers.
   */
  @NonNull
  public static List<ApplicationIconResource> requireApplicationIconResources(
      @NonNull Context context) {
    List<ApplicationIconResource> result = findApplicationIconResources(context);
    if (result.isEmpty()) {
      ApplicationInfo appInfo = context.getApplicationInfo();
      int targetSdkVersion = appInfo != null ? appInfo.targetSdkVersion : 0;
      throw new AssertionError(
          "Expected at least one launcher package with a matching application icon resource on "
              + "SDK "
              + Build.VERSION.SDK_INT
              + " (targetSdk="
              + targetSdkVersion
              + "), but found 0. Verify AndroidManifest.xml declares <queries> for "
              + Intent.ACTION_MAIN
              + " / "
              + Intent.CATEGORY_LAUNCHER
              + ".");
    }
    return result;
  }

  private static int getApplicationIconResourceId(
      PackageManager packageManager,
      String packageName,
      @Nullable ApplicationInfo fallbackApplicationInfo) {
    try {
      PackageInfo packageInfo = packageManager.getPackageInfo(packageName, /* flags= */ 0);
      if (packageInfo != null && packageInfo.applicationInfo != null) {
        return packageInfo.applicationInfo.icon;
      }
    } catch (NameNotFoundException e) {
      return 0;
    }
    return fallbackApplicationInfo != null ? fallbackApplicationInfo.icon : 0;
  }

  /**
   * Resolves the icon resource only when its {@link Resources#getResourcePackageName(int)} matches
   * {@code packageName}. When the application package name and resource package name differ (for
   * example, legacy Calendar apps where the application package is {@code
   * com.google.android.calendar} while the icon resource package is {@code com.android.calendar}),
   * a standard {@code android.resource://<package>/<type>/<name>} URI cannot both obtain the
   * package context and resolve the resource id, so such packages are skipped.
   */
  @Nullable
  private static ApplicationIconResource resolvePackageIconResource(
      Context context, @Nullable String ownPackageName, String packageName, int iconResourceId) {
    Resources resources = getResourcesForPackage(context, ownPackageName, packageName);
    if (resources == null) {
      return null;
    }
    try {
      String resourcePackageName = resources.getResourcePackageName(iconResourceId);
      if (!packageName.equals(resourcePackageName)) {
        return null;
      }
      String resourceTypeName = resources.getResourceTypeName(iconResourceId);
      String resourceEntryName = resources.getResourceEntryName(iconResourceId);
      if (TextUtils.isEmpty(resourceTypeName) || TextUtils.isEmpty(resourceEntryName)) {
        return null;
      }
      return new ApplicationIconResource(
          packageName, iconResourceId, resourceTypeName, resourceEntryName);
    } catch (Resources.NotFoundException e) {
      return null;
    }
  }

  @Nullable
  private static Resources getResourcesForPackage(
      Context context, @Nullable String ownPackageName, String packageName) {
    if (packageName.equals(ownPackageName)) {
      return context.getResources();
    }
    try {
      Context packageContext = context.createPackageContext(packageName, /* flags= */ 0);
      return packageContext != null ? packageContext.getResources() : null;
    } catch (NameNotFoundException e) {
      return null;
    }
  }
}
