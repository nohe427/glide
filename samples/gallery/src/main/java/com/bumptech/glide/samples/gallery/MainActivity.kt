package com.bumptech.glide.samples.gallery

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import com.bumptech.glide.Glide
import com.bumptech.glide.MemoryCategory

/** Displays a [HorizontalGalleryFragment].  */
class MainActivity : FragmentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(R.layout.main_activity)
    Glide.get(this).setMemoryCategory(MemoryCategory.HIGH)
    if (isBenchmarkFixtureMode()) {
      replaceFragment(useBenchmarkFixtures = true)
    } else if (
      PERMISSIONS_REQUEST.any {
        ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
      }
    ) {
      requestStoragePermission()
    } else {
      replaceFragment(useBenchmarkFixtures = false)
    }
  }

  private fun isBenchmarkFixtureMode(): Boolean =
    intent?.getBooleanExtra(EXTRA_BENCHMARK_FIXTURE_MODE, false) == true

  private fun requestStoragePermission() {
    ActivityCompat.requestPermissions(
      this, PERMISSIONS_REQUEST, REQUEST_READ_STORAGE)
  }

  private fun replaceFragment(useBenchmarkFixtures: Boolean = false) {
    val fragment: Fragment = HorizontalGalleryFragment.newInstance(useBenchmarkFixtures)
    supportFragmentManager
      .beginTransaction()
      .replace(R.id.fragment_container, fragment)
      .commit()
  }

  override fun onRequestPermissionsResult(
    requestCode: Int, permissions: Array<String>, grantResults: IntArray,
  ) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    when (requestCode) {
      REQUEST_READ_STORAGE -> {
        // If request is cancelled, the result arrays are empty.
        if (
          grantResults.size == PERMISSIONS_REQUEST.size &&
            grantResults.isNotEmpty() &&
            grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        ) {
          replaceFragment()
        } else {
          Toast.makeText(this, "Storage permission is required", Toast.LENGTH_LONG).show()
        }
      }
    }
  }

  companion object {
    const val EXTRA_BENCHMARK_FIXTURE_MODE = "BENCHMARK_FIXTURE_MODE"
    private const val REQUEST_READ_STORAGE = 0
    private val PERMISSIONS_REQUEST =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
      } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
      }
  }
}