package com.bumptech.glide.benchmark;

import static com.google.common.truth.Truth.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ApplicationProvider;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;

@RunWith(RobolectricTestRunner.class)
public class MediaStoreBenchmarkHelperTest {
  private final Context app = ApplicationProvider.getApplicationContext();

  @Test
  public void resourceUriFromId_buildsAndroidResourceUri() {
    Uri uri = MediaStoreBenchmarkHelper.resourceUriFromId(app, R.raw.small);

    assertThat(uri.getScheme()).isEqualTo(ContentResolver.SCHEME_ANDROID_RESOURCE);
    assertThat(uri.getAuthority()).isEqualTo(app.getPackageName());
    assertThat(uri.getPathSegments()).containsExactly("raw", "small").inOrder();
  }

  @Test
  @Config(sdk = 23)
  public void insertQueryAndDeleteMediaStore_worksOnApi23WithoutIsPendingOrApi30Delete()
      throws Exception {
    FakeMediaProvider provider = registerFakeMediaProvider();

    Uri inserted = MediaStoreBenchmarkHelper.insertMediaStoreImage(app, R.raw.small);
    assertThat(inserted).isNotNull();
    assertThat(provider.insertedValues).hasSize(1);
    assertThat(provider.insertedValues.get(0).containsKey(MediaStore.MediaColumns.IS_PENDING))
        .isFalse();
    assertThat(provider.updatedValues).isEmpty();

    String filepath = MediaStoreBenchmarkHelper.getMediaStoreFilepath(app, inserted);
    assertThat(filepath).isNotNull();
    assertThat(new File(filepath).length()).isEqualTo(readRawResource(R.raw.small).length);

    assertThat(MediaStoreBenchmarkHelper.deleteMediaStoreUri(app, inserted)).isTrue();
    assertThat(MediaStoreBenchmarkHelper.deleteMediaStoreUri(app, inserted)).isFalse();
    assertThat(MediaStoreBenchmarkHelper.deleteMediaStoreUri(app, null)).isFalse();
  }

  @Test
  @Config(sdk = 28)
  public void insertAndDeleteMediaStore_worksOnApi28WithoutNoSuchMethodError() throws Exception {
    FakeMediaProvider provider = registerFakeMediaProvider();

    Uri inserted = MediaStoreBenchmarkHelper.insertMediaStoreImage(app, R.raw.small);
    assertThat(inserted).isNotNull();
    assertThat(provider.insertedValues.get(0).containsKey(MediaStore.MediaColumns.IS_PENDING))
        .isFalse();

    File backingFile = provider.filesByUri.get(inserted);
    assertThat(backingFile).isNotNull();
    assertThat(backingFile.exists()).isTrue();
    assertThat(MediaStoreBenchmarkHelper.deleteMediaStoreUri(app, inserted)).isTrue();
    assertThat(backingFile.exists()).isFalse();
  }

  @Test
  @Config(sdk = 29)
  public void insertMediaStoreImage_setsAndClearsIsPendingOnApi29() throws Exception {
    FakeMediaProvider provider = registerFakeMediaProvider();

    Uri inserted = MediaStoreBenchmarkHelper.insertMediaStoreImage(app, R.raw.small);
    assertThat(inserted).isNotNull();
    assertThat(provider.insertedValues).hasSize(1);
    assertThat(provider.insertedValues.get(0).getAsInteger(MediaStore.MediaColumns.IS_PENDING))
        .isEqualTo(1);
    assertThat(provider.updatedValues).hasSize(1);
    assertThat(provider.updatedValues.get(0).getAsInteger(MediaStore.MediaColumns.IS_PENDING))
        .isEqualTo(0);

    byte[] expectedBytes = readRawResource(R.raw.small);
    File writtenFile = provider.filesByUri.get(inserted);
    assertThat(writtenFile.length()).isEqualTo(expectedBytes.length);

    assertThat(MediaStoreBenchmarkHelper.deleteMediaStoreUri(app, inserted)).isTrue();
  }

  @Test
  public void insertMediaStoreImage_handlesNullAndSecurityExceptionsGracefully()
      throws Exception {
    ContentResolver resolver = mock(ContentResolver.class);
    Context context = contextWithResolver(resolver);

    when(resolver.insert(eq(MediaStore.Images.Media.EXTERNAL_CONTENT_URI), any()))
        .thenReturn(null);
    assertThat(MediaStoreBenchmarkHelper.insertMediaStoreImage(context, R.raw.small)).isNull();

    when(resolver.insert(eq(MediaStore.Images.Media.EXTERNAL_CONTENT_URI), any()))
        .thenThrow(new SecurityException("denied"))
        .thenThrow(new IllegalArgumentException("bad arg"))
        .thenThrow(new UnsupportedOperationException("unsupported"));
    assertThat(MediaStoreBenchmarkHelper.insertMediaStoreImage(context, R.raw.small)).isNull();
    assertThat(MediaStoreBenchmarkHelper.insertMediaStoreImage(context, R.raw.small)).isNull();
    assertThat(MediaStoreBenchmarkHelper.insertMediaStoreImage(context, R.raw.small)).isNull();
  }

  @Test
  public void insertMediaStoreImage_cleansUpPartialRowWhenOutputStreamNullOrThrows()
      throws Exception {
    ContentResolver resolver = mock(ContentResolver.class);
    Context context = contextWithResolver(resolver);
    Uri rowUri = Uri.parse("content://media/external/images/media/42");

    when(resolver.insert(eq(MediaStore.Images.Media.EXTERNAL_CONTENT_URI), any()))
        .thenReturn(rowUri);
    when(resolver.openOutputStream(rowUri)).thenReturn(null);

    assertThat(MediaStoreBenchmarkHelper.insertMediaStoreImage(context, R.raw.small)).isNull();
    verify(resolver).delete(eq(rowUri), isNull(), isNull());

    when(resolver.openOutputStream(rowUri)).thenThrow(new SecurityException("cannot open"));
    assertThat(MediaStoreBenchmarkHelper.insertMediaStoreImage(context, R.raw.small)).isNull();
  }

  @Test
  public void deleteMediaStoreUri_handlesNullAndProviderExceptions() {
    ContentResolver resolver = mock(ContentResolver.class);
    Context context = contextWithResolver(resolver);
    Uri rowUri = Uri.parse("content://media/external/images/media/99");

    assertThat(MediaStoreBenchmarkHelper.deleteMediaStoreUri(context, null)).isFalse();
    verify(resolver, never()).delete(any(), any(), any());

    when(resolver.delete(eq(rowUri), isNull(), isNull()))
        .thenThrow(new SecurityException("denied"))
        .thenThrow(new IllegalArgumentException("invalid"))
        .thenThrow(new UnsupportedOperationException("unsupported"));

    assertThat(MediaStoreBenchmarkHelper.deleteMediaStoreUri(context, rowUri)).isFalse();
    assertThat(MediaStoreBenchmarkHelper.deleteMediaStoreUri(context, rowUri)).isFalse();
    assertThat(MediaStoreBenchmarkHelper.deleteMediaStoreUri(context, rowUri)).isFalse();
  }

  @Test
  @SuppressWarnings("deprecation")
  public void getMediaStoreFilepath_handlesNullAndMalformedCursorsAndExceptions() {
    ContentResolver resolver = mock(ContentResolver.class);
    Context context = contextWithResolver(resolver);
    Uri rowUri = Uri.parse("content://media/external/images/media/7");

    assertThat(MediaStoreBenchmarkHelper.getMediaStoreFilepath(context, null)).isNull();

    when(resolver.query(eq(rowUri), any(), isNull(), isNull(), isNull())).thenReturn(null);
    assertThat(MediaStoreBenchmarkHelper.getMediaStoreFilepath(context, rowUri)).isNull();

    when(resolver.query(eq(rowUri), any(), isNull(), isNull(), isNull()))
        .thenThrow(new SecurityException("denied"))
        .thenThrow(new IllegalArgumentException("bad uri"))
        .thenThrow(new UnsupportedOperationException("unsupported"));
    assertThat(MediaStoreBenchmarkHelper.getMediaStoreFilepath(context, rowUri)).isNull();
    assertThat(MediaStoreBenchmarkHelper.getMediaStoreFilepath(context, rowUri)).isNull();
    assertThat(MediaStoreBenchmarkHelper.getMediaStoreFilepath(context, rowUri)).isNull();

    MatrixCursor emptyCursor = new MatrixCursor(new String[] {MediaStore.Images.Media.DATA});
    when(resolver.query(eq(rowUri), any(), isNull(), isNull(), isNull())).thenReturn(emptyCursor);
    assertThat(MediaStoreBenchmarkHelper.getMediaStoreFilepath(context, rowUri)).isNull();
    assertThat(emptyCursor.isClosed()).isTrue();

    MatrixCursor missingColumnCursor = new MatrixCursor(new String[] {"other_col"});
    missingColumnCursor.addRow(new Object[] {"/tmp/ignored.jpg"});
    when(resolver.query(eq(rowUri), any(), isNull(), isNull(), isNull()))
        .thenReturn(missingColumnCursor);
    assertThat(MediaStoreBenchmarkHelper.getMediaStoreFilepath(context, rowUri)).isNull();
    assertThat(missingColumnCursor.isClosed()).isTrue();

    MatrixCursor nullPathCursor = new MatrixCursor(new String[] {MediaStore.Images.Media.DATA});
    nullPathCursor.addRow(new Object[] {null});
    when(resolver.query(eq(rowUri), any(), isNull(), isNull(), isNull()))
        .thenReturn(nullPathCursor);
    assertThat(MediaStoreBenchmarkHelper.getMediaStoreFilepath(context, rowUri)).isNull();
    assertThat(nullPathCursor.isClosed()).isTrue();

    MatrixCursor validCursor = new MatrixCursor(new String[] {MediaStore.Images.Media.DATA});
    validCursor.addRow(new Object[] {"/sdcard/Pictures/glide.jpg"});
    when(resolver.query(eq(rowUri), any(), isNull(), isNull(), isNull())).thenReturn(validCursor);
    assertThat(MediaStoreBenchmarkHelper.getMediaStoreFilepath(context, rowUri))
        .isEqualTo("/sdcard/Pictures/glide.jpg");
    assertThat(validCursor.isClosed()).isTrue();
  }

  private Context contextWithResolver(final ContentResolver resolver) {
    return new ContextWrapper(app) {
      @Override
      public ContentResolver getContentResolver() {
        return resolver;
      }
    };
  }

  private FakeMediaProvider registerFakeMediaProvider() {
    FakeMediaProvider provider = new FakeMediaProvider(app.getCacheDir());
    ProviderInfo info = new ProviderInfo();
    info.authority = MediaStore.AUTHORITY;
    provider.attachInfo(app, info);
    ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider);
    return provider;
  }

  private byte[] readRawResource(int rawResId) throws IOException {
    try (InputStream is = app.getResources().openRawResource(rawResId);
        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      byte[] buf = new byte[8192];
      int read;
      while ((read = is.read(buf)) != -1) {
        out.write(buf, 0, read);
      }
      return out.toByteArray();
    }
  }

  private static final class FakeMediaProvider extends ContentProvider {
    private final File storageDir;
    private final List<ContentValues> insertedValues = new ArrayList<>();
    private final List<ContentValues> updatedValues = new ArrayList<>();
    private final Map<Uri, File> filesByUri = new HashMap<>();
    private long nextId = 1L;

    FakeMediaProvider(File storageDir) {
      this.storageDir = storageDir;
    }

    @Override
    public boolean onCreate() {
      return true;
    }

    @Nullable
    @Override
    public Uri insert(@NonNull Uri uri, @Nullable ContentValues values) {
      ContentValues copy = values == null ? new ContentValues() : new ContentValues(values);
      insertedValues.add(copy);
      long id = nextId++;
      Uri rowUri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
      try {
        File backingFile = File.createTempFile("fake_media_" + id, ".jpg", storageDir);
        filesByUri.put(rowUri, backingFile);
        return rowUri;
      } catch (IOException e) {
        throw new IllegalStateException(e);
      }
    }

    @Override
    public int update(
        @NonNull Uri uri,
        @Nullable ContentValues values,
        @Nullable String selection,
        @Nullable String[] selectionArgs) {
      if (!filesByUri.containsKey(uri)) {
        return 0;
      }
      if (values != null) {
        updatedValues.add(new ContentValues(values));
      }
      return 1;
    }

    @Override
    public int delete(
        @NonNull Uri uri, @Nullable String selection, @Nullable String[] selectionArgs) {
      File file = filesByUri.remove(uri);
      if (file == null) {
        return 0;
      }
      file.delete();
      return 1;
    }

    @Nullable
    @Override
    @SuppressWarnings("deprecation")
    public Cursor query(
        @NonNull Uri uri,
        @Nullable String[] projection,
        @Nullable String selection,
        @Nullable String[] selectionArgs,
        @Nullable String sortOrder) {
      File file = filesByUri.get(uri);
      MatrixCursor cursor = new MatrixCursor(new String[] {MediaStore.Images.Media.DATA});
      if (file != null) {
        cursor.addRow(new Object[] {file.getAbsolutePath()});
      }
      return cursor;
    }

    @Nullable
    @Override
    public String getType(@NonNull Uri uri) {
      return "image/jpeg";
    }

    @Nullable
    @Override
    public ParcelFileDescriptor openFile(@NonNull Uri uri, @NonNull String mode)
        throws FileNotFoundException {
      File file = filesByUri.get(uri);
      if (file == null) {
        throw new FileNotFoundException("Unknown URI: " + uri);
      }
      int pfdMode =
          mode.contains("w")
              ? ParcelFileDescriptor.MODE_READ_WRITE | ParcelFileDescriptor.MODE_TRUNCATE
              : ParcelFileDescriptor.MODE_READ_ONLY;
      return ParcelFileDescriptor.open(file, pfdMode);
    }
  }
}
