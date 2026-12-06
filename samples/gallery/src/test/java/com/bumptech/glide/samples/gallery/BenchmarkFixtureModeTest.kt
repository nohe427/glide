package com.bumptech.glide.samples.gallery

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BenchmarkFixtureModeTest {

  @Test
  fun loadBenchmarkFixtureData_generatesDeterministicLocalJpegFiles() = runTest {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val dataSource = MediaStoreDataSource(app)

    val firstRun = dataSource.loadBenchmarkFixtureData().first()
    val secondRun = dataSource.loadBenchmarkFixtureData().first()

    assertThat(firstRun).hasSize(MediaStoreDataSource.BENCHMARK_FIXTURE_COUNT)
    assertThat(secondRun).isEqualTo(firstRun)

    val uniqueRowIds = firstRun.map { it.rowId }.toSet()
    val uniqueUris = firstRun.map { it.uri }.toSet()
    assertThat(uniqueRowIds).hasSize(MediaStoreDataSource.BENCHMARK_FIXTURE_COUNT)
    assertThat(uniqueUris).hasSize(MediaStoreDataSource.BENCHMARK_FIXTURE_COUNT)

    firstRun.forEach { item ->
      assertThat(item.mimeType).isEqualTo("image/jpeg")
      assertThat(item.uri.scheme).isEqualTo("file")
      val path = requireNotNull(item.uri.path)
      val file = File(path)
      assertThat(file.isFile).isTrue()
      assertThat(file.length()).isGreaterThan(0L)
    }
  }

  @Test
  fun mainActivity_withBenchmarkFixtureModeTrue_attachesFragmentWithoutPermissionPrompt() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val intent =
      Intent(app, MainActivity::class.java)
        .putExtra(MainActivity.EXTRA_BENCHMARK_FIXTURE_MODE, true)

    val controller = Robolectric.buildActivity(MainActivity::class.java, intent).create()
    val activity = controller.get()
    activity.supportFragmentManager.executePendingTransactions()

    val fragment =
      activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
    assertThat(fragment).isInstanceOf(HorizontalGalleryFragment::class.java)
    assertThat(
        fragment?.arguments?.getBoolean(
          HorizontalGalleryFragment.ARG_BENCHMARK_FIXTURE_MODE,
          false,
        )
      )
      .isTrue()
    assertThat(shadowOf(activity).lastRequestedPermission).isNull()
  }

  @Test
  fun mainActivity_withoutBenchmarkFixtureModeExtra_requestsStoragePermission() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val intent = Intent(app, MainActivity::class.java)

    val controller = Robolectric.buildActivity(MainActivity::class.java, intent).create()
    val activity = controller.get()
    activity.supportFragmentManager.executePendingTransactions()

    val fragment =
      activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
    assertThat(fragment).isNull()
    val requestedPermissions = shadowOf(activity).lastRequestedPermission
    assertThat(requestedPermissions).isNotNull()
    assertThat(requestedPermissions.requestedPermissions).isNotEmpty()
  }

  @Test
  fun mainActivity_withBenchmarkFixtureModeFalse_requestsStoragePermission() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val intent =
      Intent(app, MainActivity::class.java)
        .putExtra(MainActivity.EXTRA_BENCHMARK_FIXTURE_MODE, false)

    val controller = Robolectric.buildActivity(MainActivity::class.java, intent).create()
    val activity = controller.get()
    activity.supportFragmentManager.executePendingTransactions()

    val fragment =
      activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
    assertThat(fragment).isNull()
    val requestedPermissions = shadowOf(activity).lastRequestedPermission
    assertThat(requestedPermissions).isNotNull()
    assertThat(requestedPermissions.requestedPermissions).isNotEmpty()
  }
}
