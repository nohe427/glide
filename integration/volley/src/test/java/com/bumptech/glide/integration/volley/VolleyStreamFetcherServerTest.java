package com.bumptech.glide.integration.volley;

import static com.bumptech.glide.testutil.TestUtil.assertStreamOf;
import static com.google.common.truth.Truth.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.os.Looper;
import android.os.SystemClock;
import androidx.test.core.app.ApplicationProvider;
import com.android.volley.ExecutorDelivery;
import com.android.volley.Network;
import com.android.volley.NetworkResponse;
import com.android.volley.Request;
import com.android.volley.RequestQueue;
import com.android.volley.Response;
import com.android.volley.VolleyError;
import com.android.volley.toolbox.BasicNetwork;
import com.android.volley.toolbox.DiskBasedCache;
import com.android.volley.toolbox.HurlStack;
import com.android.volley.toolbox.NoCache;
import com.android.volley.toolbox.Volley;
import com.bumptech.glide.Glide;
import com.bumptech.glide.Priority;
import com.bumptech.glide.Registry;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.Headers;
import com.bumptech.glide.load.model.LazyHeaderFactory;
import com.bumptech.glide.load.model.LazyHeaders;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.model.ModelLoaderFactory;
import com.bumptech.glide.load.model.MultiModelLoaderFactory;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowSystemClock;

/**
 * Tests {@link com.bumptech.glide.integration.volley.VolleyStreamFetcher} against server responses.
 */
@RunWith(RobolectricTestRunner.class)
@Config(
    manifest = Config.NONE,
    sdk = Config.OLDEST_SDK,
    shadows = VolleyStreamFetcherServerTest.FakeSystemClock.class)
public class VolleyStreamFetcherServerTest {
  private static final String DEFAULT_PATH = "/fakepath";

  @Rule public final TemporaryFolder tempFolder = new TemporaryFolder();

  @Mock private DataFetcher.DataCallback<InputStream> callback;

  private MockWebServer mockWebServer;
  private RequestQueue requestQueue;
  private ArgumentCaptor<InputStream> streamCaptor;
  private CountDownLatch waitForResponseLatch;

  @Before
  public void setUp() throws IOException {
    MockitoAnnotations.initMocks(this);

    waitForResponseLatch = new CountDownLatch(1);
    doAnswer(new CountDown()).when(callback).onDataReady(any(InputStream.class));
    doAnswer(new CountDown()).when(callback).onLoadFailed(any(Exception.class));
    requestQueue = Volley.newRequestQueue(ApplicationProvider.getApplicationContext());
    mockWebServer = new MockWebServer();
    mockWebServer.start();

    streamCaptor = ArgumentCaptor.forClass(InputStream.class);
  }

  @After
  public void tearDown() throws IOException {
    mockWebServer.shutdown();
    requestQueue.stop();
  }

  @Test
  public void returnsInputStreamOnStatusOk() throws Exception {
    String expected = "fakedata";
    mockWebServer.enqueue(new MockResponse().setBody(expected).setResponseCode(200));
    DataFetcher<InputStream> fetcher = getFetcher();
    fetcher.loadData(Priority.HIGH, callback);
    waitForResponseLatch.await();
    verify(callback).onDataReady(streamCaptor.capture());
    assertStreamOf(expected, streamCaptor.getValue());
  }

  @Test
  public void handlesRedirect301s() throws Exception {
    String expected = "fakedata";
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(301)
            .setHeader("Location", mockWebServer.url("/redirect").toString()));
    mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody(expected));
    getFetcher().loadData(Priority.LOW, callback);
    waitForResponseLatch.await();
    verify(callback).onDataReady(streamCaptor.capture());
    assertStreamOf(expected, streamCaptor.getValue());
  }

  @Test
  public void handlesRedirect302s() throws Exception {
    String expected = "fakedata";
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(302)
            .setHeader("Location", mockWebServer.url("/redirect").toString()));
    mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody(expected));
    getFetcher().loadData(Priority.LOW, callback);
    waitForResponseLatch.await();
    verify(callback).onDataReady(streamCaptor.capture());
    assertStreamOf(expected, streamCaptor.getValue());
  }

  @Test
  public void handlesUpToFiveRedirects() throws Exception {
    int numRedirects = 4;
    String expected = "redirectedData";
    String redirectBase = "/redirect";
    for (int i = 0; i < numRedirects; i++) {
      mockWebServer.enqueue(
          new MockResponse()
              .setResponseCode(301)
              .setHeader("Location", mockWebServer.url(redirectBase + i).toString()));
    }
    mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody(expected));

    getFetcher().loadData(Priority.NORMAL, callback);
    waitForResponseLatch.await();
    verify(callback).onDataReady(streamCaptor.capture());
    assertStreamOf(expected, streamCaptor.getValue());

    assertThat(mockWebServer.takeRequest().getPath()).contains(DEFAULT_PATH);
    for (int i = 0; i < numRedirects; i++) {
      assertThat(mockWebServer.takeRequest().getPath()).contains(redirectBase + i);
    }
  }

  @Test
  public void callsLoadFailedIfRedirectLocationIsEmpty() throws Exception {
    for (int i = 0; i < 2; i++) {
      mockWebServer.enqueue(new MockResponse().setResponseCode(301));
    }

    getFetcher().loadData(Priority.NORMAL, callback);
    waitForResponseLatch.await();
    verify(callback).onLoadFailed(isA(VolleyError.class));
  }

  @Test
  public void callsLoadFailedIfStatusCodeIsNegativeOne() throws Exception {
    mockWebServer.enqueue(new MockResponse().setResponseCode(-1));
    getFetcher().loadData(Priority.LOW, callback);
    waitForResponseLatch.await();
    verify(callback).onLoadFailed(isA(VolleyError.class));
  }

  @Test
  public void callsLoadFailedAfterTooManyRedirects() throws Exception {
    for (int i = 0; i < 20; i++) {
      mockWebServer.enqueue(
          new MockResponse()
              .setResponseCode(301)
              .setHeader("Location", mockWebServer.url("/redirect" + i).toString()));
    }
    getFetcher().loadData(Priority.NORMAL, callback);
    waitForResponseLatch.await();
    verify(callback).onLoadFailed(isA(VolleyError.class));
  }

  @Test
  public void callsLoadFailedIfStatusCodeIs500() throws Exception {
    mockWebServer.enqueue(new MockResponse().setResponseCode(500).setBody("error"));
    getFetcher().loadData(Priority.NORMAL, callback);
    waitForResponseLatch.await();
    verify(callback).onLoadFailed(isA(VolleyError.class));
  }

  @Test
  public void callsLoadFailedIfStatusCodeIs400() throws Exception {
    mockWebServer.enqueue(new MockResponse().setResponseCode(400).setBody("error"));
    getFetcher().loadData(Priority.LOW, callback);
    waitForResponseLatch.await();
    verify(callback).onLoadFailed(isA(VolleyError.class));
  }

  @Test
  public void appliesHeadersInGlideUrl() throws Exception {
    mockWebServer.enqueue(new MockResponse().setResponseCode(200));
    String headerField = "field";
    String headerValue = "value";
    Map<String, String> headersMap = new HashMap<>();
    headersMap.put(headerField, headerValue);
    Headers headers = mock(Headers.class);
    when(headers.getHeaders()).thenReturn(headersMap);

    getFetcher(headers).loadData(Priority.HIGH, callback);
    waitForResponseLatch.await();

    assertThat(mockWebServer.takeRequest().getHeader(headerField)).isEqualTo(headerValue);
  }

  @Test
  public void defaultGlideRequest_disablesVolleyCacheAndDoesNotWriteDiskCache() throws Exception {
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(200)
            .setHeader("Cache-Control", "max-age=0, stale-while-revalidate=60")
            .setBody("first"));
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(200)
            .setHeader("Cache-Control", "max-age=0, stale-while-revalidate=60")
            .setBody("second"));

    URL url = mockWebServer.url(DEFAULT_PATH).url();
    GlideUrl glideUrl = new GlideUrl(url.toString(), Headers.DEFAULT);

    CountDownLatch firstFinished = new CountDownLatch(1);
    RequestQueue.RequestFinishedListener<byte[]> firstListener =
        request -> firstFinished.countDown();
    requestQueue.addRequestFinishedListener(firstListener);
    getFetcher().loadData(Priority.HIGH, callback);
    assertThat(waitForResponseLatch.await(5, TimeUnit.SECONDS)).isTrue();
    awaitDelivery(firstFinished);
    requestQueue.removeRequestFinishedListener(firstListener);

    verify(callback).onDataReady(streamCaptor.capture());
    assertStreamOf("first", streamCaptor.getValue());
    assertThat(requestQueue.getCache().get(glideUrl.toStringUrl())).isNull();

    @SuppressWarnings("unchecked")
    DataFetcher.DataCallback<InputStream> secondCallback = mock(DataFetcher.DataCallback.class);
    CountDownLatch secondLatch = new CountDownLatch(1);
    doAnswer(
            invocation -> {
              secondLatch.countDown();
              return null;
            })
        .when(secondCallback)
        .onDataReady(any(InputStream.class));

    CountDownLatch secondFinished = new CountDownLatch(1);
    RequestQueue.RequestFinishedListener<byte[]> secondListener =
        request -> secondFinished.countDown();
    requestQueue.addRequestFinishedListener(secondListener);
    new VolleyStreamFetcher(requestQueue, glideUrl).loadData(Priority.HIGH, secondCallback);
    assertThat(secondLatch.await(5, TimeUnit.SECONDS)).isTrue();
    awaitDelivery(secondFinished);
    requestQueue.removeRequestFinishedListener(secondListener);

    ArgumentCaptor<InputStream> secondCaptor = ArgumentCaptor.forClass(InputStream.class);
    verify(secondCallback, times(1)).onDataReady(secondCaptor.capture());
    verify(secondCallback, never()).onLoadFailed(any(Exception.class));
    assertStreamOf("second", secondCaptor.getValue());
    assertThat(requestQueue.getCache().get(glideUrl.toStringUrl())).isNull();
    assertThat(mockWebServer.getRequestCount()).isEqualTo(2);
  }

  @Test
  public void defaultGlideRequest_doesNotServeCrossHeaderResponsesFromVolleyCache()
      throws Exception {
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(200)
            .setHeader("Cache-Control", "public, max-age=3600")
            .setBody("user-a-secret"));
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(200)
            .setHeader("Cache-Control", "public, max-age=3600")
            .setBody("user-b-secret"));

    Headers headersA = new LazyHeaders.Builder().addHeader("Authorization", "Bearer A").build();
    Headers headersB = new LazyHeaders.Builder().addHeader("Authorization", "Bearer B").build();

    CountDownLatch firstFinished = new CountDownLatch(1);
    RequestQueue.RequestFinishedListener<byte[]> listener =
        request -> firstFinished.countDown();
    requestQueue.addRequestFinishedListener(listener);
    getFetcher(headersA).loadData(Priority.HIGH, callback);
    assertThat(waitForResponseLatch.await(5, TimeUnit.SECONDS)).isTrue();
    awaitDelivery(firstFinished);
    requestQueue.removeRequestFinishedListener(listener);

    verify(callback).onDataReady(streamCaptor.capture());
    assertStreamOf("user-a-secret", streamCaptor.getValue());

    @SuppressWarnings("unchecked")
    DataFetcher.DataCallback<InputStream> callbackB = mock(DataFetcher.DataCallback.class);
    CountDownLatch latchB = new CountDownLatch(1);
    doAnswer(
            invocation -> {
              latchB.countDown();
              return null;
            })
        .when(callbackB)
        .onDataReady(any(InputStream.class));

    getFetcher(headersB).loadData(Priority.HIGH, callbackB);
    assertThat(latchB.await(5, TimeUnit.SECONDS)).isTrue();

    ArgumentCaptor<InputStream> captorB = ArgumentCaptor.forClass(InputStream.class);
    verify(callbackB).onDataReady(captorB.capture());
    assertStreamOf("user-b-secret", captorB.getValue());
    assertThat(mockWebServer.takeRequest().getHeader("Authorization")).isEqualTo("Bearer A");
    assertThat(mockWebServer.takeRequest().getHeader("Authorization")).isEqualTo("Bearer B");
  }

  @Test
  public void glideRequest_withCachingReEnabled_isolatesCacheEntriesByHeaders() throws Exception {
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(200)
            .setHeader("Cache-Control", "public, max-age=3600")
            .setBody("cached-a"));
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(200)
            .setHeader("Cache-Control", "public, max-age=3600")
            .setBody("cached-b"));

    DiskBasedCache diskCache = new DiskBasedCache(tempFolder.newFolder("volley-header-cache"));
    RequestQueue cachingQueue = newCachingRequestQueue(diskCache);
    cachingQueue.start();
    try {
      URL url = mockWebServer.url(DEFAULT_PATH).url();
      VolleyRequestFactory cachingFactory = newCachingRequestFactory();

      Headers headersA = new LazyHeaders.Builder().addHeader("Authorization", "Bearer A").build();
      Headers headersB = new LazyHeaders.Builder().addHeader("Authorization", "Bearer B").build();

      CountDownLatch finishedA = new CountDownLatch(1);
      RequestQueue.RequestFinishedListener<byte[]> listenerA =
          request -> finishedA.countDown();
      cachingQueue.addRequestFinishedListener(listenerA);
      new VolleyStreamFetcher(cachingQueue, new GlideUrl(url.toString(), headersA), cachingFactory)
          .loadData(Priority.HIGH, callback);
      assertThat(waitForResponseLatch.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(finishedA.await(5, TimeUnit.SECONDS)).isTrue();
      cachingQueue.removeRequestFinishedListener(listenerA);
      verify(callback).onDataReady(streamCaptor.capture());
      assertStreamOf("cached-a", streamCaptor.getValue());

      @SuppressWarnings("unchecked")
      DataFetcher.DataCallback<InputStream> callbackB = mock(DataFetcher.DataCallback.class);
      CountDownLatch latchB = new CountDownLatch(1);
      doAnswer(
              invocation -> {
                latchB.countDown();
                return null;
              })
          .when(callbackB)
          .onDataReady(any(InputStream.class));
      CountDownLatch finishedB = new CountDownLatch(1);
      cachingQueue.addRequestFinishedListener(request -> finishedB.countDown());
      new VolleyStreamFetcher(cachingQueue, new GlideUrl(url.toString(), headersB), cachingFactory)
          .loadData(Priority.HIGH, callbackB);
      assertThat(latchB.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(finishedB.await(5, TimeUnit.SECONDS)).isTrue();

      ArgumentCaptor<InputStream> captorB = ArgumentCaptor.forClass(InputStream.class);
      verify(callbackB, times(1)).onDataReady(captorB.capture());
      assertStreamOf("cached-b", captorB.getValue());
      assertThat(mockWebServer.getRequestCount()).isEqualTo(2);
    } finally {
      cachingQueue.stop();
    }
  }

  @Test
  public void glideRequest_withCachingReEnabled_invokesCallbackOnceOnSoftTtlRefreshSuccess()
      throws Exception {
    verifySoftTtlSingleCallback(
        new MockResponse().setResponseCode(200).setBody("fresh-data"), "stale-data");
  }

  @Test
  public void glideRequest_withCachingReEnabled_invokesCallbackOnceOnSoftTtlRefreshFailure()
      throws Exception {
    verifySoftTtlSingleCallback(
        new MockResponse().setResponseCode(500).setBody("server-error"), "stale-data");
  }

  @Test
  public void glideRequest_getCacheKey_incorporatesHeadersDeterministically() {
    String url = "https://example.com/image.png";
    VolleyStreamFetcher.GlideRequest emptyHeadersReq =
        new VolleyStreamFetcher.GlideRequest(
            url, callback, Request.Priority.NORMAL, Collections.<String, String>emptyMap());
    VolleyStreamFetcher.GlideRequest nullHeadersReq =
        new VolleyStreamFetcher.GlideRequest(url, callback, Request.Priority.NORMAL, null);
    assertThat(emptyHeadersReq.getCacheKey()).isEqualTo(url);
    assertThat(nullHeadersReq.getCacheKey()).isEqualTo(url);

    VolleyStreamFetcher.GlideRequest userAReq =
        new VolleyStreamFetcher.GlideRequest(
            url,
            callback,
            Request.Priority.NORMAL,
            Collections.singletonMap("Authorization", "Bearer token-a"));
    VolleyStreamFetcher.GlideRequest userBReq =
        new VolleyStreamFetcher.GlideRequest(
            url,
            callback,
            Request.Priority.NORMAL,
            Collections.singletonMap("Authorization", "Bearer token-b"));
    assertThat(userAReq.getCacheKey()).isNotEqualTo(url);
    assertThat(userAReq.getCacheKey()).isNotEqualTo(userBReq.getCacheKey());

    Map<String, String> orderOne = new LinkedHashMap<>();
    orderOne.put("Authorization", "Bearer X");
    orderOne.put("Cookie", "sid=123");
    Map<String, String> orderTwo = new LinkedHashMap<>();
    orderTwo.put("Cookie", "sid=123");
    orderTwo.put("Authorization", "Bearer X");
    VolleyStreamFetcher.GlideRequest reqOrderOne =
        new VolleyStreamFetcher.GlideRequest(url, callback, Request.Priority.NORMAL, orderOne);
    VolleyStreamFetcher.GlideRequest reqOrderTwo =
        new VolleyStreamFetcher.GlideRequest(url, callback, Request.Priority.NORMAL, orderTwo);
    assertThat(reqOrderOne.getCacheKey()).isEqualTo(reqOrderTwo.getCacheKey());

    VolleyStreamFetcher.GlideRequest boundaryOne =
        new VolleyStreamFetcher.GlideRequest(
            url, callback, Request.Priority.NORMAL, Collections.singletonMap("a", "bc"));
    VolleyStreamFetcher.GlideRequest boundaryTwo =
        new VolleyStreamFetcher.GlideRequest(
            url, callback, Request.Priority.NORMAL, Collections.singletonMap("ab", "c"));
    assertThat(boundaryOne.getCacheKey()).isNotEqualTo(boundaryTwo.getCacheKey());
  }

  @Test
  public void glideRequest_enforcesOneShotCallbackAndCancellationGuards() throws Exception {
    byte[] payload = "payload".getBytes(StandardCharsets.UTF_8);
    Map<String, String> responseHeaders =
        Collections.singletonMap("Cache-Control", "max-age=60, stale-while-revalidate=60");
    NetworkResponse networkResponse =
        new NetworkResponse(
            200, payload, /* notModified= */ false, 0L, Collections.emptyList());
    NetworkResponse cacheableResponse =
        new NetworkResponse(
            200, payload, responseHeaders, /* notModified= */ false, /* networkTimeMs= */ 0L);

    VolleyStreamFetcher.GlideRequest reqSuccessThenDup =
        new VolleyStreamFetcher.GlideRequest(
            "https://example.com/1", callback, Request.Priority.NORMAL);
    Response<byte[]> parsedDefault = reqSuccessThenDup.parseNetworkResponse(cacheableResponse);
    assertThat(parsedDefault.cacheEntry).isNull();
    reqSuccessThenDup.parseNetworkResponse(networkResponse);
    reqSuccessThenDup.parseNetworkError(new VolleyError("late-error"));

    verify(callback, times(1)).onDataReady(streamCaptor.capture());
    verify(callback, never()).onLoadFailed(any(Exception.class));
    assertStreamOf("payload", streamCaptor.getValue());

    @SuppressWarnings("unchecked")
    DataFetcher.DataCallback<InputStream> errorFirstCallback = mock(DataFetcher.DataCallback.class);
    VolleyStreamFetcher.GlideRequest reqErrorThenSuccess =
        new VolleyStreamFetcher.GlideRequest(
            "https://example.com/2", errorFirstCallback, Request.Priority.NORMAL);
    reqErrorThenSuccess.setShouldCache(true);
    reqErrorThenSuccess.parseNetworkError(new VolleyError("boom"));
    Response<byte[]> parsedCached = reqErrorThenSuccess.parseNetworkResponse(cacheableResponse);
    assertThat(parsedCached.cacheEntry).isNotNull();

    verify(errorFirstCallback, times(1)).onLoadFailed(isA(VolleyError.class));
    verify(errorFirstCallback, never()).onDataReady(any(InputStream.class));

    @SuppressWarnings("unchecked")
    DataFetcher.DataCallback<InputStream> canceledCallback = mock(DataFetcher.DataCallback.class);
    VolleyStreamFetcher.GlideRequest canceledReq =
        new VolleyStreamFetcher.GlideRequest(
            "https://example.com/3", canceledCallback, Request.Priority.NORMAL);
    canceledReq.cancel();
    canceledReq.parseNetworkResponse(networkResponse);
    canceledReq.parseNetworkError(new VolleyError("after-cancel"));
    verifyNoMoreInteractions(canceledCallback);
  }

  @Test
  public void glideRequest_concurrentCallbacksDeliverAtMostOnce() throws Exception {
    byte[] payload = "concurrent".getBytes(StandardCharsets.UTF_8);
    NetworkResponse networkResponse =
        new NetworkResponse(
            200, payload, /* notModified= */ false, 0L, Collections.emptyList());

    for (int iter = 0; iter < 50; iter++) {
      AtomicInteger callbackCount = new AtomicInteger();
      DataFetcher.DataCallback<InputStream> countingCallback =
          new DataFetcher.DataCallback<InputStream>() {
            @Override
            public void onDataReady(InputStream data) {
              callbackCount.incrementAndGet();
            }

            @Override
            public void onLoadFailed(Exception e) {
              callbackCount.incrementAndGet();
            }
          };
      VolleyStreamFetcher.GlideRequest req =
          new VolleyStreamFetcher.GlideRequest(
              "https://example.com/race", countingCallback, Request.Priority.NORMAL);

      CountDownLatch startGate = new CountDownLatch(1);
      CountDownLatch doneGate = new CountDownLatch(2);
      Thread t1 =
          new Thread(
              () -> {
                try {
                  startGate.await();
                  req.parseNetworkResponse(networkResponse);
                } catch (InterruptedException ignored) {
                  Thread.currentThread().interrupt();
                } finally {
                  doneGate.countDown();
                }
              });
      Thread t2 =
          new Thread(
              () -> {
                try {
                  startGate.await();
                  req.parseNetworkError(new VolleyError("race"));
                } catch (InterruptedException ignored) {
                  Thread.currentThread().interrupt();
                } finally {
                  doneGate.countDown();
                }
              });
      t1.start();
      t2.start();
      startGate.countDown();
      assertThat(doneGate.await(5, TimeUnit.SECONDS)).isTrue();
      t1.join(1000);
      t2.join(1000);
      assertThat(callbackCount.get()).isEqualTo(1);
    }
  }

  @Test
  public void loadData_invalidUrl_callsLoadFailedViaDeliverError() throws Exception {
    GlideUrl invalidUrl = new GlideUrl("not-a-valid-url");
    new VolleyStreamFetcher(requestQueue, invalidUrl).loadData(Priority.NORMAL, callback);

    awaitDelivery(waitForResponseLatch);

    ArgumentCaptor<Exception> errorCaptor = ArgumentCaptor.forClass(Exception.class);
    verify(callback, times(1)).onLoadFailed(errorCaptor.capture());
    verify(callback, never()).onDataReady(any(InputStream.class));
    assertThat(errorCaptor.getValue()).isInstanceOf(VolleyError.class);
    assertThat(errorCaptor.getValue().getCause()).isInstanceOf(RuntimeException.class);
  }

  @Test
  public void loadData_nonVolleyErrorRuntimeException_callsLoadFailedViaDeliverError()
      throws Exception {
    Network failingNetwork =
        request -> {
          throw new IllegalArgumentException("bad header");
        };
    RequestQueue customQueue =
        new RequestQueue(
            new NoCache(),
            failingNetwork,
            /* threadPoolSize= */ 1,
            new ExecutorDelivery(Runnable::run));
    customQueue.start();
    try {
      GlideUrl url = new GlideUrl("https://example.com/image.png");
      new VolleyStreamFetcher(customQueue, url).loadData(Priority.HIGH, callback);

      assertThat(waitForResponseLatch.await(5, TimeUnit.SECONDS)).isTrue();
      ArgumentCaptor<Exception> errorCaptor = ArgumentCaptor.forClass(Exception.class);
      verify(callback, times(1)).onLoadFailed(errorCaptor.capture());
      verify(callback, never()).onDataReady(any(InputStream.class));
      assertThat(errorCaptor.getValue()).isInstanceOf(VolleyError.class);
      assertThat(errorCaptor.getValue().getCause()).isInstanceOf(IllegalArgumentException.class);
    } finally {
      customQueue.stop();
    }
  }

  @Test
  public void glideRequest_withCachingReEnabled_deliversCoalescedCacheMisses() throws Exception {
    CountDownLatch firstInFlight = new CountDownLatch(1);
    CountDownLatch allowFirstResponse = new CountDownLatch(1);
    mockWebServer.setDispatcher(
        new Dispatcher() {
          @Override
          public MockResponse dispatch(RecordedRequest request) throws InterruptedException {
            firstInFlight.countDown();
            if (!allowFirstResponse.await(5, TimeUnit.SECONDS)) {
              return new MockResponse().setResponseCode(500);
            }
            return new MockResponse()
                .setResponseCode(200)
                .setHeader("Cache-Control", "public, max-age=3600")
                .setBody("coalesced-payload");
          }
        });

    DiskBasedCache diskCache = new DiskBasedCache(tempFolder.newFolder("volley-coalesce-cache"));
    RequestQueue cachingQueue = newCachingRequestQueue(diskCache);
    cachingQueue.start();
    try {
      URL url = mockWebServer.url(DEFAULT_PATH).url();
      GlideUrl glideUrl = new GlideUrl(url.toString(), Headers.DEFAULT);

      CountDownLatch secondParked = new CountDownLatch(1);
      AtomicReference<Request<byte[]>> secondRequestRef = new AtomicReference<>();
      RequestQueue.RequestEventListener eventListener =
          (request, event) -> {
            if (request == secondRequestRef.get()
                && event == RequestQueue.RequestEvent.REQUEST_CACHE_LOOKUP_FINISHED) {
              secondParked.countDown();
            }
          };
      cachingQueue.addRequestEventListener(eventListener);

      CountDownLatch bothFinished = new CountDownLatch(2);
      cachingQueue.addRequestFinishedListener(request -> bothFinished.countDown());

      new VolleyStreamFetcher(cachingQueue, glideUrl, newCachingRequestFactory())
          .loadData(Priority.HIGH, callback);
      assertThat(firstInFlight.await(5, TimeUnit.SECONDS)).isTrue();

      @SuppressWarnings("unchecked")
      DataFetcher.DataCallback<InputStream> callback2 = mock(DataFetcher.DataCallback.class);
      CountDownLatch latch2 = new CountDownLatch(1);
      doAnswer(
              invocation -> {
                latch2.countDown();
                return null;
              })
          .when(callback2)
          .onDataReady(any(InputStream.class));
      VolleyRequestFactory secondFactory =
          (reqUrl, reqCallback, priority, headers) -> {
            VolleyStreamFetcher.GlideRequest request =
                new VolleyStreamFetcher.GlideRequest(reqUrl, reqCallback, priority, headers);
            request.setShouldCache(true);
            secondRequestRef.set(request);
            return request;
          };

      new VolleyStreamFetcher(cachingQueue, glideUrl, secondFactory)
          .loadData(Priority.HIGH, callback2);
      assertThat(secondParked.await(5, TimeUnit.SECONDS)).isTrue();
      cachingQueue.removeRequestEventListener(eventListener);

      allowFirstResponse.countDown();

      assertThat(waitForResponseLatch.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(latch2.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(bothFinished.await(5, TimeUnit.SECONDS)).isTrue();

      verify(callback, times(1)).onDataReady(streamCaptor.capture());
      verify(callback, never()).onLoadFailed(any(Exception.class));
      assertStreamOf("coalesced-payload", streamCaptor.getValue());

      ArgumentCaptor<InputStream> secondCaptor = ArgumentCaptor.forClass(InputStream.class);
      verify(callback2, times(1)).onDataReady(secondCaptor.capture());
      verify(callback2, never()).onLoadFailed(any(Exception.class));
      assertStreamOf("coalesced-payload", secondCaptor.getValue());

      assertThat(mockWebServer.getRequestCount()).isEqualTo(1);
    } finally {
      cachingQueue.stop();
    }
  }

  @Test
  public void glideRequest_deliverResponseAndDeliverError_handleNullsOneShotAndCancellation()
      throws Exception {
    byte[] payload = "delivered".getBytes(StandardCharsets.UTF_8);

    VolleyStreamFetcher.GlideRequest deliverReq =
        new VolleyStreamFetcher.GlideRequest(
            "https://example.com/deliver", callback, Request.Priority.NORMAL);
    deliverReq.deliverResponse(payload);
    deliverReq.deliverResponse(payload);
    deliverReq.deliverError(new VolleyError("late-error"));

    verify(callback, times(1)).onDataReady(streamCaptor.capture());
    verify(callback, never()).onLoadFailed(any(Exception.class));
    assertStreamOf("delivered", streamCaptor.getValue());

    @SuppressWarnings("unchecked")
    DataFetcher.DataCallback<InputStream> nullDeliverCallback =
        mock(DataFetcher.DataCallback.class);
    VolleyStreamFetcher.GlideRequest nullDeliverReq =
        new VolleyStreamFetcher.GlideRequest(
            "https://example.com/null-deliver", nullDeliverCallback, Request.Priority.NORMAL);
    nullDeliverReq.deliverResponse(null);
    nullDeliverReq.deliverResponse(payload);

    verify(nullDeliverCallback, times(1)).onLoadFailed(isA(VolleyError.class));
    verify(nullDeliverCallback, never()).onDataReady(any(InputStream.class));

    @SuppressWarnings("unchecked")
    DataFetcher.DataCallback<InputStream> nullParseCallback = mock(DataFetcher.DataCallback.class);
    VolleyStreamFetcher.GlideRequest nullParseReq =
        new VolleyStreamFetcher.GlideRequest(
            "https://example.com/null-parse", nullParseCallback, Request.Priority.NORMAL);
    Response<byte[]> nullParsed =
        nullParseReq.parseNetworkResponse(
            new NetworkResponse(304, null, /* notModified= */ false, 0L, Collections.emptyList()));
    assertThat(nullParsed.isSuccess()).isFalse();
    nullParseReq.deliverError(new VolleyError("after-null-parse"));

    verify(nullParseCallback, times(1)).onLoadFailed(isA(VolleyError.class));
    verify(nullParseCallback, never()).onDataReady(any(InputStream.class));

    @SuppressWarnings("unchecked")
    DataFetcher.DataCallback<InputStream> nullErrorCallback = mock(DataFetcher.DataCallback.class);
    VolleyStreamFetcher.GlideRequest nullErrorReq =
        new VolleyStreamFetcher.GlideRequest(
            "https://example.com/null-error", nullErrorCallback, Request.Priority.NORMAL);
    nullErrorReq.deliverError(null);
    nullErrorReq.deliverError(new VolleyError("dup"));
    nullErrorReq.deliverResponse(payload);

    verify(nullErrorCallback, times(1)).onLoadFailed(isA(VolleyError.class));
    verify(nullErrorCallback, never()).onDataReady(any(InputStream.class));

    @SuppressWarnings("unchecked")
    DataFetcher.DataCallback<InputStream> canceledCallback = mock(DataFetcher.DataCallback.class);
    VolleyStreamFetcher.GlideRequest canceledReq =
        new VolleyStreamFetcher.GlideRequest(
            "https://example.com/canceled", canceledCallback, Request.Priority.NORMAL);
    canceledReq.cancel();
    canceledReq.deliverResponse(payload);
    canceledReq.deliverError(new VolleyError("after-cancel"));
    verifyNoMoreInteractions(canceledCallback);
  }

  @Test
  public void cancel_beforeLoadData_skipsCreateAndEnqueue() {
    RequestQueue mockQueue = mock(RequestQueue.class);
    VolleyRequestFactory mockFactory = mock(VolleyRequestFactory.class);
    GlideUrl glideUrl = new GlideUrl(mockWebServer.url(DEFAULT_PATH).toString());
    VolleyStreamFetcher fetcher = new VolleyStreamFetcher(mockQueue, glideUrl, mockFactory);

    fetcher.cancel();
    fetcher.loadData(Priority.NORMAL, callback);

    verifyNoMoreInteractions(mockFactory);
    verifyNoMoreInteractions(mockQueue);
    verifyNoMoreInteractions(callback);
    assertThat(mockWebServer.getRequestCount()).isEqualTo(0);
  }

  @Test
  public void cancel_duringLazyHeaderBuild_skipsCreateAndEnqueue() throws Exception {
    RequestQueue mockQueue = mock(RequestQueue.class);
    VolleyRequestFactory mockFactory = mock(VolleyRequestFactory.class);
    CountDownLatch headerStarted = new CountDownLatch(1);
    CountDownLatch allowHeaderReturn = new CountDownLatch(1);
    Headers blockingHeaders =
        new LazyHeaders.Builder()
            .addHeader(
                "Authorization",
                new LazyHeaderFactory() {
                  @Override
                  public String buildHeader() {
                    headerStarted.countDown();
                    try {
                      allowHeaderReturn.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                      Thread.currentThread().interrupt();
                    }
                    return "Bearer token";
                  }
                })
            .build();
    GlideUrl glideUrl = new GlideUrl(mockWebServer.url(DEFAULT_PATH).toString(), blockingHeaders);
    VolleyStreamFetcher fetcher = new VolleyStreamFetcher(mockQueue, glideUrl, mockFactory);

    Thread loaderThread = new Thread(() -> fetcher.loadData(Priority.HIGH, callback));
    loaderThread.start();
    assertThat(headerStarted.await(5, TimeUnit.SECONDS)).isTrue();

    fetcher.cancel();
    allowHeaderReturn.countDown();
    loaderThread.join(5000);
    assertThat(loaderThread.isAlive()).isFalse();

    verifyNoMoreInteractions(mockFactory);
    verifyNoMoreInteractions(mockQueue);
    verifyNoMoreInteractions(callback);
    assertThat(mockWebServer.getRequestCount()).isEqualTo(0);
  }

  @Test
  public void cancel_duringRequestFactoryCreate_cancelsRequestAndSkipsEnqueue() throws Exception {
    RequestQueue mockQueue = mock(RequestQueue.class);
    CountDownLatch createStarted = new CountDownLatch(1);
    CountDownLatch allowCreateReturn = new CountDownLatch(1);
    AtomicReference<Request<byte[]>> createdRef = new AtomicReference<>();
    VolleyRequestFactory blockingFactory =
        (reqUrl, reqCallback, priority, headers) -> {
          createStarted.countDown();
          try {
            allowCreateReturn.await(5, TimeUnit.SECONDS);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          Request<byte[]> req =
              new VolleyStreamFetcher.GlideRequest(reqUrl, reqCallback, priority, headers);
          createdRef.set(req);
          return req;
        };
    GlideUrl glideUrl = new GlideUrl(mockWebServer.url(DEFAULT_PATH).toString());
    VolleyStreamFetcher fetcher = new VolleyStreamFetcher(mockQueue, glideUrl, blockingFactory);

    Thread loaderThread = new Thread(() -> fetcher.loadData(Priority.HIGH, callback));
    loaderThread.start();
    assertThat(createStarted.await(5, TimeUnit.SECONDS)).isTrue();

    fetcher.cancel();
    allowCreateReturn.countDown();
    loaderThread.join(5000);
    assertThat(loaderThread.isAlive()).isFalse();

    assertThat(createdRef.get()).isNotNull();
    assertThat(createdRef.get().isCanceled()).isTrue();
    verify(mockQueue, never()).add(any());
    verifyNoMoreInteractions(callback);
    assertThat(mockWebServer.getRequestCount()).isEqualTo(0);
  }

  @Test
  @SuppressWarnings("deprecation")
  public void volleyUrlLoaderContextFactory_crossOriginRedirect_stripsAllSensitiveHeaders()
      throws Exception {
    MockWebServer targetServer = new MockWebServer();
    targetServer.start();
    try {
      mockWebServer.enqueue(
          new MockResponse()
              .setResponseCode(302)
              .setHeader("Location", targetServer.url("/asset.png").toString()));
      targetServer.enqueue(new MockResponse().setResponseCode(200).setBody("target-ok"));

      LazyHeaders headers =
          new LazyHeaders.Builder()
              .setHeader("User-Agent", "GlideVolleyLoaderAgent")
              .addHeader("Authorization", "Bearer secret-auth")
              .addHeader("Proxy-Authorization", "Basic secret-proxy")
              .addHeader("Cookie", "session=secret-cookie")
              .addHeader("Cookie2", "old=secret-cookie2")
              .addHeader("X-Public", "keep-me")
              .build();
      GlideUrl glideUrl = new GlideUrl(mockWebServer.url("/origin.png").toString(), headers);

      Context context = ApplicationProvider.getApplicationContext();
      ModelLoader<GlideUrl, InputStream> loader =
          new VolleyUrlLoader.Factory(context).build(mock(MultiModelLoaderFactory.class));
      ModelLoader.LoadData<InputStream> loadData =
          loader.buildLoadData(glideUrl, 100, 100, new Options());
      assertThat(loadData).isNotNull();

      loadData.fetcher.loadData(Priority.HIGH, callback);
      awaitDelivery(waitForResponseLatch);

      verify(callback, times(1)).onDataReady(streamCaptor.capture());
      verify(callback, never()).onLoadFailed(any(Exception.class));
      assertStreamOf("target-ok", streamCaptor.getValue());

      RecordedRequest originReq = mockWebServer.takeRequest();
      assertThat(originReq.getHeader("Authorization")).isEqualTo("Bearer secret-auth");
      assertThat(originReq.getHeader("Cookie")).isEqualTo("session=secret-cookie");
      assertThat(originReq.getHeader("Cookie2")).isEqualTo("old=secret-cookie2");
      assertThat(originReq.getHeader("User-Agent")).isEqualTo("GlideVolleyLoaderAgent");
      assertThat(originReq.getHeader("X-Public")).isEqualTo("keep-me");

      RecordedRequest targetReq = targetServer.takeRequest();
      assertThat(targetReq.getHeader("Authorization")).isNull();
      assertThat(targetReq.getHeader("Proxy-Authorization")).isNull();
      assertThat(targetReq.getHeader("Cookie")).isNull();
      assertThat(targetReq.getHeader("Cookie2")).isNull();
      assertThat(targetReq.getHeader("User-Agent")).isEqualTo("GlideVolleyLoaderAgent");
      assertThat(targetReq.getHeader("X-Public")).isEqualTo("keep-me");
    } finally {
      targetServer.shutdown();
    }
  }

  @Test
  @SuppressWarnings("deprecation")
  public void volleyUrlLoaderContextFactory_sameOriginRedirect_retainsSensitiveHeaders()
      throws Exception {
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(302)
            .setHeader("Location", mockWebServer.url("/same-origin-final").toString()));
    mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("same-ok"));

    LazyHeaders headers =
        new LazyHeaders.Builder()
            .setHeader("User-Agent", "GlideSameOriginAgent")
            .addHeader("Authorization", "Bearer same-auth")
            .addHeader("Proxy-Authorization", "Basic same-proxy")
            .addHeader("Cookie", "sid=same-1")
            .addHeader("Cookie2", "sid2=same-2")
            .build();
    GlideUrl glideUrl = new GlideUrl(mockWebServer.url("/same-origin-start").toString(), headers);

    Context context = ApplicationProvider.getApplicationContext();
    ModelLoader<GlideUrl, InputStream> loader =
        new VolleyUrlLoader.Factory(context).build(mock(MultiModelLoaderFactory.class));
    ModelLoader.LoadData<InputStream> loadData =
        loader.buildLoadData(glideUrl, 100, 100, new Options());
    assertThat(loadData).isNotNull();

    loadData.fetcher.loadData(Priority.NORMAL, callback);
    awaitDelivery(waitForResponseLatch);

    verify(callback, times(1)).onDataReady(streamCaptor.capture());
    verify(callback, never()).onLoadFailed(any(Exception.class));
    assertStreamOf("same-ok", streamCaptor.getValue());

    for (int i = 0; i < 2; i++) {
      RecordedRequest req = mockWebServer.takeRequest();
      assertThat(req.getHeader("Authorization")).isEqualTo("Bearer same-auth");
      assertThat(req.getHeader("Cookie")).isEqualTo("sid=same-1");
      assertThat(req.getHeader("Cookie2")).isEqualTo("sid2=same-2");
      assertThat(req.getHeader("User-Agent")).isEqualTo("GlideSameOriginAgent");
    }
  }

  @Test
  @SuppressWarnings({"deprecation", "unchecked"})
  public void volleyGlideModules_registerRedirectSafeFactoryThatStripsCrossOriginHeaders()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    Glide glide = mock(Glide.class);
    Registry libraryRegistry = mock(Registry.class);
    Registry legacyRegistry = mock(Registry.class);

    new VolleyLibraryGlideModule().registerComponents(context, glide, libraryRegistry);
    new VolleyGlideModule().registerComponents(context, glide, legacyRegistry);

    ArgumentCaptor<ModelLoaderFactory<GlideUrl, InputStream>> libFactoryCaptor =
        ArgumentCaptor.forClass(ModelLoaderFactory.class);
    verify(libraryRegistry)
        .replace(eq(GlideUrl.class), eq(InputStream.class), libFactoryCaptor.capture());

    ArgumentCaptor<ModelLoaderFactory<GlideUrl, InputStream>> legacyFactoryCaptor =
        ArgumentCaptor.forClass(ModelLoaderFactory.class);
    verify(legacyRegistry)
        .replace(eq(GlideUrl.class), eq(InputStream.class), legacyFactoryCaptor.capture());

    assertThat(libFactoryCaptor.getValue()).isInstanceOf(VolleyUrlLoader.Factory.class);
    assertThat(legacyFactoryCaptor.getValue()).isInstanceOf(VolleyUrlLoader.Factory.class);

    MockWebServer targetServer = new MockWebServer();
    targetServer.start();
    try {
      mockWebServer.enqueue(
          new MockResponse()
              .setResponseCode(307)
              .setHeader("Location", targetServer.url("/from-module").toString()));
      targetServer.enqueue(new MockResponse().setResponseCode(200).setBody("module-ok"));

      LazyHeaders headers =
          new LazyHeaders.Builder()
              .addHeader("Cookie", "sid=module-secret")
              .addHeader("Cookie2", "sid2=module-secret2")
              .addHeader("Proxy-Authorization", "Basic module-proxy")
              .addHeader("Authorization", "Bearer module-auth")
              .addHeader("X-Keep", "kept")
              .build();
      GlideUrl glideUrl = new GlideUrl(mockWebServer.url("/module-start").toString(), headers);

      ModelLoader.LoadData<InputStream> loadData =
          libFactoryCaptor
              .getValue()
              .build(mock(MultiModelLoaderFactory.class))
              .buildLoadData(glideUrl, 100, 100, new Options());
      assertThat(loadData).isNotNull();

      loadData.fetcher.loadData(Priority.HIGH, callback);
      awaitDelivery(waitForResponseLatch);

      verify(callback).onDataReady(streamCaptor.capture());
      assertStreamOf("module-ok", streamCaptor.getValue());

      RecordedRequest targetReq = targetServer.takeRequest();
      assertThat(targetReq.getHeader("Cookie")).isNull();
      assertThat(targetReq.getHeader("Cookie2")).isNull();
      assertThat(targetReq.getHeader("Proxy-Authorization")).isNull();
      assertThat(targetReq.getHeader("Authorization")).isNull();
      assertThat(targetReq.getHeader("X-Keep")).isEqualTo("kept");
    } finally {
      targetServer.shutdown();
    }
  }

  @Test
  @SuppressWarnings("deprecation")
  public void volleyDefaultRequestQueue_crossOriginBounceBack_doesNotRestoreStrippedHeaders()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    RequestQueue defaultQueue = VolleyUrlLoader.Factory.newDefaultRequestQueue(context);
    MockWebServer thirdParty = new MockWebServer();
    thirdParty.start();
    try {
      mockWebServer.enqueue(
          new MockResponse()
              .setResponseCode(302)
              .setHeader("Location", thirdParty.url("/bounce").toString()));
      thirdParty.enqueue(
          new MockResponse()
              .setResponseCode(302)
              .setHeader("Location", mockWebServer.url("/final").toString()));
      mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("bounce-ok"));

      LazyHeaders headers =
          new LazyHeaders.Builder()
              .setHeader("User-Agent", "GlideBounceAgent")
              .addHeader("Authorization", "Bearer bounce-auth")
              .addHeader("Proxy-Authorization", "Basic bounce-proxy")
              .addHeader("Cookie", "sid=bounce-cookie")
              .addHeader("Cookie2", "sid2=bounce-cookie2")
              .build();
      GlideUrl glideUrl = new GlideUrl(mockWebServer.url("/bounce-start").toString(), headers);

      ModelLoader<GlideUrl, InputStream> loader =
          new VolleyUrlLoader.Factory(defaultQueue).build(mock(MultiModelLoaderFactory.class));
      ModelLoader.LoadData<InputStream> loadData =
          loader.buildLoadData(glideUrl, 100, 100, new Options());
      assertThat(loadData).isNotNull();

      loadData.fetcher.loadData(Priority.HIGH, callback);
      awaitDelivery(waitForResponseLatch);

      verify(callback).onDataReady(streamCaptor.capture());
      assertStreamOf("bounce-ok", streamCaptor.getValue());

      assertThat(mockWebServer.takeRequest().getHeader("Cookie")).isEqualTo("sid=bounce-cookie");

      RecordedRequest thirdPartyReq = thirdParty.takeRequest();
      assertThat(thirdPartyReq.getHeader("Authorization")).isNull();
      assertThat(thirdPartyReq.getHeader("Proxy-Authorization")).isNull();
      assertThat(thirdPartyReq.getHeader("Cookie")).isNull();
      assertThat(thirdPartyReq.getHeader("Cookie2")).isNull();

      RecordedRequest originSecondReq = mockWebServer.takeRequest();
      assertThat(originSecondReq.getHeader("Authorization")).isNull();
      assertThat(originSecondReq.getHeader("Proxy-Authorization")).isNull();
      assertThat(originSecondReq.getHeader("Cookie")).isNull();
      assertThat(originSecondReq.getHeader("Cookie2")).isNull();
      assertThat(originSecondReq.getHeader("User-Agent")).isEqualTo("GlideBounceAgent");
    } finally {
      thirdParty.shutdown();
      defaultQueue.stop();
    }
  }

  private void verifySoftTtlSingleCallback(MockResponse refreshResponse, String staleBody)
      throws Exception {
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(200)
            .setHeader("Cache-Control", "max-age=0, stale-while-revalidate=60")
            .setBody(staleBody));
    mockWebServer.enqueue(refreshResponse);

    DiskBasedCache diskCache = new DiskBasedCache(tempFolder.newFolder("volley-cache"));
    RequestQueue cachingQueue = newCachingRequestQueue(diskCache);
    cachingQueue.start();
    try {
      URL url = mockWebServer.url(DEFAULT_PATH).url();
      GlideUrl glideUrl = new GlideUrl(url.toString(), Headers.DEFAULT);
      VolleyRequestFactory cachingFactory = newCachingRequestFactory();

      CountDownLatch firstFinished = new CountDownLatch(1);
      RequestQueue.RequestFinishedListener<byte[]> listener =
          new RequestQueue.RequestFinishedListener<byte[]>() {
            @Override
            public void onRequestFinished(Request<byte[]> request) {
              firstFinished.countDown();
            }
          };
      cachingQueue.addRequestFinishedListener(listener);

      @SuppressWarnings("unchecked")
      DataFetcher.DataCallback<InputStream> warmCallback = mock(DataFetcher.DataCallback.class);
      new VolleyStreamFetcher(cachingQueue, glideUrl, cachingFactory)
          .loadData(Priority.NORMAL, warmCallback);
      assertThat(firstFinished.await(5, TimeUnit.SECONDS)).isTrue();
      cachingQueue.removeRequestFinishedListener(listener);

      com.android.volley.Cache.Entry entry = diskCache.get(glideUrl.toStringUrl());
      assertThat(entry).isNotNull();
      while (System.currentTimeMillis() <= entry.softTtl) {
        Thread.sleep(2);
      }

      CountDownLatch secondFinished = new CountDownLatch(1);
      RequestQueue.RequestFinishedListener<byte[]> secondListener =
          new RequestQueue.RequestFinishedListener<byte[]>() {
            @Override
            public void onRequestFinished(Request<byte[]> request) {
              secondFinished.countDown();
            }
          };
      cachingQueue.addRequestFinishedListener(secondListener);

      new VolleyStreamFetcher(cachingQueue, glideUrl, cachingFactory)
          .loadData(Priority.NORMAL, callback);
      assertThat(waitForResponseLatch.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(secondFinished.await(5, TimeUnit.SECONDS)).isTrue();

      verify(callback, times(1)).onDataReady(streamCaptor.capture());
      verify(callback, never()).onLoadFailed(any(Exception.class));
      assertStreamOf(staleBody, streamCaptor.getValue());
      assertThat(mockWebServer.getRequestCount()).isEqualTo(2);
    } finally {
      cachingQueue.stop();
    }
  }

  private static void awaitDelivery(CountDownLatch finishedLatch) throws InterruptedException {
    long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (!finishedLatch.await(1, TimeUnit.MILLISECONDS)) {
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      if (System.nanoTime() > deadlineNanos) {
        throw new AssertionError("Timed out waiting for Volley response delivery");
      }
    }
  }

  private static RequestQueue newCachingRequestQueue(DiskBasedCache diskCache) {
    return new RequestQueue(
        diskCache,
        new BasicNetwork(new HurlStack()),
        /* threadPoolSize= */ 1,
        new ExecutorDelivery(Runnable::run));
  }

  private static VolleyRequestFactory newCachingRequestFactory() {
    return (reqUrl, reqCallback, priority, headers) -> {
      VolleyStreamFetcher.GlideRequest request =
          new VolleyStreamFetcher.GlideRequest(reqUrl, reqCallback, priority, headers);
      request.setShouldCache(true);
      return request;
    };
  }

  private DataFetcher<InputStream> getFetcher() {
    return getFetcher(Headers.DEFAULT);
  }

  private DataFetcher<InputStream> getFetcher(Headers headers) {
    URL url = mockWebServer.url(DEFAULT_PATH).url();
    return new VolleyStreamFetcher(requestQueue, new GlideUrl(url.toString(), headers));
  }

  private class CountDown implements Answer<Void> {

    @Override
    public Void answer(InvocationOnMock invocation) throws Throwable {
      waitForResponseLatch.countDown();
      return null;
    }
  }

  /** A shadow clock that doesn't rely on running on an Android thread with a Looper. */
  @Implements(SystemClock.class)
  public static class FakeSystemClock extends ShadowSystemClock {

    // Used by Shadow.
    @SuppressWarnings("unused")
    @Implementation
    public static long elapsedRealtime() {
      // The default is to return something using the main looper, which doesn't exist on
      // Volley's threads.
      return System.currentTimeMillis();
    }
  }
}
