package com.bumptech.glide.integration.volley;

import static com.bumptech.glide.testutil.TestUtil.assertStreamOf;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.android.volley.AuthFailureError;
import com.android.volley.ExecutorDelivery;
import com.android.volley.NetworkResponse;
import com.android.volley.NoConnectionError;
import com.android.volley.Request;
import com.android.volley.RequestQueue;
import com.android.volley.Response;
import com.android.volley.ServerError;
import com.android.volley.VolleyError;
import com.android.volley.toolbox.BasicNetwork;
import com.android.volley.toolbox.HttpResponse;
import com.android.volley.toolbox.HurlStack;
import com.android.volley.toolbox.NoCache;
import com.bumptech.glide.Priority;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.LazyHeaders;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ProtocolException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.Permission;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Tests for {@link RedirectSafeHurlStack}. */
@RunWith(RobolectricTestRunner.class)
@Config(
    manifest = Config.NONE,
    sdk = Config.OLDEST_SDK,
    shadows = VolleyStreamFetcherServerTest.FakeSystemClock.class)
public final class RedirectSafeHurlStackTest {

  private final List<MockWebServer> serversToShutdown = new ArrayList<>();
  private final List<RequestQueue> queuesToStop = new ArrayList<>();
  private boolean originalFollowRedirects;

  @Before
  public void setUp() {
    originalFollowRedirects = HttpURLConnection.getFollowRedirects();
    HttpURLConnection.setFollowRedirects(true);
  }

  @After
  public void tearDown() throws IOException {
    HttpURLConnection.setFollowRedirects(originalFollowRedirects);
    for (int i = queuesToStop.size() - 1; i >= 0; i--) {
      queuesToStop.get(i).stop();
    }
    queuesToStop.clear();
    for (int i = serversToShutdown.size() - 1; i >= 0; i--) {
      serversToShutdown.get(i).shutdown();
    }
    serversToShutdown.clear();
  }

  private MockWebServer startServer() throws IOException {
    MockWebServer server = new MockWebServer();
    server.start();
    serversToShutdown.add(server);
    return server;
  }

  private RequestQueue startQueue(HurlStack stack) {
    RequestQueue queue =
        new RequestQueue(
            new NoCache(),
            new BasicNetwork(stack),
            /* threadPoolSize= */ 1,
            new ExecutorDelivery(Runnable::run));
    queue.start();
    queuesToStop.add(queue);
    return queue;
  }

  @Test
  public void createConnection_disablesInstanceFollowRedirectsEvenWhenGlobalTrue()
      throws Exception {
    HttpURLConnection.setFollowRedirects(true);
    MockWebServer server = startServer();
    RedirectSafeHurlStack stack = new RedirectSafeHurlStack();
    HttpURLConnection connection = stack.createConnection(server.url("/test").url());
    try {
      assertThat(connection.getInstanceFollowRedirects()).isFalse();
    } finally {
      connection.disconnect();
    }
  }

  @Test
  public void executeRequest_crossOriginRedirectAllRedirectCodes_stripsSensitiveHeaders()
      throws Exception {
    int[] redirectCodes = {300, 301, 302, 303, 307, 308};
    RedirectSafeHurlStack stack = new RedirectSafeHurlStack();

    for (int code : redirectCodes) {
      MockWebServer origin = startServer();
      MockWebServer target = startServer();

      origin.enqueue(
          new MockResponse()
              .setResponseCode(code)
              .setHeader("Location", target.url("/img.png").toString())
              .setBody("redirecting"));
      target.enqueue(new MockResponse().setResponseCode(200).setBody("ok-" + code));

      Map<String, String> headers = new HashMap<>();
      headers.put("Authorization", "Bearer top-secret");
      headers.put("Proxy-Authorization", "Basic cHJveHk=");
      headers.put("Cookie", "session=secret-cookie");
      headers.put("Cookie2", "old-cookie=1");
      headers.put("User-Agent", "GlideAgent/5.0");
      headers.put("X-Custom", "keep-me");

      HttpResponse response =
          stack.executeRequest(
              newGetRequest(origin.url("/start").toString(), headers), Collections.emptyMap());
      assertThat(response.getStatusCode()).isEqualTo(200);
      assertThat(readUtf8AndClose(response.getContent())).isEqualTo("ok-" + code);

      RecordedRequest first = origin.takeRequest();
      assertThat(first.getHeader("Authorization")).isEqualTo("Bearer top-secret");
      assertThat(first.getHeader("Cookie")).isEqualTo("session=secret-cookie");
      assertThat(first.getHeader("Cookie2")).isEqualTo("old-cookie=1");
      assertThat(first.getHeader("User-Agent")).isEqualTo("GlideAgent/5.0");
      assertThat(first.getHeader("X-Custom")).isEqualTo("keep-me");

      RecordedRequest second = target.takeRequest();
      assertThat(second.getHeader("Authorization")).isNull();
      assertThat(second.getHeader("Proxy-Authorization")).isNull();
      assertThat(second.getHeader("Cookie")).isNull();
      assertThat(second.getHeader("Cookie2")).isNull();
      assertThat(second.getHeader("User-Agent")).isEqualTo("GlideAgent/5.0");
      assertThat(second.getHeader("X-Custom")).isEqualTo("keep-me");
    }
  }

  @Test
  public void executeRequest_crossOriginRedirect_stripsCaseInsensitiveAndAdditionalHeaders()
      throws Exception {
    MockWebServer origin = startServer();
    MockWebServer target = startServer();

    origin.enqueue(
        new MockResponse()
            .setResponseCode(302)
            .setHeader("Location", target.url("/asset").toString()));
    target.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

    Map<String, String> reqHeaders = new HashMap<>();
    reqHeaders.put("authorization", "Bearer req");
    reqHeaders.put("cOoKiE", "sid=req");
    reqHeaders.put("X-Public", "keep");

    Map<String, String> additionalHeaders = new HashMap<>();
    additionalHeaders.put("PROXY-AUTHORIZATION", "Basic add");
    additionalHeaders.put("cookie2", "old=add");
    additionalHeaders.put("X-Additional", "keep-add");

    RedirectSafeHurlStack stack = new RedirectSafeHurlStack();
    HttpResponse response =
        stack.executeRequest(
            newGetRequest(origin.url("/start").toString(), reqHeaders), additionalHeaders);
    assertThat(response.getStatusCode()).isEqualTo(200);
    assertThat(readUtf8AndClose(response.getContent())).isEqualTo("ok");

    RecordedRequest targetRequest = target.takeRequest();
    assertThat(targetRequest.getHeader("Authorization")).isNull();
    assertThat(targetRequest.getHeader("Proxy-Authorization")).isNull();
    assertThat(targetRequest.getHeader("Cookie")).isNull();
    assertThat(targetRequest.getHeader("Cookie2")).isNull();
    assertThat(targetRequest.getHeader("X-Public")).isEqualTo("keep");
    assertThat(targetRequest.getHeader("X-Additional")).isEqualTo("keep-add");
  }

  @Test
  public void executeRequest_sameOriginRelativeAndAbsoluteRedirects_retainsAllHeaders()
      throws Exception {
    MockWebServer server = startServer();
    server.enqueue(new MockResponse().setResponseCode(302).setHeader("Location", "/step2"));
    server.enqueue(
        new MockResponse()
            .setResponseCode(307)
            .setHeader("Location", server.url("/final").toString()));
    server.enqueue(new MockResponse().setResponseCode(200).setBody("same-origin-ok"));

    Map<String, String> headers = new HashMap<>();
    headers.put("Authorization", "Bearer token");
    headers.put("Proxy-Authorization", "Basic proxy");
    headers.put("Cookie", "sid=123");
    headers.put("Cookie2", "sid2=456");
    headers.put("User-Agent", "GlideSameOrigin");

    RedirectSafeHurlStack stack = new RedirectSafeHurlStack();
    HttpResponse response =
        stack.executeRequest(
            newGetRequest(server.url("/step1").toString(), headers), Collections.emptyMap());
    assertThat(response.getStatusCode()).isEqualTo(200);
    assertThat(readUtf8AndClose(response.getContent())).isEqualTo("same-origin-ok");

    for (int i = 0; i < 3; i++) {
      RecordedRequest req = server.takeRequest();
      assertThat(req.getHeader("Authorization")).isEqualTo("Bearer token");
      assertThat(req.getHeader("Cookie")).isEqualTo("sid=123");
      assertThat(req.getHeader("Cookie2")).isEqualTo("sid2=456");
      assertThat(req.getHeader("User-Agent")).isEqualTo("GlideSameOrigin");
    }
  }

  @Test
  public void executeRequest_crossOriginThenBackToOrigin_doesNotRestoreStrippedHeaders()
      throws Exception {
    MockWebServer origin = startServer();
    MockWebServer thirdParty = startServer();

    origin.enqueue(
        new MockResponse()
            .setResponseCode(302)
            .setHeader("Location", thirdParty.url("/bounce").toString()));
    thirdParty.enqueue(
        new MockResponse()
            .setResponseCode(302)
            .setHeader("Location", origin.url("/final").toString()));
    origin.enqueue(new MockResponse().setResponseCode(200).setBody("final-body"));

    Map<String, String> headers = new HashMap<>();
    headers.put("Authorization", "Bearer a");
    headers.put("Proxy-Authorization", "Basic p");
    headers.put("Cookie", "secret=abc");
    headers.put("Cookie2", "secret2=def");
    headers.put("User-Agent", "GlideBounceTest");

    RedirectSafeHurlStack stack = new RedirectSafeHurlStack();
    HttpResponse response =
        stack.executeRequest(
            newGetRequest(origin.url("/start").toString(), headers), Collections.emptyMap());
    assertThat(response.getStatusCode()).isEqualTo(200);
    assertThat(readUtf8AndClose(response.getContent())).isEqualTo("final-body");

    RecordedRequest originFirst = origin.takeRequest();
    assertThat(originFirst.getHeader("Cookie")).isEqualTo("secret=abc");

    RecordedRequest thirdPartyReq = thirdParty.takeRequest();
    assertThat(thirdPartyReq.getHeader("Authorization")).isNull();
    assertThat(thirdPartyReq.getHeader("Proxy-Authorization")).isNull();
    assertThat(thirdPartyReq.getHeader("Cookie")).isNull();
    assertThat(thirdPartyReq.getHeader("Cookie2")).isNull();

    RecordedRequest originSecond = origin.takeRequest();
    assertThat(originSecond.getHeader("Authorization")).isNull();
    assertThat(originSecond.getHeader("Proxy-Authorization")).isNull();
    assertThat(originSecond.getHeader("Cookie")).isNull();
    assertThat(originSecond.getHeader("Cookie2")).isNull();
    assertThat(originSecond.getHeader("User-Agent")).isEqualTo("GlideBounceTest");
  }

  @Test
  public void executeRequest_sameOriginThenCrossOrigin_retainsUntilCrossOriginHop()
      throws Exception {
    MockWebServer origin = startServer();
    MockWebServer thirdParty = startServer();

    origin.enqueue(new MockResponse().setResponseCode(301).setHeader("Location", "/hop1"));
    origin.enqueue(
        new MockResponse()
            .setResponseCode(302)
            .setHeader("Location", thirdParty.url("/hop2").toString()));
    thirdParty.enqueue(new MockResponse().setResponseCode(200).setBody("done"));

    Map<String, String> headers = new HashMap<>();
    headers.put("Authorization", "Bearer tok");
    headers.put("Cookie", "sid=1");
    headers.put("X-Keep", "yes");

    RedirectSafeHurlStack stack = new RedirectSafeHurlStack();
    HttpResponse response =
        stack.executeRequest(
            newGetRequest(origin.url("/start").toString(), headers), Collections.emptyMap());
    assertThat(response.getStatusCode()).isEqualTo(200);
    assertThat(readUtf8AndClose(response.getContent())).isEqualTo("done");

    assertThat(origin.takeRequest().getHeader("Cookie")).isEqualTo("sid=1");
    assertThat(origin.takeRequest().getHeader("Cookie")).isEqualTo("sid=1");

    RecordedRequest thirdPartyReq = thirdParty.takeRequest();
    assertThat(thirdPartyReq.getHeader("Authorization")).isNull();
    assertThat(thirdPartyReq.getHeader("Cookie")).isNull();
    assertThat(thirdPartyReq.getHeader("X-Keep")).isEqualTo("yes");
  }

  @Test
  public void executeRequest_protocolRelativeCrossOriginRedirect_stripsSensitiveHeaders()
      throws Exception {
    MockWebServer origin = startServer();
    MockWebServer target = startServer();

    origin.enqueue(
        new MockResponse()
            .setResponseCode(302)
            .setHeader("Location", "//" + target.getHostName() + ":" + target.getPort() + "/rel"));
    target.enqueue(new MockResponse().setResponseCode(200).setBody("rel-ok"));

    Map<String, String> headers = new HashMap<>();
    headers.put("Cookie", "sid=secret");
    headers.put("Cookie2", "sid2=secret2");
    headers.put("Proxy-Authorization", "Basic p");
    headers.put("X-Keep", "1");

    RedirectSafeHurlStack stack = new RedirectSafeHurlStack();
    HttpResponse response =
        stack.executeRequest(
            newGetRequest(origin.url("/start").toString(), headers), Collections.emptyMap());
    assertThat(response.getStatusCode()).isEqualTo(200);
    assertThat(readUtf8AndClose(response.getContent())).isEqualTo("rel-ok");

    RecordedRequest targetReq = target.takeRequest();
    assertThat(targetReq.getHeader("Cookie")).isNull();
    assertThat(targetReq.getHeader("Cookie2")).isNull();
    assertThat(targetReq.getHeader("Proxy-Authorization")).isNull();
    assertThat(targetReq.getHeader("X-Keep")).isEqualTo("1");
  }

  @Test
  public void executeRequest_differentHostnameSamePort_stripsSensitiveHeaders() throws Exception {
    MockWebServer server = startServer();
    server.enqueue(
        new MockResponse()
            .setResponseCode(302)
            .setHeader("Location", "http://127.0.0.1:" + server.getPort() + "/target"));
    server.enqueue(new MockResponse().setResponseCode(200).setBody("host-changed"));

    Map<String, String> headers = new HashMap<>();
    headers.put("Authorization", "Bearer secret");
    headers.put("Cookie", "sid=1");
    headers.put("Cookie2", "sid2=2");
    headers.put("Proxy-Authorization", "Basic proxy");
    headers.put("X-Keep", "true");

    RedirectSafeHurlStack stack = new RedirectSafeHurlStack();
    HttpResponse response =
        stack.executeRequest(
            newGetRequest("http://localhost:" + server.getPort() + "/start", headers),
            Collections.emptyMap());
    assertThat(response.getStatusCode()).isEqualTo(200);
    assertThat(readUtf8AndClose(response.getContent())).isEqualTo("host-changed");

    RecordedRequest first = server.takeRequest();
    assertThat(first.getHeader("Cookie")).isEqualTo("sid=1");

    RecordedRequest second = server.takeRequest();
    assertThat(second.getHeader("Authorization")).isNull();
    assertThat(second.getHeader("Proxy-Authorization")).isNull();
    assertThat(second.getHeader("Cookie")).isNull();
    assertThat(second.getHeader("Cookie2")).isNull();
    assertThat(second.getHeader("X-Keep")).isEqualTo("true");
  }

  @Test
  public void executeRequest_304NotModified_returns304WithoutFollowingRedirect()
      throws Exception {
    MockWebServer server = startServer();
    server.enqueue(new MockResponse().setResponseCode(304).setHeader("ETag", "\"v1\""));

    RedirectSafeHurlStack stack = new RedirectSafeHurlStack();
    HttpResponse response =
        stack.executeRequest(
            newGetRequest(server.url("/cached").toString(), Collections.emptyMap()),
            Collections.singletonMap("If-None-Match", "\"v1\""));

    assertThat(response.getStatusCode()).isEqualTo(304);
    assertThat(response.getContent()).isNull();
    assertThat(server.getRequestCount()).isEqualTo(1);
    assertThat(server.takeRequest().getHeader("If-None-Match")).isEqualTo("\"v1\"");
  }

  @Test
  public void executeRequest_postRedirect302And307_handlesMethodAndBodyCorrectly()
      throws Exception {
    MockWebServer origin = startServer();
    MockWebServer target = startServer();

    origin.enqueue(
        new MockResponse()
            .setResponseCode(302)
            .setHeader("Location", target.url("/after-302").toString()));
    target.enqueue(new MockResponse().setResponseCode(200).setBody("get-after-302"));

    RedirectSafeHurlStack stack = new RedirectSafeHurlStack();
    Request<byte[]> post302 =
        newPostRequest(
            origin.url("/post").toString(),
            Collections.singletonMap("Cookie", "sid=secret"),
            "hello".getBytes(StandardCharsets.UTF_8));
    HttpResponse resp302 = stack.executeRequest(post302, Collections.emptyMap());
    assertThat(readUtf8AndClose(resp302.getContent())).isEqualTo("get-after-302");

    RecordedRequest originReq302 = origin.takeRequest();
    assertThat(originReq302.getMethod()).isEqualTo("POST");
    assertThat(originReq302.getBody().readUtf8()).isEqualTo("hello");

    RecordedRequest targetReq302 = target.takeRequest();
    assertThat(targetReq302.getMethod()).isEqualTo("GET");
    assertThat(targetReq302.getHeader("Cookie")).isNull();
    assertThat(targetReq302.getHeader("Content-Type")).isNull();
    assertThat(targetReq302.getBodySize()).isEqualTo(0);

    origin.enqueue(
        new MockResponse()
            .setResponseCode(307)
            .setHeader("Location", target.url("/after-307").toString()));
    target.enqueue(new MockResponse().setResponseCode(200).setBody("post-after-307"));

    Request<byte[]> post307 =
        newPostRequest(
            origin.url("/post307").toString(),
            Collections.singletonMap("Authorization", "Bearer secret"),
            "payload".getBytes(StandardCharsets.UTF_8));
    HttpResponse resp307 = stack.executeRequest(post307, Collections.emptyMap());
    assertThat(readUtf8AndClose(resp307.getContent())).isEqualTo("post-after-307");

    RecordedRequest targetReq307 = target.takeRequest();
    assertThat(targetReq307.getMethod()).isEqualTo("POST");
    assertThat(targetReq307.getBody().readUtf8()).isEqualTo("payload");
    assertThat(targetReq307.getHeader("Authorization")).isNull();
  }

  @Test
  public void executeRequest_nonHttpRedirectScheme_throwsProtocolException() throws Exception {
    String[] nonHttpTargets = {
      "file:///etc/passwd", "ftp://example.com/a.jpg", "jar:file:///tmp/a.jar!/b",
    };
    RedirectSafeHurlStack stack = new RedirectSafeHurlStack();

    for (String target : nonHttpTargets) {
      MockWebServer origin = startServer();
      origin.enqueue(new MockResponse().setResponseCode(302).setHeader("Location", target));

      try {
        stack.executeRequest(
            newGetRequest(origin.url("/start").toString(), Collections.emptyMap()),
            Collections.emptyMap());
        fail("Expected ProtocolException for redirect target " + target);
      } catch (ProtocolException expected) {
        assertThat(expected.getMessage()).contains("Unsupported URL protocol");
      }
    }
  }

  @Test
  public void executeRequest_selfRedirectLoop_throwsProtocolExceptionImmediately()
      throws Exception {
    MockWebServer server = startServer();
    server.enqueue(
        new MockResponse()
            .setResponseCode(301)
            .setHeader("Location", server.url("/loop").toString()));

    RedirectSafeHurlStack stack = new RedirectSafeHurlStack();
    try {
      stack.executeRequest(
          newGetRequest(server.url("/loop").toString(), Collections.emptyMap()),
          Collections.emptyMap());
      fail("Expected ProtocolException for self redirect loop");
    } catch (ProtocolException expected) {
      assertThat(expected.getMessage()).contains("Redirect loop");
    }
    assertThat(server.getRequestCount()).isEqualTo(1);
  }

  @Test
  public void executeRequest_exceedingMaxRedirects_throwsProtocolException() throws Exception {
    MockWebServer server = startServer();
    for (int i = 0; i < 4; i++) {
      server.enqueue(
          new MockResponse()
              .setResponseCode(302)
              .setHeader("Location", server.url("/hop" + (i + 1)).toString()));
    }

    RedirectSafeHurlStack stack =
        new RedirectSafeHurlStack(/* urlRewriter= */ null, /* sslSocketFactory= */ null, 4);
    try {
      stack.executeRequest(
          newGetRequest(server.url("/hop0").toString(), Collections.emptyMap()),
          Collections.emptyMap());
      fail("Expected ProtocolException when exceeding max redirects");
    } catch (ProtocolException expected) {
      assertThat(expected.getMessage()).contains("Too many redirects");
    }
    assertThat(server.getRequestCount()).isEqualTo(4);
  }

  @Test
  public void executeRequest_missingOrEmptyLocation_returns3xxResponseForBasicNetwork()
      throws Exception {
    MockWebServer server = startServer();
    server.enqueue(new MockResponse().setResponseCode(302).setBody("missing"));
    server.enqueue(
        new MockResponse().setResponseCode(301).setHeader("Location", "   ").setBody("blank"));

    RequestQueue queue = startQueue(new RedirectSafeHurlStack());
    for (int i = 0; i < 2; i++) {
      @SuppressWarnings("unchecked")
      DataFetcher.DataCallback<InputStream> cb = mock(DataFetcher.DataCallback.class);
      CountDownLatch latch = new CountDownLatch(1);
      AtomicReference<Exception> errorRef = new AtomicReference<>();
      VolleyStreamFetcher fetcher =
          new VolleyStreamFetcher(
              queue,
              new GlideUrl(
                  server.url("/empty-loc-" + i).toString(),
                  new LazyHeaders.Builder().addHeader("Cookie", "sid=1").build()));
      fetcher.loadData(
          Priority.HIGH,
          new DataFetcher.DataCallback<InputStream>() {
            @Override
            public void onDataReady(@Nullable InputStream data) {
              cb.onDataReady(data);
              latch.countDown();
            }

            @Override
            public void onLoadFailed(@NonNull Exception e) {
              errorRef.set(e);
              cb.onLoadFailed(e);
              latch.countDown();
            }
          });
      assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
      verify(cb, never()).onDataReady(any(InputStream.class));
      assertThat(errorRef.get()).isInstanceOf(ServerError.class);
      ServerError serverError = (ServerError) errorRef.get();
      assertThat(serverError.networkResponse).isNotNull();
      assertThat(serverError.networkResponse.statusCode).isEqualTo(i == 0 ? 302 : 301);
    }
  }

  @Test
  public void executeRequest_malformedLocation_throwsProtocolException() throws Exception {
    MockWebServer server = startServer();
    server.enqueue(
        new MockResponse().setResponseCode(302).setHeader("Location", "http://[invalid-ipv6"));
    server.enqueue(
        new MockResponse()
            .setResponseCode(302)
            .setHeader("Location", "https://good.example\\@evil.example/b"));

    RedirectSafeHurlStack stack = new RedirectSafeHurlStack();
    for (int i = 0; i < 2; i++) {
      try {
        stack.executeRequest(
            newGetRequest(server.url("/start-" + i).toString(), Collections.emptyMap()),
            Collections.emptyMap());
        fail("Expected ProtocolException for malformed redirect Location");
      } catch (ProtocolException expected) {
        assertThat(expected.getMessage()).contains("Invalid redirect location");
      }
    }
  }

  @Test
  public void executeRequest_urlRewriterBlocksAndDetectsProxyMaskedCrossOriginRedirects()
      throws Exception {
    MockWebServer origin = startServer();
    origin.enqueue(
        new MockResponse().setResponseCode(302).setHeader("Location", "https://blocked.example/x"));

    HurlStack.UrlRewriter blockingRewriter =
        url -> url.contains("blocked.example") ? null : url;
    RedirectSafeHurlStack blockingStack = new RedirectSafeHurlStack(blockingRewriter);
    try {
      blockingStack.executeRequest(
          newGetRequest(origin.url("/start").toString(), Collections.emptyMap()),
          Collections.emptyMap());
      fail("Expected IOException when UrlRewriter blocks redirect target");
    } catch (IOException expected) {
      assertThat(expected.getMessage()).contains("URL blocked by rewriter");
    }

    // Even if a UrlRewriter maps both origin and third-party URLs onto the same proxy server,
    // RedirectSafeHurlStack must still strip sensitive headers when the logical redirect target is
    // cross-origin.
    MockWebServer proxyServer = startServer();
    proxyServer.enqueue(
        new MockResponse()
            .setResponseCode(302)
            .setHeader("Location", "http://thirdparty.example/secret.png"));
    proxyServer.enqueue(new MockResponse().setResponseCode(200).setBody("proxied-ok"));

    HurlStack.UrlRewriter proxyRewriter =
        url -> {
          if (url.startsWith("http://origin.example/")) {
            return proxyServer.url(url.substring("http://origin.example".length())).toString();
          }
          if (url.startsWith("http://thirdparty.example/")) {
            return proxyServer.url(url.substring("http://thirdparty.example".length())).toString();
          }
          return url;
        };
    RedirectSafeHurlStack proxyStack = new RedirectSafeHurlStack(proxyRewriter);
    Map<String, String> headers = new HashMap<>();
    headers.put("Authorization", "Bearer secret");
    headers.put("Cookie", "sid=secret");
    headers.put("X-Public", "keep");

    HttpResponse response =
        proxyStack.executeRequest(
            newGetRequest("http://origin.example/start", headers), Collections.emptyMap());
    assertThat(readUtf8AndClose(response.getContent())).isEqualTo("proxied-ok");

    RecordedRequest first = proxyServer.takeRequest();
    assertThat(first.getHeader("Authorization")).isEqualTo("Bearer secret");
    assertThat(first.getHeader("Cookie")).isEqualTo("sid=secret");

    RecordedRequest second = proxyServer.takeRequest();
    assertThat(second.getHeader("Authorization")).isNull();
    assertThat(second.getHeader("Cookie")).isNull();
    assertThat(second.getHeader("X-Public")).isEqualTo("keep");
  }

  @Test
  public void executeRequest_canceledDuringRedirect_abortsFollowUpHop() throws Exception {
    MockWebServer origin = startServer();
    MockWebServer target = startServer();
    final AtomicBoolean canceledOnFirstHop = new AtomicBoolean(false);
    final AtomicReference<Request<byte[]>> requestRef = new AtomicReference<>();

    origin.setDispatcher(
        new Dispatcher() {
          @Override
          public MockResponse dispatch(RecordedRequest request) {
            if (canceledOnFirstHop.compareAndSet(false, true)) {
              requestRef.get().cancel();
            }
            return new MockResponse()
                .setResponseCode(302)
                .setHeader("Location", target.url("/final").toString());
          }
        });

    Request<byte[]> request =
        newGetRequest(
            origin.url("/start").toString(), Collections.singletonMap("Cookie", "sid=1"));
    requestRef.set(request);

    RedirectSafeHurlStack stack = new RedirectSafeHurlStack();
    try {
      stack.executeRequest(request, Collections.emptyMap());
      fail("Expected IOException when request is canceled mid-redirect");
    } catch (IOException expected) {
      assertThat(expected.getMessage()).contains("canceled");
    }
    assertThat(target.getRequestCount()).isEqualTo(0);
  }

  @Test
  public void isSameOrigin_handlesNormalizationIpv6AndMalformedAuthorityEdgeCases()
      throws Exception {
    assertThat(
            RedirectSafeHurlStack.isSameOrigin(
                new URL("HTTPS://Example.COM:443/a.png"),
                new URL("https://example.com/b.png")))
        .isTrue();
    assertThat(
            RedirectSafeHurlStack.isSameOrigin(
                new URL("http://Example.COM:80/a.png"),
                new URL("http://example.com:/b.png")))
        .isTrue();
    assertThat(
            RedirectSafeHurlStack.isSameOrigin(
                new URL("http://[::1]:8080/a"),
                new URL("http://[::1]:8080/b")))
        .isTrue();
    assertThat(
            RedirectSafeHurlStack.isSameOrigin(
                new URL("http://[2001:DB8::1]/a"),
                new URL("http://[2001:db8::1]:80/b")))
        .isTrue();
    assertThat(
            RedirectSafeHurlStack.isSameOrigin(
                new URL("http://user@example.com/a"),
                new URL("http://example.com/b")))
        .isTrue();

    // Cross-origin cases.
    assertThat(
            RedirectSafeHurlStack.isSameOrigin(
                new URL("http://example.com/a"),
                new URL("https://example.com/b")))
        .isFalse();
    assertThat(
            RedirectSafeHurlStack.isSameOrigin(
                new URL("http://[::1]:8080/a"),
                new URL("http://[::1]:9090/b")))
        .isFalse();
    assertThat(RedirectSafeHurlStack.parseOrigin("https://good.example\\@evil.example/b"))
        .isNull();
    assertThat(RedirectSafeHurlStack.parseOrigin("https://good.example\\evil.example/b"))
        .isNull();
    assertThat(RedirectSafeHurlStack.parseOrigin("https://a@b@evil.example/b"))
        .isNull();
    assertThat(RedirectSafeHurlStack.parseOrigin("http://example.com:0/a"))
        .isNull();
    assertThat(RedirectSafeHurlStack.parseOrigin("http:///a"))
        .isNull();
    assertThat(
            RedirectSafeHurlStack.isSameOrigin(
                new URL("https://a@b@evil.example/a"),
                new URL("https://b@evil.example/b")))
        .isFalse();
    assertThat(
            RedirectSafeHurlStack.isSameOrigin(
                new URL("http://example.com:0/a"),
                new URL("http://example.com:0/b")))
        .isFalse();
    assertThat(
            RedirectSafeHurlStack.isSameOrigin(
                new URL("http:///a"),
                new URL("http:///b")))
        .isFalse();
  }

  @Test
  public void volleyStreamFetcher_withRedirectSafeHurlStack_stripsCrossOriginAndKeepsSameOrigin()
      throws Exception {
    MockWebServer origin = startServer();
    MockWebServer thirdParty = startServer();
    RequestQueue queue = startQueue(new RedirectSafeHurlStack());

    // 1. Same-origin hop then cross-origin hop via VolleyStreamFetcher.
    origin.enqueue(new MockResponse().setResponseCode(302).setHeader("Location", "/same"));
    origin.enqueue(
        new MockResponse()
            .setResponseCode(302)
            .setHeader("Location", thirdParty.url("/target").toString()));
    thirdParty.enqueue(new MockResponse().setResponseCode(200).setBody("stream-ok"));

    LazyHeaders headers =
        new LazyHeaders.Builder()
            .setHeader("User-Agent", "GlideVolleyTest")
            .addHeader("Authorization", "Bearer top-secret")
            .addHeader("Proxy-Authorization", "Basic proxy-secret")
            .addHeader("Cookie", "sid=cookie-secret")
            .addHeader("Cookie2", "sid2=cookie2-secret")
            .addHeader("X-Public", "kept")
            .build();
    GlideUrl glideUrl = new GlideUrl(origin.url("/start").toString(), headers);

    @SuppressWarnings("unchecked")
    DataFetcher.DataCallback<InputStream> cb = mock(DataFetcher.DataCallback.class);
    CountDownLatch latch = new CountDownLatch(1);
    ArgumentCaptor<InputStream> streamCaptor = ArgumentCaptor.forClass(InputStream.class);
    new VolleyStreamFetcher(queue, glideUrl)
        .loadData(
            Priority.HIGH,
            new DataFetcher.DataCallback<InputStream>() {
              @Override
              public void onDataReady(@Nullable InputStream data) {
                cb.onDataReady(data);
                latch.countDown();
              }

              @Override
              public void onLoadFailed(@NonNull Exception e) {
                cb.onLoadFailed(e);
                latch.countDown();
              }
            });

    assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
    verify(cb).onDataReady(streamCaptor.capture());
    assertStreamOf("stream-ok", streamCaptor.getValue());

    RecordedRequest originReq1 = origin.takeRequest();
    assertThat(originReq1.getHeader("Cookie")).isEqualTo("sid=cookie-secret");
    RecordedRequest originReq2 = origin.takeRequest();
    assertThat(originReq2.getHeader("Authorization")).isEqualTo("Bearer top-secret");
    assertThat(originReq2.getHeader("Cookie")).isEqualTo("sid=cookie-secret");
    assertThat(originReq2.getHeader("Cookie2")).isEqualTo("sid2=cookie2-secret");

    RecordedRequest thirdPartyReq = thirdParty.takeRequest();
    assertThat(thirdPartyReq.getHeader("Authorization")).isNull();
    assertThat(thirdPartyReq.getHeader("Proxy-Authorization")).isNull();
    assertThat(thirdPartyReq.getHeader("Cookie")).isNull();
    assertThat(thirdPartyReq.getHeader("Cookie2")).isNull();
    assertThat(thirdPartyReq.getHeader("User-Agent")).isEqualTo("GlideVolleyTest");
    assertThat(thirdPartyReq.getHeader("X-Public")).isEqualTo("kept");

    // 2. Non-HTTP redirect via VolleyStreamFetcher fails cleanly with NoConnectionError.
    origin.enqueue(
        new MockResponse().setResponseCode(302).setHeader("Location", "file:///etc/passwd"));
    @SuppressWarnings("unchecked")
    DataFetcher.DataCallback<InputStream> failCb = mock(DataFetcher.DataCallback.class);
    CountDownLatch failLatch = new CountDownLatch(1);
    AtomicReference<Exception> errorRef = new AtomicReference<>();
    new VolleyStreamFetcher(queue, new GlideUrl(origin.url("/bad-scheme").toString(), headers))
        .loadData(
            Priority.HIGH,
            new DataFetcher.DataCallback<InputStream>() {
              @Override
              public void onDataReady(@Nullable InputStream data) {
                failCb.onDataReady(data);
                failLatch.countDown();
              }

              @Override
              public void onLoadFailed(@NonNull Exception e) {
                errorRef.set(e);
                failCb.onLoadFailed(e);
                failLatch.countDown();
              }
            });

    assertThat(failLatch.await(5, TimeUnit.SECONDS)).isTrue();
    verify(failCb).onLoadFailed(any(VolleyError.class));
    assertThat(errorRef.get()).isInstanceOf(NoConnectionError.class);
    assertThat(errorRef.get().getCause()).isInstanceOf(ProtocolException.class);
  }

  @Test
  public void executeRequest_proxyAuthorizationAndAllSensitiveHeaders_strippedOnSetRequestProperty()
      throws Exception {
    MockWebServer origin = startServer();
    MockWebServer thirdParty = startServer();

    origin.enqueue(new MockResponse().setResponseCode(302).setHeader("Location", "/same-hop"));
    origin.enqueue(
        new MockResponse()
            .setResponseCode(302)
            .setHeader("Location", thirdParty.url("/cross-hop").toString()));
    thirdParty.enqueue(
        new MockResponse()
            .setResponseCode(302)
            .setHeader("Location", origin.url("/back-to-origin").toString()));
    origin.enqueue(new MockResponse().setResponseCode(200).setBody("verified"));

    final List<Map<String, String>> recordedHopHeaders = new ArrayList<>();
    RedirectSafeHurlStack stack =
        new RedirectSafeHurlStack() {
          @Override
          protected HttpURLConnection createConnection(URL url) throws IOException {
            Map<String, String> hopHeaders = new HashMap<>();
            recordedHopHeaders.add(hopHeaders);
            return new RecordingHttpURLConnection(super.createConnection(url), hopHeaders);
          }
        };

    Map<String, String> headers = new HashMap<>();
    headers.put("Authorization", "Bearer a");
    headers.put("Proxy-Authorization", "Basic p");
    headers.put("Cookie", "sid=1");
    headers.put("Cookie2", "sid2=2");
    headers.put("X-Public", "keep");

    HttpResponse response =
        stack.executeRequest(
            newGetRequest(origin.url("/start").toString(), headers), Collections.emptyMap());
    assertThat(readUtf8AndClose(response.getContent())).isEqualTo("verified");
    assertThat(recordedHopHeaders).hasSize(4);

    // Hop 0 (origin /start) and Hop 1 (same-origin /same-hop) receive all sensitive headers.
    for (int hop = 0; hop < 2; hop++) {
      Map<String, String> hopMap = recordedHopHeaders.get(hop);
      assertThat(hopMap).containsEntry("Authorization", "Bearer a");
      assertThat(hopMap).containsEntry("Proxy-Authorization", "Basic p");
      assertThat(hopMap).containsEntry("Cookie", "sid=1");
      assertThat(hopMap).containsEntry("Cookie2", "sid2=2");
      assertThat(hopMap).containsEntry("X-Public", "keep");
    }

    // Hop 2 (cross-origin /cross-hop) and Hop 3 (bounce back to origin) strip all 4 headers.
    for (int hop = 2; hop < 4; hop++) {
      Map<String, String> hopMap = recordedHopHeaders.get(hop);
      assertThat(hopMap).doesNotContainKey("Authorization");
      assertThat(hopMap).doesNotContainKey("Proxy-Authorization");
      assertThat(hopMap).doesNotContainKey("Cookie");
      assertThat(hopMap).doesNotContainKey("Cookie2");
      assertThat(hopMap).containsEntry("X-Public", "keep");
    }
  }

  private static final class RecordingHttpURLConnection extends HttpURLConnection {
    private final HttpURLConnection delegate;
    private final Map<String, String> recordedHeaders;

    RecordingHttpURLConnection(
        HttpURLConnection delegate, Map<String, String> recordedHeaders) {
      super(delegate.getURL());
      this.delegate = delegate;
      this.recordedHeaders = recordedHeaders;
    }

    @Override
    public void setRequestProperty(String key, String value) {
      recordedHeaders.put(key, value);
      delegate.setRequestProperty(key, value);
    }

    @Override
    public void addRequestProperty(String key, String value) {
      recordedHeaders.put(key, value);
      delegate.addRequestProperty(key, value);
    }

    @Override
    public Map<String, List<String>> getRequestProperties() {
      return delegate.getRequestProperties();
    }

    @Override
    public void setInstanceFollowRedirects(boolean followRedirects) {
      delegate.setInstanceFollowRedirects(followRedirects);
    }

    @Override
    public boolean getInstanceFollowRedirects() {
      return delegate.getInstanceFollowRedirects();
    }

    @Override
    public void setConnectTimeout(int timeout) {
      delegate.setConnectTimeout(timeout);
    }

    @Override
    public void setReadTimeout(int timeout) {
      delegate.setReadTimeout(timeout);
    }

    @Override
    public void setUseCaches(boolean useCaches) {
      delegate.setUseCaches(useCaches);
    }

    @Override
    public void setDoInput(boolean doInput) {
      delegate.setDoInput(doInput);
    }

    @Override
    public void setDoOutput(boolean doOutput) {
      delegate.setDoOutput(doOutput);
    }

    @Override
    public void setRequestMethod(String method) throws ProtocolException {
      delegate.setRequestMethod(method);
    }

    @Override
    public String getRequestMethod() {
      return delegate.getRequestMethod();
    }

    @Override
    public int getResponseCode() throws IOException {
      return delegate.getResponseCode();
    }

    @Override
    public String getResponseMessage() throws IOException {
      return delegate.getResponseMessage();
    }

    @Override
    public String getHeaderField(String name) {
      return delegate.getHeaderField(name);
    }

    @Override
    public Map<String, List<String>> getHeaderFields() {
      return delegate.getHeaderFields();
    }

    @Override
    public int getContentLength() {
      return delegate.getContentLength();
    }

    @Override
    public InputStream getInputStream() throws IOException {
      return delegate.getInputStream();
    }

    @Override
    public InputStream getErrorStream() {
      return delegate.getErrorStream();
    }

    @Override
    public OutputStream getOutputStream() throws IOException {
      return delegate.getOutputStream();
    }

    @Override
    public void connect() throws IOException {
      delegate.connect();
    }

    @Override
    public void disconnect() {
      delegate.disconnect();
    }

    @Override
    public boolean usingProxy() {
      return delegate.usingProxy();
    }

    @Override
    public Permission getPermission() throws IOException {
      return delegate.getPermission();
    }
  }

  private static Request<byte[]> newGetRequest(String url, Map<String, String> headers) {
    return new Request<byte[]>(Request.Method.GET, url, null) {
      @Override
      public Map<String, String> getHeaders() throws AuthFailureError {
        return headers;
      }

      @Override
      protected Response<byte[]> parseNetworkResponse(NetworkResponse response) {
        return Response.success(response.data, null);
      }

      @Override
      protected void deliverResponse(byte[] response) {}
    };
  }

  private static Request<byte[]> newPostRequest(
      String url, Map<String, String> headers, byte[] body) {
    return new Request<byte[]>(Request.Method.POST, url, null) {
      @Override
      public Map<String, String> getHeaders() throws AuthFailureError {
        return headers;
      }

      @Override
      public byte[] getBody() {
        return body;
      }

      @Override
      public String getBodyContentType() {
        return "application/octet-stream";
      }

      @Override
      protected Response<byte[]> parseNetworkResponse(NetworkResponse response) {
        return Response.success(response.data, null);
      }

      @Override
      protected void deliverResponse(byte[] response) {}
    };
  }

  private static String readUtf8AndClose(@Nullable InputStream inputStream) throws IOException {
    if (inputStream == null) {
      return "";
    }
    try (InputStream stream = inputStream) {
      ByteArrayOutputStream output = new ByteArrayOutputStream();
      byte[] buffer = new byte[1024];
      int read;
      while ((read = stream.read(buffer)) != -1) {
        output.write(buffer, 0, read);
      }
      return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }
  }
}
