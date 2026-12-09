package com.bumptech.glide.samples.gallery

import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.os.Parcelable
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.provider.MediaStore.MediaColumns
import androidx.compose.runtime.Immutable
import androidx.core.graphics.createBitmap
import com.bumptech.glide.util.Preconditions
import com.bumptech.glide.util.Util
import java.io.File
import java.io.FileOutputStream
import java.util.ArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Loads metadata from the media store for images and videos. */
class MediaStoreDataSource
internal constructor(
  private val context: Context,
) {
  private val refreshCallbacks = CopyOnWriteArraySet<() -> Unit>()

  /** Signals active [loadMediaStoreData] collectors to re-query MediaStore. */
  fun refresh() {
    for (callback in refreshCallbacks) {
      callback()
    }
  }

  fun loadMediaStoreData(): Flow<List<MediaStoreData>> = flow {
    val pendingRefresh = AtomicBoolean(true)
    val waiter = AtomicReference<CancellableContinuation<Unit>?>(null)
    val triggerRefresh: () -> Unit = {
      pendingRefresh.set(true)
      val cont = waiter.getAndSet(null)
      if (cont != null && cont.isActive) {
        cont.resume(Unit)
      }
    }
    val contentObserver =
      object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
          super.onChange(selfChange)
          triggerRefresh()
        }
      }

    val contentResolver = context.contentResolver
    contentResolver.registerContentObserver(
      MEDIA_STORE_FILE_URI,
      /* notifyForDescendants=*/ true,
      contentObserver,
    )
    refreshCallbacks.add(triggerRefresh)
    try {
      while (true) {
        if (pendingRefresh.getAndSet(false)) {
          emit(withContext(Dispatchers.IO) { querySafely() })
        } else {
          awaitRefresh(pendingRefresh, waiter)
        }
      }
    } finally {
      refreshCallbacks.remove(triggerRefresh)
      waiter.getAndSet(null)
      contentResolver.unregisterContentObserver(contentObserver)
    }
  }

  /** Generates and emits deterministic local JPEG files for Macrobenchmark runs. */
  fun loadBenchmarkFixtureData(): Flow<List<MediaStoreData>> = flow {
    emit(withContext(Dispatchers.IO) { ensureBenchmarkFixtures() })
  }

  private fun ensureBenchmarkFixtures(): List<MediaStoreData> {
    val fixtureDir = File(context.cacheDir, BENCHMARK_FIXTURE_DIR)
    fixtureDir.mkdirs()
    val paint = Paint()
    val items = ArrayList<MediaStoreData>(BENCHMARK_FIXTURE_COUNT)
    for (index in 0 until BENCHMARK_FIXTURE_COUNT) {
      val file = File(fixtureDir, "fixture_${index.toString().padStart(2, '0')}.jpg")
      if (!file.isFile || file.length() == 0L) {
        writeDeterministicFixtureImage(file, index, paint)
      }
      items.add(
        MediaStoreData(
          type = Type.IMAGE,
          rowId = (index + 1).toLong(),
          uri = Uri.fromFile(file),
          mimeType = BENCHMARK_FIXTURE_MIME_TYPE,
          dateModified = BENCHMARK_BASE_DATE_MODIFIED + index,
          orientation = 0,
          dateTaken = BENCHMARK_BASE_DATE_TAKEN + index * BENCHMARK_DATE_STEP_MS,
          displayName = file.name,
        )
      )
    }
    return items
  }

  private fun writeDeterministicFixtureImage(file: File, index: Int, paint: Paint) {
    val bitmap = createBitmap(BENCHMARK_IMAGE_SIZE_PX, BENCHMARK_IMAGE_SIZE_PX)
    try {
      val canvas = Canvas(bitmap)
      val red = (index * COLOR_STEP_R) % COLOR_CHANNEL_MOD
      val green = (index * COLOR_STEP_G + COLOR_OFFSET_G) % COLOR_CHANNEL_MOD
      val blue = (index * COLOR_STEP_B + COLOR_OFFSET_B) % COLOR_CHANNEL_MOD
      canvas.drawColor(Color.rgb(red, green, blue))
      paint.color = Color.rgb(COLOR_MAX - red, COLOR_MAX - green, COLOR_MAX - blue)
      val stripeTop = ((index % STRIPE_BANDS) * STRIPE_HEIGHT_PX).toFloat()
      canvas.drawRect(
        0f,
        stripeTop,
        BENCHMARK_IMAGE_SIZE_PX.toFloat(),
        stripeTop + STRIPE_HEIGHT_PX,
        paint,
      )
      FileOutputStream(file).use { out ->
        bitmap.compress(Bitmap.CompressFormat.JPEG, BENCHMARK_JPEG_QUALITY, out)
      }
    } finally {
      bitmap.recycle()
    }
  }

  private fun querySafely(): List<MediaStoreData> =
    try {
      query()
    } catch (_: SecurityException) {
      emptyList()
    }

  private fun query(): List<MediaStoreData> {
    Preconditions.checkArgument(
      Util.isOnBackgroundThread(),
      "Can only query from a background thread",
    )
    val cursor =
      context.contentResolver.query(
        MEDIA_STORE_FILE_URI,
        PROJECTION,
        SELECTION,
        /* selectionArgs= */ null,
        SORT_ORDER,
      )
    return cursor?.use { readCursor(it) } ?: emptyList()
  }

  private fun readCursor(cursor: Cursor): List<MediaStoreData> {
    val count = cursor.count
    if (count <= 0) {
      return emptyList()
    }
    val idColNum = cursor.getColumnIndexOrThrow(MediaColumns._ID)
    val dateTakenColNum = cursor.getColumnIndexOrThrow(MediaColumns.DATE_TAKEN)
    val dateModifiedColNum = cursor.getColumnIndexOrThrow(MediaColumns.DATE_MODIFIED)
    val mimeTypeColNum = cursor.getColumnIndexOrThrow(MediaColumns.MIME_TYPE)
    val orientationColNum = cursor.getColumnIndexOrThrow(MediaColumns.ORIENTATION)
    val mediaTypeColumnIndex = cursor.getColumnIndexOrThrow(FileColumns.MEDIA_TYPE)
    val displayNameIndex = cursor.getColumnIndexOrThrow(MediaColumns.DISPLAY_NAME)

    val data = ArrayList<MediaStoreData>(count)
    while (cursor.moveToNext()) {
      val id = cursor.getLong(idColNum)
      val dateTaken = cursor.getLong(dateTakenColNum)
      val mimeType = cursor.getString(mimeTypeColNum)
      val dateModified = cursor.getLong(dateModifiedColNum)
      val orientation = cursor.getInt(orientationColNum)
      val displayName = cursor.getString(displayNameIndex)
      val isImage = cursor.getInt(mediaTypeColumnIndex) == FileColumns.MEDIA_TYPE_IMAGE
      val type = if (isImage) Type.IMAGE else Type.VIDEO
      val baseUri =
        if (isImage) {
          MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        } else {
          MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
      data.add(
        MediaStoreData(
          type = type,
          rowId = id,
          uri = ContentUris.withAppendedId(baseUri, id),
          mimeType = mimeType,
          dateModified = dateModified,
          orientation = orientation,
          dateTaken = dateTaken,
          displayName = displayName,
        )
      )
    }
    return data
  }

  companion object {
    internal const val BENCHMARK_FIXTURE_COUNT = 24
    private const val BENCHMARK_FIXTURE_DIR = "benchmark_fixtures"
    private const val BENCHMARK_FIXTURE_MIME_TYPE = "image/jpeg"
    private const val BENCHMARK_IMAGE_SIZE_PX = 256
    private const val BENCHMARK_JPEG_QUALITY = 80
    private const val BENCHMARK_BASE_DATE_MODIFIED = 1_700_000_000L
    private const val BENCHMARK_BASE_DATE_TAKEN = 1_700_000_000_000L
    private const val BENCHMARK_DATE_STEP_MS = 1_000L
    private const val COLOR_STEP_R = 47
    private const val COLOR_STEP_G = 83
    private const val COLOR_STEP_B = 131
    private const val COLOR_OFFSET_G = 60
    private const val COLOR_OFFSET_B = 120
    private const val COLOR_CHANNEL_MOD = 256
    private const val COLOR_MAX = 255
    private const val STRIPE_BANDS = 4
    private const val STRIPE_HEIGHT_PX = 64

    private val MEDIA_STORE_FILE_URI = MediaStore.Files.getContentUri("external")
    private const val SELECTION =
      "${FileColumns.MEDIA_TYPE} = ${FileColumns.MEDIA_TYPE_IMAGE} OR " +
        "${FileColumns.MEDIA_TYPE} = ${FileColumns.MEDIA_TYPE_VIDEO}"
    private const val SORT_ORDER = "${MediaColumns.DATE_TAKEN} DESC"
    private val PROJECTION =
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

/** A data model containing data for a single media item. */
// Manually implements Parcelable to bypass compiler plugin deadlocks/unresolved
// reference issues between kotlin-parcelize and AGP 9.0's built-in Kotlin compiler support.
@Immutable
data class MediaStoreData(
  val type: Type,
  val rowId: Long,
  val uri: Uri,
  val mimeType: String?,
  val dateModified: Long,
  val orientation: Int,
  val dateTaken: Long,
  val displayName: String?,
) : Parcelable {

  @Suppress("DEPRECATION")
  constructor(parcel: Parcel) : this(
    Type.valueOf(parcel.readString() ?: Type.IMAGE.name),
    parcel.readLong(),
    parcel.readParcelable(Uri::class.java.classLoader) ?: Uri.EMPTY,
    parcel.readString(),
    parcel.readLong(),
    parcel.readInt(),
    parcel.readLong(),
    parcel.readString(),
  )

  override fun writeToParcel(parcel: Parcel, flags: Int) {
    parcel.writeString(type.name)
    parcel.writeLong(rowId)
    parcel.writeParcelable(uri, flags)
    parcel.writeString(mimeType)
    parcel.writeLong(dateModified)
    parcel.writeInt(orientation)
    parcel.writeLong(dateTaken)
    parcel.writeString(displayName)
  }

  override fun describeContents(): Int {
    return 0
  }

  companion object CREATOR : Parcelable.Creator<MediaStoreData> {
    override fun createFromParcel(parcel: Parcel): MediaStoreData {
      return MediaStoreData(parcel)
    }

    override fun newArray(size: Int): Array<MediaStoreData?> {
      return arrayOfNulls(size)
    }
  }
}

/** The type of data. */
enum class Type {
  VIDEO,
  IMAGE,
}

private suspend fun awaitRefresh(
  pendingRefresh: AtomicBoolean,
  waiter: AtomicReference<CancellableContinuation<Unit>?>,
) {
  suspendCancellableCoroutine { cont ->
    waiter.set(cont)
    cont.invokeOnCancellation { waiter.compareAndSet(cont, null) }
    if (pendingRefresh.get() && waiter.compareAndSet(cont, null) && cont.isActive) {
      cont.resume(Unit)
    }
  }
}
