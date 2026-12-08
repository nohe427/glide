package com.bumptech.glide.integration.cronet;

import static com.google.common.truth.Truth.assertThat;

import androidx.annotation.Nullable;
import java.nio.ByteBuffer;
import java.util.AbstractMap.SimpleImmutableEntry;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.chromium.net.UrlResponseInfo;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/** Unit tests for {@link BufferQueue} buffer sizing heuristics and allocation safety. */
@RunWith(JUnit4.class)
public final class BufferQueueTest {

  private static final int DEFAULT_BUFFER_SIZE = 16384;
  private static final int MAX_BUFFER_SIZE = 524288;

  @Test
  public void firstBufferSize_withoutContentLength_returnsDefault() {
    UrlResponseInfo info = responseWithHeaders(Collections.emptyMap());
    assertThat(BufferQueue.Builder.firstBufferSize(info)).isEqualTo(DEFAULT_BUFFER_SIZE);
  }

  @Test
  public void firstBufferSize_withNullHeaders_returnsDefault() {
    UrlResponseInfo info = responseWithHeaders(/* headers= */ null);
    assertThat(BufferQueue.Builder.firstBufferSize(info)).isEqualTo(DEFAULT_BUFFER_SIZE);
  }

  @Test
  public void firstBufferSize_uncompressedResponse_returnsContentLengthPlusOne() {
    UrlResponseInfo noEncoding =
        responseWithHeaders(caseInsensitiveHeaders("content-length", "1024"));
    UrlResponseInfo identityLower =
        responseWithHeaders(
            caseInsensitiveHeaders("content-length", "1024", "content-encoding", "identity"));
    UrlResponseInfo identityUpper =
        responseWithHeaders(
            caseInsensitiveHeaders("content-length", "1024", "content-encoding", "IDENTITY"));
    UrlResponseInfo identityEmpty =
        responseWithHeaders(
            caseInsensitiveHeaders("content-length", "1024", "content-encoding", "  "));

    assertThat(BufferQueue.Builder.firstBufferSize(noEncoding)).isEqualTo(1025);
    assertThat(BufferQueue.Builder.firstBufferSize(identityLower)).isEqualTo(1025);
    assertThat(BufferQueue.Builder.firstBufferSize(identityUpper)).isEqualTo(1025);
    assertThat(BufferQueue.Builder.firstBufferSize(identityEmpty)).isEqualTo(1025);
  }

  @Test
  public void firstBufferSize_compressedResponse_returnsTwoTimesContentLength() {
    UrlResponseInfo gzip =
        responseWithHeaders(
            caseInsensitiveHeaders("content-length", "1024", "content-encoding", "gzip"));
    UrlResponseInfo br =
        responseWithHeaders(
            caseInsensitiveHeaders("content-length", "512", "content-encoding", "br"));

    Map<String, List<String>> multiEncodingMap = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    multiEncodingMap.put("content-length", Collections.singletonList("500"));
    List<String> encodings = new ArrayList<>();
    encodings.add("identity");
    encodings.add("gzip");
    multiEncodingMap.put("content-encoding", encodings);
    UrlResponseInfo multiEncoding = responseWithHeaders(multiEncodingMap);

    assertThat(BufferQueue.Builder.firstBufferSize(gzip)).isEqualTo(2048);
    assertThat(BufferQueue.Builder.firstBufferSize(br)).isEqualTo(1024);
    assertThat(BufferQueue.Builder.firstBufferSize(multiEncoding)).isEqualTo(1000);
  }

  @Test
  public void firstBufferSize_zeroContentLength_clampsToMinimumOneByte() {
    UrlResponseInfo uncompressedZero =
        responseWithHeaders(caseInsensitiveHeaders("content-length", "0"));
    UrlResponseInfo compressedZero =
        responseWithHeaders(
            caseInsensitiveHeaders("content-length", "0", "content-encoding", "gzip"));

    assertThat(BufferQueue.Builder.firstBufferSize(uncompressedZero)).isEqualTo(1);
    assertThat(BufferQueue.Builder.firstBufferSize(compressedZero)).isEqualTo(1);

    ByteBuffer first = BufferQueue.builder().getFirstBuffer(compressedZero);
    assertThat(first.capacity()).isEqualTo(1);
    assertThat(first.hasRemaining()).isTrue();

    ByteBuffer discardableFirst = BufferQueue.discardableBuilder().getFirstBuffer(compressedZero);
    assertThat(discardableFirst.capacity()).isEqualTo(1);
    assertThat(discardableFirst.hasRemaining()).isTrue();
  }

  @Test
  public void firstBufferSize_negativeOrMalformedContentLength_fallsBackToDefault() {
    String[] invalidValues = {
      "-1",
      "-1024",
      "",
      "   ",
      "abc",
      "12.34",
      "100, 100",
      "+100",
      "99999999999999999999999"
    };
    for (String value : invalidValues) {
      UrlResponseInfo info =
          responseWithHeaders(
              caseInsensitiveHeaders("content-length", value, "content-encoding", "gzip"));
      assertThat(BufferQueue.Builder.firstBufferSize(info)).isEqualTo(DEFAULT_BUFFER_SIZE);
    }
  }

  @Test
  public void firstBufferSize_emptyHeaderLists_fallsBackSafely() {
    Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    headers.put("content-length", Collections.emptyList());
    headers.put("content-encoding", Collections.emptyList());
    assertThat(BufferQueue.Builder.firstBufferSize(responseWithHeaders(headers)))
        .isEqualTo(DEFAULT_BUFFER_SIZE);

    headers.put("content-length", Collections.singletonList("64"));
    assertThat(BufferQueue.Builder.firstBufferSize(responseWithHeaders(headers))).isEqualTo(65);
  }

  @Test
  public void firstBufferSize_multipleContentLengthHeaders_validatesConsistency() {
    Map<String, List<String>> conflicting = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    List<String> diffValues = new ArrayList<>();
    diffValues.add("100");
    diffValues.add("200");
    conflicting.put("content-length", diffValues);
    assertThat(BufferQueue.Builder.firstBufferSize(responseWithHeaders(conflicting)))
        .isEqualTo(DEFAULT_BUFFER_SIZE);

    Map<String, List<String>> matching = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    List<String> sameValues = new ArrayList<>();
    sameValues.add("100");
    sameValues.add("100");
    matching.put("content-length", sameValues);
    assertThat(BufferQueue.Builder.firstBufferSize(responseWithHeaders(matching))).isEqualTo(101);
  }

  @Test
  public void firstBufferSize_largeOrOverflowingContentLength_clampsToMaxWithoutOverflow() {
    String[] largeValues = {
      Long.toString(MAX_BUFFER_SIZE),
      Long.toString(Long.MAX_VALUE / 2L + 1L),
      Long.toString(Long.MAX_VALUE),
      " 600000 "
    };
    for (String value : largeValues) {
      UrlResponseInfo uncompressed =
          responseWithHeaders(caseInsensitiveHeaders("content-length", value));
      UrlResponseInfo compressed =
          responseWithHeaders(
              caseInsensitiveHeaders("content-length", value, "content-encoding", "gzip"));
      assertThat(BufferQueue.Builder.firstBufferSize(uncompressed)).isEqualTo(MAX_BUFFER_SIZE);
      assertThat(BufferQueue.Builder.firstBufferSize(compressed)).isEqualTo(MAX_BUFFER_SIZE);
    }

    UrlResponseInfo compressedMid =
        responseWithHeaders(
            caseInsensitiveHeaders("content-length", "300000", "content-encoding", "gzip"));
    assertThat(BufferQueue.Builder.firstBufferSize(compressedMid)).isEqualTo(MAX_BUFFER_SIZE);
  }

  @Test
  public void firstBufferSize_titleCaseHeadersInCaseSensitiveMap_handledCorrectly() {
    Map<String, List<String>> headers = new LinkedHashMap<>();
    headers.put("Content-Length", Collections.singletonList("100"));
    headers.put("Content-Encoding", Collections.singletonList("gzip"));

    assertThat(BufferQueue.Builder.firstBufferSize(responseWithHeaders(headers))).isEqualTo(200);
  }

  private static Map<String, List<String>> caseInsensitiveHeaders(String k1, String v1) {
    Map<String, List<String>> map = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    map.put(k1, Collections.singletonList(v1));
    return map;
  }

  private static Map<String, List<String>> caseInsensitiveHeaders(
      String k1, String v1, String k2, String v2) {
    Map<String, List<String>> map = caseInsensitiveHeaders(k1, v1);
    map.put(k2, Collections.singletonList(v2));
    return map;
  }

  private static UrlResponseInfo responseWithHeaders(
      @Nullable final Map<String, List<String>> headers) {
    return new UrlResponseInfo() {
      @Override
      public String getUrl() {
        return "https://example.com/resource";
      }

      @Override
      public List<String> getUrlChain() {
        return Collections.singletonList(getUrl());
      }

      @Override
      public int getHttpStatusCode() {
        return 200;
      }

      @Override
      public String getHttpStatusText() {
        return "OK";
      }

      @Override
      public List<Map.Entry<String, String>> getAllHeadersAsList() {
        if (headers == null) {
          return Collections.emptyList();
        }
        List<Map.Entry<String, String>> entries = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
          for (String value : entry.getValue()) {
            entries.add(new SimpleImmutableEntry<>(entry.getKey(), value));
          }
        }
        return entries;
      }

      @Override
      public Map<String, List<String>> getAllHeaders() {
        return headers;
      }

      @Override
      public boolean wasCached() {
        return false;
      }

      @Override
      public String getNegotiatedProtocol() {
        return "";
      }

      @Override
      public String getProxyServer() {
        return "";
      }

      @Override
      public long getReceivedByteCount() {
        return 0;
      }
    };
  }
}
