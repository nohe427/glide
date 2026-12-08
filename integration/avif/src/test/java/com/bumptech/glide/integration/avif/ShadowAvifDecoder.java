package com.bumptech.glide.integration.avif;

import android.graphics.Bitmap;
import java.nio.ByteBuffer;
import org.aomedia.avif.android.AvifDecoder;
import org.aomedia.avif.android.AvifDecoder.Info;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

/** Robolectric shadow for {@link AvifDecoder} to avoid loading native JNI libraries in JVM tests. */
@Implements(AvifDecoder.class)
public final class ShadowAvifDecoder {
  private static boolean getInfoResult = true;
  private static boolean decodeResult = true;
  private static int width = 16;
  private static int height = 16;
  private static int depth = 8;
  private static boolean alphaPresent;
  private static ByteBuffer lastInfoBuffer;
  private static int lastInfoLength;
  private static ByteBuffer lastDecodeBuffer;
  private static int lastDecodeLength;
  private static Bitmap lastDecodeBitmap;
  private static int getInfoCalls;
  private static int decodeCalls;

  private ShadowAvifDecoder() {}

  public static void reset() {
    getInfoResult = true;
    decodeResult = true;
    width = 16;
    height = 16;
    depth = 8;
    alphaPresent = false;
    lastInfoBuffer = null;
    lastInfoLength = 0;
    lastDecodeBuffer = null;
    lastDecodeLength = 0;
    lastDecodeBitmap = null;
    getInfoCalls = 0;
    decodeCalls = 0;
  }

  public static void setInfo(int width, int height, int depth, boolean alphaPresent) {
    ShadowAvifDecoder.width = width;
    ShadowAvifDecoder.height = height;
    ShadowAvifDecoder.depth = depth;
    ShadowAvifDecoder.alphaPresent = alphaPresent;
  }

  public static void setGetInfoResult(boolean result) {
    getInfoResult = result;
  }

  public static void setDecodeResult(boolean result) {
    decodeResult = result;
  }

  public static ByteBuffer getLastInfoBuffer() {
    return lastInfoBuffer;
  }

  public static int getLastInfoLength() {
    return lastInfoLength;
  }

  public static ByteBuffer getLastDecodeBuffer() {
    return lastDecodeBuffer;
  }

  public static int getLastDecodeLength() {
    return lastDecodeLength;
  }

  public static Bitmap getLastDecodeBitmap() {
    return lastDecodeBitmap;
  }

  public static int getGetInfoCalls() {
    return getInfoCalls;
  }

  public static int getDecodeCalls() {
    return decodeCalls;
  }

  @SuppressWarnings("checkstyle:MethodName")
  @Implementation
  protected static void __staticInitializer__() {
    // Skip System.loadLibrary("avif_android") on JVM tests.
  }

  @Implementation
  protected static boolean getInfo(ByteBuffer encoded, int length, Info info) {
    getInfoCalls++;
    lastInfoBuffer = encoded;
    lastInfoLength = length;
    if (!getInfoResult) {
      return false;
    }
    info.width = width;
    info.height = height;
    info.depth = depth;
    info.alphaPresent = alphaPresent;
    return true;
  }

  @Implementation
  protected static boolean decode(ByteBuffer encoded, int length, Bitmap bitmap, int threads) {
    decodeCalls++;
    lastDecodeBuffer = encoded;
    lastDecodeLength = length;
    lastDecodeBitmap = bitmap;
    return decodeResult;
  }
}
