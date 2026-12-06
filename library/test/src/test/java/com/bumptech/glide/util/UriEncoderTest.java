package com.bumptech.glide.util;

import static com.google.common.truth.Truth.assertThat;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/** Pure-JVM parity tests for {@link UriEncoder} against Android {@code android.net.Uri.encode}. */
@RunWith(JUnit4.class)
public final class UriEncoderTest {
  private static final String GLIDE_ALLOWED_URI_CHARS = "@#&=*+-_.,:!?()/~'%;$[]";

  @Test
  public void encode_nullInput_returnsNull() {
    assertThat(UriEncoder.encode(null, null)).isNull();
    assertThat(UriEncoder.encode(null, GLIDE_ALLOWED_URI_CHARS)).isNull();
  }

  @Test
  public void encode_emptyInput_returnsSameReference() {
    String empty = "";
    assertThat(UriEncoder.encode(empty, null)).isSameInstanceAs(empty);
    assertThat(UriEncoder.encode(empty, GLIDE_ALLOWED_URI_CHARS)).isSameInstanceAs(empty);
  }

  @Test
  public void encode_alreadySafeAscii_returnsSameReferenceWithZeroAllocation() {
    String defaultSafe = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-!.~'()*";
    assertThat(UriEncoder.encode(defaultSafe, null)).isSameInstanceAs(defaultSafe);

    String url =
        "https://user@example.com:8080/path/to/img-1_2.jpg?a=1&b=2;c=[3]#frag%20$!~'()*+,";
    assertThat(UriEncoder.encode(url, GLIDE_ALLOWED_URI_CHARS)).isSameInstanceAs(url);
  }

  @Test
  public void encode_alreadyEncodedPercentSequences_areNotDoubleEncodedWhenPercentAllowed() {
    String alreadyEncoded = "https://example.com/hello%20world/%C3%A0/file%5B1%5D.png";
    String result = UriEncoder.encode(alreadyEncoded, GLIDE_ALLOWED_URI_CHARS);
    assertThat(result).isSameInstanceAs(alreadyEncoded);
  }

  @Test
  public void encode_percentWithoutAllowList_isEncoded() {
    assertThat(UriEncoder.encode("100% safe", null)).isEqualTo("100%25%20safe");
    assertThat(UriEncoder.encode("a/b?c=d#e", null)).isEqualTo("a%2Fb%3Fc%3Dd%23e");
  }

  @Test
  public void encode_spacesAndDelimiters_useUppercaseHex() {
    assertThat(UriEncoder.encode("https://example.com/a b/c<d>{e}|^`\\", GLIDE_ALLOWED_URI_CHARS))
        .isEqualTo("https://example.com/a%20b/c%3Cd%3E%7Be%7D%7C%5E%60%5C");
  }

  @Test
  public void encode_queryParamsAndIpv6Brackets_preservedWithGlideAllowList() {
    String ipv6 = "http://[2600:1f13:37c:1400:ba21:7165:5fc7:736e]/img?foo=bar&x=[1,2];y=3";
    assertThat(UriEncoder.encode(ipv6, GLIDE_ALLOWED_URI_CHARS)).isSameInstanceAs(ipv6);
  }

  @Test
  public void encode_nonAsciiBmpUtf8_accentedLatinAndCjk() {
    // 2-byte UTF-8: U+00E0 ('à') -> %C3%A0, U+00E9 ('é') -> %C3%A9
    assertThat(UriEncoder.encode("https://example.com/caf\u00E9/\u00E0.jpg", GLIDE_ALLOWED_URI_CHARS))
        .isEqualTo("https://example.com/caf%C3%A9/%C3%A0.jpg");

    // 3-byte UTF-8: U+4E2D ('中') -> %E4%B8%AD, U+6587 ('文') -> %E6%96%87
    assertThat(UriEncoder.encode("https://example.com/\u4E2D\u6587.png", GLIDE_ALLOWED_URI_CHARS))
        .isEqualTo("https://example.com/%E4%B8%AD%E6%96%87.png");
  }

  @Test
  public void encode_surrogatePairEmoji_encodesAsFourUtf8BytesUppercase() {
    // U+1F600 (😀) = \uD83D\uDE00 -> F0 9F 98 80
    // U+1F680 (🚀) = \uD83D\uDE80 -> F0 9F 9A 80
    String emojiUrl = "https://example.com/\uD83D\uDE00-\uD83D\uDE80.png";
    assertThat(UriEncoder.encode(emojiUrl, GLIDE_ALLOWED_URI_CHARS))
        .isEqualTo("https://example.com/%F0%9F%98%80-%F0%9F%9A%80.png");
  }

  @Test
  public void encode_unpairedSurrogates_replacedWithUtf8ReplacementChar() {
    // Lone high surrogate at end
    assertThat(UriEncoder.encode("a\uD800", GLIDE_ALLOWED_URI_CHARS)).isEqualTo("a%EF%BF%BD");
    // Lone high surrogate followed by ASCII
    assertThat(UriEncoder.encode("\uD800b", GLIDE_ALLOWED_URI_CHARS)).isEqualTo("%EF%BF%BDb");
    // Lone high surrogate followed by another high surrogate then valid low surrogate
    assertThat(UriEncoder.encode("\uD800\uD83D\uDE00", GLIDE_ALLOWED_URI_CHARS))
        .isEqualTo("%EF%BF%BD%F0%9F%98%80");
    // Lone low surrogate
    assertThat(UriEncoder.encode("a\uDC00b", GLIDE_ALLOWED_URI_CHARS)).isEqualTo("a%EF%BF%BDb");
    // Reversed surrogate pair (low then high)
    assertThat(UriEncoder.encode("\uDE00\uD83D", GLIDE_ALLOWED_URI_CHARS))
        .isEqualTo("%EF%BF%BD%EF%BF%BD");
  }

  @Test
  public void encode_controlAndBoundaryAsciiCharacters_encodedAsUppercaseHex() {
    assertThat(UriEncoder.encode("\u0000\u0009\n\r\u001F\u007F", GLIDE_ALLOWED_URI_CHARS))
        .isEqualTo("%00%09%0A%0D%1F%7F");
  }

  @Test
  public void encode_disallowedAtStartMiddleAndEnd_handlesAllSpanPositions() {
    assertThat(UriEncoder.encode(" ", GLIDE_ALLOWED_URI_CHARS)).isEqualTo("%20");
    assertThat(UriEncoder.encode(" a", GLIDE_ALLOWED_URI_CHARS)).isEqualTo("%20a");
    assertThat(UriEncoder.encode("a ", GLIDE_ALLOWED_URI_CHARS)).isEqualTo("a%20");
    assertThat(UriEncoder.encode(" a  b ", GLIDE_ALLOWED_URI_CHARS)).isEqualTo("%20a%20%20b%20");
  }
}
