package com.bumptech.glide.load.resource.bitmap;

import static com.google.common.truth.Truth.assertThat;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.engine.Resource;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.annotation.Config;

@RunWith(AndroidJUnit4.class)
@Config(sdk = Build.VERSION_CODES.VANILLA_ICE_CREAM)
public final class UriBitmapImageDecoderResourceDecoderTest {

  @Rule public final TemporaryFolder tempFolder = new TemporaryFolder();

  private Context context;
  private UriBitmapImageDecoderResourceDecoder decoder;
  private Options options;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    decoder = new UriBitmapImageDecoderResourceDecoder(context);
    options = new Options();
  }

  @Test
  public void handles_returnsTrueForUri() throws IOException {
    ContentValues values = new ContentValues();
    values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
    Uri uri =
        context.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
    assertThat(decoder.handles(uri, options)).isTrue();
  }

  @Test
  public void decode_withNonExistentUri_returnsNull() throws IOException {
    Uri uri = Uri.parse("file:///non-existent-file.png");
    assertThat(decoder.decode(uri, /* width= */ 100, /* height= */ 100, options)).isNull();
  }

  @Test
  public void handles_returnsTrueForFileUri() throws IOException {
    Uri uri = Uri.parse("file:///path/to/image.png");
    assertThat(decoder.handles(uri, options)).isTrue();
  }

  @Test
  public void handles_returnsTrueForResourceUri() throws IOException {
    Uri uri = Uri.parse("android.resource://com.bumptech.glide.test/raw/image");
    assertThat(decoder.handles(uri, options)).isTrue();
  }

  @Test
  public void handles_returnsFalseForHttpUri() throws IOException {
    Uri uri = Uri.parse("http://example.com/image.png");
    assertThat(decoder.handles(uri, options)).isFalse();
  }

  @Test
  public void handles_returnsFalseForGifUri() throws IOException {
    ContentValues values = new ContentValues();
    values.put(MediaStore.Images.Media.MIME_TYPE, "image/gif");
    Uri uri =
        context.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
    assertThat(decoder.handles(uri, options)).isFalse();
  }

  @Test
  public void handles_withTargetFrameOption_returnsFalse() throws IOException {
    Uri uri = Uri.parse("file:///path/to/image.png");
    options.set(VideoDecoder.TARGET_FRAME, 1000L);
    assertThat(decoder.handles(uri, options)).isFalse();
  }

  @Test
  public void handles_withZeroTargetFrameOption_returnsFalse() throws IOException {
    Uri uri = Uri.parse("file:///path/to/image.png");
    options.set(VideoDecoder.TARGET_FRAME, 0L);
    assertThat(decoder.handles(uri, options)).isFalse();
  }

  @Test
  public void handles_onlyRejectPositiveVideoFrames_zeroTargetFrame_returnsTrueForImageUri()
      throws IOException {
    UriBitmapImageDecoderResourceDecoder positiveFrameOnlyDecoder =
        new UriBitmapImageDecoderResourceDecoder(
            context, /* onlyRejectPositiveVideoFrames= */ true);
    Uri uri = Uri.parse("file:///path/to/image.png");
    options.set(VideoDecoder.TARGET_FRAME, 0L);
    assertThat(positiveFrameOnlyDecoder.handles(uri, options)).isTrue();
  }

  @Test
  public void handles_onlyRejectPositiveVideoFrames_zeroTargetFrame_returnsFalseForVideoUri()
      throws IOException {
    UriBitmapImageDecoderResourceDecoder positiveFrameOnlyDecoder =
        new UriBitmapImageDecoderResourceDecoder(
            context, /* onlyRejectPositiveVideoFrames= */ true);
    Uri uri = Uri.parse("file:///path/to/video.mp4");
    options.set(VideoDecoder.TARGET_FRAME, 0L);
    assertThat(positiveFrameOnlyDecoder.handles(uri, options)).isFalse();
  }

  @Test
  public void handles_onlyRejectPositiveVideoFrames_positiveTargetFrame_returnsFalse()
      throws IOException {
    UriBitmapImageDecoderResourceDecoder positiveFrameOnlyDecoder =
        new UriBitmapImageDecoderResourceDecoder(
            context, /* onlyRejectPositiveVideoFrames= */ true);
    Uri uri = Uri.parse("file:///path/to/image.png");
    options.set(VideoDecoder.TARGET_FRAME, 1000L);
    assertThat(positiveFrameOnlyDecoder.handles(uri, options)).isFalse();
  }

  @Test
  // Robolectric 4.16.1's ShadowNativeImageDecoder caps nCreate/nDecodeBitmap shadows at
  // maxSdk = 34, whereas UriBitmapImageDecoderResourceDecoder.decode uses standard API 28+
  // ImageDecoder.createSource(ContentResolver, Uri).
  @Config(sdk = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
  public void decode_solidColor_returnsExactColor() throws IOException {
    Bitmap bmp = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888);
    Canvas canvas = new Canvas(bmp);
    canvas.drawColor(Color.RED);

    Robolectric.setupContentProvider(FileBackedImageContentProvider.class, IMAGE_AUTHORITY);
    File imageFile = tempFolder.newFile("solid.png");
    try (FileOutputStream fos = new FileOutputStream(imageFile)) {
      assertThat(bmp.compress(Bitmap.CompressFormat.PNG, 0, fos)).isTrue();
    }
    Uri uri =
        new Uri.Builder()
            .scheme(ContentResolver.SCHEME_CONTENT)
            .authority(IMAGE_AUTHORITY)
            .path(imageFile.getAbsolutePath())
            .build();

    Resource<Bitmap> resource = decoder.decode(uri, /* width= */ 100, /* height= */ 100, options);
    assertThat(resource).isNotNull();
    Bitmap decoded = resource.get();

    assertThat(decoded.getPixel(0, 0)).isEqualTo(Color.RED);
  }

  @Test
  public void handles_returnsFalseForVideoUri() throws IOException {
    ContentValues values = new ContentValues();
    values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
    Uri uri =
        context.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
    assertThat(decoder.handles(uri, options)).isFalse();
  }

  @Test
  public void handles_returnsFalseForVideoFileUri() throws IOException {
    Uri uri = Uri.parse("file:///path/to/video.mp4");
    assertThat(decoder.handles(uri, options)).isFalse();
  }

  @Test
  public void handles_returnsFalseForTextUri() throws IOException {
    ContentValues values = new ContentValues();
    values.put(MediaStore.Files.FileColumns.MIME_TYPE, "text/plain");
    Uri uri =
        context.getContentResolver().insert(MediaStore.Files.getContentUri("external"), values);
    assertThat(decoder.handles(uri, options)).isFalse();
  }

  @Test
  public void handles_returnsFalseForUnknownExtensionFileUri() throws IOException {
    Uri uri = Uri.parse("file:///path/to/file.unknown");
    assertThat(decoder.handles(uri, options)).isFalse();
  }

  @Test
  public void handles_contentUriWithImageExtension_usesExtensionWithoutQueryingProvider()
      throws IOException {
    Robolectric.setupContentProvider(CountingVideoContentProvider.class, FAKE_AUTHORITY);
    Uri uri = Uri.parse("content://" + FAKE_AUTHORITY + "/12345.jpg");

    assertThat(decoder.handles(uri, options)).isTrue();
    assertThat(CountingVideoContentProvider.getTypeCalls).isEqualTo(0);
  }

  @Test
  public void handles_contentUriWithoutExtension_fallsBackToProviderType() throws IOException {
    Robolectric.setupContentProvider(CountingVideoContentProvider.class, FAKE_AUTHORITY);
    Uri uri = Uri.parse("content://" + FAKE_AUTHORITY + "/12345");

    assertThat(decoder.handles(uri, options)).isFalse();
    assertThat(CountingVideoContentProvider.getTypeCalls).isEqualTo(1);
  }

  @Test
  public void handles_mediaStoreVideoUri_returnsFalseWithoutQueryingProvider() throws IOException {
    Robolectric.setupContentProvider(CountingVideoContentProvider.class, MediaStore.AUTHORITY);
    Uri uri = Uri.parse("content://media/external/video/media/12345");

    assertThat(decoder.handles(uri, options)).isFalse();
    assertThat(CountingVideoContentProvider.getTypeCalls).isEqualTo(0);
  }

  @Test
  public void
      handles_onlyRejectPositiveVideoFrames_zeroTargetFrame_mediaStoreVideoUri_skipsProvider()
          throws IOException {
    UriBitmapImageDecoderResourceDecoder positiveFrameOnlyDecoder =
        new UriBitmapImageDecoderResourceDecoder(
            context, /* onlyRejectPositiveVideoFrames= */ true);
    Robolectric.setupContentProvider(CountingVideoContentProvider.class, MediaStore.AUTHORITY);
    Uri uri = Uri.parse("content://media/external/video/media/12345");
    options.set(VideoDecoder.TARGET_FRAME, 0L);

    assertThat(positiveFrameOnlyDecoder.handles(uri, options)).isFalse();
    assertThat(CountingVideoContentProvider.getTypeCalls).isEqualTo(0);
  }

  @Test
  // Robolectric 4.16.1's ShadowNativeImageDecoder caps nCreate/nDecodeBitmap shadows at
  // maxSdk = 34, whereas UriBitmapImageDecoderResourceDecoder.decode uses standard API 28+
  // ImageDecoder.createSource(ContentResolver, Uri).
  @Config(sdk = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
  public void decode_elongatedImage_floorsTargetSizeToAtLeastOnePixel() throws IOException {
    Bitmap bmp = Bitmap.createBitmap(1000, 2, Bitmap.Config.ARGB_8888);

    Robolectric.setupContentProvider(FileBackedImageContentProvider.class, IMAGE_AUTHORITY);
    File imageFile = tempFolder.newFile("elongated.png");
    try (FileOutputStream fos = new FileOutputStream(imageFile)) {
      assertThat(bmp.compress(Bitmap.CompressFormat.PNG, 0, fos)).isTrue();
    }
    Uri uri =
        new Uri.Builder()
            .scheme(ContentResolver.SCHEME_CONTENT)
            .authority(IMAGE_AUTHORITY)
            .path(imageFile.getAbsolutePath())
            .build();

    options.set(DownsampleStrategy.OPTION, DownsampleStrategy.FIT_CENTER);
    Resource<Bitmap> resource = decoder.decode(uri, /* width= */ 10, /* height= */ 10, options);

    assertThat(resource).isNotNull();
    assertThat(resource.get().getWidth()).isEqualTo(10);
    assertThat(resource.get().getHeight()).isEqualTo(1);
  }

  private static final String FAKE_AUTHORITY = "com.bumptech.glide.test.fake";
  private static final String IMAGE_AUTHORITY = "com.bumptech.glide.test.image";

  /**
   * File-backed {@link ContentProvider} so Robolectric native {@link android.graphics.ImageDecoder}
   * receives a real seekable file descriptor via {@link #openAssetFile(Uri, String)}.
   */
  public static final class FileBackedImageContentProvider extends ContentProvider {

    @Override
    public boolean onCreate() {
      return true;
    }

    @Nullable
    @Override
    public String getType(@NonNull Uri uri) {
      return "image/png";
    }

    @Nullable
    @Override
    public AssetFileDescriptor openAssetFile(@NonNull Uri uri, @NonNull String mode)
        throws FileNotFoundException {
      String path = uri.getPath();
      if (path == null) {
        throw new FileNotFoundException("Missing path for URI: " + uri);
      }
      File file = new File(path);
      if (!file.exists()) {
        throw new FileNotFoundException("File does not exist: " + file);
      }
      return new AssetFileDescriptor(
          ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY),
          0,
          AssetFileDescriptor.UNKNOWN_LENGTH);
    }

    @Nullable
    @Override
    public Cursor query(
        @NonNull Uri uri,
        @Nullable String[] projection,
        @Nullable String selection,
        @Nullable String[] selectionArgs,
        @Nullable String sortOrder) {
      return null;
    }

    @Nullable
    @Override
    public Uri insert(@NonNull Uri uri, @Nullable ContentValues values) {
      return null;
    }

    @Override
    public int delete(
        @NonNull Uri uri, @Nullable String selection, @Nullable String[] selectionArgs) {
      return 0;
    }

    @Override
    public int update(
        @NonNull Uri uri,
        @Nullable ContentValues values,
        @Nullable String selection,
        @Nullable String[] selectionArgs) {
      return 0;
    }
  }

  public static final class CountingVideoContentProvider extends ContentProvider {
    static int getTypeCalls;

    @Override
    public boolean onCreate() {
      getTypeCalls = 0;
      return true;
    }

    @Nullable
    @Override
    public String getType(@NonNull Uri uri) {
      getTypeCalls++;
      return "video/mp4";
    }

    @Nullable
    @Override
    public Cursor query(
        @NonNull Uri uri,
        @Nullable String[] projection,
        @Nullable String selection,
        @Nullable String[] selectionArgs,
        @Nullable String sortOrder) {
      return null;
    }

    @Nullable
    @Override
    public Uri insert(@NonNull Uri uri, @Nullable ContentValues values) {
      return null;
    }

    @Override
    public int delete(
        @NonNull Uri uri, @Nullable String selection, @Nullable String[] selectionArgs) {
      return 0;
    }

    @Override
    public int update(
        @NonNull Uri uri,
        @Nullable ContentValues values,
        @Nullable String selection,
        @Nullable String[] selectionArgs) {
      return 0;
    }
  }
}
