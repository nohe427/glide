package com.bumptech.glide.samples.gallery

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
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
import org.robolectric.shadows.ShadowLooper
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
  fun onRequestPermissionsResult_api34Plus_whenAllPermissionsGranted_attachesFragment() {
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
        PackageManager.PERMISSION_GRANTED,
        PackageManager.PERMISSION_GRANTED,
        PackageManager.PERMISSION_GRANTED,
      ),
    )
    activity.supportFragmentManager.executePendingTransactions()

    assertAuthorizedAndAttached(activity, initialRequest)
  }

  @Test
  fun onRequestPermissionsResult_api34Plus_whenFullAccessGrantedWithoutUserSelected_attaches() {
    val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
    val initialRequest = shadowOf(activity).lastRequestedPermission

    activity.onRequestPermissionsResult(
      initialRequest.requestCode,
      initialRequest.requestedPermissions,
      intArrayOf(
        PackageManager.PERMISSION_GRANTED,
        PackageManager.PERMISSION_GRANTED,
        PackageManager.PERMISSION_DENIED,
      ),
    )
    activity.supportFragmentManager.executePendingTransactions()

    assertAuthorizedAndAttached(activity, initialRequest)
  }

  @Test
  fun onRequestPermissionsResult_api34Plus_whenOnlyVisualUserSelectedGranted_attachesFragment() {
    val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
    val initialRequest = shadowOf(activity).lastRequestedPermission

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

    assertAuthorizedAndAttached(activity, initialRequest)
  }

  @Test
  fun onCreate_api34Plus_whenVisualUserSelectedAlreadyGranted_attachesWithoutPrompting() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)

    val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
    activity.supportFragmentManager.executePendingTransactions()

    val fragment = activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
    assertThat(fragment).isInstanceOf(HorizontalGalleryFragment::class.java)
    assertThat(shadowOf(activity).lastRequestedPermission).isNull()
  }

  @Test
  @Config(sdk = [33])
  fun onRequestPermissionsResult_api33_whenImagesAndVideoGranted_attachesFragment() {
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

    assertAuthorizedAndAttached(activity, initialRequest)
  }

  @Test
  @Config(sdk = [33])
  fun onRequestPermissionsResult_api33_whenSecondPermissionDenied_doesNotAttachOrReprompt() {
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
  fun onRequestPermissionsResult_api34Plus_whenSecondPermissionDenied_doesNotAttachOrReprompt() {
    val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
    val initialRequest = shadowOf(activity).lastRequestedPermission

    activity.onRequestPermissionsResult(
      initialRequest.requestCode,
      initialRequest.requestedPermissions,
      intArrayOf(
        PackageManager.PERMISSION_GRANTED,
        PackageManager.PERMISSION_DENIED,
        PackageManager.PERMISSION_DENIED,
      ),
    )
    activity.supportFragmentManager.executePendingTransactions()

    assertDenialHandledWithoutLoop(activity, initialRequest)
  }

  @Test
  fun onRequestPermissionsResult_api34Plus_whenFirstPermissionDenied_doesNotAttachOrReprompt() {
    val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
    val initialRequest = shadowOf(activity).lastRequestedPermission

    activity.onRequestPermissionsResult(
      initialRequest.requestCode,
      initialRequest.requestedPermissions,
      intArrayOf(
        PackageManager.PERMISSION_DENIED,
        PackageManager.PERMISSION_GRANTED,
        PackageManager.PERMISSION_DENIED,
      ),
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
  fun onRequestPermissionsResult_api34Plus_whenGrantResultsTruncated_doesNotAttachOrReprompt() {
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

    assertAuthorizedAndAttached(activity, initialRequest)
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
  fun onCreate_api34Plus_whenOnlyFirstPermissionGranted_requestsPermissions() {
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
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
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
      intArrayOf(
        PackageManager.PERMISSION_GRANTED,
        PackageManager.PERMISSION_GRANTED,
        PackageManager.PERMISSION_GRANTED,
      ),
    )
    activity.supportFragmentManager.executePendingTransactions()

    val fragment = activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
    assertThat(fragment).isNull()
    assertThat(ShadowToast.shownToastCount()).isEqualTo(0)
    assertThat(shadowOf(activity).lastRequestedPermission).isSameInstanceAs(initialRequest)
  }

  @Test
  fun onRecreate_whenFragmentAlreadyAttached_preservesFragmentStateAndViewModel() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    shadowOf(app).grantPermissions(
      Manifest.permission.READ_MEDIA_IMAGES,
      Manifest.permission.READ_MEDIA_VIDEO,
    )

    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    ShadowLooper.idleMainLooper()
    val initialActivity = controller.get()
    val initialFragment =
      initialActivity.supportFragmentManager.findFragmentById(R.id.fragment_container)
    assertThat(initialFragment).isInstanceOf(HorizontalGalleryFragment::class.java)
    val initialViewModel =
      ViewModelProvider(initialFragment!!)[GalleryViewModel::class.java]
    val initialFragmentId = extractFragmentWho(initialFragment.toString())

    controller.recreate()
    ShadowLooper.idleMainLooper()
    val recreatedActivity = controller.get()
    val recreatedFragment =
      recreatedActivity.supportFragmentManager.findFragmentById(R.id.fragment_container)
    val recreatedViewModel =
      ViewModelProvider(recreatedFragment!!)[GalleryViewModel::class.java]
    val recreatedFragmentId = extractFragmentWho(recreatedFragment.toString())

    assertThat(recreatedFragmentId).isEqualTo(initialFragmentId)
    assertThat(recreatedViewModel).isSameInstanceAs(initialViewModel)
    assertThat(shadowOf(recreatedActivity).lastRequestedPermission).isNull()
  }

  private fun extractFragmentWho(fragmentToString: String): String =
    fragmentToString.substringAfter('(').substringBefore(' ').substringBefore(')')

  @Test
  fun onRecreate_whenPermissionDenied_doesNotRepromptAndShowsDeniedUi() {
    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    val activity = controller.get()
    val initialRequest = shadowOf(activity).lastRequestedPermission
    assertThat(initialRequest).isNotNull()

    activity.onRequestPermissionsResult(
      initialRequest.requestCode,
      initialRequest.requestedPermissions,
      intArrayOf(
        PackageManager.PERMISSION_DENIED,
        PackageManager.PERMISSION_DENIED,
        PackageManager.PERMISSION_DENIED,
      ),
    )
    activity.supportFragmentManager.executePendingTransactions()
    assertThat(ShadowToast.shownToastCount()).isEqualTo(1)

    controller.recreate()
    val recreated = controller.get()
    assertThat(shadowOf(recreated).lastRequestedPermission).isNull()
    assertThat(ShadowToast.shownToastCount()).isEqualTo(1)
    assertThat(recreated.supportFragmentManager.findFragmentById(R.id.fragment_container))
      .isNull()

    val deniedContainer = recreated.findViewById<View>(R.id.permission_denied_container)
    assertThat(deniedContainer).isNotNull()
    assertThat(deniedContainer.visibility).isEqualTo(View.VISIBLE)
    assertThat(recreated.findViewById<Button>(R.id.permission_retry_button).visibility)
      .isEqualTo(View.VISIBLE)
    assertThat(recreated.findViewById<Button>(R.id.permission_settings_button).visibility)
      .isEqualTo(View.VISIBLE)
  }

  @Test
  fun permissionDeniedUi_retryAndOpenSettings_triggerExpectedActions() {
    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    val activity = controller.get()
    val initialRequest = shadowOf(activity).lastRequestedPermission

    activity.onRequestPermissionsResult(
      initialRequest.requestCode,
      initialRequest.requestedPermissions,
      intArrayOf(
        PackageManager.PERMISSION_DENIED,
        PackageManager.PERMISSION_DENIED,
        PackageManager.PERMISSION_DENIED,
      ),
    )

    val retryButton = activity.findViewById<Button>(R.id.permission_retry_button)
    val settingsButton = activity.findViewById<Button>(R.id.permission_settings_button)
    val messageView = activity.findViewById<TextView>(R.id.permission_denied_message)
    assertThat(messageView.text.toString()).isNotEmpty()

    retryButton.performClick()
    val retryRequest = shadowOf(activity).lastRequestedPermission
    assertThat(retryRequest).isNotSameInstanceAs(initialRequest)

    settingsButton.performClick()
    val settingsIntent = shadowOf(activity).nextStartedActivity
    assertThat(settingsIntent).isNotNull()
    assertThat(settingsIntent.action).isEqualTo(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    assertThat(settingsIntent.data?.scheme).isEqualTo("package")
    assertThat(settingsIntent.data?.schemeSpecificPart).isEqualTo(activity.packageName)
  }

  @Test
  fun onCreate_whenRationaleShouldBeShown_displaysRationaleAndWaitsForUserAction() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val controller = Robolectric.buildActivity(MainActivity::class.java)
    val activity = controller.get()
    shadowOf(app.packageManager)
      .setShouldShowRequestPermissionRationale(Manifest.permission.READ_MEDIA_IMAGES, true)

    controller.create()

    assertThat(shadowOf(activity).lastRequestedPermission).isNull()
    val container = activity.findViewById<View>(R.id.permission_denied_container)
    assertThat(container.visibility).isEqualTo(View.VISIBLE)
    assertThat(activity.findViewById<TextView>(R.id.permission_denied_message).text.toString())
      .isEqualTo(activity.getString(R.string.media_permission_rationale))

    activity.findViewById<Button>(R.id.permission_retry_button).performClick()
    assertThat(shadowOf(activity).lastRequestedPermission).isNotNull()
  }

  @Test
  fun onResume_afterPermissionGrantedInSettings_attachesFragmentAndHidesDeniedUi() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    val activity = controller.get()
    val initialRequest = shadowOf(activity).lastRequestedPermission

    activity.onRequestPermissionsResult(
      initialRequest.requestCode,
      initialRequest.requestedPermissions,
      intArrayOf(
        PackageManager.PERMISSION_DENIED,
        PackageManager.PERMISSION_DENIED,
        PackageManager.PERMISSION_DENIED,
      ),
    )
    assertThat(activity.findViewById<View>(R.id.permission_denied_container).visibility)
      .isEqualTo(View.VISIBLE)

    shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    controller.pause().resume()
    activity.supportFragmentManager.executePendingTransactions()

    val fragment = activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
    assertThat(fragment).isInstanceOf(HorizontalGalleryFragment::class.java)
    assertThat(activity.findViewById<View>(R.id.permission_denied_container).visibility)
      .isEqualTo(View.GONE)
  }

  @Test
  fun onRecreate_whenPermissionRevokedAfterGrant_removesFragmentAndShowsDeniedUi() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    shadowOf(app).grantPermissions(
      Manifest.permission.READ_MEDIA_IMAGES,
      Manifest.permission.READ_MEDIA_VIDEO,
    )

    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    ShadowLooper.idleMainLooper()
    val initialActivity = controller.get()
    assertThat(initialActivity.supportFragmentManager.findFragmentById(R.id.fragment_container))
      .isInstanceOf(HorizontalGalleryFragment::class.java)

    shadowOf(app).denyPermissions(
      Manifest.permission.READ_MEDIA_IMAGES,
      Manifest.permission.READ_MEDIA_VIDEO,
      Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    )

    controller.recreate()
    ShadowLooper.idleMainLooper()
    val recreated = controller.get()
    assertThat(recreated.supportFragmentManager.findFragmentById(R.id.fragment_container))
      .isNull()
    assertThat(shadowOf(recreated).lastRequestedPermission).isNull()

    val deniedContainer = recreated.findViewById<View>(R.id.permission_denied_container)
    assertThat(deniedContainer).isNotNull()
    assertThat(deniedContainer.visibility).isEqualTo(View.VISIBLE)
    assertThat(recreated.findViewById<TextView>(R.id.permission_denied_message).text.toString())
      .isEqualTo(recreated.getString(R.string.media_permission_denied_settings))
    assertThat(recreated.findViewById<Button>(R.id.permission_retry_button).visibility)
      .isEqualTo(View.VISIBLE)
    assertThat(recreated.findViewById<Button>(R.id.permission_settings_button).visibility)
      .isEqualTo(View.VISIBLE)

    shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    controller.pause().resume()
    recreated.supportFragmentManager.executePendingTransactions()
    assertThat(recreated.supportFragmentManager.findFragmentById(R.id.fragment_container))
      .isInstanceOf(HorizontalGalleryFragment::class.java)
    assertThat(recreated.findViewById<View>(R.id.permission_denied_container).visibility)
      .isEqualTo(View.GONE)
  }

  @Test
  fun onRecreate_whenPartialMediaPermissionRevokedAfterGrant_removesFragmentAndShowsDeniedUi() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    shadowOf(app).grantPermissions(
      Manifest.permission.READ_MEDIA_IMAGES,
      Manifest.permission.READ_MEDIA_VIDEO,
    )

    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    ShadowLooper.idleMainLooper()
    assertThat(controller.get().supportFragmentManager.findFragmentById(R.id.fragment_container))
      .isInstanceOf(HorizontalGalleryFragment::class.java)

    shadowOf(app).denyPermissions(Manifest.permission.READ_MEDIA_VIDEO)

    controller.recreate()
    ShadowLooper.idleMainLooper()
    val recreated = controller.get()
    assertThat(recreated.supportFragmentManager.findFragmentById(R.id.fragment_container))
      .isNull()
    assertThat(shadowOf(recreated).lastRequestedPermission).isNull()
    assertThat(recreated.findViewById<View>(R.id.permission_denied_container).visibility)
      .isEqualTo(View.VISIBLE)
  }

  @Test
  fun onResume_whenPermissionRevokedWhilePaused_removesFragmentSynchronouslyAndShowsDeniedUi() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    shadowOf(app).grantPermissions(
      Manifest.permission.READ_MEDIA_IMAGES,
      Manifest.permission.READ_MEDIA_VIDEO,
    )

    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    ShadowLooper.idleMainLooper()
    val activity = controller.get()
    assertThat(activity.supportFragmentManager.findFragmentById(R.id.fragment_container))
      .isInstanceOf(HorizontalGalleryFragment::class.java)

    shadowOf(app).denyPermissions(
      Manifest.permission.READ_MEDIA_IMAGES,
      Manifest.permission.READ_MEDIA_VIDEO,
      Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    )

    controller.pause().resume()

    assertThat(activity.supportFragmentManager.findFragmentById(R.id.fragment_container)).isNull()
    assertThat(shadowOf(activity).lastRequestedPermission).isNull()
    val deniedContainer = activity.findViewById<View>(R.id.permission_denied_container)
    assertThat(deniedContainer).isNotNull()
    assertThat(deniedContainer.visibility).isEqualTo(View.VISIBLE)
    assertThat(activity.findViewById<TextView>(R.id.permission_denied_message).text.toString())
      .isEqualTo(activity.getString(R.string.media_permission_denied_settings))

    controller.pause().resume()
    assertThat(activity.supportFragmentManager.findFragmentById(R.id.fragment_container)).isNull()
    assertThat(shadowOf(activity).lastRequestedPermission).isNull()
    assertThat(deniedContainer.visibility).isEqualTo(View.VISIBLE)

    shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    controller.pause().resume()
    activity.supportFragmentManager.executePendingTransactions()
    assertThat(activity.supportFragmentManager.findFragmentById(R.id.fragment_container))
      .isInstanceOf(HorizontalGalleryFragment::class.java)
    assertThat(deniedContainer.visibility).isEqualTo(View.GONE)
  }

  @Test
  fun onResume_whenPermissionRevokedWithRationale_showsRationaleWithoutPromptLoop() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)

    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    ShadowLooper.idleMainLooper()
    val activity = controller.get()
    assertThat(activity.supportFragmentManager.findFragmentById(R.id.fragment_container))
      .isInstanceOf(HorizontalGalleryFragment::class.java)

    shadowOf(app).denyPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    shadowOf(app.packageManager)
      .setShouldShowRequestPermissionRationale(Manifest.permission.READ_MEDIA_IMAGES, true)

    controller.pause().resume()

    assertThat(activity.supportFragmentManager.findFragmentById(R.id.fragment_container)).isNull()
    assertThat(shadowOf(activity).lastRequestedPermission).isNull()
    assertThat(activity.findViewById<View>(R.id.permission_denied_container).visibility)
      .isEqualTo(View.VISIBLE)
    assertThat(activity.findViewById<TextView>(R.id.permission_denied_message).text.toString())
      .isEqualTo(activity.getString(R.string.media_permission_rationale))
  }

  @Test
  fun onRecreate_inBenchmarkFixtureModeWithoutPermissions_preservesFragmentAndViewModel() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val intent =
      Intent(app, MainActivity::class.java)
        .putExtra(MainActivity.EXTRA_BENCHMARK_FIXTURE_MODE, true)

    val controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
    ShadowLooper.idleMainLooper()
    val initialActivity = controller.get()
    val initialFragment =
      initialActivity.supportFragmentManager.findFragmentById(R.id.fragment_container)
    assertThat(initialFragment).isInstanceOf(HorizontalGalleryFragment::class.java)
    assertThat(
        initialFragment?.arguments?.getBoolean(
          HorizontalGalleryFragment.ARG_BENCHMARK_FIXTURE_MODE,
          false,
        )
      )
      .isTrue()
    assertThat(shadowOf(initialActivity).lastRequestedPermission).isNull()
    val initialViewModel = ViewModelProvider(initialFragment!!)[GalleryViewModel::class.java]
    val initialFragmentId = extractFragmentWho(initialFragment.toString())

    controller.recreate()
    ShadowLooper.idleMainLooper()
    val recreated = controller.get()
    val recreatedFragment =
      recreated.supportFragmentManager.findFragmentById(R.id.fragment_container)
    assertThat(recreatedFragment).isInstanceOf(HorizontalGalleryFragment::class.java)
    assertThat(
        recreatedFragment?.arguments?.getBoolean(
          HorizontalGalleryFragment.ARG_BENCHMARK_FIXTURE_MODE,
          false,
        )
      )
      .isTrue()
    assertThat(extractFragmentWho(recreatedFragment.toString())).isEqualTo(initialFragmentId)
    val recreatedViewModel = ViewModelProvider(recreatedFragment!!)[GalleryViewModel::class.java]
    assertThat(recreatedViewModel).isSameInstanceAs(initialViewModel)
    assertThat(shadowOf(recreated).lastRequestedPermission).isNull()
    assertThat(recreated.findViewById<View>(R.id.permission_denied_container)).isNull()

    controller.pause().resume()
    val resumedFragment =
      recreated.supportFragmentManager.findFragmentById(R.id.fragment_container)
    assertThat(resumedFragment).isSameInstanceAs(recreatedFragment)
    assertThat(shadowOf(recreated).lastRequestedPermission).isNull()
  }

  private fun assertAuthorizedAndAttached(
    activity: MainActivity,
    initialRequest: ShadowActivity.PermissionsRequest,
  ) {
    val fragment = activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
    assertThat(fragment).isInstanceOf(HorizontalGalleryFragment::class.java)
    assertThat(ShadowToast.shownToastCount()).isEqualTo(0)
    assertThat(shadowOf(activity).lastRequestedPermission).isSameInstanceAs(initialRequest)
    val deniedContainer = activity.findViewById<View>(R.id.permission_denied_container)
    if (deniedContainer != null) {
      assertThat(deniedContainer.visibility).isEqualTo(View.GONE)
    }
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
    val deniedContainer = activity.findViewById<View>(R.id.permission_denied_container)
    assertThat(deniedContainer).isNotNull()
    assertThat(deniedContainer.visibility).isEqualTo(View.VISIBLE)
  }
}
