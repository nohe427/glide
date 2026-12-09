package com.bumptech.glide.samples.giphy;

import static com.google.common.truth.Truth.assertThat;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import androidx.test.core.app.ApplicationProvider;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

/** Unit tests for {@link Api} networking resilience, JSON parsing, key handling, and URL helpers. */
@RunWith(RobolectricTestRunner.class)
public final class ApiTest {
  private static final long WAIT_TIMEOUT_MS = 5000L;
  private static final long POLL_SLEEP_MS = 10L;

  private MockWebServer server;

  @Before
  public void setUp() throws IOException {
    server = new MockWebServer();
    server.start();
  }

  @After
  public void tearDown() throws IOException {
    if (server != null) {
      server.shutdown();
    }
  }

  @Test
  @Config(sdk = {23, 34})
  public void manifest_disallowsCleartextTrafficAcrossMinAndTargetSdks() {
    assertThat(Build.VERSION.SDK_INT).isIn(Arrays.asList(23, 34));
    Context context = ApplicationProvider.getApplicationContext();
    int flags = context.getApplicationInfo().flags;
    assertThat(flags & ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC).isEqualTo(0);
    assertThat(
            context
                .getResources()
                .getIdentifier("network_security_config", "xml", context.getPackageName()))
        .isEqualTo(0);
    assertThat(Api.buildTrendingUrl("https://api.giphy.com/", "key")).startsWith("https://");
  }

  @Test
  public void buildTrendingUrl_missingOrBlankApiKey_returnsNull() {
    assertThat(Api.buildTrendingUrl("https://api.giphy.com/", null)).isNull();
    assertThat(Api.buildTrendingUrl("https://api.giphy.com/", "")).isNull();
    assertThat(Api.buildTrendingUrl("https://api.giphy.com/", "   ")).isNull();
  }

  @Test
  public void buildTrendingUrl_validApiKey_appendsUrlEncodedApiKey() {
    String url = Api.buildTrendingUrl("https://api.giphy.com/", " test&key=1 ");
    assertThat(url)
        .isEqualTo(
            "https://api.giphy.com/v1/gifs/trending?limit=100&offset=0&api_key=test%26key%3D1");
  }

  @Test
  public void getTrending_withEmptyApiKey_skipsNetworkAndNotifiesEmptyResult() {
    HandlerThread bgThread = new HandlerThread("test-empty-key-api");
    bgThread.start();
    try {
      Api api =
          new Api(
              new Handler(bgThread.getLooper()),
              new Handler(Looper.getMainLooper()),
              "");
      AtomicReference<Api.SearchResult> received = new AtomicReference<>();
      api.addMonitor(received::set);

      api.getTrending();
      api.getTrending("   ");
      Shadows.shadowOf(Looper.getMainLooper()).idle();

      assertThat(BuildConfig.GIPHY_API_KEY).isNotNull();
      assertThat(BuildConfig.GIPHY_API_KEY).isNotEqualTo("dc6zaTOxFJmzC");
      assertThat(server.getRequestCount()).isEqualTo(0);
      assertThat(received.get()).isNotNull();
      assertThat(received.get().data).isNotNull();
      assertThat(received.get().data).isEmpty();
    } finally {
      bgThread.quitSafely();
    }
  }

  @Test
  public void fetchSearchResult_setsPositiveDefaultTimeoutsAndHandlesReadTimeout() {
    assertThat(Api.CONNECT_TIMEOUT_MS).isGreaterThan(0);
    assertThat(Api.READ_TIMEOUT_MS).isGreaterThan(0);

    server.enqueue(
        new MockResponse()
            .setResponseCode(200)
            .setBody("{\"data\":[]}")
            .setBodyDelay(500, TimeUnit.MILLISECONDS));

    Api.SearchResult result = Api.fetchSearchResult(server.url("/slow").toString(), 200, 50);

    assertThat(result).isNotNull();
    assertThat(result.data).isNotNull();
    assertThat(result.data).isEmpty();
  }

  @Test
  public void fetchSearchResult_decodesUtf8Payload() {
    String utf8Json =
        "{\"data\":[{\"id\":\"café-🚀\",\"images\":{\"original\":{\"url\":\"https://media.giphy.test/orig.gif\",\"width\":100,\"height\":100}}}]}";
    server.enqueue(new MockResponse().setResponseCode(200).setBody(utf8Json));

    Api.SearchResult result = Api.fetchSearchResult(server.url("/utf8").toString());

    assertThat(result.data).hasLength(1);
    assertThat(result.data[0].id).isEqualTo("café-🚀");
  }

  @Test
  public void parseSearchResult_nullEmptyMalformedAndMissingData_normalizesToEmpty()
      throws IOException {
    assertThat(Api.parseSearchResult((InputStream) null).data).isEmpty();
    assertThat(Api.parseSearchResult((StringReader) null).data).isEmpty();
    assertThat(Api.parseSearchResult(new ByteArrayInputStream(new byte[0])).data).isEmpty();
    assertThat(
            Api.parseSearchResult(new ByteArrayInputStream("null".getBytes(StandardCharsets.UTF_8)))
                .data)
        .isEmpty();
    assertThat(
            Api.parseSearchResult(new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)))
                .data)
        .isEmpty();
    assertThat(
            Api.parseSearchResult(
                    new ByteArrayInputStream(
                        "<html>502 Bad Gateway</html>".getBytes(StandardCharsets.UTF_8)))
                .data)
        .isEmpty();
    assertThat(
            Api.parseSearchResult(
                    new ByteArrayInputStream("{\"data\":".getBytes(StandardCharsets.UTF_8)))
                .data)
        .isEmpty();
  }

  @Test
  public void fetchSearchResult_httpErrorAndMalformedUrl_returnsNormalizedEmptyResult() {
    server.enqueue(new MockResponse().setResponseCode(500).setBody("Internal Server Error"));

    assertThat(Api.fetchSearchResult(server.url("/err").toString()).data).isEmpty();
    assertThat(Api.fetchSearchResult("not-a-valid-url").data).isEmpty();
    assertThat(Api.fetchSearchResult(null).data).isEmpty();
  }

  @Test
  public void query_malformedJsonAndNullBody_keepsApiThreadAliveForSubsequentQueries()
      throws InterruptedException {
    server.enqueue(new MockResponse().setResponseCode(200).setBody("<html>captive portal</html>"));
    server.enqueue(new MockResponse().setResponseCode(200).setBody("null"));
    server.enqueue(
        new MockResponse()
            .setResponseCode(200)
            .setBody(
                "{\"data\":[{\"id\":\"recovered\",\"images\":{\"fixed_height\":{\"url\":\"https://media.giphy.test/fh.gif\",\"width\":200,\"height\":200}}}]}"));

    HandlerThread bgThread = new HandlerThread("test-api_thread");
    bgThread.start();
    try {
      Api api =
          new Api(
              new Handler(bgThread.getLooper()),
              new Handler(Looper.getMainLooper()),
              "test-key");
      List<Api.SearchResult> results = new ArrayList<>();
      CountDownLatch latch = new CountDownLatch(4);
      api.addMonitor(
          result -> {
            results.add(result);
            latch.countDown();
          });

      api.query(server.url("/malformed").toString());
      api.query(server.url("/null").toString());
      api.query("://bad-url");
      api.query(server.url("/valid").toString());

      long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_TIMEOUT_MS);
      while (latch.getCount() > 0 && System.nanoTime() < deadlineNanos) {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        Thread.sleep(POLL_SLEEP_MS);
      }
      Shadows.shadowOf(Looper.getMainLooper()).idle();

      assertThat(latch.getCount()).isEqualTo(0);
      assertThat(bgThread.isAlive()).isTrue();
      assertThat(results).hasSize(4);
      assertThat(results.get(0).data).isEmpty();
      assertThat(results.get(1).data).isEmpty();
      assertThat(results.get(2).data).isEmpty();
      assertThat(results.get(3).data).hasLength(1);
      assertThat(results.get(3).data[0].id).isEqualTo("recovered");
    } finally {
      bgThread.quitSafely();
    }
  }

  @Test
  public void fallbackUrlHelpers_handleNullsAndEmptyUrlsConsistently() {
    assertThat(Api.getOriginalOrFallbackUrl(null)).isNull();
    assertThat(Api.getFixedHeightOrFallbackUrl(null)).isNull();

    Api.GifResult noImages = new Api.GifResult();
    assertThat(Api.getOriginalOrFallbackUrl(noImages)).isNull();
    assertThat(Api.getFixedHeightOrFallbackUrl(noImages)).isNull();

    Api.GifResult onlyWidth = new Api.GifResult();
    onlyWidth.images = new Api.GifUrlSet();
    onlyWidth.images.original = gifImage("");
    onlyWidth.images.fixed_width = gifImage("https://media.giphy.test/fw.gif");
    assertThat(Api.getOriginalOrFallbackUrl(onlyWidth))
        .isEqualTo("https://media.giphy.test/fw.gif");
    assertThat(Api.getFixedHeightOrFallbackUrl(onlyWidth))
        .isEqualTo("https://media.giphy.test/fw.gif");

    Api.GifResult allThree = new Api.GifResult();
    allThree.images = new Api.GifUrlSet();
    allThree.images.original = gifImage("https://media.giphy.test/orig.gif");
    allThree.images.fixed_width = gifImage("https://media.giphy.test/fw.gif");
    allThree.images.fixed_height = gifImage("https://media.giphy.test/fh.gif");
    assertThat(Api.getOriginalOrFallbackUrl(allThree))
        .isEqualTo("https://media.giphy.test/orig.gif");
    assertThat(Api.getFixedHeightOrFallbackUrl(allThree))
        .isEqualTo("https://media.giphy.test/fh.gif");
  }

  @Test
  public void gifResultJsonHelpers_roundTripValidAndRejectInvalid() {
    assertThat(Api.toJson(null)).isNull();
    assertThat(Api.parseGifResult(null)).isNull();
    assertThat(Api.parseGifResult("")).isNull();
    assertThat(Api.parseGifResult("null")).isNull();
    assertThat(Api.parseGifResult("{invalid")).isNull();
    assertThat(Api.parseGifResult("[1,2,3]")).isNull();

    Api.GifResult original = new Api.GifResult();
    original.id = "gif-1";
    original.images = new Api.GifUrlSet();
    original.images.original = gifImage("https://media.giphy.test/orig.gif");

    String json = Api.toJson(original);
    assertThat(json).isNotNull();
    assertThat(Api.parseGifResult(json)).isEqualTo(original);
  }

  private static Api.GifImage gifImage(String url) {
    Api.GifImage image = new Api.GifImage();
    image.url = url;
    image.width = 100;
    image.height = 100;
    return image;
  }
}
