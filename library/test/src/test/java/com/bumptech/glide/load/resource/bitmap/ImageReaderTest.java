package com.bumptech.glide.load.resource.bitmap;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.drawable.Drawable;
import android.os.Build.VERSION_CODES;
import android.util.DisplayMetrics;
import com.bumptech.glide.load.ImageHeaderParser;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceDecoder;
import com.bumptech.glide.load.data.InputStreamRewinder;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPoolAdapter;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.resource.DefaultOnHeaderDecodedListener;
import com.bumptech.glide.load.resource.drawable.AnimatedImageDecoder;
import com.bumptech.glide.load.resource.drawable.AnimatedWebpDecoder;
import com.bumptech.glide.testutil.TestResourceUtil;
import com.google.common.io.ByteStreams;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
public class ImageReaderTest {

  private static final String ROTATED_JPEG_RESOURCE_NAME = "issue387_rotated_jpeg.jpg";
  // Exceeds Skia's 4 KB GIF read buffer so seeking back before pre-frame extensions fails.
  private static final int LARGE_EXTENSION_PAYLOAD_SIZE = 28 * 1024;

  private List<ImageHeaderParser> parsers;
  private LruArrayPool byteArrayPool;

  @Before
  public void setUp() {
    parsers = new ArrayList<>();
    parsers.add(new DefaultImageHeaderParser());
    byteArrayPool = new LruArrayPool();
  }

  @Test
  public void byteBufferReader_heapBuffer_decodesBitmap() throws IOException {
    byte[] imageBytes = openResourceBytes(ROTATED_JPEG_RESOURCE_NAME);
    ByteBuffer buffer = ByteBuffer.wrap(imageBytes);
    ImageReader.ByteBufferReader reader =
        new ImageReader.ByteBufferReader(buffer, parsers, byteArrayPool);

    BitmapFactory.Options options = new BitmapFactory.Options();
    Bitmap bitmap = reader.decodeBitmap(options);

    assertThat(bitmap).isNotNull();
    assertThat(bitmap.getWidth()).isGreaterThan(0);
    assertThat(bitmap.getHeight()).isGreaterThan(0);
  }

  @Test
  public void byteBufferReader_directBuffer_decodesWithByteBufferStream() throws IOException {
    byte[] imageBytes = openResourceBytes(ROTATED_JPEG_RESOURCE_NAME);
    ByteBuffer buffer = ByteBuffer.allocateDirect(imageBytes.length);
    buffer.put(imageBytes);
    buffer.position(0);
    ImageReader.ByteBufferReader reader =
        new ImageReader.ByteBufferReader(
            buffer, parsers, byteArrayPool, /* enableDirectByteBufferDecoding= */ true);

    BitmapFactory.Options options = new BitmapFactory.Options();
    Bitmap bitmap = reader.decodeBitmap(options);

    assertThat(bitmap).isNotNull();
    assertThat(bitmap.getWidth()).isGreaterThan(0);
    assertThat(bitmap.getHeight()).isGreaterThan(0);
    // ByteBufferStream advances buffer.position() to its limit. Falling back to a copy rewinds the
    // buffer and copies from a duplicate, which would leave buffer.position() at 0.
    assertThat(buffer.position()).isEqualTo(buffer.limit());
  }

  @Test
  public void byteBufferReader_directBuffer_decodesBoundsWithByteBufferStream() throws IOException {
    ByteBuffer buffer = toDirectBuffer(openResourceBytes(ROTATED_JPEG_RESOURCE_NAME));
    ImageReader.ByteBufferReader reader =
        new ImageReader.ByteBufferReader(
            buffer, parsers, byteArrayPool, /* enableDirectByteBufferDecoding= */ true);

    BitmapFactory.Options options = new BitmapFactory.Options();
    options.inJustDecodeBounds = true;
    reader.decodeBitmap(options);

    assertThat(options.outWidth).isGreaterThan(0);
    assertThat(options.outHeight).isGreaterThan(0);
    // Bounds-only decodes always return null. Treating that as a failure would fall back to a
    // copy, which rewinds the buffer to position 0.
    assertThat(buffer.position()).isGreaterThan(0);
  }

  @Test
  public void byteBufferReader_sliceBuffer_decodesBitmap() throws IOException {
    byte[] imageBytes = openResourceBytes(ROTATED_JPEG_RESOURCE_NAME);
    ByteBuffer buffer = ByteBuffer.allocate(imageBytes.length + 10);
    buffer.position(5);
    buffer.put(imageBytes);
    buffer.position(5);
    buffer.limit(5 + imageBytes.length);
    ByteBuffer slice = buffer.slice();
    ImageReader.ByteBufferReader reader =
        new ImageReader.ByteBufferReader(slice, parsers, byteArrayPool);

    BitmapFactory.Options options = new BitmapFactory.Options();
    Bitmap bitmap = reader.decodeBitmap(options);

    assertThat(bitmap).isNotNull();
    assertThat(bitmap.getWidth()).isGreaterThan(0);
    assertThat(bitmap.getHeight()).isGreaterThan(0);
  }

  @Test
  public void byteBufferReader_readOnlyHeapBuffer_decodesWithByteBufferStream() throws IOException {
    byte[] imageBytes = openResourceBytes(ROTATED_JPEG_RESOURCE_NAME);
    ByteBuffer buffer = ByteBuffer.wrap(imageBytes).asReadOnlyBuffer();
    ImageReader.ByteBufferReader reader =
        new ImageReader.ByteBufferReader(
            buffer, parsers, byteArrayPool, /* enableDirectByteBufferDecoding= */ true);

    BitmapFactory.Options options = new BitmapFactory.Options();
    Bitmap bitmap = reader.decodeBitmap(options);

    assertThat(bitmap).isNotNull();
    assertThat(bitmap.getWidth()).isGreaterThan(0);
    assertThat(bitmap.getHeight()).isGreaterThan(0);
    // ByteBufferStream advances buffer.position() to its limit. Falling back to a copy rewinds the
    // buffer and copies from a duplicate, which would leave buffer.position() at 0.
    assertThat(buffer.position()).isEqualTo(buffer.limit());
  }

  @Test
  public void byteBufferReader_experimentDisabled_decodesBitmapWithStream() throws IOException {
    byte[] imageBytes = openResourceBytes(ROTATED_JPEG_RESOURCE_NAME);
    ByteBuffer buffer = ByteBuffer.wrap(imageBytes);
    ImageReader.ByteBufferReader reader =
        new ImageReader.ByteBufferReader(
            buffer, parsers, byteArrayPool, /* enableDirectByteBufferDecoding= */ false);

    BitmapFactory.Options options = new BitmapFactory.Options();
    Bitmap bitmap = reader.decodeBitmap(options);

    assertThat(bitmap).isNotNull();
    assertThat(bitmap.getWidth()).isGreaterThan(0);
    assertThat(bitmap.getHeight()).isGreaterThan(0);
    assertThat(buffer.position()).isEqualTo(buffer.limit());
  }

  // Since Android V, BitmapFactory.decodeStream returns null for GIFs whose pre-frame extension
  // blocks exceed Skia's 4 KB GIF read buffer.
  @Test
  @Config(sdk = VERSION_CODES.VANILLA_ICE_CREAM)
  public void byteBufferReader_directBuffer_gifWithLargeMetadata_fallsBackToCopy() {
    ByteBuffer buffer = toDirectBuffer(gifWithApplicationExtension(LARGE_EXTENSION_PAYLOAD_SIZE));
    ImageReader.ByteBufferReader reader =
        new ImageReader.ByteBufferReader(
            buffer, parsers, byteArrayPool, /* enableDirectByteBufferDecoding= */ true);

    BitmapFactory.Options options = new BitmapFactory.Options();
    Bitmap bitmap = reader.decodeBitmap(options);

    assertThat(bitmap).isNotNull();
    assertThat(bitmap.getWidth()).isEqualTo(1);
    assertThat(bitmap.getHeight()).isEqualTo(1);
  }

  @Test
  @Config(sdk = VERSION_CODES.VANILLA_ICE_CREAM)
  public void byteBufferReader_directBuffer_gifWithLargeMetadata_decodesBounds() {
    ByteBuffer buffer = toDirectBuffer(gifWithApplicationExtension(LARGE_EXTENSION_PAYLOAD_SIZE));
    ImageReader.ByteBufferReader reader =
        new ImageReader.ByteBufferReader(
            buffer, parsers, byteArrayPool, /* enableDirectByteBufferDecoding= */ true);

    BitmapFactory.Options options = new BitmapFactory.Options();
    options.inJustDecodeBounds = true;
    reader.decodeBitmap(options);

    assertThat(options.outWidth).isEqualTo(1);
    assertThat(options.outHeight).isEqualTo(1);
  }

  @Test
  public void downsampler_ultraWidePngWithFitCenter_doesNotDivideByZero() throws IOException {
    byte[] pngBytes = createSolidPngBytes(2000, 2);
    Downsampler downsampler = createDownsampler();
    Options options = new Options();
    options.set(DownsampleStrategy.OPTION, DownsampleStrategy.FIT_CENTER);

    Resource<Bitmap> result =
        downsampler.decode(new ByteArrayInputStream(pngBytes), 10, 10, options);

    assertThat(result).isNotNull();
    assertThat(result.get().getWidth()).isAtLeast(1);
    assertThat(result.get().getHeight()).isAtLeast(1);
  }

  @Test
  public void downsampler_ultraTallPngWithAtMost_clampsSampledDimension() throws IOException {
    byte[] pngBytes = createSolidPngBytes(2, 2000);
    Downsampler downsampler = createDownsampler();
    Options options = new Options();
    options.set(DownsampleStrategy.OPTION, DownsampleStrategy.AT_MOST);

    Resource<Bitmap> result =
        downsampler.decode(ByteBuffer.wrap(pngBytes), 10, 10, options);

    assertThat(result).isNotNull();
    assertThat(result.get().getWidth()).isAtLeast(1);
    assertThat(result.get().getHeight()).isAtLeast(1);
  }

  @Test
  @Config(sdk = VERSION_CODES.UPSIDE_DOWN_CAKE)
  public void defaultOnHeaderDecodedListener_threeArgCtor_ultraWideImage_floorsToOnePixel()
      throws IOException {
    byte[] pngBytes = createSolidPngBytes(2000, 2);
    Options options = new Options();
    options.set(DownsampleStrategy.OPTION, DownsampleStrategy.FIT_CENTER);

    Bitmap decoded =
        ImageDecoder.decodeBitmap(
            ImageDecoder.createSource(ByteBuffer.wrap(pngBytes)),
            new DefaultOnHeaderDecodedListener(10, 10, options));

    assertThat(decoded.getWidth()).isEqualTo(10);
    assertThat(decoded.getHeight()).isEqualTo(1);
  }

  @Test
  @Config(sdk = VERSION_CODES.UPSIDE_DOWN_CAKE)
  public void defaultOnHeaderDecodedListener_fourArgFalse_ultraTallImage_floorsToOnePixel()
      throws IOException {
    byte[] pngBytes = createSolidPngBytes(2, 2000);
    Options options = new Options();
    options.set(DownsampleStrategy.OPTION, DownsampleStrategy.FIT_CENTER);

    Bitmap decoded =
        ImageDecoder.decodeBitmap(
            ImageDecoder.createSource(ByteBuffer.wrap(pngBytes)),
            new DefaultOnHeaderDecodedListener(
                10, 10, options, /* floorTargetSizeToOnePixel= */ false));

    assertThat(decoded.getWidth()).isEqualTo(1);
    assertThat(decoded.getHeight()).isEqualTo(10);
  }

  @Test
  @Config(sdk = VERSION_CODES.UPSIDE_DOWN_CAKE)
  public void imageDecoderResourceDecoders_defaultConfig_ultraWideImage_floorsToOnePixel()
      throws IOException {
    byte[] pngBytes = createSolidPngBytes(2000, 2);
    Options options = new Options();
    options.set(DownsampleStrategy.OPTION, DownsampleStrategy.FIT_CENTER);

    Resource<Bitmap> fromSource =
        new BitmapImageDecoderResourceDecoder()
            .decode(ImageDecoder.createSource(ByteBuffer.wrap(pngBytes)), 10, 10, options);
    Resource<Bitmap> fromBuffer =
        new ByteBufferBitmapImageDecoderResourceDecoder(
                parsers, byteArrayPool, /* respectExifOrientation= */ false)
            .decode(ByteBuffer.wrap(pngBytes), 10, 10, options);
    Resource<Bitmap> fromStream =
        new InputStreamBitmapImageDecoderResourceDecoder(
                parsers,
                /* useHeapBuffer= */ true,
                byteArrayPool,
                /* useArrayPool= */ true,
                /* respectExifOrientation= */ false)
            .decode(new ByteArrayInputStream(pngBytes), 10, 10, options);

    assertThat(fromSource.get().getWidth()).isEqualTo(10);
    assertThat(fromSource.get().getHeight()).isEqualTo(1);
    assertThat(fromBuffer.get().getWidth()).isEqualTo(10);
    assertThat(fromBuffer.get().getHeight()).isEqualTo(1);
    assertThat(fromStream.get().getWidth()).isEqualTo(10);
    assertThat(fromStream.get().getHeight()).isEqualTo(1);
  }

  @Test
  @Config(sdk = VERSION_CODES.UPSIDE_DOWN_CAKE)
  @SuppressWarnings("deprecation")
  public void animatedDecoders_tinyTargetOnElongatedAnimatedWebp_floorsTargetSizeToOnePixel()
      throws IOException {
    byte[] animWebp = createElongatedAnimatedWebpBytes(1000, 2);
    Options options = new Options();
    options.set(DownsampleStrategy.OPTION, DownsampleStrategy.FIT_CENTER);

    ResourceDecoder<ByteBuffer, Drawable> animImageDecoder =
        AnimatedImageDecoder.byteBufferDecoder(parsers, byteArrayPool);
    ResourceDecoder<ByteBuffer, Drawable> animWebpDecoder =
        AnimatedWebpDecoder.byteBufferDecoder(parsers, byteArrayPool);

    Resource<Drawable> res1 = animImageDecoder.decode(ByteBuffer.wrap(animWebp), 10, 10, options);
    Resource<Drawable> res2 = animWebpDecoder.decode(ByteBuffer.wrap(animWebp), 10, 10, options);

    assertThat(res1).isNotNull();
    assertThat(res1.get().getIntrinsicWidth()).isEqualTo(10);
    assertThat(res1.get().getIntrinsicHeight()).isEqualTo(1);
    assertThat(res2).isNotNull();
    assertThat(res2.get().getIntrinsicWidth()).isEqualTo(10);
    assertThat(res2.get().getIntrinsicHeight()).isEqualTo(1);
  }

  @Test
  public void downsampler_inputStream_releasesPooledBuffersAfterDecode() throws IOException {
    int initialPoolSize = seedArrayPool(4);
    TrackingArrayPool trackingPool = new TrackingArrayPool(byteArrayPool);
    DisplayMetrics metrics = new DisplayMetrics();
    metrics.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
    Downsampler downsampler =
        new Downsampler(parsers, metrics, new BitmapPoolAdapter(), trackingPool);
    byte[] jpegBytes = openResourceBytes(ROTATED_JPEG_RESOURCE_NAME);

    Resource<Bitmap> result =
        downsampler.decode(new NonMarkableByteArrayInputStream(jpegBytes), 100, 100, new Options());

    assertThat(result).isNotNull();
    assertThat(result.get().getWidth()).isGreaterThan(0);
    assertThat(trackingPool.standardBufferGetCount).isEqualTo(2);
    assertThat(trackingPool.putCount).isEqualTo(trackingPool.getCount);
    assertThat(byteArrayPool.getCoreArrayPool().getCurrentSize()).isEqualTo(initialPoolSize);
  }

  @Test
  public void downsampler_inputStream_whenDecodeThrows_stillReleasesPooledBuffers() {
    int initialPoolSize = seedArrayPool(4);
    TrackingArrayPool trackingPool = new TrackingArrayPool(byteArrayPool);
    DisplayMetrics metrics = new DisplayMetrics();
    metrics.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
    Downsampler downsampler =
        new Downsampler(parsers, metrics, new BitmapPoolAdapter(), trackingPool);
    byte[] pngBytes = createSolidPngBytes(16, 16);

    assertThrows(
        IOException.class,
        () ->
            downsampler.decode(
                new NonMarkableByteArrayInputStream(pngBytes),
                16,
                16,
                new Options(),
                new Downsampler.DecodeCallbacks() {
                  @Override
                  public void onObtainBounds() {}

                  @Override
                  public void onDecodeComplete(BitmapPool bitmapPool, Bitmap downsampled)
                      throws IOException {
                    throw new IOException("forced callback failure");
                  }
                }));

    assertThat(trackingPool.standardBufferGetCount).isEqualTo(2);
    assertThat(trackingPool.putCount).isEqualTo(trackingPool.getCount);
    assertThat(byteArrayPool.getCoreArrayPool().getCurrentSize()).isEqualTo(initialPoolSize);
  }

  @Test
  public void streamBitmapDecoder_withInputStreamRewinder_avoidsDoubleBufferingAndLeaks()
      throws IOException {
    int initialPoolSize = seedArrayPool(4);
    TrackingArrayPool trackingPool = new TrackingArrayPool(byteArrayPool);
    DisplayMetrics metrics = new DisplayMetrics();
    metrics.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
    Downsampler downsampler =
        new Downsampler(parsers, metrics, new BitmapPoolAdapter(), trackingPool);
    StreamBitmapDecoder decoder = new StreamBitmapDecoder(downsampler, trackingPool);
    byte[] jpegBytes = openResourceBytes(ROTATED_JPEG_RESOURCE_NAME);

    InputStreamRewinder rewinder =
        new InputStreamRewinder(new NonMarkableByteArrayInputStream(jpegBytes), trackingPool);
    try {
      // InputStreamRewinder checked out 1 stream buffer; decode must only check out inTempStorage.
      assertThat(trackingPool.standardBufferGetCount).isEqualTo(1);
      Resource<Bitmap> result = decoder.decode(rewinder.rewindAndGet(), 100, 100, new Options());
      assertThat(result).isNotNull();
      assertThat(result.get().getWidth()).isGreaterThan(0);
      assertThat(trackingPool.standardBufferGetCount).isEqualTo(2);
      assertThat(trackingPool.putCount).isEqualTo(trackingPool.getCount - 1);
      assertThat(byteArrayPool.getCoreArrayPool().getCurrentSize())
          .isEqualTo(initialPoolSize - ArrayPool.STANDARD_BUFFER_SIZE_BYTES);
    } finally {
      rewinder.cleanup();
    }

    assertThat(trackingPool.putCount).isEqualTo(trackingPool.getCount);
    assertThat(byteArrayPool.getCoreArrayPool().getCurrentSize()).isEqualTo(initialPoolSize);
  }

  @Test
  public void streamBitmapDecoder_withRawInputStream_allocatesSingleStreamBufferAndLeaksZero()
      throws IOException {
    int initialPoolSize = seedArrayPool(4);
    TrackingArrayPool trackingPool = new TrackingArrayPool(byteArrayPool);
    DisplayMetrics metrics = new DisplayMetrics();
    metrics.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
    Downsampler downsampler =
        new Downsampler(parsers, metrics, new BitmapPoolAdapter(), trackingPool);
    StreamBitmapDecoder decoder = new StreamBitmapDecoder(downsampler, trackingPool);
    byte[] jpegBytes = openResourceBytes(ROTATED_JPEG_RESOURCE_NAME);

    Resource<Bitmap> result =
        decoder.decode(new NonMarkableByteArrayInputStream(jpegBytes), 100, 100, new Options());

    assertThat(result).isNotNull();
    assertThat(result.get().getWidth()).isGreaterThan(0);
    // 1 RecyclableBufferedInputStream buffer + 1 Downsampler inTempStorage buffer.
    assertThat(trackingPool.standardBufferGetCount).isEqualTo(2);
    assertThat(trackingPool.putCount).isEqualTo(trackingPool.getCount);
    assertThat(byteArrayPool.getCoreArrayPool().getCurrentSize()).isEqualTo(initialPoolSize);
  }

  @Test
  public void streamBitmapDecoder_whenStreamExceedsMarkReadLimit_preservesRewinderMarkAndReset()
      throws IOException {
    int initialPoolSize = seedArrayPool(4);
    TrackingArrayPool trackingPool = new TrackingArrayPool(byteArrayPool);
    DisplayMetrics metrics = new DisplayMetrics();
    metrics.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
    Downsampler downsampler =
        new Downsampler(parsers, metrics, new BitmapPoolAdapter(), trackingPool);
    StreamBitmapDecoder decoder = new StreamBitmapDecoder(downsampler, trackingPool);

    byte[] oversizedGarbage = new byte[6 * 1024 * 1024];
    oversizedGarbage[0] = (byte) 0xAB;
    InputStreamRewinder rewinder =
        new InputStreamRewinder(
            new NonMarkableByteArrayInputStream(oversizedGarbage), trackingPool);
    try {
      Resource<Bitmap> result = decoder.decode(rewinder.rewindAndGet(), 100, 100, new Options());
      assertThat(result).isNull();

      // MarkEnforcingInputStream prevents header parsing from overflowing the 5 MiB mark limit, so
      // InputStreamRewinder can still rewind to byte 0 for subsequent decoders.
      InputStream rewound = rewinder.rewindAndGet();
      assertThat(rewound.read()).isEqualTo(0xAB);
    } finally {
      rewinder.cleanup();
    }
    assertThat(byteArrayPool.getCoreArrayPool().getCurrentSize()).isEqualTo(initialPoolSize);
  }

  @Test
  public void streamBitmapDecoder_withImageLargerThanStandardBuffer_decodesAndFixesMarkLimit()
      throws IOException {
    int initialPoolSize = seedArrayPool(4);
    TrackingArrayPool trackingPool = new TrackingArrayPool(byteArrayPool);
    DisplayMetrics metrics = new DisplayMetrics();
    metrics.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
    Downsampler downsampler =
        new Downsampler(parsers, metrics, new BitmapPoolAdapter(), trackingPool);
    StreamBitmapDecoder decoder = new StreamBitmapDecoder(downsampler, trackingPool);

    byte[] largePngBytes = createNoisyPngBytes(300, 300);
    assertThat(largePngBytes.length).isGreaterThan(ArrayPool.STANDARD_BUFFER_SIZE_BYTES);

    Resource<Bitmap> result =
        decoder.decode(
            new NonMarkableByteArrayInputStream(largePngBytes), 300, 300, new Options());

    assertThat(result).isNotNull();
    assertThat(result.get().getWidth()).isEqualTo(300);
    assertThat(result.get().getHeight()).isEqualTo(300);
    assertThat(trackingPool.maxPutLength).isEqualTo(ArrayPool.STANDARD_BUFFER_SIZE_BYTES);
    assertThat(byteArrayPool.getCoreArrayPool().getCurrentSize()).isEqualTo(initialPoolSize);
  }

  @Test
  public void streamBitmapDecoder_whenStreamThrowsDuringDecode_propagatesIOExceptionAndCleansUp() {
    int initialPoolSize = seedArrayPool(4);
    TrackingArrayPool trackingPool = new TrackingArrayPool(byteArrayPool);
    DisplayMetrics metrics = new DisplayMetrics();
    metrics.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
    Downsampler downsampler =
        new Downsampler(parsers, metrics, new BitmapPoolAdapter(), trackingPool);
    StreamBitmapDecoder decoder = new StreamBitmapDecoder(downsampler, trackingPool);

    final byte[] validHeader = createNoisyPngBytes(300, 300);
    InputStream failingStream =
        new InputStream() {
          private int pos;

          @Override
          public int read() throws IOException {
            throw new IOException("forced read failure");
          }

          @Override
          public int read(byte[] b, int off, int len) throws IOException {
            // Serve the first 256 bytes so inJustDecodeBounds succeeds, then fail mid-image.
            if (pos == 0) {
              int firstChunk = Math.min(len, 256);
              System.arraycopy(validHeader, 0, b, off, firstChunk);
              pos += firstChunk;
              return firstChunk;
            }
            throw new IOException("forced stream failure");
          }
        };

    assertThrows(
        IOException.class, () -> decoder.decode(failingStream, 300, 300, new Options()));
    assertThat(trackingPool.getCount).isEqualTo(trackingPool.putCount);
    assertThat(byteArrayPool.getCoreArrayPool().getCurrentSize()).isEqualTo(initialPoolSize);
  }

  private int seedArrayPool(int count) {
    for (int i = 0; i < count; i++) {
      byteArrayPool.put(new byte[ArrayPool.STANDARD_BUFFER_SIZE_BYTES]);
    }
    return byteArrayPool.getCoreArrayPool().getCurrentSize();
  }

  private static byte[] createNoisyPngBytes(int width, int height) {
    Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
    Random random = new Random(42L);
    int[] pixels = new int[width * height];
    for (int i = 0; i < pixels.length; i++) {
      pixels[i] = 0xFF000000 | random.nextInt(0x00FFFFFF);
    }
    bmp.setPixels(pixels, 0, width, 0, 0, width, height);
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    assertThat(bmp.compress(Bitmap.CompressFormat.PNG, 100, out)).isTrue();
    return out.toByteArray();
  }

  private static final class NonMarkableByteArrayInputStream extends FilterInputStream {
    NonMarkableByteArrayInputStream(byte[] bytes) {
      super(new ByteArrayInputStream(bytes));
    }

    @Override
    public boolean markSupported() {
      return false;
    }

    @Override
    public synchronized void mark(int readlimit) {
      // No-op.
    }

    @Override
    public synchronized void reset() throws IOException {
      throw new IOException("mark/reset not supported");
    }
  }

  private static final class TrackingArrayPool implements ArrayPool {
    private final ArrayPool delegate;
    int getCount;
    int putCount;
    int standardBufferGetCount;
    int maxPutLength;

    TrackingArrayPool(ArrayPool delegate) {
      this.delegate = delegate;
    }

    @Deprecated
    @Override
    public <T> void put(T array, Class<T> arrayClass) {
      put(array);
    }

    @Override
    public <T> void put(T array) {
      putCount++;
      if (array instanceof byte[]) {
        maxPutLength = Math.max(maxPutLength, ((byte[]) array).length);
      }
      delegate.put(array);
    }

    @Override
    public <T> T get(int size, Class<T> arrayClass) {
      getCount++;
      if (size >= ArrayPool.STANDARD_BUFFER_SIZE_BYTES) {
        standardBufferGetCount++;
      }
      return delegate.get(size, arrayClass);
    }

    @Override
    public <T> T getExact(int size, Class<T> arrayClass) {
      getCount++;
      if (size >= ArrayPool.STANDARD_BUFFER_SIZE_BYTES) {
        standardBufferGetCount++;
      }
      return delegate.getExact(size, arrayClass);
    }

    @Override
    public void clearMemory() {
      delegate.clearMemory();
    }

    @Override
    public void trimMemory(int level) {
      delegate.trimMemory(level);
    }
  }

  private Downsampler createDownsampler() {
    DisplayMetrics metrics = new DisplayMetrics();
    metrics.densityDpi = DisplayMetrics.DENSITY_DEFAULT;
    return new Downsampler(parsers, metrics, new BitmapPoolAdapter(), byteArrayPool);
  }

  private static byte[] createSolidPngBytes(int width, int height) {
    Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    assertThat(bmp.compress(Bitmap.CompressFormat.PNG, 0, out)).isTrue();
    return out.toByteArray();
  }

  private static byte[] createElongatedAnimatedWebpBytes(int width, int height)
      throws IOException {
    Bitmap frame = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565);
    frame.setHasAlpha(false);
    ByteArrayOutputStream webpOut = new ByteArrayOutputStream();
    assertThat(frame.compress(Bitmap.CompressFormat.WEBP, 80, webpOut)).isTrue();
    byte[] singleWebp = webpOut.toByteArray();
    // Locate the VP8 / VP8L bitstream chunk (skipping any VP8X / ICCP metadata chunks).
    byte[] frameChunk = extractWebpBitstreamChunk(singleWebp);

    ByteArrayOutputStream body = new ByteArrayOutputStream();
    // VP8X chunk (10 bytes): animation flag (0x02) + canvas dimensions (W-1, H-1).
    body.write(new byte[] {'V', 'P', '8', 'X', 10, 0, 0, 0, 0x02, 0, 0, 0});
    writeLe24(body, width - 1);
    writeLe24(body, height - 1);
    // ANIM chunk (6 bytes): background color = 0, loop count = 0.
    body.write(new byte[] {'A', 'N', 'I', 'M', 6, 0, 0, 0, 0, 0, 0, 0, 0, 0});

    // Two ANMF frames so ImageDecoder decodes an AnimatedImageDrawable.
    for (int f = 0; f < 2; f++) {
      int anmfPayloadSize = 16 + frameChunk.length;
      body.write(new byte[] {'A', 'N', 'M', 'F'});
      writeLe32(body, anmfPayloadSize);
      // Frame X/2 = 0, Y/2 = 0.
      writeLe24(body, 0);
      writeLe24(body, 0);
      writeLe24(body, width - 1);
      writeLe24(body, height - 1);
      // Duration = 100ms, flags = 0.
      writeLe24(body, 100);
      body.write(0);
      body.write(frameChunk);
      if ((anmfPayloadSize & 1) != 0) {
        body.write(0);
      }
    }

    byte[] bodyBytes = body.toByteArray();
    ByteArrayOutputStream riff = new ByteArrayOutputStream(12 + bodyBytes.length);
    riff.write(new byte[] {'R', 'I', 'F', 'F'});
    writeLe32(riff, 4 + bodyBytes.length);
    riff.write(new byte[] {'W', 'E', 'B', 'P'});
    riff.write(bodyBytes);
    return riff.toByteArray();
  }

  private static byte[] extractWebpBitstreamChunk(byte[] webp) {
    int pos = 12;
    while (pos + 8 <= webp.length) {
      int size =
          (webp[pos + 4] & 0xFF)
              | ((webp[pos + 5] & 0xFF) << 8)
              | ((webp[pos + 6] & 0xFF) << 16)
              | ((webp[pos + 7] & 0xFF) << 24);
      int totalChunkBytes = 8 + size + (size & 1);
      boolean isVp8 =
          webp[pos] == 'V'
              && webp[pos + 1] == 'P'
              && webp[pos + 2] == '8'
              && (webp[pos + 3] == ' ' || webp[pos + 3] == 'L');
      if (isVp8 && pos + totalChunkBytes <= webp.length) {
        byte[] chunk = new byte[totalChunkBytes];
        System.arraycopy(webp, pos, chunk, 0, totalChunkBytes);
        return chunk;
      }
      pos += totalChunkBytes;
    }
    throw new IllegalStateException("No VP8/VP8L chunk found in encoded WebP");
  }

  private static void writeLe24(ByteArrayOutputStream out, int value) {
    out.write(value & 0xFF);
    out.write((value >> 8) & 0xFF);
    out.write((value >> 16) & 0xFF);
  }

  private static void writeLe32(ByteArrayOutputStream out, int value) {
    out.write(value & 0xFF);
    out.write((value >> 8) & 0xFF);
    out.write((value >> 16) & 0xFF);
    out.write((value >> 24) & 0xFF);
  }

  private static ByteBuffer toDirectBuffer(byte[] bytes) {
    ByteBuffer buffer = ByteBuffer.allocateDirect(bytes.length);
    buffer.put(bytes);
    buffer.position(0);
    return buffer;
  }

  /**
   * Returns a 1x1 GIF with an application extension of {@code payloadSize} bytes before its only
   * frame.
   */
  private static byte[] gifWithApplicationExtension(int payloadSize) {
    ByteArrayOutputStream os = new ByteArrayOutputStream();
    // Header, logical screen descriptor and a 2-entry global color table.
    writeBytes(os, 'G', 'I', 'F', '8', '9', 'a', 1, 0, 1, 0, 0x80, 0, 0);
    writeBytes(os, 0, 0, 0, 0xFF, 0xFF, 0xFF);
    // Generic GIF89a application extension split into 255-byte data sub-blocks.
    writeBytes(os, 0x21, 0xFF, 11, 'T', 'E', 'S', 'T', '_', 'A', 'P', 'P', 1, 0, 0);
    for (int remaining = payloadSize; remaining > 0; remaining -= 255) {
      int subBlockSize = Math.min(255, remaining);
      os.write(subBlockSize);
      os.write(new byte[subBlockSize], /* off= */ 0, subBlockSize);
    }
    os.write(0);
    // Image descriptor and LZW data for a single pixel, followed by the trailer.
    writeBytes(os, 0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2, 2, 0x44, 1, 0, 0x3B);
    return os.toByteArray();
  }

  private static void writeBytes(ByteArrayOutputStream os, int... bytes) {
    for (int b : bytes) {
      os.write(b);
    }
  }

  private byte[] openResourceBytes(String resourceName) throws IOException {
    try (InputStream is = TestResourceUtil.openResource(getClass(), resourceName)) {
      return ByteStreams.toByteArray(is);
    }
  }
}
