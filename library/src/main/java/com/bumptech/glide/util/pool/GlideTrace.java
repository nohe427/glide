package com.bumptech.glide.util.pool;

import java.util.concurrent.atomic.AtomicInteger;

/** Systracing utilities for Glide. */
public final class GlideTrace {
  // Enable this locally to see tracing statements.
  private static final boolean TRACING_ENABLED = false;

  private static final AtomicInteger COOKIE_CREATOR = new AtomicInteger();

  /** Maximum length of a systrace tag. */
  private static final int MAX_LENGTH = 127;

  private GlideTrace() {
    // Utility class.
  }

  private static boolean isTracingEnabled() {
    return TRACING_ENABLED || GlideTracer.hasCustomBackend();
  }

  private static String truncateTag(String tag) {
    if (tag.length() > MAX_LENGTH) {
      return tag.substring(0, MAX_LENGTH - 1);
    }
    return tag;
  }

  public static void beginSection(String tag) {
    if (isTracingEnabled()) {
      GlideTracer.beginSection(truncateTag(tag));
    }
  }

  public static void beginSectionFormat(String format, Object arg1) {
    if (isTracingEnabled()) {
      GlideTracer.beginSection(truncateTag(String.format(format, arg1)));
    }
  }

  public static void beginSectionFormat(String format, Object arg1, Object arg2) {
    if (isTracingEnabled()) {
      GlideTracer.beginSection(truncateTag(String.format(format, arg1, arg2)));
    }
  }

  public static void beginSectionFormat(String format, Object arg1, Object arg2, Object arg3) {
    if (isTracingEnabled()) {
      GlideTracer.beginSection(truncateTag(String.format(format, arg1, arg2, arg3)));
    }
  }

  public static int beginSectionAsync(String tag) {
    if (isTracingEnabled()) {
      int cookie = COOKIE_CREATOR.incrementAndGet();
      GlideTracer.beginAsyncSection(truncateTag(tag), cookie);
      return cookie;
    }
    return -1;
  }

  public static void endSectionAsync(String tag, int cookie) {
    if (isTracingEnabled()) {
      GlideTracer.endAsyncSection(tag, cookie);
    }
  }

  public static void endSection() {
    if (isTracingEnabled()) {
      GlideTracer.endSection();
    }
  }
}
