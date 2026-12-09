package com.bumptech.glide.gifencoder;


import android.graphics.Bitmap;
import android.graphics.Color;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;

/**
 * Class AnimatedGifEncoder - Encodes a GIF file consisting of one or more
 * frames.
 *
 * <pre>
 *  Example:
 *     AnimatedGifEncoder e = new AnimatedGifEncoder();
 *     e.start(outputFileName);
 *     e.setDelay(1000);   // 1 frame per sec
 *     e.addFrame(image1);
 *     e.addFrame(image2);
 *     e.addFrame(image3, 100, 100);    // set position of the frame
 *     e.finish();
 * </pre>
 *
 * No copyright asserted on the source code of this class. May be used for any
 * purpose, however, refer to the Unisys LZW patent for restrictions on use of
 * the associated LZWEncoder class. Please forward any corrections to
 * kweiner@fmsware.com.
 *
 * @author Kevin Weiner, FM Software
 * @version 1.03 November 2003
 *
 */

public class AnimatedGifEncoder {
    private static final String TAG = "AnimatedGifEncoder";

    // The minimum % of an images pixels that must be transparent for us to set a transparent index
    // automatically.
    private static final double MIN_TRANSPARENT_PERCENTAGE = 4d;

    private static final int MAP_CACHE_SIZE = 1024;
    private static final int MAP_CACHE_MIN_PIXELS = 512;
    private static final int MAP_CACHE_PROBE_PIXELS = 1024;
    private static final int MAP_CACHE_MIN_PROBE_HITS = 32;
    private static final int MAP_CACHE_HASH_MIX = 0x9E3779B1;
    private static final int MAP_CACHE_SHIFT = 22; // 32 - log2(MAP_CACHE_SIZE)
    private static final long MAP_CACHE_KEY_MASK = 0xFFFFFFFF00FFFFFFL;

    private static final byte[] GIF89A_HEADER = {'G', 'I', 'F', '8', '9', 'a'};

    private static final byte[] NETSCAPE_APP_ID = {
            'N', 'E', 'T', 'S', 'C', 'A', 'P', 'E', '2', '.', '0'
    };

    private int width; // image size

    private int height;

    private int fixedWidth; // set by setSize()

    private int fixedHeight;

    private Integer transparent = null; // transparent color if given

    private int transIndex; // transparent index in color table

    private int repeat = -1; // no repeat

    private int delay = 0; // frame delay (hundredths)

    private boolean started = false; // ready to output frames

    private OutputStream out;

    private FileOutputStream fileOut;

    private Bitmap image; // current frame

    private int[] pixelsInt; // ARGB pixels from frame

    private byte[] indexedPixels; // converted frame indexed to palette

    private int colorDepth; // number of bit planes

    private byte[] colorTab; // RGB palette

    private final boolean[] usedEntry = new boolean[256]; // active palette entries

    private int palSize = 7; // color table size (bits-1)

    private int dispose = -1; // disposal code (-1 = use default)

    private boolean closeStream = false; // close stream when finished

    private boolean firstFrame = true;

    private boolean sizeSet = false; // if false, get size from first frame

    private int sample = 10; // default sample interval for quantizer

    private boolean hasTransparentPixels;

    private int transparentSlot = -1;

    private int totalTransparentPixels;

    private boolean hasPendingFrame = false;

    private int pendingX;

    private int pendingY;

    private NeuQuant neuQuant;

    private LZWEncoder lzwEncoder;

    private long[] mapCache;

    private int mapCacheGen;

    private final byte[] scratch = new byte[19];

    /**
     * Sets the delay time between each frame, or changes it for subsequent frames
     * (applies to last frame added).
     *
     * @param ms
     *          int delay time in milliseconds
     */
    public void setDelay(int ms) {
        delay = Math.round(ms / 10.0f);
    }

    /**
     * Sets the GIF frame disposal code for the last added frame and any
     * subsequent frames. Default is 0 if no transparent color has been set,
     * otherwise 2.
     *
     * @param code
     *          int disposal code.
     */
    public void setDispose(int code) {
        if (code >= 0) {
            dispose = code;
        }
    }

    /**
     * Sets the number of times the set of GIF frames should be played. Default is
     * 1; 0 means play indefinitely. Must be invoked before the first image is
     * added.
     *
     * @param iter
     *          int number of iterations.
     */
    public void setRepeat(int iter) {
        if (iter >= 0) {
            repeat = iter;
        }
    }

    /**
     * Sets the transparent color for the last added frame and any subsequent
     * frames. Since all colors are subject to modification in the quantization
     * process, the color in the final palette for each frame closest to the given
     * color becomes the transparent color for that frame. May be set to null to
     * indicate no transparent color.
     *
     * @param color
     *          Color to be treated as transparent on display.
     */
    public void setTransparent(int color) {
        transparent = color;
    }

    /**
     * Adds next GIF frame. The frame is not written immediately, but is actually
     * deferred until the next frame is received so that timing data can be
     * inserted. Invoking <code>finish()</code> flushes all frames. If
     * <code>setSize</code> was invoked, the size is used for all subsequent frames.
     * Otherwise, the actual size of the image is used for each frames.
     *
     * @param im
     *          BufferedImage containing frame to write.
     * @return true if successful.
     */
    public boolean addFrame(@Nullable Bitmap im) {
        return addFrame(im, 0, 0);
    }

    /**
     * Adds next GIF frame to the specified position. The frame is not written immediately, but is
     * actually deferred until the next frame is received so that timing data can be inserted.
     * Invoking <code>finish()</code> flushes all frames. If <code>setSize</code> was invoked, the
     * size is used for all subsequent frames. Otherwise, the actual size of the image is used for
     * each frame.
     *
     * See page 11 of http://giflib.sourceforge.net/gif89.txt for the position of the frame
     *
     * @param im
     *          BufferedImage containing frame to write.
     * @param x
     *          Column number, in pixels, of the left edge of the image, with respect to the left
     *          edge of the Logical Screen.
     * @param y
     *          Row number, in pixels, of the top edge of the image with respect to the top edge of
     *          the Logical Screen.
     * @return true if successful.
     */
    public boolean addFrame(@Nullable Bitmap im, int x, int y) {
        if ((im == null) || !started) {
            return false;
        }
        boolean ok = true;
        try {
            if (hasPendingFrame) {
                flushPendingFrame();
            }
            if (sizeSet) {
                setFrameSize(fixedWidth, fixedHeight);
            } else {
                setFrameSize(im.getWidth(), im.getHeight());
            }
            pendingX = x;
            pendingY = y;
            image = im;
            getImagePixels(); // extract pixels directly into reusable buffer
            image = null;
            analyzePixels(); // build color table & map pixels
            hasPendingFrame = true;
        } catch (IOException e) {
            ok = false;
        }

        return ok;
    }

    /**
     * Flushes any pending data and closes output file. If writing to an
     * OutputStream, the stream is not closed.
     */
    public boolean finish() {
        if (!started) {
            return false;
        }
        boolean ok = true;
        started = false;
        try {
            if (hasPendingFrame) {
                flushPendingFrame();
            }
            out.write(0x3b); // GIF trailer
            out.flush();
        } catch (IOException e) {
            ok = false;
        } finally {
            if (closeStream && out != null) {
                try {
                    out.close();
                } catch (IOException e) {
                    ok = false;
                }
            }
            if (fileOut != null) {
                closeQuietly(fileOut);
            }
            resetState();
        }

        return ok;
    }

    /**
     * Sets frame rate in frames per second. Equivalent to
     * <code>setDelay(1000/fps)</code>.
     *
     * @param fps
     *          float frame rate (frames per second)
     */
    public void setFrameRate(float fps) {
        if (fps != 0f) {
            delay = Math.round(100f / fps);
        }
    }

    /**
     * Sets quality of color quantization (conversion of images to the maximum 256
     * colors allowed by the GIF specification). Lower values (minimum = 1)
     * produce better colors, but slow processing significantly. 10 is the
     * default, and produces good color mapping at reasonable speeds. Values
     * greater than 20 do not yield significant improvements in speed.
     *
     * @param quality int greater than 0.
     */
    public void setQuality(int quality) {
        if (quality < 1) {
            quality = 1;
        }
        sample = quality;
    }

    /**
     * Sets the fixed GIF frame size for all the frames.
     * This should be called before start.
     *
     * @param w
     *          int frame width.
     * @param h
     *          int frame width.
     */
    public void setSize(int w, int h) {
        if (started) {
            return;
        }

        fixedWidth = w;
        fixedHeight = h;
        if (fixedWidth < 1) {
            fixedWidth = 320;
        }
        if (fixedHeight < 1) {
            fixedHeight = 240;
        }

        sizeSet = true;
    }

    /**
     * Sets current GIF frame size.
     *
     * @param w
     *          int frame width.
     * @param h
     *          int frame width.
     */
    private void setFrameSize(int w, int h) {
        width = w;
        height = h;
    }

    /**
     * Initiates GIF file creation on the given stream. The stream is not closed
     * automatically.
     *
     * @param os
     *          OutputStream on which GIF images are written.
     * @return false if initial write failed.
     */
    public boolean start(@Nullable OutputStream os) {
        if (os == null) {
            return false;
        }
        if (started && closeStream) {
            closeQuietly(out);
            closeQuietly(fileOut);
        }
        boolean ok = true;
        closeStream = false;
        fileOut = null;
        hasPendingFrame = false;
        firstFrame = true;
        transIndex = 0;
        hasTransparentPixels = false;
        transparentSlot = -1;
        totalTransparentPixels = 0;
        image = null;
        pendingX = 0;
        pendingY = 0;
        out = os;
        try {
            out.write(GIF89A_HEADER); // header
        } catch (IOException e) {
            ok = false;
            out = null;
        }
        return started = ok;
    }

    /**
     * Initiates writing of a GIF file with the specified name.
     *
     * @param file
     *          String containing output file name.
     * @return false if open or initial write failed.
     */
    public boolean start(@NonNull String file) {
        if (started && closeStream) {
            closeQuietly(out);
            closeQuietly(fileOut);
        }
        boolean ok;
        FileOutputStream fos = null;
        BufferedOutputStream bos = null;
        try {
            fos = new FileOutputStream(file);
            bos = new BufferedOutputStream(fos);
            ok = start(bos);
            if (ok) {
                closeStream = true;
                fileOut = fos;
            } else {
                closeQuietly(bos);
                closeQuietly(fos);
            }
        } catch (IOException e) {
            ok = false;
            out = null;
            closeStream = false;
            fileOut = null;
            closeQuietly(bos);
            closeQuietly(fos);
        }
        return started = ok;
    }

    /**
     * Flushes the pending deferred frame using the latest GCE settings (delay, dispose,
     * transparent).
     */
    private void flushPendingFrame() throws IOException {
        hasPendingFrame = false;
        if (transparent != null) {
            if (transparent.intValue() == Color.TRANSPARENT && totalTransparentPixels > 0) {
                if (transparentSlot < 0) {
                    mergeClosestOpaqueEntriesAndAssignTransparent(width * height);
                }
                transIndex = transparentSlot;
            } else {
                transIndex = findClosest(transparent);
            }
        } else if (hasTransparentPixels) {
            transIndex = transparentSlot;
        } else {
            transIndex = 0;
        }
        if (firstFrame) {
            writeLSD(); // logical screen descriptor
            writePalette(); // global color table
            if (repeat >= 0) {
                // use NS app extension to indicate reps
                writeNetscapeExt();
            }
        }
        writeGraphicCtrlExt(); // write graphic control extension
        writeImageDesc(pendingX, pendingY); // image descriptor
        if (!firstFrame) {
            writePalette(); // local color table
        }
        writePixels(); // encode and write pixel data
        firstFrame = false;
    }

    private void resetState() {
        width = 0;
        height = 0;
        fixedWidth = 0;
        fixedHeight = 0;
        sizeSet = false;
        transparent = null;
        transIndex = 0;
        repeat = -1;
        delay = 0;
        dispose = -1;
        sample = 10;
        out = null;
        fileOut = null;
        image = null;
        pixelsInt = null;
        indexedPixels = null;
        colorDepth = 0;
        colorTab = null;
        Arrays.fill(usedEntry, false);
        palSize = 7;
        closeStream = false;
        firstFrame = true;
        hasTransparentPixels = false;
        transparentSlot = -1;
        totalTransparentPixels = 0;
        hasPendingFrame = false;
        pendingX = 0;
        pendingY = 0;
        neuQuant = null;
        lzwEncoder = null;
        mapCache = null;
        mapCacheGen = 0;
    }

    private static void closeQuietly(@Nullable Closeable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (IOException e) {
                // Ignored.
            }
        }
    }

    /**
     * Analyzes image colors and creates color map.
     */
    private void analyzePixels() {
        int nPix = width * height;
        if (indexedPixels == null || indexedPixels.length < nPix) {
            indexedPixels = new byte[nPix];
        }
        if (colorTab == null) {
            colorTab = new byte[3 * 256];
        }
        if (neuQuant == null) {
            neuQuant = new NeuQuant();
        }
        if (nPix > 0) {
            neuQuant.processPixels(pixelsInt, nPix, sample, colorTab);
        }
        Arrays.fill(usedEntry, false);

        transparentSlot = -1;
        int transparentCount = nPix > 0 ? mapOpaquePixels(nPix) : 0;

        totalTransparentPixels = transparentCount;
        colorDepth = 8;
        palSize = 7;

        double transparentPercentage = nPix > 0
                ? 100 * transparentCount / (double) nPix
                : 0d;
        // Assume images with greater where more than n% of the pixels are transparent actually have
        // transparency. See issue #214.
        hasTransparentPixels = transparentPercentage > MIN_TRANSPARENT_PERCENTAGE;

        if (transparentCount > 0) {
            assignTransparentPixels(nPix, transparentCount);
        }

        if (Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, "got pixels for frame with " + transparentPercentage
                + "% transparent pixels");
        }
    }

    /**
     * Maps opaque pixels to palette indices while counting alpha == 0 pixels. For images larger
     * than {@link #MAP_CACHE_MIN_PIXELS}, probes the opening window with a direct-mapped RGB cache
     * and keeps caching for the remainder only when repeated non-consecutive colors justify it.
     */
    private int mapOpaquePixels(int nPix) {
        final int[] pix = pixelsInt;
        final byte[] indexed = indexedPixels;
        final boolean[] used = usedEntry;
        final NeuQuant nq = neuQuant;

        if (nPix <= MAP_CACHE_MIN_PIXELS) {
            return mapOpaqueDirect(pix, indexed, used, nq, 0, nPix);
        }

        final long[] cache = obtainMapCache();
        int gen = ++mapCacheGen;
        if (gen == 0) {
            Arrays.fill(cache, 0L);
            gen = mapCacheGen = 1;
        }
        final long genBits = ((long) gen) << 32;

        int probeEnd = Math.min(nPix, MAP_CACHE_PROBE_PIXELS);
        int transparentCount = 0;
        int cacheHits = 0;
        // Sentinel -1 is outside 24-bit RGB range so transparent pixels never alias opaque black.
        int prevRgb = -1;
        int prevIndex = 0;

        for (int i = 0; i < probeEnd; i++) {
            int pixel = pix[i];
            if ((pixel & 0xff000000) == 0) {
                transparentCount++;
                continue;
            }
            int rgb = pixel & 0x00ffffff;
            int index;
            if (rgb == prevRgb) {
                index = prevIndex;
            } else {
                prevRgb = rgb;
                long expectedKey = genBits | rgb;
                int slot = (rgb * MAP_CACHE_HASH_MIX) >>> MAP_CACHE_SHIFT;
                long entry = cache[slot];
                if ((entry & MAP_CACHE_KEY_MASK) == expectedKey) {
                    index = (int) (entry >>> 24) & 0xff;
                    cacheHits++;
                } else {
                    index = nq.map(pixel & 0xff, (pixel >> 8) & 0xff, (pixel >> 16) & 0xff);
                    used[index] = true;
                    cache[slot] = expectedKey | (((long) index) << 24);
                }
                prevIndex = index;
            }
            indexed[i] = (byte) index;
        }

        if (probeEnd < nPix) {
            if (cacheHits >= MAP_CACHE_MIN_PROBE_HITS) {
                transparentCount += mapOpaqueCached(
                        pix, indexed, used, nq, cache, genBits, probeEnd, nPix);
            } else {
                transparentCount += mapOpaqueDirect(pix, indexed, used, nq, probeEnd, nPix);
            }
        }
        return transparentCount;
    }

    private static int mapOpaqueDirect(
            int[] pix, byte[] indexed, boolean[] used, NeuQuant nq, int start, int end) {
        int transparentCount = 0;
        int prevRgb = -1;
        int prevIndex = 0;
        for (int i = start; i < end; i++) {
            int pixel = pix[i];
            if ((pixel & 0xff000000) == 0) {
                transparentCount++;
                continue;
            }
            int rgb = pixel & 0x00ffffff;
            int index;
            if (rgb == prevRgb) {
                index = prevIndex;
            } else {
                prevRgb = rgb;
                index = nq.map(pixel & 0xff, (pixel >> 8) & 0xff, (pixel >> 16) & 0xff);
                used[index] = true;
                prevIndex = index;
            }
            indexed[i] = (byte) index;
        }
        return transparentCount;
    }

    private static int mapOpaqueCached(
            int[] pix,
            byte[] indexed,
            boolean[] used,
            NeuQuant nq,
            long[] cache,
            long genBits,
            int start,
            int end) {
        int transparentCount = 0;
        int prevRgb = -1;
        int prevIndex = 0;
        for (int i = start; i < end; i++) {
            int pixel = pix[i];
            if ((pixel & 0xff000000) == 0) {
                transparentCount++;
                continue;
            }
            int rgb = pixel & 0x00ffffff;
            int index;
            if (rgb == prevRgb) {
                index = prevIndex;
            } else {
                prevRgb = rgb;
                long expectedKey = genBits | rgb;
                int slot = (rgb * MAP_CACHE_HASH_MIX) >>> MAP_CACHE_SHIFT;
                long entry = cache[slot];
                if ((entry & MAP_CACHE_KEY_MASK) == expectedKey) {
                    index = (int) (entry >>> 24) & 0xff;
                } else {
                    index = nq.map(pixel & 0xff, (pixel >> 8) & 0xff, (pixel >> 16) & 0xff);
                    used[index] = true;
                    cache[slot] = expectedKey | (((long) index) << 24);
                }
                prevIndex = index;
            }
            indexed[i] = (byte) index;
        }
        return transparentCount;
    }

    private long[] obtainMapCache() {
        if (mapCache == null) {
            mapCache = new long[MAP_CACHE_SIZE];
        }
        return mapCache;
    }

    /**
     * Maps all alpha == 0 pixels to a dedicated palette slot isolated from opaque colors (including
     * Color.BLACK), merging the two closest opaque entries when all 256 palette slots are in use.
     */
    private void assignTransparentPixels(int nPix, int transparentCount) {
        final int[] pix = pixelsInt;
        final byte[] indexed = indexedPixels;
        final boolean[] used = usedEntry;
        final byte[] tab = colorTab;

        if (transparentCount == nPix) {
            transparentSlot = 0;
            used[0] = true;
            tab[0] = 0;
            tab[1] = 0;
            tab[2] = 0;
            Arrays.fill(indexed, 0, nPix, (byte) 0);
            return;
        }

        int unusedSlot = -1;
        for (int i = 0; i < 256; i++) {
            if (!used[i]) {
                unusedSlot = i;
                break;
            }
        }

        if (unusedSlot >= 0) {
            transparentSlot = unusedSlot;
            used[unusedSlot] = true;
            int offset = unusedSlot * 3;
            tab[offset] = 0;
            tab[offset + 1] = 0;
            tab[offset + 2] = 0;
            final byte transByte = (byte) unusedSlot;
            for (int i = 0; i < nPix; i++) {
                if ((pix[i] & 0xff000000) == 0) {
                    indexed[i] = transByte;
                }
            }
            return;
        }

        if (hasTransparentPixels
                || (transparent != null && transparent.intValue() == Color.TRANSPARENT)) {
            mergeClosestOpaqueEntriesAndAssignTransparent(nPix);
            return;
        }

        // <= 4% transparent pixels and transparency not enabled: map to nearest palette entry so
        // indexedPixels holds valid indices rather than stale data from a previous frame.
        final NeuQuant nq = neuQuant;
        for (int i = 0; i < nPix; i++) {
            int pixel = pix[i];
            if ((pixel & 0xff000000) == 0) {
                int index = nq.map(pixel & 0xff, (pixel >> 8) & 0xff, (pixel >> 16) & 0xff);
                used[index] = true;
                indexed[i] = (byte) index;
            }
        }
    }

    /**
     * Frees one slot among 256 used opaque palette entries by merging the two closest colors,
     * keeping the more frequent entry's RGB intact, and assigns the freed slot to all alpha == 0
     * pixels.
     */
    private void mergeClosestOpaqueEntriesAndAssignTransparent(int nPix) {
        final byte[] tab = colorTab;
        final int[] pix = pixelsInt;
        final byte[] indexed = indexedPixels;

        int bestA = 0;
        int bestB = 1;
        int minDist = Integer.MAX_VALUE;
        for (int a = 0; a < 255; a++) {
            int ia = a * 3;
            int rA = tab[ia] & 0xff;
            int gA = tab[ia + 1] & 0xff;
            int bA = tab[ia + 2] & 0xff;
            for (int b = a + 1; b < 256; b++) {
                int ib = b * 3;
                int dr = rA - (tab[ib] & 0xff);
                int dg = gA - (tab[ib + 1] & 0xff);
                int db = bA - (tab[ib + 2] & 0xff);
                int d = dr * dr + dg * dg + db * db;
                if (d < minDist) {
                    minDist = d;
                    bestA = a;
                    bestB = b;
                    if (d == 0) {
                        break;
                    }
                }
            }
            if (minDist == 0) {
                break;
            }
        }

        int keepIndex = bestA;
        int evictIndex = bestB;
        if (minDist > 0) {
            int countA = 0;
            int countB = 0;
            final byte byteA = (byte) bestA;
            final byte byteB = (byte) bestB;
            for (int i = 0; i < nPix; i++) {
                if ((pix[i] & 0xff000000) != 0) {
                    byte idx = indexed[i];
                    if (idx == byteA) {
                        countA++;
                    } else if (idx == byteB) {
                        countB++;
                    }
                }
            }
            if (countB > countA) {
                keepIndex = bestB;
                evictIndex = bestA;
            }
        }

        final byte keepByte = (byte) keepIndex;
        final byte evictByte = (byte) evictIndex;
        for (int i = 0; i < nPix; i++) {
            if ((pix[i] & 0xff000000) == 0) {
                indexed[i] = evictByte;
            } else if (indexed[i] == evictByte) {
                indexed[i] = keepByte;
            }
        }

        transparentSlot = evictIndex;
        usedEntry[evictIndex] = true;
        int offset = evictIndex * 3;
        tab[offset] = 0;
        tab[offset + 1] = 0;
        tab[offset + 2] = 0;
    }

    /**
     * Returns index of palette color closest to c
     *
     */
    private int findClosest(int color) {
        if (colorTab == null) {
            return -1;
        }
        int r = Color.red(color);
        int g = Color.green(color);
        int b = Color.blue(color);
        int minpos = -1;
        int dmin = 256 * 256 * 256;
        int len = colorTab.length;
        final byte[] tab = colorTab;
        final boolean[] used = usedEntry;
        final int skipSlot = transparentSlot;
        for (int index = 0, i = 0; i < len; index++, i += 3) {
            if (!used[index] || index == skipSlot) {
                continue;
            }
            int dr = r - (tab[i] & 0xff);
            int dg = g - (tab[i + 1] & 0xff);
            int db = b - (tab[i + 2] & 0xff);
            int d = dr * dr + dg * dg + db * db;
            if (d < dmin) {
                dmin = d;
                minpos = index;
            }
        }
        if (minpos == -1) {
            return skipSlot >= 0 ? skipSlot : 0;
        }
        return minpos;
    }

    /**
     * Extracts image pixels directly into reusable int array "pixelsInt" without extra Bitmap
     * copies.
     */
    private void getImagePixels() {
        int w = image.getWidth();
        int h = image.getHeight();
        int nPix = width * height;
        boolean needZeroFill = (w < width) || (h < height);
        if (pixelsInt == null || pixelsInt.length < nPix) {
            pixelsInt = new int[nPix];
        } else if (needZeroFill) {
            Arrays.fill(pixelsInt, 0, nPix, 0);
        }

        if (nPix == 0) {
            return;
        }

        int copyW = Math.min(w, width);
        int copyH = Math.min(h, height);
        if (copyW > 0 && copyH > 0) {
            image.getPixels(pixelsInt, 0, width, 0, 0, copyW, copyH);
        }
    }

    /**
     * Writes Graphic Control Extension
     */
    private void writeGraphicCtrlExt() throws IOException {
        int transp;
        int disp;
        if (transparent == null && !hasTransparentPixels) {
            transp = 0;
            disp = 0; // dispose = no action
        } else {
            transp = 1;
            disp = 2; // force clear if using transparent color
        }
        if (dispose >= 0) {
            disp = dispose & 7; // user override
        }
        disp <<= 2;

        byte[] buf = scratch;
        buf[0] = 0x21; // extension introducer
        buf[1] = (byte) 0xf9; // GCE label
        buf[2] = 4; // data block size
        buf[3] = (byte) (disp | transp); // packed fields
        buf[4] = (byte) (delay & 0xff); // delay x 1/100 sec
        buf[5] = (byte) ((delay >> 8) & 0xff);
        buf[6] = (byte) transIndex; // transparent color index
        buf[7] = 0; // block terminator
        out.write(buf, 0, 8);
    }

    /**
     * Writes Image Descriptor
     */
    private void writeImageDesc(int x, int y) throws IOException {
        byte[] buf = scratch;
        buf[0] = 0x2c; // image separator
        buf[1] = (byte) (x & 0xff); // image position
        buf[2] = (byte) ((x >> 8) & 0xff);
        buf[3] = (byte) (y & 0xff);
        buf[4] = (byte) ((y >> 8) & 0xff);
        buf[5] = (byte) (width & 0xff); // image size
        buf[6] = (byte) ((width >> 8) & 0xff);
        buf[7] = (byte) (height & 0xff);
        buf[8] = (byte) ((height >> 8) & 0xff);
        // packed fields
        if (firstFrame) {
            // no LCT - GCT is used for first (or only) frame
            buf[9] = 0;
        } else {
            // specify normal LCT
            buf[9] = (byte) (0x80 | palSize);
        }
        out.write(buf, 0, 10);
    }

    /**
     * Writes Logical Screen Descriptor
     */
    private void writeLSD() throws IOException {
        byte[] buf = scratch;
        // logical screen size
        buf[0] = (byte) (width & 0xff);
        buf[1] = (byte) ((width >> 8) & 0xff);
        buf[2] = (byte) (height & 0xff);
        buf[3] = (byte) ((height >> 8) & 0xff);
        // packed fields: GCT flag=1, color resolution=7, sort=0, gct size
        buf[4] = (byte) (0x80 | 0x70 | palSize);
        buf[5] = 0; // background color index
        buf[6] = 0; // pixel aspect ratio - assume 1:1
        out.write(buf, 0, 7);
    }

    /**
     * Writes Netscape application extension to define repeat count.
     */
    private void writeNetscapeExt() throws IOException {
        byte[] buf = scratch;
        buf[0] = 0x21; // extension introducer
        buf[1] = (byte) 0xff; // app extension label
        buf[2] = 11; // block size
        System.arraycopy(NETSCAPE_APP_ID, 0, buf, 3, NETSCAPE_APP_ID.length);
        buf[14] = 3; // sub-block size
        buf[15] = 1; // loop sub-block id
        buf[16] = (byte) (repeat & 0xff); // loop count (extra iterations, 0=repeat forever)
        buf[17] = (byte) ((repeat >> 8) & 0xff);
        buf[18] = 0; // block terminator
        out.write(buf, 0, 19);
    }

    /**
     * Writes color table
     */
    private void writePalette() throws IOException {
        out.write(colorTab, 0, colorTab.length);
        int n = (3 * 256) - colorTab.length;
        for (int i = 0; i < n; i++) {
            out.write(0);
        }
    }

    /**
     * Encodes and writes pixel data
     */
    private void writePixels() throws IOException {
        if (lzwEncoder == null) {
            lzwEncoder = new LZWEncoder();
        }
        lzwEncoder.encode(width, height, indexedPixels, colorDepth, out);
    }
}
