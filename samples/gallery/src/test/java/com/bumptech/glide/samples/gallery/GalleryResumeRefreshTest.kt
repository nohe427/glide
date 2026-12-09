package com.bumptech.glide.samples.gallery

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.provider.MediaStore.MediaColumns
import android.view.View
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GalleryResumeRefreshTest {

  private lateinit var app: Application
  private lateinit var provider: FakeMediaProvider

  @Before
  fun setUp() {
    app = ApplicationProvider.getApplicationContext()
    provider = FakeMediaProvider()
    ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)
  }

  @After
  fun tearDown() {
    ShadowContentResolver.reset()
  }

  @Test
  fun onResume_afterPartialToFullUpgradeInSettings_refreshesWithoutProcessDeath() {
    shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    provider.rows =
      listOf(
        MediaRow(id = 1L, isVideo = false, mimeType = "image/jpeg", displayName = "partial_1.jpg")
      )

    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    val activity = controller.get()
    val fragment =
      activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
        as HorizontalGalleryFragment
    val viewModel = ViewModelProvider(fragment)[GalleryViewModel::class.java]

    awaitQueryAndUiState(expectedQueryCount = 1, viewModel = viewModel) {
      it.map { item -> item.displayName } == listOf("partial_1.jpg")
    }
    Thread.sleep(50)
    ShadowLooper.idleMainLooper()
    assertThat(provider.queryCount.get()).isEqualTo(1)

    shadowOf(app).grantPermissions(
      Manifest.permission.READ_MEDIA_IMAGES,
      Manifest.permission.READ_MEDIA_VIDEO,
    )
    provider.rows =
      listOf(
        MediaRow(id = 1L, isVideo = false, mimeType = "image/jpeg", displayName = "partial_1.jpg"),
        MediaRow(id = 2L, isVideo = false, mimeType = "image/jpeg", displayName = "full_2.jpg"),
        MediaRow(id = 3L, isVideo = true, mimeType = "video/mp4", displayName = "full_3.mp4"),
      )

    controller.pause().resume()

    awaitQueryAndUiState(expectedQueryCount = 2, viewModel = viewModel) {
      it.map { item -> item.displayName } == listOf("partial_1.jpg", "full_2.jpg", "full_3.mp4")
    }

    val resumedFragment = activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
    assertThat(resumedFragment).isSameInstanceAs(fragment)
    assertThat(ViewModelProvider(resumedFragment!!)[GalleryViewModel::class.java])
      .isSameInstanceAs(viewModel)
    assertThat(provider.queryCount.get()).isEqualTo(2)
  }

  @Test
  fun onResume_afterPartialToFullUpgradeFromZeroSelectedPhotos_loadsAllMedia() {
    shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    provider.rows = emptyList()

    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    val activity = controller.get()
    val fragment =
      activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
        as HorizontalGalleryFragment
    val viewModel = ViewModelProvider(fragment)[GalleryViewModel::class.java]

    awaitCondition { provider.queryCount.get() == 1 }
    ShadowLooper.idleMainLooper()
    assertThat(viewModel.mediaStoreData.value).isEmpty()

    shadowOf(app).grantPermissions(
      Manifest.permission.READ_MEDIA_IMAGES,
      Manifest.permission.READ_MEDIA_VIDEO,
    )
    provider.rows =
      listOf(
        MediaRow(id = 10L, isVideo = false, mimeType = "image/jpeg", displayName = "full_10.jpg"),
        MediaRow(id = 11L, isVideo = true, mimeType = "video/mp4", displayName = "full_11.mp4"),
      )

    controller.pause().resume()

    awaitQueryAndUiState(expectedQueryCount = 2, viewModel = viewModel) {
      it.map { item -> item.displayName } == listOf("full_10.jpg", "full_11.mp4")
    }
    assertThat(activity.supportFragmentManager.findFragmentById(R.id.fragment_container))
      .isSameInstanceAs(fragment)
  }

  @Test
  fun onResume_afterPartialReselectionInSettings_refreshesWithUnchangedPermissionFlags() {
    shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    provider.rows =
      listOf(
        MediaRow(id = 1L, isVideo = false, mimeType = "image/jpeg", displayName = "selected_1.jpg")
      )

    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    val activity = controller.get()
    val fragment =
      activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
        as HorizontalGalleryFragment
    val viewModel = ViewModelProvider(fragment)[GalleryViewModel::class.java]

    awaitQueryAndUiState(expectedQueryCount = 1, viewModel = viewModel) {
      it.map { item -> item.displayName } == listOf("selected_1.jpg")
    }

    provider.rows =
      listOf(
        MediaRow(
          id = 2L,
          isVideo = false,
          mimeType = "image/jpeg",
          displayName = "reselected_2.jpg",
        ),
        MediaRow(id = 3L, isVideo = true, mimeType = "video/mp4", displayName = "reselected_3.mp4"),
      )

    controller.pause().resume()

    awaitQueryAndUiState(expectedQueryCount = 2, viewModel = viewModel) {
      it.map { item -> item.displayName } == listOf("reselected_2.jpg", "reselected_3.mp4")
    }
    assertThat(activity.supportFragmentManager.findFragmentById(R.id.fragment_container))
      .isSameInstanceAs(fragment)
    assertThat(provider.queryCount.get()).isEqualTo(2)
  }

  @Test
  fun onResume_afterFullToPartialDowngradeInSettings_refreshesToSubset() {
    shadowOf(app).grantPermissions(
      Manifest.permission.READ_MEDIA_IMAGES,
      Manifest.permission.READ_MEDIA_VIDEO,
    )
    provider.rows =
      listOf(
        MediaRow(id = 1L, isVideo = false, mimeType = "image/jpeg", displayName = "full_1.jpg"),
        MediaRow(id = 2L, isVideo = false, mimeType = "image/jpeg", displayName = "full_2.jpg"),
      )

    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    val activity = controller.get()
    val fragment =
      activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
        as HorizontalGalleryFragment
    val viewModel = ViewModelProvider(fragment)[GalleryViewModel::class.java]

    awaitQueryAndUiState(expectedQueryCount = 1, viewModel = viewModel) {
      it.map { item -> item.displayName } == listOf("full_1.jpg", "full_2.jpg")
    }

    shadowOf(app)
      .denyPermissions(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    provider.rows =
      listOf(
        MediaRow(id = 2L, isVideo = false, mimeType = "image/jpeg", displayName = "full_2.jpg")
      )

    controller.pause().resume()

    awaitQueryAndUiState(expectedQueryCount = 2, viewModel = viewModel) {
      it.map { item -> item.displayName } == listOf("full_2.jpg")
    }
    assertThat(activity.supportFragmentManager.findFragmentById(R.id.fragment_container))
      .isSameInstanceAs(fragment)
  }

  @Test
  fun onResume_afterPermissionRevokedInSettings_removesFragmentWithoutExtraQuery() {
    shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    provider.rows =
      listOf(
        MediaRow(id = 1L, isVideo = false, mimeType = "image/jpeg", displayName = "partial_1.jpg")
      )

    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    val activity = controller.get()
    val fragment =
      activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
        as HorizontalGalleryFragment
    val viewModel = ViewModelProvider(fragment)[GalleryViewModel::class.java]

    awaitQueryAndUiState(expectedQueryCount = 1, viewModel = viewModel) {
      it.map { item -> item.displayName } == listOf("partial_1.jpg")
    }

    shadowOf(app)
      .denyPermissions(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
      )
    controller.pause().resume()
    Thread.sleep(50)
    ShadowLooper.idleMainLooper()

    assertThat(activity.supportFragmentManager.findFragmentById(R.id.fragment_container)).isNull()
    assertThat(activity.findViewById<View>(R.id.permission_denied_container).visibility)
      .isEqualTo(View.VISIBLE)
    assertThat(provider.queryCount.get()).isEqualTo(1)
  }

  @Test
  fun onResume_whenAttachedAfterInitialDenial_doesNotDuplicateInitialQuery() {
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
    assertThat(provider.queryCount.get()).isEqualTo(0)

    shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    provider.rows =
      listOf(
        MediaRow(id = 1L, isVideo = false, mimeType = "image/jpeg", displayName = "selected_1.jpg")
      )
    controller.pause().resume()
    activity.supportFragmentManager.executePendingTransactions()

    val fragment =
      activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
        as HorizontalGalleryFragment
    val viewModel = ViewModelProvider(fragment)[GalleryViewModel::class.java]

    awaitQueryAndUiState(expectedQueryCount = 1, viewModel = viewModel) {
      it.map { item -> item.displayName } == listOf("selected_1.jpg")
    }
    Thread.sleep(50)
    ShadowLooper.idleMainLooper()
    assertThat(provider.queryCount.get()).isEqualTo(1)

    shadowOf(app).grantPermissions(
      Manifest.permission.READ_MEDIA_IMAGES,
      Manifest.permission.READ_MEDIA_VIDEO,
    )
    provider.rows =
      listOf(
        MediaRow(id = 1L, isVideo = false, mimeType = "image/jpeg", displayName = "selected_1.jpg"),
        MediaRow(id = 2L, isVideo = false, mimeType = "image/jpeg", displayName = "full_2.jpg"),
      )
    controller.pause().resume()

    awaitQueryAndUiState(expectedQueryCount = 2, viewModel = viewModel) {
      it.map { item -> item.displayName } == listOf("selected_1.jpg", "full_2.jpg")
    }
  }

  @Test
  fun onResume_inBenchmarkFixtureMode_doesNotQueryMediaStore() {
    val intent =
      Intent(app, MainActivity::class.java)
        .putExtra(MainActivity.EXTRA_BENCHMARK_FIXTURE_MODE, true)
    val controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
    val activity = controller.get()
    val fragment =
      activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
        as HorizontalGalleryFragment
    val viewModel = ViewModelProvider(fragment)[GalleryViewModel::class.java]

    awaitCondition {
      ShadowLooper.idleMainLooper()
      viewModel.mediaStoreData.value.size == MediaStoreDataSource.BENCHMARK_FIXTURE_COUNT
    }
    assertThat(provider.queryCount.get()).isEqualTo(0)

    controller.pause().resume()
    viewModel.refresh()
    Thread.sleep(50)
    ShadowLooper.idleMainLooper()

    assertThat(provider.queryCount.get()).isEqualTo(0)
    assertThat(viewModel.mediaStoreData.value)
      .hasSize(MediaStoreDataSource.BENCHMARK_FIXTURE_COUNT)
  }

  @Test
  fun galleryViewModel_refresh_queriesUpdatedMediaStoreRows() {
    provider.rows =
      listOf(MediaRow(id = 1L, isVideo = false, mimeType = "image/jpeg", displayName = "a.jpg"))
    val store = ViewModelStore()
    val viewModel =
      ViewModelProvider(store, GalleryViewModel.Factory(app, useBenchmarkFixtures = false))[
        GalleryViewModel::class.java
      ]
    try {
      awaitQueryAndUiState(expectedQueryCount = 1, viewModel = viewModel) {
        it.map { item -> item.displayName } == listOf("a.jpg")
      }

      provider.rows =
        listOf(
          MediaRow(id = 1L, isVideo = false, mimeType = "image/jpeg", displayName = "a.jpg"),
          MediaRow(id = 2L, isVideo = false, mimeType = "image/jpeg", displayName = "b.jpg"),
        )
      viewModel.refresh()

      awaitQueryAndUiState(expectedQueryCount = 2, viewModel = viewModel) {
        it.map { item -> item.displayName } == listOf("a.jpg", "b.jpg")
      }
    } finally {
      store.clear()
    }
  }

  @Test
  fun onRecreate_whenFragmentAlreadyAttached_doesNotTriggerRedundantQuery() {
    shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    provider.rows =
      listOf(
        MediaRow(id = 1L, isVideo = false, mimeType = "image/jpeg", displayName = "partial_1.jpg")
      )

    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    val initialFragment =
      controller.get().supportFragmentManager.findFragmentById(R.id.fragment_container)
        as HorizontalGalleryFragment
    val viewModel = ViewModelProvider(initialFragment)[GalleryViewModel::class.java]

    awaitQueryAndUiState(expectedQueryCount = 1, viewModel = viewModel) {
      it.map { item -> item.displayName } == listOf("partial_1.jpg")
    }

    controller.recreate()
    Thread.sleep(50)
    ShadowLooper.idleMainLooper()

    val recreatedFragment =
      controller.get().supportFragmentManager.findFragmentById(R.id.fragment_container)
        as HorizontalGalleryFragment
    assertThat(ViewModelProvider(recreatedFragment)[GalleryViewModel::class.java])
      .isSameInstanceAs(viewModel)
    assertThat(provider.queryCount.get()).isEqualTo(1)
  }

  @Test
  fun onResume_afterPauseThenRecreate_preservesPendingRefresh() {
    shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    provider.rows =
      listOf(
        MediaRow(id = 1L, isVideo = false, mimeType = "image/jpeg", displayName = "partial_1.jpg")
      )

    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    val initialFragment =
      controller.get().supportFragmentManager.findFragmentById(R.id.fragment_container)
        as HorizontalGalleryFragment
    val viewModel = ViewModelProvider(initialFragment)[GalleryViewModel::class.java]

    awaitQueryAndUiState(expectedQueryCount = 1, viewModel = viewModel) {
      it.map { item -> item.displayName } == listOf("partial_1.jpg")
    }

    controller.pause()
    shadowOf(app).grantPermissions(
      Manifest.permission.READ_MEDIA_IMAGES,
      Manifest.permission.READ_MEDIA_VIDEO,
    )
    provider.rows =
      listOf(
        MediaRow(id = 1L, isVideo = false, mimeType = "image/jpeg", displayName = "partial_1.jpg"),
        MediaRow(id = 2L, isVideo = false, mimeType = "image/jpeg", displayName = "full_2.jpg"),
      )

    controller.recreate()

    awaitQueryAndUiState(expectedQueryCount = 2, viewModel = viewModel) {
      it.map { item -> item.displayName } == listOf("partial_1.jpg", "full_2.jpg")
    }
  }

  @Test
  fun onRequestPermissionsResult_whenFragmentAlreadyAttached_refreshesMediaStore() {
    shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    provider.rows =
      listOf(
        MediaRow(id = 1L, isVideo = false, mimeType = "image/jpeg", displayName = "partial_1.jpg")
      )

    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    val activity = controller.get()
    val fragment =
      activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
        as HorizontalGalleryFragment
    val viewModel = ViewModelProvider(fragment)[GalleryViewModel::class.java]

    awaitQueryAndUiState(expectedQueryCount = 1, viewModel = viewModel) {
      it.map { item -> item.displayName } == listOf("partial_1.jpg")
    }

    provider.rows =
      listOf(
        MediaRow(id = 1L, isVideo = false, mimeType = "image/jpeg", displayName = "partial_1.jpg"),
        MediaRow(id = 2L, isVideo = false, mimeType = "image/jpeg", displayName = "full_2.jpg"),
      )
    activity.onRequestPermissionsResult(
      0,
      arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
      ),
      intArrayOf(
        PackageManager.PERMISSION_GRANTED,
        PackageManager.PERMISSION_GRANTED,
        PackageManager.PERMISSION_GRANTED,
      ),
    )

    awaitQueryAndUiState(expectedQueryCount = 2, viewModel = viewModel) {
      it.map { item -> item.displayName } == listOf("partial_1.jpg", "full_2.jpg")
    }
  }

  @Test
  @Config(sdk = [33])
  fun mainActivity_api33_withMediaPermissionsWithoutExternalStorage_loadsMediaStore() {
    shadowOf(app)
      .grantPermissions(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
      )
    provider.rows =
      listOf(MediaRow(id = 33L, isVideo = false, mimeType = "image/jpeg", displayName = "a33.jpg"))

    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    val activity = controller.get()
    val fragment =
      activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
        as HorizontalGalleryFragment
    val viewModel = ViewModelProvider(fragment)[GalleryViewModel::class.java]

    awaitQueryAndUiState(expectedQueryCount = 1, viewModel = viewModel) {
      it.map { item -> item.displayName } == listOf("a33.jpg")
    }
  }

  private fun awaitQueryAndUiState(
    expectedQueryCount: Int,
    viewModel: GalleryViewModel,
    predicate: (List<MediaStoreData>) -> Boolean,
  ) {
    awaitCondition {
      ShadowLooper.idleMainLooper()
      provider.queryCount.get() >= expectedQueryCount && predicate(viewModel.mediaStoreData.value)
    }
  }

  private fun awaitCondition(timeoutMs: Long = 5_000L, condition: () -> Boolean) {
    val deadline = SystemClock.uptimeMillis() + timeoutMs
    while (SystemClock.uptimeMillis() < deadline) {
      ShadowLooper.idleMainLooper()
      if (condition()) {
        return
      }
      Thread.sleep(10)
    }
    ShadowLooper.idleMainLooper()
    assertThat(condition()).isTrue()
  }

  private data class MediaRow(
    val id: Long,
    val isVideo: Boolean,
    val mimeType: String,
    val displayName: String,
  )

  private class FakeMediaProvider : ContentProvider() {
    val queryCount = AtomicInteger(0)
    @Volatile var rows: List<MediaRow> = emptyList()

    override fun onCreate(): Boolean = true

    override fun query(
      uri: Uri,
      projection: Array<out String>?,
      selection: String?,
      selectionArgs: Array<out String>?,
      sortOrder: String?,
    ): Cursor {
      if (uri != MEDIA_STORE_FILE_URI) {
        return MatrixCursor(emptyArray(), 0)
      }
      queryCount.incrementAndGet()
      val activeRows = rows
      val cursor = MatrixCursor(COLUMNS, activeRows.size)
      for ((idx, row) in activeRows.withIndex()) {
        cursor.addRow(
          arrayOf<Any>(
            row.id,
            1_700_000_000_000L + idx,
            1_700_000_000L + idx,
            row.mimeType,
            0,
            row.displayName,
            if (row.isVideo) FileColumns.MEDIA_TYPE_VIDEO else FileColumns.MEDIA_TYPE_IMAGE,
          )
        )
      }
      return cursor
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
      uri: Uri,
      values: ContentValues?,
      selection: String?,
      selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
      private val MEDIA_STORE_FILE_URI = MediaStore.Files.getContentUri("external")
      private val COLUMNS =
        arrayOf(
          MediaColumns._ID,
          MediaColumns.DATE_TAKEN,
          MediaColumns.DATE_MODIFIED,
          MediaColumns.MIME_TYPE,
          MediaColumns.ORIENTATION,
          MediaColumns.DISPLAY_NAME,
          FileColumns.MEDIA_TYPE,
        )
    }
  }
}
