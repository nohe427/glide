package com.bumptech.glide.gifdecoder;

/*
 * Copyright (c) 2013 Xcellent Creations, Inc.
 *
 * Permission is hereby granted, free of charge, to any person obtaining
 * a copy of this software and associated documentation files (the
 * "Software"), to deal in the Software without restriction, including
 * without limitation the rights to use, copy, modify, merge, publish,
 * distribute, sublicense, and/or sell copies of the Software, and to
 * permit persons to whom the Software is furnished to do so, subject to
 * the following conditions:
 *
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
 * EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
 * MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE
 * LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION
 * OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION
 * WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */

import static com.bumptech.glide.gifdecoder.GifFrame.DISPOSAL_BACKGROUND;
import static com.bumptech.glide.gifdecoder.GifFrame.DISPOSAL_NONE;
import static com.bumptech.glide.gifdecoder.GifFrame.DISPOSAL_PREVIOUS;
import static com.bumptech.glide.gifdecoder.GifFrame.DISPOSAL_UNSPECIFIED;

import android.graphics.Bitmap;
import android.graphics.Bitmap.Config;
import android.util.Log;
import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Reads frame data from a GIF image source and decodes it into individual frames for animation
 * purposes.  Image data can be read from either and InputStream source or a byte[].
 *
 * <p>This class is optimized for running animations with the frames, there are no methods to get
 * individual frame images, only to decode the next frame in the animation sequence.  Instead, it
 * lowers its memory footprint by only housing the minimum data necessary to decode the next frame
 * in the animation sequence.
 *
 * <p>The animation must be manually moved forward using {@link #advance()} before requesting the
 * next frame.  This method must also be called before you request the first frame or an error
 * will occur.
 *
 * <p>Implementation adapted from sample code published in Lyons. (2004). <em>Java for
 * Programmers</em>, republished under the MIT Open Source License
 *
 * @see <a href="https://www.w3.org/Graphics/GIF/spec-gif89a.txt">GIF 89a Specification</a>
 */
public final class StandardGifDecoder implements GifDecoder {
  private static final String TAG = StandardGifDecoder.class.getSimpleName();

  /** Maximum pixel stack size for decoding LZW compressed data. */
  private static final int MAX_STACK_SIZE = 4 * 1024;

  private static final int MIN_LZW_CODE_SIZE = 2;

  private static final int MAX_LZW_CODE_SIZE = 11;

  private static final int MAX_COLOR_TABLE_SIZE = 256;

  private static final int MAX_SUB_BLOCK_SIZE = 255;

  private static final long MAX_GIF_PIXEL_COUNT = 16L * 1024L * 1024L;

  private static final long MAX_GIF_MEMORY_BUDGET_BYTES = 128L * 1024L * 1024L;

  private static final long SCRATCH_MULTIPLIER_BASE = 2L;

  private static final long SCRATCH_MULTIPLIER_WITH_PREVIOUS = 3L;

  private static final int NULL_CODE = -1;

  private static final int INITIAL_FRAME_POINTER = -1;

  private static final int BYTES_PER_INTEGER = Integer.SIZE / 8;

  private static final int MASK_INT_LOWEST_BYTE = 0x000000FF;

  @ColorInt
  private static final int COLOR_TRANSPARENT_BLACK = 0x00000000;

  // Global File Header values and parsing flags.
  /**
   * Active color table.
   * Maximum size is 256, see GifHeaderParser.readColorTable
   */
  @ColorInt
  private int[] act;
  /** Private color table that can be modified if needed. */
  @ColorInt
  private final int[] pct = new int[256];

  private final GifDecoder.BitmapProvider bitmapProvider;

  /** Raw GIF data from input source. */
  private ByteBuffer rawData;

  /** Raw data read working array. */
  private byte[] block;

  private GifHeaderParser parser;

  // LZW decoder working arrays.
  private short[] prefix;
  private byte[] suffix;
  private byte[] pixelStack;
  private byte[] mainPixels;
  @ColorInt
  private int[] mainScratch;

  private int framePointer = INITIAL_FRAME_POINTER;
  private GifHeader header;
  private Bitmap previousImage;
  private boolean savePrevious;
  @GifDecodeStatus
  private int status;
  private int sampleSize;
  private int downsampledHeight;
  private int downsampledWidth;
  @Nullable
  private Boolean isFirstFrameTransparent;
  @NonNull
  private Bitmap.Config bitmapConfig = Config.ARGB_8888;

  // Public API.
  @SuppressWarnings("unused")
  public StandardGifDecoder(
      @NonNull GifDecoder.BitmapProvider provider, GifHeader gifHeader, ByteBuffer rawData) {
    this(provider, gifHeader, rawData, 1 /*sampleSize*/);
  }

  public StandardGifDecoder(
      @NonNull GifDecoder.BitmapProvider provider, GifHeader gifHeader, ByteBuffer rawData,
      int sampleSize) {
    this(provider);
    setData(gifHeader, rawData, sampleSize);
  }

  public StandardGifDecoder(
      @NonNull GifDecoder.BitmapProvider provider) {
    this.bitmapProvider = provider;
    header = new GifHeader();
  }

  @Override
  public int getWidth() {
    GifHeader currentHeader = header;
    return currentHeader != null ? currentHeader.width : 0;
  }

  @Override
  public int getHeight() {
    GifHeader currentHeader = header;
    return currentHeader != null ? currentHeader.height : 0;
  }

  @NonNull
  @Override
  public ByteBuffer getData() {
    return rawData;
  }

  @Override
  public int getStatus() {
    return status;
  }

  @Override
  public void advance() {
    GifHeader currentHeader = header;
    if (currentHeader != null && currentHeader.frameCount > 0) {
      framePointer = (framePointer + 1) % currentHeader.frameCount;
    }
  }

  @Override
  public int getDelay(int n) {
    GifHeader currentHeader = header;
    int delay = -1;
    if (currentHeader != null
        && n >= 0
        && n < currentHeader.frameCount
        && n < currentHeader.frames.size()) {
      delay = currentHeader.frames.get(n).delay;
    }
    return delay;
  }

  @Override
  public int getNextDelay() {
    GifHeader currentHeader = header;
    int currentPointer = framePointer;
    if (currentHeader == null || currentHeader.frameCount <= 0 || currentPointer < 0) {
      return 0;
    }

    return getDelay(currentPointer);
  }

  @Override
  public int getFrameCount() {
    GifHeader currentHeader = header;
    return currentHeader != null ? currentHeader.frameCount : 0;
  }

  @Override
  public int getCurrentFrameIndex() {
    return framePointer;
  }

  @Override
  public void resetFrameIndex() {
    framePointer = INITIAL_FRAME_POINTER;
  }

  @Deprecated
  @Override
  public int getLoopCount() {
    GifHeader currentHeader = header;
    if (currentHeader == null
        || currentHeader.loopCount == GifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST) {
      return 1;
    }
    return currentHeader.loopCount;
  }

  @Override
  public int getNetscapeLoopCount() {
    GifHeader currentHeader = header;
    return currentHeader != null
        ? currentHeader.loopCount
        : GifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST;
  }

  @Override
  public int getTotalIterationCount() {
    GifHeader currentHeader = header;
    if (currentHeader == null
        || currentHeader.loopCount == GifHeader.NETSCAPE_LOOP_COUNT_DOES_NOT_EXIST) {
      return 1;
    }
    if (currentHeader.loopCount == GifHeader.NETSCAPE_LOOP_COUNT_FOREVER) {
      return TOTAL_ITERATION_COUNT_FOREVER;
    }
    return currentHeader.loopCount + 1;
  }

  @Override
  public int getByteSize() {
    ByteBuffer data = rawData;
    byte[] pixels = mainPixels;
    int[] scratch = mainScratch;
    return (data != null ? data.limit() : 0)
        + (pixels != null ? pixels.length : 0)
        + (scratch != null ? scratch.length * BYTES_PER_INTEGER : 0);
  }

  @Nullable
  @Override
  public synchronized Bitmap getNextFrame() {
    if (status == STATUS_FORMAT_ERROR || status == STATUS_OPEN_ERROR) {
      if (Log.isLoggable(TAG, Log.DEBUG)) {
        Log.d(TAG, "Unable to decode frame, status=" + status);
      }
      return null;
    }
    if (header == null
        || header.frameCount <= 0
        || framePointer < 0
        || framePointer >= header.frames.size()
        || downsampledWidth <= 0
        || downsampledHeight <= 0
        || mainScratch == null
        || mainPixels == null) {
      if (Log.isLoggable(TAG, Log.DEBUG)) {
        Log.d(TAG, "Unable to decode frame"
            + ", frameCount=" + (header == null ? null : header.frameCount)
            + ", framePointer=" + framePointer
        );
      }
      status = STATUS_FORMAT_ERROR;
      return null;
    }
    status = STATUS_OK;

    if (block == null) {
      block = bitmapProvider.obtainByteArray(MAX_SUB_BLOCK_SIZE);
    }

    GifFrame currentFrame = header.frames.get(framePointer);
    GifFrame previousFrame = null;
    int previousIndex = framePointer - 1;
    if (previousIndex >= 0) {
      previousFrame = header.frames.get(previousIndex);
    }

    // Set the appropriate color table.
    int[] colorTable = currentFrame.lct != null ? currentFrame.lct : header.gct;
    if (colorTable == null) {
      if (Log.isLoggable(TAG, Log.DEBUG)) {
        Log.d(TAG, "No valid color table found for frame #" + framePointer);
      }
      // No color table defined.
      status = STATUS_FORMAT_ERROR;
      return null;
    }

    // Reset the transparent pixel in the color table
    if (currentFrame.transparency || colorTable.length < MAX_COLOR_TABLE_SIZE) {
      // Prepare local copy of color table ("pct = act"), see #1068
      int copyCount = Math.min(colorTable.length, pct.length);
      System.arraycopy(colorTable, 0, pct, 0, copyCount);
      if (copyCount < pct.length) {
        Arrays.fill(pct, copyCount, pct.length, COLOR_TRANSPARENT_BLACK);
      }
      // Forget about act reference from shared header object, use copied version
      act = pct;
      if (currentFrame.transparency
          && currentFrame.transIndex >= 0
          && currentFrame.transIndex < pct.length) {
        // Set transparent color if specified.
        pct[currentFrame.transIndex] = COLOR_TRANSPARENT_BLACK;
      }

      if (currentFrame.transparency
          && currentFrame.dispose == DISPOSAL_BACKGROUND
          && framePointer == 0) {
        // TODO: We should check and see if all individual pixels are replaced. If they are, the
        // first frame isn't actually transparent. For now, it's simpler and safer to assume
        // drawing a transparent background means the GIF contains transparency.
        isFirstFrameTransparent = true;
      }
    } else {
      act = colorTable;
    }

    // Transfer pixel data to image.
    return setPixels(currentFrame, previousFrame);
  }

  @Override
  public int read(@Nullable InputStream is, int contentLength) {
    synchronized (this) {
      if (is != null) {
        try {
          int capacity = (contentLength > 0) ? (contentLength + 4 * 1024) : 16 * 1024;
          ByteArrayOutputStream buffer = new ByteArrayOutputStream(capacity);
          int nRead;
          byte[] data = new byte[16 * 1024];
          while ((nRead = is.read(data, 0, data.length)) != -1) {
            buffer.write(data, 0, nRead);
          }
          buffer.flush();

          read(buffer.toByteArray());
        } catch (IOException e) {
          Log.w(TAG, "Error reading data from stream", e);
          status = STATUS_OPEN_ERROR;
        } finally {
          try {
            is.close();
          } catch (IOException e) {
            Log.w(TAG, "Error closing stream", e);
          }
        }
      } else {
        status = STATUS_OPEN_ERROR;
      }

      return status;
    }
  }

  @Override
  public synchronized void clear() {
    header = null;
    releaseScratchArrays();
    rawData = null;
    act = null;
    isFirstFrameTransparent = null;
    framePointer = INITIAL_FRAME_POINTER;
    downsampledWidth = 0;
    downsampledHeight = 0;
    savePrevious = false;
    if (block != null) {
      bitmapProvider.release(block);
      block = null;
    }
  }

  private void releaseScratchArrays() {
    if (mainPixels != null) {
      bitmapProvider.release(mainPixels);
      mainPixels = null;
    }
    if (mainScratch != null) {
      bitmapProvider.release(mainScratch);
      mainScratch = null;
    }
    if (previousImage != null) {
      bitmapProvider.release(previousImage);
      previousImage = null;
    }
  }

  @Override
  public synchronized void setData(@NonNull GifHeader header, @NonNull byte[] data) {
    setData(header, ByteBuffer.wrap(data));
  }

  @Override
  public synchronized void setData(@NonNull GifHeader header, @NonNull ByteBuffer buffer) {
    setData(header, buffer, 1);
  }

  @Override
  public synchronized void setData(@NonNull GifHeader header, @NonNull ByteBuffer buffer,
      int sampleSize) {
    if (sampleSize <= 0) {
      throw new IllegalArgumentException("Sample size must be >=0, not: " + sampleSize);
    }
    releaseScratchArrays();

    // Make sure sample size is a power of 2.
    sampleSize = Integer.highestOneBit(sampleSize);
    this.header = header;
    framePointer = INITIAL_FRAME_POINTER;
    isFirstFrameTransparent = null;
    // Initialize the raw data buffer.
    rawData = buffer.asReadOnlyBuffer();
    rawData.position(0);
    rawData.order(ByteOrder.LITTLE_ENDIAN);

    // No point in specially saving an old frame if we're never going to use it.
    savePrevious = false;
    long maxFramePixels = 0L;
    boolean hasInvalidFrameDimensions = false;
    for (int i = 0, count = header.frames.size(); i < count; i++) {
      GifFrame frame = header.frames.get(i);
      if (frame.dispose == DISPOSAL_PREVIOUS) {
        savePrevious = true;
      }
      if (frame.iw <= 0 || frame.ih <= 0) {
        hasInvalidFrameDimensions = true;
      } else {
        long framePixels = (long) frame.iw * frame.ih;
        if (framePixels > maxFramePixels) {
          maxFramePixels = framePixels;
        }
      }
    }

    this.sampleSize = sampleSize;
    int width = header.width;
    int height = header.height;
    if (header.status != STATUS_OK
        || hasInvalidFrameDimensions
        || !isWithinDecoderBudget(width, height, sampleSize, maxFramePixels, savePrevious)) {
      downsampledWidth = 0;
      downsampledHeight = 0;
      if (header.status == STATUS_OPEN_ERROR) {
        this.status = STATUS_OPEN_ERROR;
      } else if (header.status == STATUS_OK
          && header.frameCount <= 0
          && header.frames.isEmpty()
          && width == 0
          && height == 0) {
        this.status = STATUS_OK;
      } else {
        this.status = STATUS_FORMAT_ERROR;
      }
      return;
    }

    this.status = STATUS_OK;
    downsampledWidth = width / sampleSize;
    downsampledHeight = height / sampleSize;
    // Now that we know the size, init scratch arrays.
    // TODO Find a way to avoid this entirely or at least downsample it (either should be possible).
    mainPixels = bitmapProvider.obtainByteArray(width * height);
    mainScratch = bitmapProvider.obtainIntArray(downsampledWidth * downsampledHeight);
  }

  private static boolean isWithinDecoderBudget(
      int width, int height, int sampleSize, long maxFramePixels, boolean savePrevious) {
    if (width <= 0 || height <= 0 || sampleSize <= 0) {
      return false;
    }
    int downsampledW = width / sampleSize;
    int downsampledH = height / sampleSize;
    if (downsampledW <= 0 || downsampledH <= 0) {
      return false;
    }
    long fullPixels = (long) width * height;
    long requiredMainPixels = Math.max(fullPixels, maxFramePixels);
    long downsampledPixels = (long) downsampledW * downsampledH;
    long scratchMultiplier =
        savePrevious ? SCRATCH_MULTIPLIER_WITH_PREVIOUS : SCRATCH_MULTIPLIER_BASE;
    long estimatedBytes =
        requiredMainPixels + downsampledPixels * BYTES_PER_INTEGER * scratchMultiplier;
    return requiredMainPixels <= MAX_GIF_PIXEL_COUNT
        && downsampledPixels <= MAX_GIF_PIXEL_COUNT
        && estimatedBytes <= MAX_GIF_MEMORY_BUDGET_BYTES;
  }

  @NonNull
  private GifHeaderParser getHeaderParser() {
    if (parser == null) {
      parser = new GifHeaderParser();
    }
    return parser;
  }

  @Override
  @GifDecodeStatus
  public synchronized int read(@Nullable byte[] data) {
    if (data == null) {
      status = STATUS_OPEN_ERROR;
      return status;
    }
    this.header = getHeaderParser().setData(data).parseHeader();
    if (header.status == STATUS_OK) {
      setData(header, data);
    } else {
      releaseScratchArrays();
      rawData = null;
      act = null;
      framePointer = INITIAL_FRAME_POINTER;
      downsampledWidth = 0;
      downsampledHeight = 0;
      this.status = header.status;
    }

    return status;
  }

  @Override
  public void setDefaultBitmapConfig(@NonNull Bitmap.Config config) {
    if (config != Bitmap.Config.ARGB_8888 && config != Bitmap.Config.RGB_565) {
      throw new IllegalArgumentException("Unsupported format: " + config
          + ", must be one of " + Bitmap.Config.ARGB_8888 + " or " + Bitmap.Config.RGB_565);
    }

    bitmapConfig = config;
  }

  /**
   * Creates new frame image from current data (and previous frames as specified by their
   * disposition codes).
   */
  @Nullable
  private Bitmap setPixels(GifFrame currentFrame, GifFrame previousFrame) {
    // Final location of blended pixels.
    final int[] dest = mainScratch;
    final int pixelCount = downsampledWidth * downsampledHeight;
    if (dest.length < pixelCount || !decodeBitmapData(currentFrame)) {
      status = STATUS_FORMAT_ERROR;
      return null;
    }

    // clear all pixels when meet first frame and drop prev image from last loop
    if (previousFrame == null) {
      if (previousImage != null) {
        bitmapProvider.release(previousImage);
        previousImage = null;
      }
      Arrays.fill(dest, 0, pixelCount, COLOR_TRANSPARENT_BLACK);
    }

    // clear all pixels when dispose is 3 but previousImage is null.
    // When DISPOSAL_PREVIOUS and previousImage didn't be set, new frame should draw on
    // a empty image
    if (previousFrame != null && previousFrame.dispose == DISPOSAL_PREVIOUS
            && previousImage == null) {
      Arrays.fill(dest, 0, pixelCount, COLOR_TRANSPARENT_BLACK);
    }

    // fill in starting image contents based on last image's dispose code
    if (previousFrame != null && previousFrame.dispose > DISPOSAL_UNSPECIFIED) {
      // We don't need to do anything for DISPOSAL_NONE, if it has the correct pixels so will our
      // mainScratch and therefore so will our dest array.
      if (previousFrame.dispose == DISPOSAL_BACKGROUND) {
        // Start with a canvas filled with the background color
        @ColorInt int c = COLOR_TRANSPARENT_BLACK;
        if (!currentFrame.transparency) {
          c = header.bgColor;
          if (currentFrame.lct != null && header.bgIndex == currentFrame.transIndex) {
            c = COLOR_TRANSPARENT_BLACK;
          }
        }
        clearBackgroundRect(dest, previousFrame, c);
      } else if (previousFrame.dispose == DISPOSAL_PREVIOUS && previousImage != null) {
        // Start with the previous frame
        previousImage.getPixels(dest, 0, downsampledWidth, 0, 0, downsampledWidth,
            downsampledHeight);
      }
    }

    if (currentFrame.interlace || sampleSize != 1) {
      copyCopyIntoScratchRobust(currentFrame);
    } else {
      copyIntoScratchFast(currentFrame);
    }

    // Copy pixels into previous image
    if (savePrevious && (currentFrame.dispose == DISPOSAL_UNSPECIFIED
        || currentFrame.dispose == DISPOSAL_NONE)) {
      if (previousImage == null) {
        previousImage = getNextBitmap();
      }
      previousImage.setPixels(dest, 0, downsampledWidth, 0, 0, downsampledWidth,
          downsampledHeight);
    }

    // Set pixels for current image.
    Bitmap result = getNextBitmap();
    result.setPixels(dest, 0, downsampledWidth, 0, 0, downsampledWidth, downsampledHeight);
    return result;
  }

  private void clearBackgroundRect(int[] dest, GifFrame previousFrame, @ColorInt int color) {
    int downsampledIH = previousFrame.ih / sampleSize;
    int downsampledIY = previousFrame.iy / sampleSize;
    int downsampledIW = previousFrame.iw / sampleSize;
    int downsampledIX = previousFrame.ix / sampleSize;
    if (downsampledIW <= 0 || downsampledIH <= 0) {
      return;
    }
    int startX = Math.max(0, downsampledIX);
    int startY = Math.max(0, downsampledIY);
    int endX = (int) Math.min((long) downsampledWidth, (long) downsampledIX + downsampledIW);
    int endY = (int) Math.min((long) downsampledHeight, (long) downsampledIY + downsampledIH);
    if (startX >= endX || startY >= endY) {
      return;
    }
    for (int y = startY; y < endY; y++) {
      int rowOffset = y * downsampledWidth;
      int fromIndex = rowOffset + startX;
      int toIndex = Math.min(rowOffset + endX, dest.length);
      if (fromIndex < toIndex) {
        Arrays.fill(dest, fromIndex, toIndex, color);
      }
    }
  }

  @SuppressWarnings("checkstyle:UnnecessaryParentheses") // Readability
  private void copyIntoScratchFast(GifFrame currentFrame) {
    int[] dest = mainScratch;
    int frameHeight = currentFrame.ih;
    int frameWidth = currentFrame.iw;
    int iy = currentFrame.iy;
    int ix = currentFrame.ix;
    // Copy each source line to the appropriate place in the destination.
    boolean isFirstFrame = framePointer == 0;
    int width = this.downsampledWidth;
    int height = this.downsampledHeight;
    byte[] mainPixels = this.mainPixels;
    int[] act = this.act;
    int transparentColorIndex = -1;

    int startX = Math.max(0, ix);
    int endX = (int) Math.min((long) width, (long) ix + frameWidth);
    int startY = Math.max(0, iy);
    int endY = (int) Math.min((long) height, (long) iy + frameHeight);
    int colsToCopy = endX - startX;

    if (frameWidth > 0 && frameHeight > 0 && colsToCopy > 0 && startY < endY) {
      int skippedLeftCols = startX - ix;
      int startRow = startY - iy;
      int endRow = endY - iy;
      int rowSx = startRow * frameWidth + skippedLeftCols;
      int rowDx = startY * width + startX;
      for (int row = startRow; row < endRow; row++) {
        transparentColorIndex =
            copyRowFast(
                mainPixels, act, dest, rowSx, rowDx, colsToCopy, transparentColorIndex);
        rowSx += frameWidth;
        rowDx += width;
      }
    }

    isFirstFrameTransparent =
        (isFirstFrameTransparent != null && isFirstFrameTransparent)
            || (isFirstFrameTransparent == null && isFirstFrame && transparentColorIndex != -1);
  }

  private void copyCopyIntoScratchRobust(GifFrame currentFrame) {
    if (sampleSize == 1) {
      copyInterlacedSample1IntoScratch(currentFrame);
    } else {
      copyDownsampledIntoScratch(currentFrame);
    }
  }

  private void copyInterlacedSample1IntoScratch(GifFrame currentFrame) {
    int[] dest = mainScratch;
    int frameHeight = currentFrame.ih;
    int frameWidth = currentFrame.iw;
    int iy = currentFrame.iy;
    int ix = currentFrame.ix;
    int width = this.downsampledWidth;
    int height = this.downsampledHeight;
    byte[] mainPixels = this.mainPixels;
    int[] act = this.act;
    int startX = Math.max(0, ix);
    int endX = (int) Math.min((long) width, (long) ix + frameWidth);
    int colsToCopy = endX - startX;
    int transparentColorIndex = -1;
    boolean isFirstFrame = framePointer == 0;

    if (frameWidth > 0 && frameHeight > 0 && colsToCopy > 0 && height > 0) {
      int skippedLeftCols = startX - ix;
      int pass = 1;
      int inc = 8;
      int iline = 0;
      int maxRow = Math.min(frameHeight, mainPixels.length / frameWidth);
      for (int i = 0; i < maxRow; i++) {
        while (iline >= frameHeight && pass < 4) {
          pass++;
          switch (pass) {
            case 2:
              iline = 4;
              break;
            case 3:
              iline = 2;
              inc = 4;
              break;
            case 4:
              iline = 1;
              inc = 2;
              break;
            default:
              break;
          }
        }
        int line = iline;
        iline += inc;
        long destLineLong = (long) line + iy;
        if (destLineLong >= 0L && destLineLong < height) {
          int sx = i * frameWidth + skippedLeftCols;
          int dx = (int) destLineLong * width + startX;
          transparentColorIndex =
              copyRowFast(
                  mainPixels, act, dest, sx, dx, colsToCopy, transparentColorIndex);
        }
      }
    }

    if (isFirstFrameTransparent == null) {
      isFirstFrameTransparent = isFirstFrame && transparentColorIndex != -1;
    }
  }

  private static int copyRowFast(
      byte[] mainPixels,
      int[] act,
      int[] dest,
      int sx,
      int dx,
      int colsToCopy,
      int transparentColorIndex) {
    int count = Math.min(colsToCopy, Math.min(dest.length - dx, mainPixels.length - sx));
    if (count <= 0) {
      return transparentColorIndex;
    }
    int dlim = dx + count;
    while (dx < dlim) {
      int currentColorIndex = mainPixels[sx] & MASK_INT_LOWEST_BYTE;
      if (currentColorIndex != transparentColorIndex) {
        int color = act[currentColorIndex];
        if (color != COLOR_TRANSPARENT_BLACK) {
          dest[dx] = color;
        } else {
          transparentColorIndex = currentColorIndex;
        }
      }
      ++sx;
      ++dx;
    }
    return transparentColorIndex;
  }

  private void copyDownsampledIntoScratch(GifFrame currentFrame) {
    int[] dest = mainScratch;
    int sampleSize = this.sampleSize;
    int frameWidth = currentFrame.iw;
    int frameHeight = currentFrame.ih;
    int downsampledIH = frameHeight / sampleSize;
    int downsampledIY = currentFrame.iy / sampleSize;
    int downsampledIW = frameWidth / sampleSize;
    int downsampledIX = currentFrame.ix / sampleSize;
    int width = this.downsampledWidth;
    int height = this.downsampledHeight;
    byte[] mainPixels = this.mainPixels;
    int[] act = this.act;
    boolean isFirstFrame = framePointer == 0;
    boolean trackTransparency = isFirstFrame && isFirstFrameTransparent == null;
    boolean sawTransparent = false;

    int startX = Math.max(0, downsampledIX);
    int endX = (int) Math.min((long) width, (long) downsampledIX + downsampledIW);
    int startY = Math.max(0, downsampledIY);
    int endY = (int) Math.min((long) height, (long) downsampledIY + downsampledIH);
    int colsToCopy = endX - startX;

    if (downsampledIW > 0 && downsampledIH > 0 && colsToCopy > 0 && startY < endY) {
      int skippedSourceCols = (startX - downsampledIX) * sampleSize;
      int framePixelCount = Math.min(mainPixels.length, frameWidth * frameHeight);
      boolean interlaced = currentFrame.interlace;
      int pass1Rows = interlaced ? (frameHeight + 7) >>> 3 : 0;
      int pass2Rows = interlaced ? (frameHeight + 3) >>> 3 : 0;
      int pass3Rows = interlaced ? (frameHeight + 1) >>> 2 : 0;
      int startRow = startY - downsampledIY;
      int endRow = endY - downsampledIY;
      int maxSpan = colsToCopy * sampleSize;

      for (int dy = startRow; dy < endRow; dy++) {
        int destLine = dy + downsampledIY;
        int sy0 = dy * sampleSize;
        int row1Buf = interlaced ? interlaceSourceRow(sy0, pass1Rows, pass2Rows, pass3Rows) : sy0;
        int row2Buf =
            interlaced ? interlaceSourceRow(sy0 + 1, pass1Rows, pass2Rows, pass3Rows) : sy0 + 1;
        int row1Start = row1Buf * frameWidth + skippedSourceCols;
        int row2Start = row2Buf * frameWidth + skippedSourceCols;
        int row1Limit = Math.min(framePixelCount, row1Start + maxSpan);
        int row2Limit = Math.min(framePixelCount, row2Start + maxSpan);

        int dx = destLine * width + startX;
        int count = Math.min(colsToCopy, dest.length - dx);
        int dlim = dx + count;
        while (dx < dlim) {
          int averageColor =
              averageColorsNear(
                  row1Start, row2Start, row1Limit, row2Limit, sampleSize, mainPixels, act);
          if (averageColor != COLOR_TRANSPARENT_BLACK) {
            dest[dx] = averageColor;
          } else if (trackTransparency) {
            sawTransparent = true;
            trackTransparency = false;
          }
          row1Start += sampleSize;
          row2Start += sampleSize;
          dx++;
        }
      }
    }

    if (isFirstFrameTransparent == null) {
      isFirstFrameTransparent = sawTransparent;
    }
  }

  private static int interlaceSourceRow(int y, int pass1Rows, int pass2Rows, int pass3Rows) {
    if ((y & 7) == 0) {
      return y >>> 3;
    } else if ((y & 7) == 4) {
      return pass1Rows + (y >>> 3);
    } else if ((y & 3) == 2) {
      return pass1Rows + pass2Rows + (y >>> 2);
    } else {
      return pass1Rows + pass2Rows + pass3Rows + (y >>> 1);
    }
  }

  @ColorInt
  private static int averageColorsNear(
      int row1Start,
      int row2Start,
      int row1Limit,
      int row2Limit,
      int sampleSize,
      byte[] mainPixels,
      int[] act) {
    int alphaSum = 0;
    int redSum = 0;
    int greenSum = 0;
    int blueSum = 0;
    int totalAdded = 0;

    int start = row1Start;
    int end = Math.min(row1Start + sampleSize, row1Limit);
    for (int r = 0; r < 2; r++) {
      for (int i = start; i < end; i++) {
        int currentColor = act[mainPixels[i] & MASK_INT_LOWEST_BYTE];
        if (currentColor != 0) {
          alphaSum += currentColor >>> 24;
          redSum += (currentColor >> 16) & MASK_INT_LOWEST_BYTE;
          greenSum += (currentColor >> 8) & MASK_INT_LOWEST_BYTE;
          blueSum += currentColor & MASK_INT_LOWEST_BYTE;
          totalAdded++;
        }
      }
      start = row2Start;
      end = Math.min(row2Start + sampleSize, row2Limit);
    }

    if (totalAdded == 0) {
      return COLOR_TRANSPARENT_BLACK;
    }
    return ((alphaSum / totalAdded) << 24)
        | ((redSum / totalAdded) << 16)
        | ((greenSum / totalAdded) << 8)
        | (blueSum / totalAdded);
  }

  /**
   * Decodes LZW image data into pixel array. Adapted from John Cristy's BitmapMagick.
   */
  private boolean decodeBitmapData(GifFrame frame) {
    int frameWidth = frame != null ? frame.iw : header.width;
    int frameHeight = frame != null ? frame.ih : header.height;
    int frameStart = frame != null ? frame.bufferFrameStart : 0;
    if (frameWidth <= 0
        || frameHeight <= 0
        || frameStart < 0
        || frameStart > rawData.limit()) {
      return false;
    }
    long npixLong = (long) frameWidth * frameHeight;
    if (header == null
        || !isWithinDecoderBudget(
            header.width, header.height, sampleSize, npixLong, savePrevious)) {
      return false;
    }
    int npix = (int) npixLong;

    if (frame != null) {
      // Jump to the frame start position.
      rawData.position(frameStart);
    }

    if (mainPixels == null || mainPixels.length < npix) {
      if (mainPixels != null) {
        bitmapProvider.release(mainPixels);
      }
      // Allocate new pixel array.
      mainPixels = bitmapProvider.obtainByteArray(npix);
    }
    byte[] mainPixels = this.mainPixels;
    if (mainPixels.length < npix) {
      return false;
    }
    if (prefix == null) {
      prefix = new short[MAX_STACK_SIZE];
    }
    short[] prefix = this.prefix;
    if (suffix == null) {
      suffix = new byte[MAX_STACK_SIZE];
    }
    byte[] suffix = this.suffix;
    if (pixelStack == null) {
      pixelStack = new byte[MAX_STACK_SIZE + 1];
    }
    byte[] pixelStack = this.pixelStack;

    if (!rawData.hasRemaining()) {
      return finishPartialDecode(mainPixels, 0, npix);
    }

    // Initialize GIF data stream decoder.
    int dataSize = readByte();
    if (dataSize < MIN_LZW_CODE_SIZE || dataSize > MAX_LZW_CODE_SIZE) {
      return finishPartialDecode(mainPixels, 0, npix);
    }

    int clear = 1 << dataSize;
    int endOfInformation = clear + 1;
    int available = clear + 2;
    int oldCode = NULL_CODE;
    int codeSize = dataSize + 1;
    int codeMask = (1 << codeSize) - 1;

    for (int code = 0; code < clear; code++) {
      prefix[code] = 0;
      suffix[code] = (byte) code;
    }
    byte[] block = this.block;
    // Decode GIF pixel stream.
    int datum = 0;
    int bits = 0;
    int count = 0;
    int first = 0;
    int top = 0;
    int bi = 0;
    int pi = 0;
    while (pi < npix) {
      // Refill bit buffer until we have enough bits for the next code (codeSize <= 12).
      while (bits < codeSize) {
        if (count == 0) {
          count = readBlock();
          if (count <= 0) {
            return finishPartialDecode(mainPixels, pi, npix);
          }
          bi = 0;
        }
        datum += (block[bi++] & MASK_INT_LOWEST_BYTE) << bits;
        bits += 8;
        --count;
      }

      while (bits >= codeSize && pi < npix) {
        // Get the next code.
        int code = datum & codeMask;
        datum >>>= codeSize;
        bits -= codeSize;

        // Interpret the code.
        if (code == clear) {
          // Reset decoder.
          codeSize = dataSize + 1;
          codeMask = (1 << codeSize) - 1;
          available = clear + 2;
          oldCode = NULL_CODE;
          continue;
        } else if (code == endOfInformation) {
          return finishPartialDecode(mainPixels, pi, npix);
        } else if (oldCode == NULL_CODE) {
          if (code >= clear) {
            return finishPartialDecode(mainPixels, pi, npix);
          }
          mainPixels[pi++] = suffix[code];
          oldCode = code;
          first = code;
          continue;
        }

        if (code > available || code >= MAX_STACK_SIZE) {
          return finishPartialDecode(mainPixels, pi, npix);
        }

        int inCode = code;
        if (code == available) {
          if (top >= MAX_STACK_SIZE) {
            return finishPartialDecode(mainPixels, pi, npix);
          }
          pixelStack[top++] = (byte) first;
          code = oldCode;
        }

        while (code >= clear) {
          if (top >= MAX_STACK_SIZE) {
            return finishPartialDecode(mainPixels, pi, npix);
          }
          pixelStack[top++] = suffix[code];
          int nextCode = prefix[code];
          if (nextCode < 0 || nextCode >= code) {
            return finishPartialDecode(mainPixels, pi, npix);
          }
          code = nextCode;
        }
        first = suffix[code] & MASK_INT_LOWEST_BYTE;

        mainPixels[pi++] = (byte) first;
        int remainingPixels = npix - pi;
        if (top <= remainingPixels) {
          while (top > 0) {
            // Pop a pixel off the pixel stack.
            mainPixels[pi++] = pixelStack[--top];
          }
        } else {
          while (pi < npix) {
            mainPixels[pi++] = pixelStack[--top];
          }
          break;
        }

        // Add a new string to the string table.
        if (available < MAX_STACK_SIZE) {
          prefix[available] = (short) oldCode;
          suffix[available] = (byte) first;
          ++available;
          if ((available & codeMask) == 0 && available < MAX_STACK_SIZE) {
            ++codeSize;
            codeMask += available;
          }
        }
        oldCode = inCode;
      }
    }

    return true;
  }

  private boolean finishPartialDecode(byte[] mainPixels, int pi, int npix) {
    status = STATUS_PARTIAL_DECODE;
    if (pi < npix) {
      Arrays.fill(mainPixels, pi, npix, (byte) COLOR_TRANSPARENT_BLACK);
    }
    return true;
  }

  /**
   * Reads a single byte from the input stream.
   */
  private int readByte() {
    if (!rawData.hasRemaining()) {
      return 0;
    }
    return rawData.get() & MASK_INT_LOWEST_BYTE;
  }

  /**
   * Reads next variable length block from input.
   *
   * @return number of bytes stored in "buffer".
   */
  private int readBlock() {
    int blockSize = readByte();
    if (blockSize <= 0) {
      return blockSize;
    }
    int toRead = Math.min(blockSize, Math.min(rawData.remaining(), block.length));
    if (toRead > 0) {
      rawData.get(block, 0, toRead);
    }
    return toRead;
  }

  private Bitmap getNextBitmap() {
    Bitmap.Config config = isFirstFrameTransparent == null || isFirstFrameTransparent
        ? Bitmap.Config.ARGB_8888 : bitmapConfig;
    Bitmap result = bitmapProvider.obtain(downsampledWidth, downsampledHeight, config);
    result.setHasAlpha(true);
    return result;
  }
}
