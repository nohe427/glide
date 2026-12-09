package com.bumptech.glide.samples.gallery

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.provider.MediaStore.MediaColumns
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.load.data.mediastore.MediaStoreUtil
import com.bumptech.glide.load.model.stream.MediaStoreImageThumbLoader
import com.bumptech.glide.load.model.stream.MediaStoreVideoThumbLoader
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MediaStoreDataSourceTest {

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
  fun loadMediaStoreData_constructsTypedUris_compatibleWithGlideThumbLoaders() = runBlocking {
    provider.rows =
      listOf(
        MediaRow(id = 101L, isVideo = false, mimeType = "image/jpeg", displayName = "photo.jpg"),
        MediaRow(id = 202L, isVideo = true, mimeType = "video/mp4", displayName = "clip.mp4"),
      )

    val items = withTimeout(5_000) { MediaStoreDataSource(app).loadMediaStoreData().first() }

    assertThat(items).hasSize(2)
    val imageItem = items[0]
    val videoItem = items[1]
    assertThat(imageItem.type).isEqualTo(Type.IMAGE)
    assertThat(imageItem.uri.toString()).isEqualTo("content://media/external/images/media/101")
    assertThat(MediaStoreUtil.isMediaStoreImageUri(imageItem.uri)).isTrue()
    assertThat(MediaStoreUtil.isMediaStoreVideoUri(imageItem.uri)).isFalse()

    assertThat(videoItem.type).isEqualTo(Type.VIDEO)
    assertThat(videoItem.uri.toString()).isEqualTo("content://media/external/video/media/202")
    assertThat(MediaStoreUtil.isMediaStoreVideoUri(videoItem.uri)).isTrue()
    assertThat(MediaStoreUtil.isMediaStoreImageUri(videoItem.uri)).isFalse()

    val imageThumbLoader = MediaStoreImageThumbLoader(app)
    val videoThumbLoader = MediaStoreVideoThumbLoader(app)
    assertThat(imageThumbLoader.handles(imageItem.uri)).isTrue()
    assertThat(videoThumbLoader.handles(imageItem.uri)).isFalse()
    assertThat(videoThumbLoader.handles(videoItem.uri)).isTrue()
    assertThat(imageThumbLoader.handles(videoItem.uri)).isFalse()
  }

  @Test
  fun loadMediaStoreData_whenSecurityExceptionThrown_emitsEmptyListGracefully() = runBlocking {
    provider.throwSecurityException.set(true)

    val items = withTimeout(5_000) { MediaStoreDataSource(app).loadMediaStoreData().first() }

    assertThat(items).isEmpty()
  }

  @Test
  fun loadMediaStoreData_whenPermissionRevokedDuringOnChange_emitsEmptyListWithoutCrash() =
    runBlocking {
      provider.rows =
        listOf(MediaRow(id = 1L, isVideo = false, mimeType = "image/jpeg", displayName = "a.jpg"))
      val emissions = mutableListOf<List<MediaStoreData>>()
      val firstEmitted = CountDownLatch(1)
      val secondEmitted = CountDownLatch(2)

      val job =
        launch(Dispatchers.Default) {
          MediaStoreDataSource(app).loadMediaStoreData().collect { list ->
            synchronized(emissions) { emissions.add(list) }
            firstEmitted.countDown()
            secondEmitted.countDown()
          }
        }

      assertThat(firstEmitted.await(5, TimeUnit.SECONDS)).isTrue()
      provider.throwSecurityException.set(true)
      val observer =
        shadowOf(app.contentResolver)
          .getContentObservers(MediaStore.Files.getContentUri("external"))
          .first()
      observer.onChange(false)

      assertThat(secondEmitted.await(5, TimeUnit.SECONDS)).isTrue()
      job.cancelAndJoin()

      assertThat(emissions[0]).hasSize(1)
      assertThat(emissions[1]).isEmpty()
    }

  @Test
  fun loadMediaStoreData_serializesAndConflatesRapidOnChangeCallbacks() = runBlocking {
    val firstStarted = CountDownLatch(1)
    val allowFirstToFinish = CountDownLatch(1)
    val secondEmitted = CountDownLatch(2)
    provider.onQuery = { seq ->
      if (seq == 1) {
        firstStarted.countDown()
        allowFirstToFinish.await(5, TimeUnit.SECONDS)
      }
      listOf(
        MediaRow(
          id = seq.toLong(),
          isVideo = false,
          mimeType = "image/jpeg",
          displayName = "gen_$seq.jpg",
        )
      )
    }

    val emissions = mutableListOf<List<MediaStoreData>>()
    val job =
      launch(Dispatchers.Default) {
        MediaStoreDataSource(app).loadMediaStoreData().collect { list ->
          synchronized(emissions) { emissions.add(list) }
          secondEmitted.countDown()
        }
      }

    assertThat(firstStarted.await(5, TimeUnit.SECONDS)).isTrue()
    val observer =
      shadowOf(app.contentResolver)
        .getContentObservers(MediaStore.Files.getContentUri("external"))
        .first()
    repeat(20) { observer.onChange(false) }
    allowFirstToFinish.countDown()

    assertThat(secondEmitted.await(5, TimeUnit.SECONDS)).isTrue()
    Thread.sleep(50)
    job.cancelAndJoin()

    assertThat(provider.queryCount.get()).isEqualTo(2)
    assertThat(emissions.map { it.single().displayName })
      .containsExactly("gen_1.jpg", "gen_2.jpg")
      .inOrder()
    assertThat(
        shadowOf(app.contentResolver)
          .getContentObservers(MediaStore.Files.getContentUri("external"))
      )
      .isEmpty()
  }

  @Test
  fun loadMediaStoreData_whenCursorNullOrEmpty_emitsEmptyList() = runBlocking {
    provider.returnNullCursor.set(true)
    val nullResult = withTimeout(5_000) { MediaStoreDataSource(app).loadMediaStoreData().first() }
    assertThat(nullResult).isEmpty()

    provider.returnNullCursor.set(false)
    provider.rows = emptyList()
    val emptyResult = withTimeout(5_000) { MediaStoreDataSource(app).loadMediaStoreData().first() }
    assertThat(emptyResult).isEmpty()
  }

  @Test
  fun refresh_triggersNewQueryWithoutContentObserverChange() = runBlocking {
    provider.rows =
      listOf(MediaRow(id = 1L, isVideo = false, mimeType = "image/jpeg", displayName = "one.jpg"))
    val dataSource = MediaStoreDataSource(app)
    val emissions = mutableListOf<List<MediaStoreData>>()
    val firstEmitted = CountDownLatch(1)
    val secondEmitted = CountDownLatch(2)

    val job =
      launch(Dispatchers.Default) {
        dataSource.loadMediaStoreData().collect { list ->
          synchronized(emissions) { emissions.add(list) }
          firstEmitted.countDown()
          secondEmitted.countDown()
        }
      }

    assertThat(firstEmitted.await(5, TimeUnit.SECONDS)).isTrue()
    provider.rows =
      listOf(
        MediaRow(id = 1L, isVideo = false, mimeType = "image/jpeg", displayName = "one.jpg"),
        MediaRow(id = 2L, isVideo = true, mimeType = "video/mp4", displayName = "two.mp4"),
      )
    dataSource.refresh()

    assertThat(secondEmitted.await(5, TimeUnit.SECONDS)).isTrue()
    job.cancelAndJoin()

    assertThat(provider.queryCount.get()).isEqualTo(2)
    assertThat(emissions[0].map { it.displayName }).containsExactly("one.jpg")
    assertThat(emissions[1].map { it.displayName }).containsExactly("one.jpg", "two.mp4").inOrder()
  }

  @Test
  fun refresh_conflatesRapidCallsWhileQueryInFlightAndCleansUpOnCancel() = runBlocking {
    val firstStarted = CountDownLatch(1)
    val allowFirstToFinish = CountDownLatch(1)
    val secondEmitted = CountDownLatch(2)
    provider.onQuery = { seq ->
      if (seq == 1) {
        firstStarted.countDown()
        allowFirstToFinish.await(5, TimeUnit.SECONDS)
      }
      listOf(
        MediaRow(
          id = seq.toLong(),
          isVideo = false,
          mimeType = "image/jpeg",
          displayName = "refresh_$seq.jpg",
        )
      )
    }

    val dataSource = MediaStoreDataSource(app)
    val emissions = mutableListOf<List<MediaStoreData>>()
    val job =
      launch(Dispatchers.Default) {
        dataSource.loadMediaStoreData().collect { list ->
          synchronized(emissions) { emissions.add(list) }
          secondEmitted.countDown()
        }
      }

    assertThat(firstStarted.await(5, TimeUnit.SECONDS)).isTrue()
    repeat(10) { dataSource.refresh() }
    allowFirstToFinish.countDown()

    assertThat(secondEmitted.await(5, TimeUnit.SECONDS)).isTrue()
    Thread.sleep(50)
    job.cancelAndJoin()

    assertThat(provider.queryCount.get()).isEqualTo(2)
    assertThat(emissions.map { it.single().displayName })
      .containsExactly("refresh_1.jpg", "refresh_2.jpg")
      .inOrder()

    dataSource.refresh()
    Thread.sleep(50)
    assertThat(provider.queryCount.get()).isEqualTo(2)
  }

  @Test
  fun refresh_whenNoActiveCollectors_isNoOpAndNextCollectionLoadsCurrentRows() {
    runBlocking {
      val dataSource = MediaStoreDataSource(app)
      dataSource.refresh()
      assertThat(provider.queryCount.get()).isEqualTo(0)

      provider.rows =
        listOf(MediaRow(id = 7L, isVideo = false, mimeType = "image/jpeg", displayName = "new.jpg"))
      val items = withTimeout(5_000) { dataSource.loadMediaStoreData().first() }

      assertThat(provider.queryCount.get()).isEqualTo(1)
      assertThat(items.map { it.displayName }).containsExactly("new.jpg")
    }
  }

  @Test
  @Config(sdk = [33])
  fun loadMediaStoreData_api33_queriesMediaStoreCleanly() {
    runBlocking {
      provider.rows =
        listOf(
          MediaRow(id = 33L, isVideo = false, mimeType = "image/jpeg", displayName = "a33.jpg")
        )

      val items = withTimeout(5_000) { MediaStoreDataSource(app).loadMediaStoreData().first() }

      assertThat(items.map { it.displayName }).containsExactly("a33.jpg")
    }
  }

  private data class MediaRow(
    val id: Long,
    val isVideo: Boolean,
    val mimeType: String,
    val displayName: String,
  )

  private class FakeMediaProvider : ContentProvider() {
    val queryCount = AtomicInteger(0)
    val throwSecurityException = AtomicBoolean(false)
    val returnNullCursor = AtomicBoolean(false)
    @Volatile var rows: List<MediaRow> = emptyList()
    @Volatile var onQuery: ((Int) -> List<MediaRow>)? = null

    override fun onCreate(): Boolean = true

    override fun query(
      uri: Uri,
      projection: Array<out String>?,
      selection: String?,
      selectionArgs: Array<out String>?,
      sortOrder: String?,
    ): Cursor? {
      val seq = queryCount.incrementAndGet()
      if (throwSecurityException.get()) {
        throw SecurityException("Read media permission revoked")
      }
      if (returnNullCursor.get()) {
        return null
      }
      val activeRows = onQuery?.invoke(seq) ?: rows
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
