package com.bumptech.glide.integration.okhttp;

import static com.google.common.truth.Truth.assertThat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.Priority;
import com.bumptech.glide.load.HttpException;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.data.DataFetcher.DataCallback;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.LazyHeaders;
import com.bumptech.glide.load.model.ModelLoader.LoadData;
import com.squareup.okhttp.HttpUrl;
import com.squareup.okhttp.OkHttpClient;
import com.squareup.okhttp.Response;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.CookieHandler;
import java.net.InetAddress;
import java.net.ProtocolException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/** Integration tests for cross-origin redirect header stripping in {@link OkHttpStreamFetcher}. */
@RunWith(JUnit4.class)
@SuppressWarnings("deprecation")
public final class OkHttpStreamFetcherRedirectTest {

  private final List<Closeable> resourcesToClose = new ArrayList<>();

  @After
  public void tearDown() throws IOException {
    for (int i = resourcesToClose.size() - 1; i >= 0; i--) {
      resourcesToClose.get(i).close();
    }
    resourcesToClose.clear();
  }

  private MiniHttpServer startServer() throws IOException {
    MiniHttpServer server = new MiniHttpServer();
    resourcesToClose.add(server);
    return server;
  }

  @Test
  public void loadData_crossOriginRedirect_stripsAllSensitiveHeadersFromDirectFetcher()
      throws Exception {
    int[] redirectCodes = new int[] {300, 301, 302, 303, 307, 308};
    OkHttpClient client = new OkHttpClient();

    for (int statusCode : redirectCodes) {
      MiniHttpServer origin = startServer();
      MiniHttpServer target = startServer();

      origin.enqueue(
          statusCode,
          "Redirect",
          Collections.singletonMap("Location", target.url("/img.png")),
          "redirecting");
      target.enqueue(200, "OK", Collections.emptyMap(), "ok-" + statusCode);

      LazyHeaders headers =
          new LazyHeaders.Builder()
              .setHeader("User-Agent", "GlideAgent/5.0")
              .addHeader("X-Custom", "keep-me")
              .addHeader("Authorization", "Bearer top-secret")
              .addHeader("Proxy-Authorization", "Basic cHJveHk=")
              .addHeader("Cookie", "session=secret-cookie")
              .addHeader("Cookie2", "old-cookie=1")
              .build();
      GlideUrl glideUrl = new GlideUrl(origin.url("/start"), headers);

      OkHttpStreamFetcher fetcher = new OkHttpStreamFetcher(client, glideUrl);
      SyncCallback callback = new SyncCallback();
      fetcher.loadData(Priority.HIGH, callback);
      callback.await();
      try {
        assertThat(callback.error).isNull();
        assertThat(readUtf8(callback.data)).isEqualTo("ok-" + statusCode);
      } finally {
        fetcher.cleanup();
      }

      RecordedHttpRequest first = origin.takeRequest();
      assertThat(first.header("authorization")).isEqualTo("Bearer top-secret");
      assertThat(first.header("proxy-authorization")).isEqualTo("Basic cHJveHk=");
      assertThat(first.header("cookie")).isEqualTo("session=secret-cookie");
      assertThat(first.header("cookie2")).isEqualTo("old-cookie=1");
      assertThat(first.header("user-agent")).isEqualTo("GlideAgent/5.0");
      assertThat(first.header("x-custom")).isEqualTo("keep-me");

      RecordedHttpRequest second = target.takeRequest();
      assertThat(second.header("authorization")).isNull();
      assertThat(second.header("proxy-authorization")).isNull();
      assertThat(second.header("cookie")).isNull();
      assertThat(second.header("cookie2")).isNull();
      assertThat(second.header("user-agent")).isEqualTo("GlideAgent/5.0");
      assertThat(second.header("x-custom")).isEqualTo("keep-me");
    }
  }

  @Test
  public void loadData_crossOriginRedirect_stripsCaseInsensitiveHeadersViaUrlLoader()
      throws Exception {
    MiniHttpServer origin = startServer();
    MiniHttpServer target = startServer();
    origin.enqueue(
        302,
        "Found",
        Collections.singletonMap("Location", target.url("/asset")),
        "moved");
    target.enqueue(200, "OK", Collections.emptyMap(), "loader-ok");

    LazyHeaders headers =
        new LazyHeaders.Builder()
            .setHeader("User-Agent", "GlideLoaderTest")
            .addHeader("cookie", "a=1")
            .addHeader("cOoKiE2", "b=2")
            .addHeader("proxy-authorization", "Bearer p")
            .addHeader("authorization", "Bearer a")
            .build();
    GlideUrl glideUrl = new GlideUrl(origin.url("/initial"), headers);

    OkHttpUrlLoader loader =
        (OkHttpUrlLoader) new OkHttpUrlLoader.Factory(new OkHttpClient()).build(null);
    LoadData<InputStream> loadData = loader.buildLoadData(glideUrl, 100, 100, new Options());
    assertThat(loadData).isNotNull();

    SyncCallback callback = new SyncCallback();
    loadData.fetcher.loadData(Priority.NORMAL, callback);
    callback.await();
    try {
      assertThat(callback.error).isNull();
      assertThat(readUtf8(callback.data)).isEqualTo("loader-ok");
    } finally {
      loadData.fetcher.cleanup();
    }

    RecordedHttpRequest second = target.takeRequest();
    assertThat(second.header("cookie")).isNull();
    assertThat(second.header("cookie2")).isNull();
    assertThat(second.header("proxy-authorization")).isNull();
    assertThat(second.header("authorization")).isNull();
    assertThat(second.header("user-agent")).isEqualTo("GlideLoaderTest");
  }

  @Test
  public void loadData_crossOriginRedirect_stripsProxyAuthorizationOnlyHeader() throws Exception {
    MiniHttpServer origin = startServer();
    MiniHttpServer target = startServer();
    origin.enqueue(
        302,
        "Found",
        Collections.singletonMap("Location", target.url("/asset")),
        "moved");
    target.enqueue(200, "OK", Collections.emptyMap(), "proxy-ok");

    LazyHeaders headers =
        new LazyHeaders.Builder()
            .setHeader("User-Agent", "GlideProxyAuth")
            .addHeader("Proxy-Authorization", "Basic cHJveHk=")
            .build();
    OkHttpStreamFetcher fetcher =
        new OkHttpStreamFetcher(new OkHttpClient(), new GlideUrl(origin.url("/start"), headers));
    SyncCallback callback = new SyncCallback();
    fetcher.loadData(Priority.NORMAL, callback);
    callback.await();
    try {
      assertThat(callback.error).isNull();
      assertThat(readUtf8(callback.data)).isEqualTo("proxy-ok");
    } finally {
      fetcher.cleanup();
    }

    assertThat(origin.takeRequest().header("proxy-authorization")).isEqualTo("Basic cHJveHk=");
    RecordedHttpRequest targetReq = target.takeRequest();
    assertThat(targetReq.header("proxy-authorization")).isNull();
    assertThat(targetReq.header("user-agent")).isEqualTo("GlideProxyAuth");
  }

  @Test
  public void loadData_crossOriginRedirect_stripsCookie2OnlyHeader() throws Exception {
    MiniHttpServer origin = startServer();
    MiniHttpServer target = startServer();
    origin.enqueue(
        302,
        "Found",
        Collections.singletonMap("Location", target.url("/asset")),
        "moved");
    target.enqueue(200, "OK", Collections.emptyMap(), "cookie2-ok");

    LazyHeaders headers =
        new LazyHeaders.Builder()
            .setHeader("User-Agent", "GlideCookie2")
            .addHeader("Cookie2", "$Version=\"1\"")
            .build();
    OkHttpStreamFetcher fetcher =
        new OkHttpStreamFetcher(new OkHttpClient(), new GlideUrl(origin.url("/start"), headers));
    SyncCallback callback = new SyncCallback();
    fetcher.loadData(Priority.NORMAL, callback);
    callback.await();
    try {
      assertThat(callback.error).isNull();
      assertThat(readUtf8(callback.data)).isEqualTo("cookie2-ok");
    } finally {
      fetcher.cleanup();
    }

    assertThat(origin.takeRequest().header("cookie2")).isEqualTo("$Version=\"1\"");
    RecordedHttpRequest targetReq = target.takeRequest();
    assertThat(targetReq.header("cookie2")).isNull();
    assertThat(targetReq.header("user-agent")).isEqualTo("GlideCookie2");
  }

  @Test
  public void loadData_sameOriginRedirect_retainsAllSensitiveHeaders() throws Exception {
    MiniHttpServer server = startServer();
    server.enqueue(
        302,
        "Found",
        Collections.singletonMap("Location", "/step2"),
        "step1");
    server.enqueue(
        307,
        "Temporary Redirect",
        Collections.singletonMap("Location", server.url("/final")),
        "step2");
    server.enqueue(200, "OK", Collections.emptyMap(), "same-origin-ok");

    LazyHeaders headers =
        new LazyHeaders.Builder()
            .setHeader("User-Agent", "GlideSameOrigin")
            .addHeader("Authorization", "Bearer token")
            .addHeader("Proxy-Authorization", "Basic proxy")
            .addHeader("Cookie", "sid=123")
            .addHeader("Cookie2", "sid2=456")
            .build();

    OkHttpStreamFetcher fetcher =
        new OkHttpStreamFetcher(new OkHttpClient(), new GlideUrl(server.url("/step1"), headers));
    SyncCallback callback = new SyncCallback();
    fetcher.loadData(Priority.NORMAL, callback);
    callback.await();
    try {
      assertThat(callback.error).isNull();
      assertThat(readUtf8(callback.data)).isEqualTo("same-origin-ok");
    } finally {
      fetcher.cleanup();
    }

    for (int i = 0; i < 3; i++) {
      RecordedHttpRequest req = server.takeRequest();
      assertThat(req.header("authorization")).isEqualTo("Bearer token");
      assertThat(req.header("proxy-authorization")).isEqualTo("Basic proxy");
      assertThat(req.header("cookie")).isEqualTo("sid=123");
      assertThat(req.header("cookie2")).isEqualTo("sid2=456");
      assertThat(req.header("user-agent")).isEqualTo("GlideSameOrigin");
    }
  }

  @Test
  public void loadData_redirectBackToOrigin_doesNotRestoreStrippedHeaders() throws Exception {
    MiniHttpServer origin = startServer();
    MiniHttpServer thirdParty = startServer();

    origin.enqueue(
        302,
        "Found",
        Collections.singletonMap("Location", thirdParty.url("/bounce")),
        "to-third-party");
    thirdParty.enqueue(
        302,
        "Found",
        Collections.singletonMap("Location", origin.url("/final")),
        "back-to-origin");
    origin.enqueue(200, "OK", Collections.emptyMap(), "final-body");

    LazyHeaders headers =
        new LazyHeaders.Builder()
            .setHeader("User-Agent", "GlideBounceTest")
            .addHeader("Cookie", "secret=abc")
            .addHeader("Cookie2", "secret2=def")
            .addHeader("Proxy-Authorization", "Basic p")
            .addHeader("Authorization", "Bearer a")
            .build();

    OkHttpStreamFetcher fetcher =
        new OkHttpStreamFetcher(new OkHttpClient(), new GlideUrl(origin.url("/start"), headers));
    SyncCallback callback = new SyncCallback();
    fetcher.loadData(Priority.NORMAL, callback);
    callback.await();
    try {
      assertThat(callback.error).isNull();
      assertThat(readUtf8(callback.data)).isEqualTo("final-body");
    } finally {
      fetcher.cleanup();
    }

    RecordedHttpRequest originFirst = origin.takeRequest();
    assertThat(originFirst.header("cookie")).isEqualTo("secret=abc");

    RecordedHttpRequest thirdPartyReq = thirdParty.takeRequest();
    assertThat(thirdPartyReq.header("cookie")).isNull();
    assertThat(thirdPartyReq.header("cookie2")).isNull();
    assertThat(thirdPartyReq.header("proxy-authorization")).isNull();
    assertThat(thirdPartyReq.header("authorization")).isNull();

    RecordedHttpRequest originSecond = origin.takeRequest();
    assertThat(originSecond.header("cookie")).isNull();
    assertThat(originSecond.header("cookie2")).isNull();
    assertThat(originSecond.header("proxy-authorization")).isNull();
    assertThat(originSecond.header("authorization")).isNull();
    assertThat(originSecond.header("user-agent")).isEqualTo("GlideBounceTest");
  }

  @Test
  public void loadData_multiHopCrossOriginRedirect_keepsSensitiveHeadersStripped()
      throws Exception {
    MiniHttpServer origin = startServer();
    MiniHttpServer hop1 = startServer();
    MiniHttpServer hop2 = startServer();

    origin.enqueue(
        302,
        "Found",
        Collections.singletonMap("Location", hop1.url("/hop1")),
        "step0");
    hop1.enqueue(
        302,
        "Found",
        Collections.singletonMap("Location", hop2.url("/hop2")),
        "step1");
    hop2.enqueue(200, "OK", Collections.emptyMap(), "multi-ok");

    LazyHeaders headers =
        new LazyHeaders.Builder()
            .setHeader("User-Agent", "GlideMultiHop")
            .addHeader("Cookie", "sid=secret")
            .addHeader("Proxy-Authorization", "Basic p")
            .build();

    OkHttpStreamFetcher fetcher =
        new OkHttpStreamFetcher(new OkHttpClient(), new GlideUrl(origin.url("/start"), headers));
    SyncCallback callback = new SyncCallback();
    fetcher.loadData(Priority.NORMAL, callback);
    callback.await();
    try {
      assertThat(callback.error).isNull();
      assertThat(readUtf8(callback.data)).isEqualTo("multi-ok");
    } finally {
      fetcher.cleanup();
    }

    assertThat(origin.takeRequest().header("cookie")).isEqualTo("sid=secret");
    RecordedHttpRequest hop1Req = hop1.takeRequest();
    assertThat(hop1Req.header("cookie")).isNull();
    assertThat(hop1Req.header("proxy-authorization")).isNull();
    RecordedHttpRequest hop2Req = hop2.takeRequest();
    assertThat(hop2Req.header("cookie")).isNull();
    assertThat(hop2Req.header("proxy-authorization")).isNull();
    assertThat(hop2Req.header("user-agent")).isEqualTo("GlideMultiHop");
  }

  @Test
  public void loadData_crossOriginRedirectWithCookieHandler_keepsTargetOriginHandlerCookiesOnly()
      throws Exception {
    MiniHttpServer origin = startServer();
    MiniHttpServer target = startServer();

    origin.enqueue(
        302,
        "Found",
        Collections.singletonMap("Location", target.url("/asset")),
        "redirect");
    target.enqueue(200, "OK", Collections.emptyMap(), "jar-ok");

    final int targetPort = target.port;
    CookieHandler cookieHandler =
        new CookieHandler() {
          @Override
          public Map<String, List<String>> get(
              URI uri, Map<String, List<String>> requestHeaders) {
            if (uri.getPort() == targetPort) {
              return Collections.singletonMap(
                  "Cookie", Collections.singletonList("target_cookie=allowed"));
            }
            return Collections.emptyMap();
          }

          @Override
          public void put(URI uri, Map<String, List<String>> responseHeaders) {
            // No-op
          }
        };

    OkHttpClient client = new OkHttpClient();
    client.setCookieHandler(cookieHandler);
    LazyHeaders headers =
        new LazyHeaders.Builder()
            .addHeader("Cookie", "manual_origin_cookie=secret")
            .build();

    OkHttpStreamFetcher fetcher =
        new OkHttpStreamFetcher(client, new GlideUrl(origin.url("/start"), headers));
    SyncCallback callback = new SyncCallback();
    fetcher.loadData(Priority.NORMAL, callback);
    callback.await();
    try {
      assertThat(callback.error).isNull();
      assertThat(readUtf8(callback.data)).isEqualTo("jar-ok");
    } finally {
      fetcher.cleanup();
    }

    assertThat(origin.takeRequest().header("cookie")).isEqualTo("manual_origin_cookie=secret");
    assertThat(target.takeRequest().header("cookie")).isEqualTo("target_cookie=allowed");
  }

  @Test
  public void loadData_whenClientFollowRedirectsFalse_doesNotFollowRedirect() throws Exception {
    MiniHttpServer origin = startServer();
    MiniHttpServer target = startServer();
    origin.enqueue(
        302,
        "Found",
        Collections.singletonMap("Location", target.url("/asset")),
        "no-follow");

    OkHttpClient client = new OkHttpClient();
    client.setFollowRedirects(false);
    LazyHeaders headers = new LazyHeaders.Builder().addHeader("Cookie", "sid=1").build();

    OkHttpStreamFetcher fetcher =
        new OkHttpStreamFetcher(client, new GlideUrl(origin.url("/start"), headers));
    SyncCallback callback = new SyncCallback();
    fetcher.loadData(Priority.NORMAL, callback);
    callback.await();
    try {
      assertThat(callback.error).isInstanceOf(HttpException.class);
      assertThat(((HttpException) callback.error).getStatusCode()).isEqualTo(302);
    } finally {
      fetcher.cleanup();
    }
    assertThat(target.requestCount()).isEqualTo(0);
  }

  @Test
  public void loadData_whenFollowSslRedirectsFalse_rejectsCrossSchemeRedirect() throws Exception {
    MiniHttpServer origin = startServer();
    origin.enqueue(
        302,
        "Found",
        Collections.singletonMap("Location", "https://example.invalid/asset"),
        "cross-scheme");

    OkHttpClient client = new OkHttpClient();
    client.setFollowRedirects(true);
    client.setFollowSslRedirects(false);
    LazyHeaders headers = new LazyHeaders.Builder().addHeader("Cookie", "sid=1").build();

    OkHttpStreamFetcher fetcher =
        new OkHttpStreamFetcher(client, new GlideUrl(origin.url("/start"), headers));
    SyncCallback callback = new SyncCallback();
    fetcher.loadData(Priority.NORMAL, callback);
    callback.await();
    try {
      assertThat(callback.error).isInstanceOf(HttpException.class);
      assertThat(((HttpException) callback.error).getStatusCode()).isEqualTo(302);
    } finally {
      fetcher.cleanup();
    }
  }

  @Test
  public void loadData_withMissingOrEmptyLocation_failsWithHttpException() throws Exception {
    MiniHttpServer origin = startServer();
    origin.enqueue(302, "Found", Collections.emptyMap(), "missing-location");
    origin.enqueue(
        302,
        "Found",
        Collections.singletonMap("Location", ""),
        "empty-location");

    OkHttpClient client = new OkHttpClient();
    LazyHeaders headers = new LazyHeaders.Builder().addHeader("Cookie", "sid=1").build();

    for (int i = 0; i < 2; i++) {
      OkHttpStreamFetcher fetcher =
          new OkHttpStreamFetcher(client, new GlideUrl(origin.url("/start" + i), headers));
      SyncCallback callback = new SyncCallback();
      fetcher.loadData(Priority.NORMAL, callback);
      callback.await();
      try {
        assertThat(callback.error).isInstanceOf(HttpException.class);
        assertThat(((HttpException) callback.error).getStatusCode()).isEqualTo(302);
      } finally {
        fetcher.cleanup();
      }
    }
  }

  @Test
  public void loadData_exceedingMaxRedirects_failsWithProtocolException() throws Exception {
    MiniHttpServer origin = startServer();
    for (int i = 0; i < 25; i++) {
      origin.enqueue(
          302,
          "Found",
          Collections.singletonMap("Location", origin.url("/hop" + (i + 1))),
          "loop");
    }

    LazyHeaders headers = new LazyHeaders.Builder().addHeader("Cookie", "sid=1").build();
    OkHttpStreamFetcher fetcher =
        new OkHttpStreamFetcher(new OkHttpClient(), new GlideUrl(origin.url("/hop0"), headers));
    SyncCallback callback = new SyncCallback();
    fetcher.loadData(Priority.NORMAL, callback);
    callback.await();
    try {
      assertThat(callback.error).isInstanceOf(ProtocolException.class);
      assertThat(origin.requestCount()).isEqualTo(21);
    } finally {
      fetcher.cleanup();
    }
  }

  @Test
  public void loadData_authorizationOnlyWithoutCookie_stillStripsAuthorizationViaOkHttp()
      throws Exception {
    MiniHttpServer origin = startServer();
    MiniHttpServer target = startServer();
    origin.enqueue(
        302,
        "Found",
        Collections.singletonMap("Location", target.url("/asset")),
        "redirect");
    target.enqueue(200, "OK", Collections.emptyMap(), "auth-ok");

    LazyHeaders headers =
        new LazyHeaders.Builder()
            .setHeader("User-Agent", "GlideAuthOnly")
            .addHeader("Authorization", "Bearer secret")
            .build();
    OkHttpStreamFetcher fetcher =
        new OkHttpStreamFetcher(new OkHttpClient(), new GlideUrl(origin.url("/start"), headers));
    SyncCallback callback = new SyncCallback();
    fetcher.loadData(Priority.NORMAL, callback);
    callback.await();
    try {
      assertThat(callback.error).isNull();
      assertThat(readUtf8(callback.data)).isEqualTo("auth-ok");
    } finally {
      fetcher.cleanup();
    }

    assertThat(origin.takeRequest().header("authorization")).isEqualTo("Bearer secret");
    RecordedHttpRequest targetReq = target.takeRequest();
    assertThat(targetReq.header("authorization")).isNull();
    assertThat(targetReq.header("user-agent")).isEqualTo("GlideAuthOnly");
  }

  @Test
  public void loadData_protocolRelativeCrossOriginRedirect_stripsSensitiveHeaders()
      throws Exception {
    MiniHttpServer origin = startServer();
    MiniHttpServer target = startServer();
    origin.enqueue(
        302,
        "Found",
        Collections.singletonMap("Location", "//127.0.0.1:" + target.port + "/rel"),
        "redirect");
    target.enqueue(200, "OK", Collections.emptyMap(), "rel-ok");

    LazyHeaders headers =
        new LazyHeaders.Builder()
            .setHeader("User-Agent", "GlideRelTest")
            .addHeader("Cookie", "sid=secret")
            .addHeader("Cookie2", "sid2=secret2")
            .addHeader("Proxy-Authorization", "Basic p")
            .build();
    OkHttpStreamFetcher fetcher =
        new OkHttpStreamFetcher(new OkHttpClient(), new GlideUrl(origin.url("/start"), headers));
    SyncCallback callback = new SyncCallback();
    fetcher.loadData(Priority.NORMAL, callback);
    callback.await();
    try {
      assertThat(callback.error).isNull();
      assertThat(readUtf8(callback.data)).isEqualTo("rel-ok");
    } finally {
      fetcher.cleanup();
    }

    RecordedHttpRequest targetReq = target.takeRequest();
    assertThat(targetReq.header("cookie")).isNull();
    assertThat(targetReq.header("cookie2")).isNull();
    assertThat(targetReq.header("proxy-authorization")).isNull();
    assertThat(targetReq.header("user-agent")).isEqualTo("GlideRelTest");
  }

  @Test
  public void loadData_withSensitiveHeadersAndNoRedirect_succeedsInSingleRequest()
      throws Exception {
    MiniHttpServer origin = startServer();
    origin.enqueue(200, "OK", Collections.emptyMap(), "direct-ok");

    LazyHeaders headers =
        new LazyHeaders.Builder()
            .setHeader("User-Agent", "GlideDirectCookie")
            .addHeader("Cookie", "sid=direct")
            .addHeader("Proxy-Authorization", "Basic p")
            .build();
    OkHttpUrlLoader loader = new OkHttpUrlLoader(new OkHttpClient());
    LoadData<InputStream> loadData =
        loader.buildLoadData(new GlideUrl(origin.url("/img"), headers), 100, 100, new Options());
    SyncCallback callback = new SyncCallback();
    loadData.fetcher.loadData(Priority.NORMAL, callback);
    callback.await();
    try {
      assertThat(callback.error).isNull();
      assertThat(readUtf8(callback.data)).isEqualTo("direct-ok");
      assertThat(origin.requestCount()).isEqualTo(1);
    } finally {
      loadData.fetcher.cleanup();
    }

    RecordedHttpRequest req = origin.takeRequest();
    assertThat(req.header("cookie")).isEqualTo("sid=direct");
    assertThat(req.header("proxy-authorization")).isEqualTo("Basic p");
  }

  @Test
  public void cancel_duringRedirect_preventsSubsequentHop() throws Exception {
    MiniHttpServer origin = startServer();
    MiniHttpServer target = startServer();
    origin.enqueue(
        302,
        "Found",
        Collections.singletonMap("Location", target.url("/target")),
        "redirect");

    LazyHeaders headers = new LazyHeaders.Builder().addHeader("Cookie", "sid=1").build();
    OkHttpClient cancelingClient = new OkHttpClient();
    final OkHttpStreamFetcher[] fetcherHolder = new OkHttpStreamFetcher[1];
    cancelingClient
        .networkInterceptors()
        .add(
            chain -> {
              Response response = chain.proceed(chain.request());
              fetcherHolder[0].cancel();
              return response;
            });

    OkHttpStreamFetcher fetcher =
        new OkHttpStreamFetcher(cancelingClient, new GlideUrl(origin.url("/start"), headers));
    fetcherHolder[0] = fetcher;

    SyncCallback callback = new SyncCallback();
    fetcher.loadData(Priority.NORMAL, callback);
    callback.await();
    try {
      assertThat(callback.error).isInstanceOf(IOException.class);
      assertThat(target.requestCount()).isEqualTo(0);
    } finally {
      fetcher.cleanup();
    }
  }

  @Test
  public void getOrCreateNoRedirectClient_cachesPerClientWithoutMutatingOriginal() {
    OkHttpClient clientA = new OkHttpClient();
    OkHttpClient clientB = new OkHttpClient();

    OkHttpClient derivedA1 = OkHttpStreamFetcher.getOrCreateNoRedirectClient(clientA);
    OkHttpClient derivedA2 = OkHttpStreamFetcher.getOrCreateNoRedirectClient(clientA);
    OkHttpClient derivedB = OkHttpStreamFetcher.getOrCreateNoRedirectClient(clientB);
    OkHttpClient derivedA3 = OkHttpStreamFetcher.getOrCreateNoRedirectClient(clientA);

    assertThat(derivedA1).isNotSameInstanceAs(clientA);
    assertThat(derivedA1).isSameInstanceAs(derivedA2);
    assertThat(derivedA1).isSameInstanceAs(derivedA3);
    assertThat(derivedB).isNotSameInstanceAs(derivedA1);
    assertThat(derivedA1.getFollowRedirects()).isFalse();
    assertThat(derivedA1.getFollowSslRedirects()).isFalse();
    assertThat(clientA.getFollowRedirects()).isTrue();
    assertThat(clientA.getFollowSslRedirects()).isTrue();
  }

  @Test
  public void isSameOrigin_checksSchemeHostAndDefaultPort() {
    assertThat(
            OkHttpStreamFetcher.isSameOrigin(
                HttpUrl.parse("http://example.com/a"),
                HttpUrl.parse("HTTP://EXAMPLE.COM:80/b")))
        .isTrue();
    assertThat(
            OkHttpStreamFetcher.isSameOrigin(
                HttpUrl.parse("https://example.com/a"),
                HttpUrl.parse("https://example.com:443/b")))
        .isTrue();
    assertThat(
            OkHttpStreamFetcher.isSameOrigin(
                HttpUrl.parse("http://example.com/a"),
                HttpUrl.parse("https://example.com/a")))
        .isFalse();
    assertThat(
            OkHttpStreamFetcher.isSameOrigin(
                HttpUrl.parse("http://example.com:8080/a"),
                HttpUrl.parse("http://example.com:8081/a")))
        .isFalse();
    assertThat(
            OkHttpStreamFetcher.isSameOrigin(
                HttpUrl.parse("http://a.example.com/a"),
                HttpUrl.parse("http://b.example.com/a")))
        .isFalse();
  }

  private static String readUtf8(@Nullable InputStream inputStream) throws IOException {
    if (inputStream == null) {
      return "";
    }
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    byte[] buffer = new byte[1024];
    int read;
    while ((read = inputStream.read(buffer)) != -1) {
      output.write(buffer, 0, read);
    }
    return new String(output.toByteArray(), StandardCharsets.UTF_8);
  }

  private static final class SyncCallback implements DataCallback<InputStream> {
    private final CountDownLatch latch = new CountDownLatch(1);
    @Nullable InputStream data;
    @Nullable Exception error;

    @Override
    public void onDataReady(@Nullable InputStream data) {
      this.data = data;
      latch.countDown();
    }

    @Override
    public void onLoadFailed(@NonNull Exception e) {
      this.error = e;
      latch.countDown();
    }

    void await() throws InterruptedException {
      assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
    }
  }

  private static final class RecordedHttpRequest {
    final Map<String, String> lowerCaseHeaders;

    RecordedHttpRequest(Map<String, String> lowerCaseHeaders) {
      this.lowerCaseHeaders = lowerCaseHeaders;
    }

    @Nullable
    String header(String name) {
      return lowerCaseHeaders.get(name.toLowerCase(Locale.US));
    }
  }

  private static final class QueuedResponse {
    final int code;
    final String message;
    final Map<String, String> headers;
    final byte[] body;

    QueuedResponse(int code, String message, Map<String, String> headers, String body) {
      this.code = code;
      this.message = message;
      this.headers = headers;
      this.body = body.getBytes(StandardCharsets.UTF_8);
    }
  }

  private static final class MiniHttpServer implements Closeable {
    private final ServerSocket serverSocket;
    private final int port;
    private final ExecutorService executor;
    private final Queue<QueuedResponse> responses = new ConcurrentLinkedQueue<>();
    private final Queue<RecordedHttpRequest> requests = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);

    MiniHttpServer() throws IOException {
      this.serverSocket = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
      this.port = serverSocket.getLocalPort();
      this.executor = Executors.newCachedThreadPool();
      this.executor.execute(this::acceptLoop);
    }

    String url(String path) {
      return "http://127.0.0.1:" + port + path;
    }

    void enqueue(int code, String message, Map<String, String> headers, String body) {
      responses.add(new QueuedResponse(code, message, headers, body));
    }

    RecordedHttpRequest takeRequest() {
      RecordedHttpRequest request = requests.poll();
      assertThat(request).isNotNull();
      return request;
    }

    int requestCount() {
      return requests.size();
    }

    private void acceptLoop() {
      while (!closed.get()) {
        try {
          Socket socket = serverSocket.accept();
          executor.execute(() -> handleConnection(socket));
        } catch (IOException e) {
          // Ignored
        }
      }
    }

    private void handleConnection(Socket socket) {
      try (Socket autoClose = socket) {
        BufferedInputStream in = new BufferedInputStream(autoClose.getInputStream());
        OutputStream out = autoClose.getOutputStream();
        while (!closed.get()) {
          RecordedHttpRequest request = readRequest(in);
          if (request == null) {
            return;
          }
          requests.add(request);
          QueuedResponse response = responses.poll();
          if (response == null) {
            response = new QueuedResponse(500, "No Enqueued Response", Collections.emptyMap(), "");
          }
          writeResponse(out, response);
          if ("close".equalsIgnoreCase(request.header("connection"))) {
            return;
          }
        }
      } catch (IOException e) {
        // Ignored
      }
    }

    @Nullable
    private static RecordedHttpRequest readRequest(BufferedInputStream in) throws IOException {
      String requestLine = readLine(in);
      if (requestLine == null || requestLine.isEmpty()) {
        return null;
      }
      Map<String, String> headers = new LinkedHashMap<>();
      while (true) {
        String line = readLine(in);
        if (line == null || line.isEmpty()) {
          break;
        }
        int colon = line.indexOf(':');
        if (colon > 0) {
          String key = line.substring(0, colon).trim().toLowerCase(Locale.US);
          String value = line.substring(colon + 1).trim();
          headers.put(key, value);
        }
      }
      return new RecordedHttpRequest(headers);
    }

    @Nullable
    private static String readLine(BufferedInputStream in) throws IOException {
      ByteArrayOutputStream buf = new ByteArrayOutputStream();
      int b;
      while ((b = in.read()) != -1) {
        if (b == '\n') {
          break;
        }
        if (b != '\r') {
          buf.write(b);
        }
      }
      if (b == -1 && buf.size() == 0) {
        return null;
      }
      return new String(buf.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static void writeResponse(OutputStream out, QueuedResponse response)
        throws IOException {
      StringBuilder sb = new StringBuilder();
      sb.append("HTTP/1.1 ")
          .append(response.code)
          .append(' ')
          .append(response.message)
          .append("\r\n");
      sb.append("Content-Length: ").append(response.body.length).append("\r\n");
      for (Map.Entry<String, String> entry : response.headers.entrySet()) {
        sb.append(entry.getKey()).append(": ").append(entry.getValue()).append("\r\n");
      }
      sb.append("\r\n");
      out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
      out.write(response.body);
      out.flush();
    }

    @Override
    public void close() throws IOException {
      if (closed.compareAndSet(false, true)) {
        serverSocket.close();
        executor.shutdownNow();
      }
    }
  }
}
