package com.bumptech.glide.integration.gifencoder;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.app.Application;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import androidx.annotation.NonNull;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.gifdecoder.GifDecoder;
import com.bumptech.glide.gifdecoder.GifHeader;
import com.bumptech.glide.gifdecoder.GifHeaderParser;
import com.bumptech.glide.gifdecoder.StandardGifDecoder;
import com.bumptech.glide.gifencoder.AnimatedGifEncoder;
import com.bumptech.glide.load.EncodeStrategy;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.Transformation;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPoolAdapter;
import com.bumptech.glide.load.resource.UnitTransformation;
import com.bumptech.glide.load.resource.bitmap.BitmapResource;
import com.bumptech.glide.load.resource.gif.GifBitmapProvider;
import com.bumptech.glide.load.resource.gif.GifDrawable;
import com.bumptech.glide.util.ByteBufferUtil;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Tests for {@link com.bumptech.glide.integration.gifencoder.ReEncodingGifResourceEncoder}. */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = Config.OLDEST_SDK)
public class ReEncodingGifResourceEncoderTest {
  @Mock private Resource<GifDrawable> resource;
  @Mock private GifDecoder decoder;
  @Mock private GifHeaderParser parser;
  @Mock private AnimatedGifEncoder gifEncoder;
  @Mock private Resource<Bitmap> frameResource;
  @Mock private GifDrawable gifDrawable;
  @Mock private Transformation<Bitmap> frameTransformation;
  @Mock private Resource<Bitmap> transformedResource;

  private ReEncodingGifResourceEncoder.Factory factory;
  private ReEncodingGifResourceEncoder encoder;
  private Options options;
  private File file;

  @SuppressWarnings("unchecked")
  @Before
  public void setUp() throws IOException {
    MockitoAnnotations.initMocks(this);

    Application context = ApplicationProvider.getApplicationContext();

    factory = mock(ReEncodingGifResourceEncoder.Factory.class);
    GifHeader defaultHeader = mock(GifHeader.class);
    when(defaultHeader.getStatus()).thenReturn(GifDecoder.STATUS_OK);
    when(defaultHeader.getNumFrames()).thenReturn(1);
    when(parser.parseHeader()).thenReturn(defaultHeader);
    when(decoder.getNextFrame()).thenReturn(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888));
    when(factory.buildDecoder(any(GifDecoder.BitmapProvider.class))).thenReturn(decoder);
    when(factory.buildParser()).thenReturn(parser);
    when(factory.buildEncoder()).thenReturn(gifEncoder);
    when(factory.buildFrameResource(anyBitmapOrNull(), any(BitmapPool.class)))
        .thenReturn(frameResource);
    when(factory.buildOutputStream(any(File.class)))
        .thenAnswer(
            invocation ->
                new BufferedOutputStream(new FileOutputStream((File) invocation.getArgument(0))));

    // TODO Util.anyResource once Util is moved to testutil module (remove unchecked above!)
    when(frameTransformation.transform(anyContext(), any(Resource.class), anyInt(), anyInt()))
        .thenReturn(frameResource);

    when(gifDrawable.getFrameTransformation()).thenReturn(frameTransformation);
    when(gifDrawable.getBuffer()).thenReturn(ByteBuffer.allocate(0));

    when(resource.get()).thenReturn(gifDrawable);

    encoder = new ReEncodingGifResourceEncoder(context, mock(BitmapPool.class), factory);
    options = new Options();
    options.set(ReEncodingGifResourceEncoder.ENCODE_TRANSFORMATION, true);

    file = new File(context.getCacheDir(), "test");
  }

  @After
  public void tearDown() {
    // GC before delete() to release files on Windows (https://stackoverflow.com/a/4213208/253468)
    System.gc();
    if (file.exists() && !file.delete()) {
      throw new RuntimeException("Failed to delete file");
    }
  }

  @Test
  public void encodeStrategy_withEncodeTransformationTrue_returnsTransformed() {
    assertThat(encoder.getEncodeStrategy(options)).isEqualTo(EncodeStrategy.TRANSFORMED);
  }

  @Test
  public void encodeStrategy_withEncodeTransformationUnSet_returnsSource() {
    options.set(ReEncodingGifResourceEncoder.ENCODE_TRANSFORMATION, null);
    assertThat(encoder.getEncodeStrategy(options)).isEqualTo(EncodeStrategy.SOURCE);
  }

  @Test
  public void encodeStrategy_withEncodeTransformationFalse_returnsSource() {
    options.set(ReEncodingGifResourceEncoder.ENCODE_TRANSFORMATION, false);
    assertThat(encoder.getEncodeStrategy(options)).isEqualTo(EncodeStrategy.SOURCE);
  }

  @Test
  public void encode_withEncodeTransformationFalse_writesSourceDataToStream() throws IOException {
    options.set(ReEncodingGifResourceEncoder.ENCODE_TRANSFORMATION, false);
    String expected = "testString";
    byte[] data = expected.getBytes("UTF-8");
    when(gifDrawable.getBuffer()).thenReturn(ByteBuffer.wrap(data));

    assertTrue(encoder.encode(resource, file, options));
    assertThat(getEncodedData()).isEqualTo(expected);
  }

  @Test
  public void encode_WithEncodeTransformationFalse_whenOsThrows_returnsFalse() throws IOException {
    options.set(ReEncodingGifResourceEncoder.ENCODE_TRANSFORMATION, false);
    byte[] data = "testString".getBytes("UTF-8");
    when(gifDrawable.getBuffer()).thenReturn(ByteBuffer.wrap(data));

    assertThat(file.mkdirs()).isTrue();

    assertFalse(encoder.encode(resource, file, options));
  }

  @Test
  public void returnsFalseIfEncoderFailsToStart() {
    when(decoder.getFrameCount()).thenReturn(1);
    when(gifEncoder.start(any(OutputStream.class))).thenReturn(false);
    assertFalse(encoder.encode(resource, file, options));
  }

  @Test
  public void setsDataOnParserBeforeParsingHeader() {
    ByteBuffer data = ByteBuffer.allocate(1);
    when(gifDrawable.getBuffer()).thenReturn(data);

    GifHeader header = mock(GifHeader.class);
    when(header.getStatus()).thenReturn(GifDecoder.STATUS_OK);
    when(header.getNumFrames()).thenReturn(1);
    when(parser.parseHeader()).thenReturn(header);

    encoder.encode(resource, file, options);

    InOrder order = inOrder(parser, decoder);
    order.verify(parser).setData(eq(data));
    order.verify(parser).parseHeader();
    order.verify(decoder).setData(header, data);
  }

  @Test
  public void advancesDecoderBeforeAttemptingToGetFirstFrame() {
    when(gifEncoder.start(any(OutputStream.class))).thenReturn(true);
    when(decoder.getFrameCount()).thenReturn(1);
    when(decoder.getNextFrame()).thenReturn(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888));

    encoder.encode(resource, file, options);

    InOrder order = inOrder(decoder);
    order.verify(decoder).advance();
    order.verify(decoder).getNextFrame();
  }

  @Test
  public void setsDelayOnEncoderAfterAddingFrame() {
    when(gifEncoder.start(any(OutputStream.class))).thenReturn(true);
    when(gifEncoder.addFrame(anyBitmapOrNull())).thenReturn(true);

    when(decoder.getFrameCount()).thenReturn(1);
    when(decoder.getNextFrame()).thenReturn(Bitmap.createBitmap(100, 100, Bitmap.Config.RGB_565));
    int expectedIndex = 34;
    when(decoder.getCurrentFrameIndex()).thenReturn(expectedIndex);
    int expectedDelay = 5000;
    when(decoder.getDelay(eq(expectedIndex))).thenReturn(expectedDelay);

    encoder.encode(resource, file, options);

    InOrder order = inOrder(gifEncoder, decoder);
    order.verify(decoder).advance();
    order.verify(gifEncoder).addFrame(anyBitmapOrNull());
    order.verify(gifEncoder).setDelay(eq(expectedDelay));
    order.verify(decoder).advance();
  }

  @Test
  public void writesSingleFrameToEncoderAndReturnsTrueIfEncoderFinishes() {
    Bitmap frame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888);
    when(frameResource.get()).thenReturn(frame);

    when(decoder.getFrameCount()).thenReturn(1);
    when(decoder.getNextFrame()).thenReturn(frame);

    when(gifEncoder.start(any(OutputStream.class))).thenReturn(true);
    when(gifEncoder.addFrame(eq(frame))).thenReturn(true);
    when(gifEncoder.finish()).thenReturn(true);

    assertTrue(encoder.encode(resource, file, options));
    verify(gifEncoder).addFrame(eq(frame));
  }

  @Test
  public void returnsFalseIfAddingFrameFails() {
    when(decoder.getFrameCount()).thenReturn(1);
    when(decoder.getNextFrame()).thenReturn(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888));

    when(gifEncoder.start(any(OutputStream.class))).thenReturn(true);
    when(gifEncoder.addFrame(anyBitmapOrNull())).thenReturn(false);

    assertFalse(encoder.encode(resource, file, options));
  }

  @Test
  public void returnsFalseIfFinishingFails() {
    when(decoder.getFrameCount()).thenReturn(1);
    when(gifEncoder.start(any(OutputStream.class))).thenReturn(true);
    when(gifEncoder.finish()).thenReturn(false);

    assertFalse(encoder.encode(resource, file, options));
  }

  @Test
  public void writesTransformedBitmaps() {
    final Bitmap frame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888);
    when(decoder.getFrameCount()).thenReturn(1);
    when(decoder.getNextFrame()).thenReturn(frame);

    when(gifEncoder.start(any(OutputStream.class))).thenReturn(true);

    int expectedWidth = 123;
    int expectedHeight = 456;
    when(gifDrawable.getIntrinsicWidth()).thenReturn(expectedWidth);
    when(gifDrawable.getIntrinsicHeight()).thenReturn(expectedHeight);

    Bitmap transformedFrame = Bitmap.createBitmap(200, 200, Bitmap.Config.RGB_565);
    when(transformedResource.get()).thenReturn(transformedFrame);
    when(frameTransformation.transform(
            anyContext(), eq(frameResource), eq(expectedWidth), eq(expectedHeight)))
        .thenReturn(transformedResource);
    when(gifDrawable.getFrameTransformation()).thenReturn(frameTransformation);

    encoder.encode(resource, file, options);

    verify(gifEncoder).addFrame(eq(transformedFrame));
  }

  @Test
  public void recyclesFrameResourceBeforeWritingIfTransformedResourceIsDifferent() {
    when(decoder.getFrameCount()).thenReturn(1);
    when(frameTransformation.transform(anyContext(), eq(frameResource), anyInt(), anyInt()))
        .thenReturn(transformedResource);
    Bitmap expected = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888);
    when(transformedResource.get()).thenReturn(expected);

    when(gifEncoder.start(any(OutputStream.class))).thenReturn(true);

    encoder.encode(resource, file, options);

    InOrder order = inOrder(frameResource, gifEncoder);
    order.verify(frameResource).recycle();
    order.verify(gifEncoder).addFrame(eq(expected));
  }

  @Test
  public void recyclesTransformedResourceAfterWritingIfTransformedResourceIsDifferent() {
    when(decoder.getFrameCount()).thenReturn(1);
    Bitmap expected = Bitmap.createBitmap(100, 200, Bitmap.Config.RGB_565);
    when(transformedResource.get()).thenReturn(expected);
    when(frameTransformation.transform(anyContext(), eq(frameResource), anyInt(), anyInt()))
        .thenReturn(transformedResource);

    when(gifEncoder.start(any(OutputStream.class))).thenReturn(true);

    encoder.encode(resource, file, options);

    InOrder order = inOrder(transformedResource, gifEncoder);
    order.verify(gifEncoder).addFrame(eq(expected));
    order.verify(transformedResource).recycle();
  }

  @Test
  public void recyclesFrameResourceAfterWritingIfFrameResourceIsNotTransformed() {
    when(decoder.getFrameCount()).thenReturn(1);
    when(frameTransformation.transform(anyContext(), eq(frameResource), anyInt(), anyInt()))
        .thenReturn(frameResource);
    Bitmap expected = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888);
    when(frameResource.get()).thenReturn(expected);

    when(gifEncoder.start(any(OutputStream.class))).thenReturn(true);

    encoder.encode(resource, file, options);

    InOrder order = inOrder(frameResource, gifEncoder);
    order.verify(gifEncoder).addFrame(eq(expected));
    order.verify(frameResource).recycle();
  }

  @Test
  public void writesBytesDirectlyToDiskIfTransformationIsUnitTransformation() {
    when(gifDrawable.getFrameTransformation()).thenReturn(UnitTransformation.<Bitmap>get());
    String expected = "expected";
    when(gifDrawable.getBuffer()).thenReturn(ByteBuffer.wrap(expected.getBytes()));

    encoder.encode(resource, file, options);

    assertThat(getEncodedData()).isEqualTo(expected);

    verify(gifEncoder, never()).start(any(OutputStream.class));
    verify(parser, never()).setData(any(byte[].class));
    verify(parser, never()).parseHeader();
  }

  @Test
  public void returnsFalseWhenOutputStreamCloseThrows() throws IOException {
    OutputStream failingStream = mock(OutputStream.class);
    doThrow(new IOException("close failed")).when(failingStream).close();
    when(factory.buildOutputStream(file)).thenReturn(failingStream);
    when(gifEncoder.start(failingStream)).thenReturn(true);
    when(decoder.getFrameCount()).thenReturn(1);
    when(gifEncoder.addFrame(anyBitmapOrNull())).thenReturn(true);
    when(gifEncoder.finish()).thenReturn(true);

    assertFalse(encoder.encode(resource, file, options));
    verify(failingStream).close();
    verify(decoder).clear();
  }

  @Test
  public void returnsFalseWhenBufferedOutputStreamFlushOnCloseThrows() throws IOException {
    OutputStream failingUnderlying =
        new OutputStream() {
          @Override
          public void write(int b) throws IOException {
            throw new IOException("flush failed");
          }
        };
    BufferedOutputStream bufferedStream = new BufferedOutputStream(failingUnderlying);
    when(factory.buildOutputStream(file)).thenReturn(bufferedStream);
    when(gifEncoder.start(bufferedStream))
        .thenAnswer(
            invocation -> {
              bufferedStream.write(1);
              return true;
            });
    when(decoder.getFrameCount()).thenReturn(1);
    when(gifEncoder.addFrame(anyBitmapOrNull())).thenReturn(true);
    when(gifEncoder.finish()).thenReturn(true);

    assertFalse(encoder.encode(resource, file, options));
    verify(decoder).clear();
  }

  @Test
  public void clearsDecoderOnNormalCompletion() {
    when(gifEncoder.start(any(OutputStream.class))).thenReturn(true);
    when(decoder.getFrameCount()).thenReturn(1);
    when(gifEncoder.addFrame(anyBitmapOrNull())).thenReturn(true);
    when(gifEncoder.finish()).thenReturn(true);

    assertTrue(encoder.encode(resource, file, options));

    InOrder order = inOrder(gifEncoder, decoder);
    order.verify(gifEncoder).finish();
    order.verify(decoder).clear();
  }

  @Test
  public void clearsDecoderWhenEncoderFailsToStart() throws IOException {
    OutputStream os = mock(OutputStream.class);
    when(factory.buildOutputStream(file)).thenReturn(os);
    when(decoder.getFrameCount()).thenReturn(1);
    when(gifEncoder.start(os)).thenReturn(false);

    assertFalse(encoder.encode(resource, file, options));

    verify(decoder).clear();
    verify(os).close();
  }

  @Test
  public void clearsDecoderWhenAddingFrameFails() {
    when(decoder.getFrameCount()).thenReturn(1);
    when(gifEncoder.start(any(OutputStream.class))).thenReturn(true);
    when(gifEncoder.addFrame(anyBitmapOrNull())).thenReturn(false);

    assertFalse(encoder.encode(resource, file, options));

    verify(frameResource).recycle();
    verify(decoder).clear();
  }

  @Test
  public void clearsDecoderWhenFinishingFails() {
    when(decoder.getFrameCount()).thenReturn(1);
    when(gifEncoder.start(any(OutputStream.class))).thenReturn(true);
    when(gifEncoder.finish()).thenReturn(false);

    assertFalse(encoder.encode(resource, file, options));

    verify(decoder).clear();
  }

  @Test
  public void clearsDecoderWhenTransformationThrows() {
    when(decoder.getFrameCount()).thenReturn(1);
    when(gifEncoder.start(any(OutputStream.class))).thenReturn(true);
    when(frameTransformation.transform(anyContext(), eq(frameResource), anyInt(), anyInt()))
        .thenThrow(new RuntimeException("transform failed"));

    assertThrows(RuntimeException.class, () -> encoder.encode(resource, file, options));

    verify(decoder).clear();
  }

  @Test
  public void clearsDecoderWhenDecoderAdvanceThrowsDuringHeaderDecode() {
    doThrow(new ArithmeticException("/ by zero")).when(decoder).advance();

    assertThrows(ArithmeticException.class, () -> encoder.encode(resource, file, options));

    verify(decoder).clear();
  }

  @Test
  public void returnsFalseAndClearsDecoderWhenNextFrameIsNull() throws IOException {
    OutputStream os = mock(OutputStream.class);
    when(factory.buildOutputStream(file)).thenReturn(os);
    when(decoder.getFrameCount()).thenReturn(1);
    when(decoder.getNextFrame()).thenReturn(null);
    when(gifEncoder.start(os)).thenReturn(true);

    assertFalse(encoder.encode(resource, file, options));

    verify(factory, never()).buildFrameResource(anyBitmapOrNull(), any(BitmapPool.class));
    verify(gifEncoder, never()).addFrame(anyBitmapOrNull());
    verify(gifEncoder, never()).finish();
    verify(decoder).clear();
    verify(os).close();
  }

  @Test
  public void returnsFalseAndClearsDecoderWhenSubsequentFrameIsNull() {
    Bitmap firstFrame = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888);
    when(decoder.getFrameCount()).thenReturn(2);
    when(decoder.getNextFrame()).thenReturn(firstFrame, (Bitmap) null);
    when(gifEncoder.start(any(OutputStream.class))).thenReturn(true);
    when(gifEncoder.addFrame(anyBitmapOrNull())).thenReturn(true);

    assertFalse(encoder.encode(resource, file, options));

    verify(frameResource).recycle();
    verify(gifEncoder, never()).finish();
    verify(decoder).clear();
  }

  @Test
  public void setsRepeatOnEncoderBeforeAddingFirstFrameWhenLoopCountNonNegative() {
    when(decoder.getFrameCount()).thenReturn(1);
    when(decoder.getNetscapeLoopCount()).thenReturn(3);
    when(gifEncoder.start(any(OutputStream.class))).thenReturn(true);
    when(gifEncoder.addFrame(anyBitmapOrNull())).thenReturn(true);
    when(gifEncoder.finish()).thenReturn(true);

    assertTrue(encoder.encode(resource, file, options));

    InOrder order = inOrder(gifEncoder);
    order.verify(gifEncoder).start(any(OutputStream.class));
    order.verify(gifEncoder).setRepeat(3);
    order.verify(gifEncoder).addFrame(anyBitmapOrNull());
    order.verify(gifEncoder).finish();
  }

  @Test
  public void doesNotSetRepeatOnEncoderWhenLoopCountIsNegative() {
    when(decoder.getFrameCount()).thenReturn(1);
    when(decoder.getNetscapeLoopCount()).thenReturn(GifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST);
    when(gifEncoder.start(any(OutputStream.class))).thenReturn(true);
    when(gifEncoder.addFrame(anyBitmapOrNull())).thenReturn(true);
    when(gifEncoder.finish()).thenReturn(true);

    assertTrue(encoder.encode(resource, file, options));

    verify(gifEncoder, never()).setRepeat(anyInt());
  }

  @Test
  public void returnsFalseWhenHeaderStatusIsNotOk() {
    GifHeader badHeader = mock(GifHeader.class);
    when(badHeader.getStatus()).thenReturn(GifDecoder.STATUS_FORMAT_ERROR);
    when(badHeader.getNumFrames()).thenReturn(1);
    when(parser.parseHeader()).thenReturn(badHeader);

    assertFalse(encoder.encode(resource, file, options));
    assertFalse(file.exists());
    verify(decoder, never()).setData(any(GifHeader.class), any(ByteBuffer.class));
    verify(gifEncoder, never()).start(any(OutputStream.class));
  }

  @Test
  public void returnsFalseWhenHeaderHasZeroFrames() {
    GifHeader emptyHeader = mock(GifHeader.class);
    when(emptyHeader.getStatus()).thenReturn(GifDecoder.STATUS_OK);
    when(emptyHeader.getNumFrames()).thenReturn(0);
    when(parser.parseHeader()).thenReturn(emptyHeader);

    assertFalse(encoder.encode(resource, file, options));
    assertFalse(file.exists());
    verify(decoder, never()).setData(any(GifHeader.class), any(ByteBuffer.class));
    verify(gifEncoder, never()).start(any(OutputStream.class));
  }

  @Test
  public void returnsFalseAndClearsDecoderWhenDecoderFrameCountIsZero() {
    when(decoder.getFrameCount()).thenReturn(0);

    assertFalse(encoder.encode(resource, file, options));
    assertFalse(file.exists());
    verify(decoder).clear();
    verify(gifEncoder, never()).start(any(OutputStream.class));
  }

  @Test
  public void encode_withNullEncodeTransformationAndNonUnitTransform_writesSourceWithoutThrowing() {
    options.set(ReEncodingGifResourceEncoder.ENCODE_TRANSFORMATION, null);
    String expected = "rawGifBytes";
    when(gifDrawable.getBuffer()).thenReturn(ByteBuffer.wrap(expected.getBytes()));

    assertTrue(encoder.encode(resource, file, options));
    assertThat(getEncodedData()).isEqualTo(expected);
    verify(gifEncoder, never()).start(any(OutputStream.class));
  }

  @Test
  public void encode_transformedLoopingGif_preservesLoopCountAndFrameDelays() throws IOException {
    ByteArrayOutputStream sourceOut = new ByteArrayOutputStream();
    AnimatedGifEncoder sourceEncoder = new AnimatedGifEncoder();
    assertTrue(sourceEncoder.start(sourceOut));
    sourceEncoder.setRepeat(4);
    sourceEncoder.addFrame(createSolidBitmap(8, 8, Color.RED));
    sourceEncoder.setDelay(80);
    sourceEncoder.addFrame(createSolidBitmap(8, 8, Color.GREEN));
    sourceEncoder.setDelay(150);
    sourceEncoder.addFrame(createSolidBitmap(8, 8, Color.BLUE));
    sourceEncoder.setDelay(240);
    assertTrue(sourceEncoder.finish());

    byte[] sourceBytes = sourceOut.toByteArray();
    when(gifDrawable.getBuffer()).thenReturn(ByteBuffer.wrap(sourceBytes));
    when(gifDrawable.getIntrinsicWidth()).thenReturn(8);
    when(gifDrawable.getIntrinsicHeight()).thenReturn(8);
    Transformation<Bitmap> colorInvertOrTint =
        new Transformation<Bitmap>() {
          @NonNull
          @Override
          public Resource<Bitmap> transform(
              @NonNull Context context,
              @NonNull Resource<Bitmap> toTransform,
              int outWidth,
              int outHeight) {
            Bitmap src = toTransform.get();
            Bitmap out = Bitmap.createBitmap(src.getWidth(), src.getHeight(), Bitmap.Config.ARGB_8888);
            out.eraseColor(src.getPixel(0, 0) == Color.RED ? Color.YELLOW : src.getPixel(0, 0));
            return BitmapResource.obtain(out, new BitmapPoolAdapter());
          }

          @Override
          public void updateDiskCacheKey(@NonNull MessageDigest messageDigest) {
            messageDigest.update("test-transform".getBytes());
          }
        };
    when(gifDrawable.getFrameTransformation()).thenReturn(colorInvertOrTint);

    ReEncodingGifResourceEncoder realEncoder =
        new ReEncodingGifResourceEncoder(
            ApplicationProvider.getApplicationContext(), new BitmapPoolAdapter());
    assertTrue(realEncoder.encode(resource, file, options));

    byte[] encoded = ByteBufferUtil.toBytes(ByteBufferUtil.fromFile(file));
    GifHeaderParser headerParser = new GifHeaderParser();
    headerParser.setData(encoded);
    GifHeader header = headerParser.parseHeader();
    assertThat(header.getStatus()).isEqualTo(GifDecoder.STATUS_OK);
    assertThat(header.getNumFrames()).isEqualTo(3);

    StandardGifDecoder verifyDecoder =
        new StandardGifDecoder(new GifBitmapProvider(new BitmapPoolAdapter()));
    try {
      verifyDecoder.setData(header, encoded);
      assertThat(verifyDecoder.getNetscapeLoopCount()).isEqualTo(4);
      assertThat(verifyDecoder.getDelay(0)).isEqualTo(80);
      assertThat(verifyDecoder.getDelay(1)).isEqualTo(150);
      assertThat(verifyDecoder.getDelay(2)).isEqualTo(240);

      verifyDecoder.advance();
      Bitmap frame0 = verifyDecoder.getNextFrame();
      assertThat(frame0).isNotNull();
      assertThat(frame0.getPixel(0, 0)).isEqualTo(Color.YELLOW);

      verifyDecoder.advance();
      Bitmap frame1 = verifyDecoder.getNextFrame();
      assertThat(frame1).isNotNull();
      assertThat(frame1.getPixel(0, 0)).isEqualTo(Color.GREEN);

      verifyDecoder.advance();
      Bitmap frame2 = verifyDecoder.getNextFrame();
      assertThat(frame2).isNotNull();
      assertThat(frame2.getPixel(0, 0)).isEqualTo(Color.BLUE);
    } finally {
      verifyDecoder.clear();
    }
  }

  @Test
  public void encode_withCorruptOrZeroFrameBytes_returnsFalseWithoutWritingFile() {
    ReEncodingGifResourceEncoder realEncoder =
        new ReEncodingGifResourceEncoder(
            ApplicationProvider.getApplicationContext(), new BitmapPoolAdapter());

    when(gifDrawable.getBuffer()).thenReturn(ByteBuffer.wrap("not-a-gif".getBytes()));
    assertFalse(realEncoder.encode(resource, file, options));
    assertFalse(file.exists());

    byte[] zeroFrameGif =
        new byte[] {'G', 'I', 'F', '8', '9', 'a', 2, 0, 2, 0, 0, 0, 0, 0x3b};
    when(gifDrawable.getBuffer()).thenReturn(ByteBuffer.wrap(zeroFrameGif));
    assertFalse(realEncoder.encode(resource, file, options));
    assertFalse(file.exists());
  }

  @Test
  public void encode_circleCroppedGifWithBlackContent_preservesOpaqueBlackAndTransparentCorners()
      throws IOException {
    int size = 24;
    Bitmap frame0 = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
    Bitmap frame1 = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
    for (int y = 0; y < size; y++) {
      for (int x = 0; x < size; x++) {
        frame0.setPixel(x, y, x < size / 2 ? Color.BLACK : Color.RED);
        frame1.setPixel(x, y, x < size / 2 ? Color.BLACK : Color.BLUE);
      }
    }

    ByteArrayOutputStream sourceOut = new ByteArrayOutputStream();
    AnimatedGifEncoder sourceEncoder = new AnimatedGifEncoder();
    assertTrue(sourceEncoder.start(sourceOut));
    sourceEncoder.addFrame(frame0);
    sourceEncoder.setDelay(60);
    sourceEncoder.addFrame(frame1);
    sourceEncoder.setDelay(80);
    assertTrue(sourceEncoder.finish());

    when(gifDrawable.getBuffer()).thenReturn(ByteBuffer.wrap(sourceOut.toByteArray()));
    when(gifDrawable.getIntrinsicWidth()).thenReturn(size);
    when(gifDrawable.getIntrinsicHeight()).thenReturn(size);
    // Robolectric's ShadowCanvas does not execute PorterDuff.Mode.SRC_IN BitmapShader draws for
    // CircleCrop, so apply the equivalent inscribed-circle alpha mask directly at the pixel level.
    Transformation<Bitmap> circleMaskTransform =
        new Transformation<Bitmap>() {
          @NonNull
          @Override
          public Resource<Bitmap> transform(
              @NonNull Context context,
              @NonNull Resource<Bitmap> toTransform,
              int outWidth,
              int outHeight) {
            Bitmap src = toTransform.get();
            int w = src.getWidth();
            int h = src.getHeight();
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            double center = (w - 1) * 0.5;
            double radiusSq = (w * 0.5) * (w * 0.5);
            for (int y = 0; y < h; y++) {
              for (int x = 0; x < w; x++) {
                double dx = x - center;
                double dy = y - center;
                out.setPixel(
                    x, y, (dx * dx + dy * dy <= radiusSq) ? src.getPixel(x, y) : Color.TRANSPARENT);
              }
            }
            return BitmapResource.obtain(out, new BitmapPoolAdapter());
          }

          @Override
          public void updateDiskCacheKey(@NonNull MessageDigest messageDigest) {
            messageDigest.update("circle-mask-transform".getBytes());
          }
        };
    when(gifDrawable.getFrameTransformation()).thenReturn(circleMaskTransform);

    ReEncodingGifResourceEncoder realEncoder =
        new ReEncodingGifResourceEncoder(
            ApplicationProvider.getApplicationContext(), new BitmapPoolAdapter());
    assertTrue(realEncoder.encode(resource, file, options));

    byte[] encoded = ByteBufferUtil.toBytes(ByteBufferUtil.fromFile(file));
    GifHeaderParser headerParser = new GifHeaderParser();
    headerParser.setData(encoded);
    GifHeader header = headerParser.parseHeader();
    assertThat(header.getStatus()).isEqualTo(GifDecoder.STATUS_OK);
    assertThat(header.getNumFrames()).isEqualTo(2);

    StandardGifDecoder verifyDecoder =
        new StandardGifDecoder(new GifBitmapProvider(new BitmapPoolAdapter()));
    try {
      verifyDecoder.setData(header, encoded);

      verifyDecoder.advance();
      Bitmap decoded0 = verifyDecoder.getNextFrame();
      assertThat(decoded0).isNotNull();
      // Corners outside the inscribed circle are transparent (~21.5% of pixels).
      assertThat(Color.alpha(decoded0.getPixel(0, 0))).isEqualTo(0);
      assertThat(Color.alpha(decoded0.getPixel(size - 1, size - 1))).isEqualTo(0);
      // Black pixels inside the left half of the circle must remain opaque Color.BLACK.
      assertThat(decoded0.getPixel(size / 4, size / 2)).isEqualTo(Color.BLACK);
      int redSide0 = decoded0.getPixel(size - 4, size / 2);
      assertThat(Color.alpha(redSide0)).isEqualTo(255);
      assertThat(Color.red(redSide0)).isGreaterThan(200);
      assertThat(Color.green(redSide0)).isEqualTo(0);
      assertThat(Color.blue(redSide0)).isEqualTo(0);

      verifyDecoder.advance();
      Bitmap decoded1 = verifyDecoder.getNextFrame();
      assertThat(decoded1).isNotNull();
      assertThat(Color.alpha(decoded1.getPixel(0, 0))).isEqualTo(0);
      assertThat(Color.alpha(decoded1.getPixel(size - 1, size - 1))).isEqualTo(0);
      assertThat(decoded1.getPixel(size / 4, size / 2)).isEqualTo(Color.BLACK);
      int blueSide1 = decoded1.getPixel(size - 4, size / 2);
      assertThat(Color.alpha(blueSide1)).isEqualTo(255);
      assertThat(Color.blue(blueSide1)).isGreaterThan(200);
      assertThat(Color.red(blueSide1)).isEqualTo(0);
      assertThat(Color.green(blueSide1)).isEqualTo(0);
    } finally {
      verifyDecoder.clear();
    }
  }

  private static Bitmap createSolidBitmap(int width, int height, int color) {
    Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
    bitmap.eraseColor(color);
    return bitmap;
  }

  private String getEncodedData() {
    try {
      return new String(ByteBufferUtil.toBytes(ByteBufferUtil.fromFile(file)));
    } catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  private static Context anyContext() {
    return any(Context.class);
  }

  private static Bitmap anyBitmapOrNull() {
    return any();
  }
}
