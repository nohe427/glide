package com.bumptech.glide.samples.gallery

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.ViewStub
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import com.bumptech.glide.Glide
import com.bumptech.glide.MemoryCategory

/** Displays a [HorizontalGalleryFragment]. */
class MainActivity : FragmentActivity(), View.OnClickListener {

  private var permissionDeniedContainer: View? = null
  private var permissionDeniedMessage: TextView? = null
  private var galleryAttached = false

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(R.layout.main_activity)
    Glide.get(this).setMemoryCategory(MemoryCategory.HIGH)

    var existingFragment = supportFragmentManager.findFragmentById(R.id.fragment_container)
    if (removeUnauthorizedGalleryFragmentIfNeeded(existingFragment)) {
      existingFragment = null
    }
    when {
      existingFragment != null -> {
        galleryAttached = true
        permissionDeniedContainer?.visibility = View.GONE
      }
      intent?.getBooleanExtra(EXTRA_BENCHMARK_FIXTURE_MODE, false) == true -> {
        attachGalleryFragment(useBenchmarkFixtures = true)
      }
      hasMediaAccess(PERMISSIONS_REQUEST) -> {
        attachGalleryFragment(useBenchmarkFixtures = false)
      }
      savedInstanceState == null && !shouldShowMediaPermissionRationale(PERMISSIONS_REQUEST) -> {
        requestStoragePermission()
      }
      else -> {
        showPermissionDeniedUi()
      }
    }
  }

  override fun onResume() {
    super.onResume()
    val currentFragment = supportFragmentManager.findFragmentById(R.id.fragment_container)
    if (removeUnauthorizedGalleryFragmentIfNeeded(currentFragment)) {
      showPermissionDeniedUi()
    } else if (
      !galleryAttached &&
        currentFragment == null &&
        hasMediaAccess(PERMISSIONS_REQUEST)
    ) {
      attachGalleryFragment(useBenchmarkFixtures = false)
    }
  }

  override fun onClick(view: View) {
    when (view.id) {
      R.id.permission_retry_button -> requestStoragePermission()
      R.id.permission_settings_button -> openAppSettings()
    }
  }

  private fun requestStoragePermission() {
    ActivityCompat.requestPermissions(this, PERMISSIONS_REQUEST, REQUEST_READ_STORAGE)
  }

  private fun attachGalleryFragment(useBenchmarkFixtures: Boolean = false) {
    galleryAttached = true
    permissionDeniedContainer?.visibility = View.GONE
    val fragment = HorizontalGalleryFragment.newInstance(useBenchmarkFixtures)
    supportFragmentManager.beginTransaction().replace(R.id.fragment_container, fragment).commit()
  }

  private fun isBenchmarkFixtureFragment(fragment: Fragment): Boolean =
    fragment.arguments?.getBoolean(HorizontalGalleryFragment.ARG_BENCHMARK_FIXTURE_MODE, false) ==
      true

  private fun removeUnauthorizedGalleryFragmentIfNeeded(fragment: Fragment?): Boolean {
    if (
      fragment == null ||
        isBenchmarkFixtureFragment(fragment) ||
        hasMediaAccess(PERMISSIONS_REQUEST)
    ) {
      return false
    }
    supportFragmentManager.beginTransaction().remove(fragment).commitNow()
    galleryAttached = false
    return true
  }

  private fun showPermissionDeniedUi() {
    val container =
      permissionDeniedContainer
        ?: (findViewById<ViewStub>(R.id.permission_denied_stub).inflate()).also { inflated ->
          permissionDeniedContainer = inflated
          permissionDeniedMessage = inflated.findViewById(R.id.permission_denied_message)
          inflated.findViewById<Button>(R.id.permission_retry_button).setOnClickListener(this)
          inflated.findViewById<Button>(R.id.permission_settings_button).setOnClickListener(this)
        }
    permissionDeniedMessage?.setText(
      if (shouldShowMediaPermissionRationale(PERMISSIONS_REQUEST)) {
        R.string.media_permission_rationale
      } else {
        R.string.media_permission_denied_settings
      }
    )
    container.visibility = View.VISIBLE
  }

  private fun openAppSettings() {
    val settingsIntent =
      Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", packageName, null),
      )
    try {
      startActivity(settingsIntent)
    } catch (_: ActivityNotFoundException) {
      Toast.makeText(this, R.string.storage_permission_required, Toast.LENGTH_LONG).show()
    }
  }

  override fun onRequestPermissionsResult(
    requestCode: Int,
    permissions: Array<String>,
    grantResults: IntArray,
  ) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    if (requestCode == REQUEST_READ_STORAGE) {
      if (isGrantResultAuthorized(permissions, grantResults, PERMISSIONS_REQUEST.size)) {
        val existingFragment = supportFragmentManager.findFragmentById(R.id.fragment_container)
        if (existingFragment == null) {
          attachGalleryFragment()
        } else {
          galleryAttached = true
          permissionDeniedContainer?.visibility = View.GONE
          (existingFragment as? HorizontalGalleryFragment)?.refreshMediaStoreData()
        }
      } else {
        showPermissionDeniedUi()
        Toast.makeText(this, R.string.storage_permission_required, Toast.LENGTH_LONG).show()
      }
    }
  }

  companion object {
    const val EXTRA_BENCHMARK_FIXTURE_MODE = "BENCHMARK_FIXTURE_MODE"
    private const val REQUEST_READ_STORAGE = 0
    private val PERMISSIONS_REQUEST =
      when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
          arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
          )
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
          arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
      }
  }
}

private fun isVisualUserSelectedPermission(permission: String): Boolean =
  Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
    permission == Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED

private fun Context.hasMediaAccess(permissions: Array<String>): Boolean {
  var fullGranted = true
  var visualSelected = false
  for (permission in permissions) {
    val granted =
      ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    if (isVisualUserSelectedPermission(permission)) {
      visualSelected = granted
    } else if (!granted) {
      fullGranted = false
    }
  }
  return fullGranted || visualSelected
}

private fun Activity.shouldShowMediaPermissionRationale(permissions: Array<String>): Boolean {
  for (permission in permissions) {
    if (ActivityCompat.shouldShowRequestPermissionRationale(this, permission)) {
      return true
    }
  }
  return false
}

private fun isGrantResultAuthorized(
  permissions: Array<String>,
  grantResults: IntArray,
  expectedPermissionCount: Int,
): Boolean {
  if (
    grantResults.size != expectedPermissionCount ||
      permissions.size != grantResults.size ||
      grantResults.isEmpty()
  ) {
    return false
  }
  var fullGranted = true
  var visualSelected = false
  for (i in permissions.indices) {
    val granted = grantResults[i] == PackageManager.PERMISSION_GRANTED
    if (isVisualUserSelectedPermission(permissions[i])) {
      visualSelected = granted
    } else if (!granted) {
      fullGranted = false
    }
  }
  return fullGranted || visualSelected
}
