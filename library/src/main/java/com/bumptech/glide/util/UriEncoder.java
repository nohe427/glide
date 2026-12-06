package com.bumptech.glide.util;

import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;

/**
 * Pure-Java UTF-8 RFC-3986 percent-encoder matching Android's {@code android.net.Uri.encode(String,
 * String)} byte-for-byte.
 *
 * <p>Characters in {@code A-Z}, {@code a-z}, {@code 0-9}, {@code "_-!.~'()*"}, and any character
 * present in {@code allow} are emitted unencoded. All other characters are encoded as UTF-8 bytes
 * using uppercase hexadecimal escapes ({@code %XX}), with unpaired UTF-16 surrogates replaced by
 * {@code U+FFFD} ({@code %EF%BF%BD}).
 *
 * <p>When every character in the input string is already allowed, the original {@link String}
 * reference is returned directly with zero allocations.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class UriEncoder {
  private static final String DEFAULT_ALLOWED_CHARS = "_-!.~'()*";
  private static final char[] HEX_DIGITS = "0123456789ABCDEF".toCharArray();
  private static final int NOT_FOUND = -1;

  private UriEncoder() {
    // Utility class.
  }

  /**
   * Percent-encodes characters in {@code s} other than unreserved characters and those listed in
   * {@code allow}.
   *
   * @param s String to encode, or {@code null}.
   * @param allow Additional characters to leave unencoded, or {@code null}.
   * @return The encoded string, {@code s} itself if no encoding is needed, or {@code null} if
   *     {@code s} is {@code null}.
   */
  @Nullable
  public static String encode(@Nullable String s, @Nullable String allow) {
    if (s == null) {
      return null;
    }

    int length = s.length();
    int firstDisallowed = findFirstDisallowed(s, length, allow);
    if (firstDisallowed == length) {
      return s;
    }

    StringBuilder encoded = new StringBuilder(length + 16);
    if (firstDisallowed > 0) {
      encoded.append(s, 0, firstDisallowed);
    }

    int current = firstDisallowed;
    while (current < length) {
      int nextAllowed = current + 1;
      while (nextAllowed < length && !isAllowed(s.charAt(nextAllowed), allow)) {
        nextAllowed++;
      }

      appendUtf8PercentEncoded(encoded, s, current, nextAllowed);
      current = nextAllowed;
      if (current >= length) {
        break;
      }

      int nextDisallowed = current;
      while (nextDisallowed < length && isAllowed(s.charAt(nextDisallowed), allow)) {
        nextDisallowed++;
      }
      encoded.append(s, current, nextDisallowed);
      current = nextDisallowed;
    }

    return encoded.toString();
  }

  private static int findFirstDisallowed(String s, int length, @Nullable String allow) {
    for (int i = 0; i < length; i++) {
      if (!isAllowed(s.charAt(i), allow)) {
        return i;
      }
    }
    return length;
  }

  private static boolean isAllowed(char c, @Nullable String allow) {
    if (c >= 'A' && c <= 'Z') {
      return true;
    }
    if (c >= 'a' && c <= 'z') {
      return true;
    }
    if (c >= '0' && c <= '9') {
      return true;
    }
    if (DEFAULT_ALLOWED_CHARS.indexOf(c) != NOT_FOUND) {
      return true;
    }
    return allow != null && allow.indexOf(c) != NOT_FOUND;
  }

  private static void appendUtf8PercentEncoded(
      StringBuilder out, String s, int start, int end) {
    for (int i = start; i < end; i++) {
      char c = s.charAt(i);
      if (c < 0x80) {
        appendPercentEncodedByte(out, c);
      } else if (c < 0x800) {
        appendPercentEncodedByte(out, 0xC0 | (c >> 6));
        appendPercentEncodedByte(out, 0x80 | (c & 0x3F));
      } else if (Character.isHighSurrogate(c)) {
        if (i + 1 < end && Character.isLowSurrogate(s.charAt(i + 1))) {
          int codePoint = Character.toCodePoint(c, s.charAt(i + 1));
          i++;
          appendPercentEncodedByte(out, 0xF0 | (codePoint >> 18));
          appendPercentEncodedByte(out, 0x80 | ((codePoint >> 12) & 0x3F));
          appendPercentEncodedByte(out, 0x80 | ((codePoint >> 6) & 0x3F));
          appendPercentEncodedByte(out, 0x80 | (codePoint & 0x3F));
        } else {
          appendReplacementChar(out);
        }
      } else if (Character.isLowSurrogate(c)) {
        appendReplacementChar(out);
      } else {
        appendPercentEncodedByte(out, 0xE0 | (c >> 12));
        appendPercentEncodedByte(out, 0x80 | ((c >> 6) & 0x3F));
        appendPercentEncodedByte(out, 0x80 | (c & 0x3F));
      }
    }
  }

  private static void appendReplacementChar(StringBuilder out) {
    // U+FFFD encoded in UTF-8: 0xEF, 0xBF, 0xBD.
    appendPercentEncodedByte(out, 0xEF);
    appendPercentEncodedByte(out, 0xBF);
    appendPercentEncodedByte(out, 0xBD);
  }

  private static void appendPercentEncodedByte(StringBuilder out, int value) {
    out.append('%');
    out.append(HEX_DIGITS[(value >>> 4) & 0x0F]);
    out.append(HEX_DIGITS[value & 0x0F]);
  }
}
