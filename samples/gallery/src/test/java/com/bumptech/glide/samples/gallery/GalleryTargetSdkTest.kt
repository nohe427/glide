package com.bumptech.glide.samples.gallery

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GalleryTargetSdkTest {

  @Test
  fun manifest_targetSdkIsAtLeast34_andDeclaresGranularMediaPermissions() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    assertThat(app.applicationInfo.targetSdkVersion)
      .isAtLeast(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)

    @Suppress("DEPRECATION")
    val packageInfo =
      app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
    assertThat(packageInfo.requestedPermissions?.toList())
      .containsAtLeast(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
      )
  }

  @Test
  @Config(sdk = [29])
  fun onRequestPermissionsResult_api29_requestsAndGrantsReadExternalStorage() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    assertThat(app.applicationInfo.targetSdkVersion)
      .isAtLeast(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)

    val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
    val initialRequest = shadowOf(activity).lastRequestedPermission
    assertThat(initialRequest).isNotNull()
    assertThat(initialRequest.requestedPermissions.toList())
      .containsExactly(Manifest.permission.READ_EXTERNAL_STORAGE)

    activity.onRequestPermissionsResult(
      initialRequest.requestCode,
      initialRequest.requestedPermissions,
      intArrayOf(PackageManager.PERMISSION_GRANTED),
    )
    activity.supportFragmentManager.executePendingTransactions()

    assertThat(activity.supportFragmentManager.findFragmentById(R.id.fragment_container))
      .isInstanceOf(HorizontalGalleryFragment::class.java)
  }

  @Test
  @Config(sdk = [33])
  fun onCreate_api33_requestsOnlyGranularImageAndVideoPermissions() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    assertThat(app.applicationInfo.targetSdkVersion)
      .isAtLeast(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)

    val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
    val initialRequest = shadowOf(activity).lastRequestedPermission
    assertThat(initialRequest).isNotNull()
    assertThat(initialRequest.requestedPermissions.toList())
      .containsExactly(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
      )
      .inOrder()
  }

  @Test
  @Config(sdk = [35])
  fun onCreate_api35_requestsGranularAndVisualUserSelectedPermissions() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    assertThat(app.applicationInfo.targetSdkVersion)
      .isAtLeast(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)

    val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
    activity.supportFragmentManager.executePendingTransactions()

    assertThat(activity.supportFragmentManager.findFragmentById(R.id.fragment_container))
      .isInstanceOf(HorizontalGalleryFragment::class.java)
    assertThat(shadowOf(activity).lastRequestedPermission).isNull()
  }

  @Test
  @Config(sdk = [35])
  fun onCreate_api35_whenUnprivileged_requestsSelectedPhotosPermissions() {
    val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
    val initialRequest = shadowOf(activity).lastRequestedPermission
    assertThat(initialRequest).isNotNull()
    assertThat(initialRequest.requestedPermissions.toList())
      .containsExactly(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
      )
      .inOrder()

    activity.onRequestPermissionsResult(
      initialRequest.requestCode,
      initialRequest.requestedPermissions,
      intArrayOf(
        PackageManager.PERMISSION_DENIED,
        PackageManager.PERMISSION_DENIED,
        PackageManager.PERMISSION_GRANTED,
      ),
    )
    activity.supportFragmentManager.executePendingTransactions()

    assertThat(activity.supportFragmentManager.findFragmentById(R.id.fragment_container))
      .isInstanceOf(HorizontalGalleryFragment::class.java)
  }
}
