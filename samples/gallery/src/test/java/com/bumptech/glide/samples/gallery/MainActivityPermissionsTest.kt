package com.bumptech.glide.samples.gallery

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivity
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityPermissionsTest {

  @Before
  fun setUp() {
    ShadowToast.reset()
  }

  @After
  fun tearDown() {
    ShadowToast.reset()
  }

  @Test
  fun onRequestPermissionsResult_api33Plus_whenAllPermissionsGranted_attachesFragment() {
    val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
    val initialRequest = shadowOf(activity).lastRequestedPermission
    assertThat(initialRequest).isNotNull()
    assertThat(initialRequest.requestedPermissions.toList())
      .containsExactly(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
      )
      .inOrder()

    activity.onRequestPermissionsResult(
      initialRequest.requestCode,
      initialRequest.requestedPermissions,
      intArrayOf(PackageManager.PERMISSION_GRANTED, PackageManager.PERMISSION_GRANTED),
    )
    activity.supportFragmentManager.executePendingTransactions()

    val fragment = activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
    assertThat(fragment).isInstanceOf(HorizontalGalleryFragment::class.java)
    assertThat(ShadowToast.shownToastCount()).isEqualTo(0)
    assertThat(shadowOf(activity).lastRequestedPermission).isSameInstanceAs(initialRequest)
  }

  @Test
  fun onRequestPermissionsResult_api33Plus_whenSecondPermissionDenied_doesNotAttachOrReprompt() {
    val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
    val initialRequest = shadowOf(activity).lastRequestedPermission

    activity.onRequestPermissionsResult(
      initialRequest.requestCode,
      initialRequest.requestedPermissions,
      intArrayOf(PackageManager.PERMISSION_GRANTED, PackageManager.PERMISSION_DENIED),
    )
    activity.supportFragmentManager.executePendingTransactions()

    assertDenialHandledWithoutLoop(activity, initialRequest)
  }

  @Test
  fun onRequestPermissionsResult_api33Plus_whenFirstPermissionDenied_doesNotAttachOrReprompt() {
    val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
    val initialRequest = shadowOf(activity).lastRequestedPermission

    activity.onRequestPermissionsResult(
      initialRequest.requestCode,
      initialRequest.requestedPermissions,
      intArrayOf(PackageManager.PERMISSION_DENIED, PackageManager.PERMISSION_GRANTED),
    )
    activity.supportFragmentManager.executePendingTransactions()

    assertDenialHandledWithoutLoop(activity, initialRequest)
  }

  @Test
  fun onRequestPermissionsResult_whenGrantResultsEmpty_doesNotAttachOrReprompt() {
    val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
    val initialRequest = shadowOf(activity).lastRequestedPermission

    activity.onRequestPermissionsResult(
      initialRequest.requestCode,
      emptyArray(),
      intArrayOf(),
    )
    activity.supportFragmentManager.executePendingTransactions()

    assertDenialHandledWithoutLoop(activity, initialRequest)
  }

  @Test
  fun onRequestPermissionsResult_api33Plus_whenGrantResultsTruncated_doesNotAttachOrReprompt() {
    val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
    val initialRequest = shadowOf(activity).lastRequestedPermission

    activity.onRequestPermissionsResult(
      initialRequest.requestCode,
      arrayOf(Manifest.permission.READ_MEDIA_IMAGES),
      intArrayOf(PackageManager.PERMISSION_GRANTED),
    )
    activity.supportFragmentManager.executePendingTransactions()

    assertDenialHandledWithoutLoop(activity, initialRequest)
  }

  @Test
  @Config(sdk = [32])
  fun onRequestPermissionsResult_preApi33_whenStorageGranted_attachesFragment() {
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

    val fragment = activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
    assertThat(fragment).isInstanceOf(HorizontalGalleryFragment::class.java)
    assertThat(ShadowToast.shownToastCount()).isEqualTo(0)
    assertThat(shadowOf(activity).lastRequestedPermission).isSameInstanceAs(initialRequest)
  }

  @Test
  @Config(sdk = [32])
  fun onRequestPermissionsResult_preApi33_whenStorageDenied_doesNotAttachOrReprompt() {
    val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
    val initialRequest = shadowOf(activity).lastRequestedPermission

    activity.onRequestPermissionsResult(
      initialRequest.requestCode,
      initialRequest.requestedPermissions,
      intArrayOf(PackageManager.PERMISSION_DENIED),
    )
    activity.supportFragmentManager.executePendingTransactions()

    assertDenialHandledWithoutLoop(activity, initialRequest)
  }

  @Test
  fun onCreate_api33Plus_whenOnlyFirstPermissionGranted_requestsPermissions() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES)

    val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
    activity.supportFragmentManager.executePendingTransactions()

    val fragment = activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
    assertThat(fragment).isNull()
    val requested = shadowOf(activity).lastRequestedPermission
    assertThat(requested).isNotNull()
    assertThat(requested.requestedPermissions.toList())
      .containsExactly(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
      )
      .inOrder()
  }

  @Test
  fun onRequestPermissionsResult_withUnrelatedRequestCode_ignoresResult() {
    val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
    val initialRequest = shadowOf(activity).lastRequestedPermission

    activity.onRequestPermissionsResult(
      initialRequest.requestCode + 1,
      initialRequest.requestedPermissions,
      intArrayOf(PackageManager.PERMISSION_GRANTED, PackageManager.PERMISSION_GRANTED),
    )
    activity.supportFragmentManager.executePendingTransactions()

    val fragment = activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
    assertThat(fragment).isNull()
    assertThat(ShadowToast.shownToastCount()).isEqualTo(0)
    assertThat(shadowOf(activity).lastRequestedPermission).isSameInstanceAs(initialRequest)
  }

  private fun assertDenialHandledWithoutLoop(
    activity: MainActivity,
    initialRequest: ShadowActivity.PermissionsRequest,
  ) {
    val fragment = activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
    assertThat(fragment).isNull()
    assertThat(ShadowToast.shownToastCount()).isEqualTo(1)
    assertThat(ShadowToast.getTextOfLatestToast()).isEqualTo("Storage permission is required")
    assertThat(shadowOf(activity).lastRequestedPermission).isSameInstanceAs(initialRequest)
  }
}
