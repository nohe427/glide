package com.bumptech.glide.integration.cronet;

import static com.google.common.truth.Truth.assertThat;
import static com.google.common.util.concurrent.Uninterruptibles.awaitUninterruptibly;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bumptech.glide.Priority;
import com.bumptech.glide.integration.cronet.ChromiumUrlLoader.Options;
import com.bumptech.glide.load.HttpException;
import com.bumptech.glide.load.data.DataFetcher.DataCallback;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.load.engine.executor.GlideExecutor.UncaughtThrowableStrategy;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.LazyHeaders;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.model.MultiModelLoaderFactory;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.AbstractMap.SimpleImmutableEntry;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import org.chromium.net.CronetEngine;
import org.chromium.net.UrlRequest;
import org.chromium.net.UrlRequest.Callback;
import org.chromium.net.UrlResponseInfo;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.robolectric.RobolectricTestRunner;

/** Regression tests for {@link ChromiumRequestSerializer} lifecycle, redirects, and status codes. */
@RunWith(RobolectricTestRunner.class)
public final class ChromiumRequestSerializerTest {

  private static final ByteBufferParser<ByteBuffer> IDENTITY_PARSER =
      new ByteBufferParser<ByteBuffer>() {
        @Override
        public ByteBuffer parse(ByteBuffer byteBuffer) {
          return byteBuffer;
        }

        @Override
        public Class<ByteBuffer> getDataClass() {
          return ByteBuffer.class;
        }
      };

  private CronetRequestFactory requestFactory;
  private UrlRequest.Builder requestBuilder;
  private UrlRequest firstRequest;
  private UrlRequest secondRequest;
  private GlideExecutor executor;

  @Before
  public void setUp() {
    requestFactory = mock(CronetRequestFactory.class);
    requestBuilder = mock(UrlRequest.Builder.class);
    firstRequest = mock(UrlRequest.class);
    secondRequest = mock(UrlRequest.class);
    executor =
        GlideExecutor.newSourceBuilder()
            .setThreadCount(1)
            .setName("cronet-test")
            .setUncaughtThrowableStrategy(UncaughtThrowableStrategy.THROW)
            .build();
    when(requestBuilder.build()).thenReturn(firstRequest, secondRequest);
  }

  @After
  public void tearDown() {
    executor.shutdownNow();
  }

  @Test
  public void startRequest_whenNewRequestThrows_cleansUpJobsAndAllowsSubsequentRequest()
      throws Exception {
    ChromiumRequestSerializer serializer =
        new ChromiumRequestSerializer(requestFactory, /* dataLogger= */ null, executor);
    GlideUrl url = new GlideUrl("https://example.com/bad");
    IllegalArgumentException failure = new IllegalArgumentException("invalid url");

    when(requestFactory.newRequest(eq(url.toStringUrl()), anyInt(), anyMap(), any(Callback.class)))
        .thenThrow(failure)
        .thenReturn(requestBuilder);

    @SuppressWarnings("unchecked")
    DataCallback<ByteBuffer> firstCallback = mock(DataCallback.class);
    new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, url)
        .loadData(Priority.HIGH, firstCallback);
    verify(firstCallback).onLoadFailed(failure);

    @SuppressWarnings("unchecked")
    DataCallback<ByteBuffer> secondCallback = mock(DataCallback.class);
    ArgumentCaptor<Callback> callbackCaptor = ArgumentCaptor.forClass(Callback.class);
    new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, url)
        .loadData(Priority.HIGH, secondCallback);

    verify(requestFactory, times(2))
        .newRequest(
            eq(url.toStringUrl()), anyInt(), anyMap(), callbackCaptor.capture());
    verify(firstRequest).start();

    succeedRequest(
        firstRequest,
        callbackCaptor.getValue(),
        responseInfo(url.toStringUrl(), 200, "content-length", "2"),
        "ok");
    drainExecutor();
    verify(secondCallback).onDataReady(any(ByteBuffer.class));
  }

  @Test
  public void startRequest_whenBuildThrowsWithCoalescedListener_notifiesBothAndRecovers()
      throws Exception {
    ChromiumRequestSerializer serializer =
        new ChromiumRequestSerializer(requestFactory, /* dataLogger= */ null, executor);
    GlideUrl url = new GlideUrl("https://example.com/coalesced-build-fail");

    CountDownLatch buildEntered = new CountDownLatch(1);
    CountDownLatch allowBuildThrow = new CountDownLatch(1);
    IllegalStateException failure = new IllegalStateException("build failed");
    UrlRequest.Builder failingBuilder = mock(UrlRequest.Builder.class);
    when(failingBuilder.build())
        .thenAnswer(
            invocation -> {
              buildEntered.countDown();
              assertThat(awaitUninterruptibly(allowBuildThrow, 2, TimeUnit.SECONDS)).isTrue();
              throw failure;
            });

    when(requestFactory.newRequest(eq(url.toStringUrl()), anyInt(), anyMap(), any(Callback.class)))
        .thenReturn(failingBuilder)
        .thenReturn(requestBuilder);

    @SuppressWarnings("unchecked")
    DataCallback<ByteBuffer> firstCallback = mock(DataCallback.class);
    @SuppressWarnings("unchecked")
    DataCallback<ByteBuffer> secondCallback = mock(DataCallback.class);
    @SuppressWarnings("unchecked")
    DataCallback<ByteBuffer> thirdCallback = mock(DataCallback.class);

    Thread firstThread =
        new Thread(
            () ->
                new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, url)
                    .loadData(Priority.HIGH, firstCallback));
    firstThread.start();
    assertThat(buildEntered.await(2, TimeUnit.SECONDS)).isTrue();

    // Coalesces onto the still-starting Job while failingBuilder.build() is blocked.
    new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, url)
        .loadData(Priority.NORMAL, secondCallback);

    allowBuildThrow.countDown();
    firstThread.join(2000);
    assertThat(firstThread.isAlive()).isFalse();

    verify(firstCallback).onLoadFailed(failure);
    verify(secondCallback).onLoadFailed(failure);

    ArgumentCaptor<Callback> callbackCaptor = ArgumentCaptor.forClass(Callback.class);
    new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, url)
        .loadData(Priority.HIGH, thirdCallback);
    verify(requestFactory, times(2))
        .newRequest(eq(url.toStringUrl()), anyInt(), anyMap(), callbackCaptor.capture());
    verify(firstRequest).start();

    succeedRequest(
        firstRequest,
        callbackCaptor.getValue(),
        responseInfo(url.toStringUrl(), 200, "content-length", "3"),
        "yes");
    drainExecutor();
    verify(thirdCallback).onDataReady(any(ByteBuffer.class));
  }

  @Test
  public void startRequest_whenStartThrows_cleansUpJobsAndReturnsPooledJob() throws Exception {
    ChromiumRequestSerializer serializer =
        new ChromiumRequestSerializer(requestFactory, /* dataLogger= */ null, executor);
    GlideUrl url = new GlideUrl("https://example.com/start-throws");

    ArgumentCaptor<Callback> callbackCaptor = ArgumentCaptor.forClass(Callback.class);
    when(requestFactory.newRequest(
            eq(url.toStringUrl()), anyInt(), anyMap(), callbackCaptor.capture()))
        .thenReturn(requestBuilder);

    IllegalStateException startFailure = new IllegalStateException("engine shut down");
    doThrow(startFailure).when(firstRequest).start();

    @SuppressWarnings("unchecked")
    DataCallback<ByteBuffer> firstCallback = mock(DataCallback.class);
    new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, url)
        .loadData(Priority.HIGH, firstCallback);
    verify(firstCallback).onLoadFailed(startFailure);

    // Next request for the same URL must start cleanly and reuse the pooled Job without cancelling.
    @SuppressWarnings("unchecked")
    DataCallback<ByteBuffer> secondCallback = mock(DataCallback.class);
    new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, url)
        .loadData(Priority.HIGH, secondCallback);
    verify(secondRequest).start();
    verify(secondRequest, never()).cancel();
    assertThat(callbackCaptor.getAllValues().get(1))
        .isSameInstanceAs(callbackCaptor.getAllValues().get(0));

    succeedRequest(
        secondRequest,
        callbackCaptor.getAllValues().get(1),
        responseInfo(url.toStringUrl(), 200, "content-length", "2"),
        "ok");
    drainExecutor();
    verify(secondCallback).onDataReady(any(ByteBuffer.class));
  }

  @Test
  public void startRequest_whenStartThrowsAfterCancel_doesNotNotifyCancelledListener()
      throws Exception {
    ChromiumRequestSerializer serializer =
        new ChromiumRequestSerializer(requestFactory, /* dataLogger= */ null, executor);
    GlideUrl url = new GlideUrl("https://example.com/cancel-before-throw");
    ChromiumUrlFetcher<ByteBuffer> fetcher =
        new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, url);

    when(requestFactory.newRequest(eq(url.toStringUrl()), anyInt(), anyMap(), any(Callback.class)))
        .thenReturn(requestBuilder);
    doAnswer(
            invocation -> {
              fetcher.cancel();
              throw new IllegalStateException("start failed");
            })
        .when(firstRequest)
        .start();

    @SuppressWarnings("unchecked")
    DataCallback<ByteBuffer> callback = mock(DataCallback.class);
    fetcher.loadData(Priority.HIGH, callback);
    verifyNoInteractions(callback);

    // Subsequent request for the same URL must not join the failed job.
    @SuppressWarnings("unchecked")
    DataCallback<ByteBuffer> retryCallback = mock(DataCallback.class);
    new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, url)
        .loadData(Priority.HIGH, retryCallback);
    verify(secondRequest).start();
  }

  @Test
  public void onSucceeded_withNon2002xxStatusCodes_deliversDataReady() throws Exception {
    int[] successCodes = {200, 201, 203, 204, 206};
    ChromiumRequestSerializer serializer =
        new ChromiumRequestSerializer(requestFactory, /* dataLogger= */ null, executor);
    ArgumentCaptor<Callback> callbackCaptor = ArgumentCaptor.forClass(Callback.class);
    when(requestFactory.newRequest(anyString(), anyInt(), anyMap(), callbackCaptor.capture()))
        .thenReturn(requestBuilder);

    for (int i = 0; i < successCodes.length; i++) {
      int code = successCodes[i];
      UrlRequest perCodeRequest = mock(UrlRequest.class);
      when(requestBuilder.build()).thenReturn(perCodeRequest);
      GlideUrl url = new GlideUrl("https://example.com/status/" + code);
      @SuppressWarnings("unchecked")
      DataCallback<ByteBuffer> callback = mock(DataCallback.class);
      new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, url).loadData(Priority.HIGH, callback);

      Callback urlCallback = callbackCaptor.getAllValues().get(i);
      if (code == 204) {
        UrlResponseInfo noContentInfo = responseInfo(url.toStringUrl(), code, "content-length", "0");
        urlCallback.onResponseStarted(perCodeRequest, noContentInfo);
        ArgumentCaptor<ByteBuffer> readBufferCaptor = ArgumentCaptor.forClass(ByteBuffer.class);
        verify(perCodeRequest, times(1)).read(readBufferCaptor.capture());
        ByteBuffer allocatedFirstBuffer = readBufferCaptor.getValue();
        assertThat(allocatedFirstBuffer.capacity()).isEqualTo(1);
        assertThat(allocatedFirstBuffer.hasRemaining()).isTrue();
        urlCallback.onSucceeded(perCodeRequest, noContentInfo);
      } else {
        succeedRequest(
            perCodeRequest,
            urlCallback,
            responseInfo(url.toStringUrl(), code, "content-length", "4"),
            "part");
      }
      verify(callback, timeout(2000)).onDataReady(any(ByteBuffer.class));
    }
  }

  @Test
  public void onSucceeded_withNon2xxStatusCodes_deliversHttpException() throws Exception {
    int[] failureCodes = {199, 300, 404};
    ChromiumRequestSerializer serializer =
        new ChromiumRequestSerializer(requestFactory, /* dataLogger= */ null, executor);
    ArgumentCaptor<Callback> callbackCaptor = ArgumentCaptor.forClass(Callback.class);
    when(requestFactory.newRequest(anyString(), anyInt(), anyMap(), callbackCaptor.capture()))
        .thenReturn(requestBuilder);

    for (int i = 0; i < failureCodes.length; i++) {
      int code = failureCodes[i];
      UrlRequest perCodeRequest = mock(UrlRequest.class);
      when(requestBuilder.build()).thenReturn(perCodeRequest);
      GlideUrl url = new GlideUrl("https://example.com/err/" + code);
      @SuppressWarnings("unchecked")
      DataCallback<ByteBuffer> callback = mock(DataCallback.class);
      new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, url).loadData(Priority.HIGH, callback);

      Callback urlCallback = callbackCaptor.getAllValues().get(i);
      UrlResponseInfo info = responseInfo(url.toStringUrl(), code, "content-length", "0");
      urlCallback.onResponseStarted(perCodeRequest, info);
      urlCallback.onSucceeded(perCodeRequest, info);

      ArgumentCaptor<Exception> errorCaptor = ArgumentCaptor.forClass(Exception.class);
      verify(callback, timeout(2000)).onLoadFailed(errorCaptor.capture());
      assertThat(errorCaptor.getValue()).isInstanceOf(HttpException.class);
      assertThat(((HttpException) errorCaptor.getValue()).getStatusCode()).isEqualTo(code);
    }
  }

  @Test
  public void onRedirectReceived_sameOriginWithSensitiveHeaders_followsWithoutRestart()
      throws Exception {
    ChromiumRequestSerializer serializer =
        new ChromiumRequestSerializer(requestFactory, /* dataLogger= */ null, executor);
    LazyHeaders headers =
        new LazyHeaders.Builder()
            .addHeader("Authorization", "Bearer secret")
            .addHeader("Cookie", "sid=123")
            .build();
    GlideUrl url = new GlideUrl("https://Example.COM:443/a.png", headers);
    ArgumentCaptor<Callback> callbackCaptor = ArgumentCaptor.forClass(Callback.class);
    when(requestFactory.newRequest(anyString(), anyInt(), anyMap(), callbackCaptor.capture()))
        .thenReturn(requestBuilder);

    @SuppressWarnings("unchecked")
    DataCallback<ByteBuffer> callback = mock(DataCallback.class);
    new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, url).loadData(Priority.HIGH, callback);

    Callback urlCallback = callbackCaptor.getValue();
    urlCallback.onRedirectReceived(
        firstRequest,
        responseInfo(url.toStringUrl(), 302),
        "HTTPS://example.com/b.png");

    verify(firstRequest).followRedirect();
    verify(firstRequest, never()).cancel();
    verify(requestFactory, times(1)).newRequest(anyString(), anyInt(), anyMap(), any());
  }

  @Test
  public void onRedirectReceived_crossOriginWithoutSensitiveHeaders_followsWithoutRestart()
      throws Exception {
    ChromiumRequestSerializer serializer =
        new ChromiumRequestSerializer(requestFactory, /* dataLogger= */ null, executor);
    LazyHeaders headers = new LazyHeaders.Builder().addHeader("X-Trace", "abc").build();
    GlideUrl url = new GlideUrl("https://origin-a.example/img.png", headers);
    ArgumentCaptor<Callback> callbackCaptor = ArgumentCaptor.forClass(Callback.class);
    when(requestFactory.newRequest(anyString(), anyInt(), anyMap(), callbackCaptor.capture()))
        .thenReturn(requestBuilder);

    @SuppressWarnings("unchecked")
    DataCallback<ByteBuffer> callback = mock(DataCallback.class);
    new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, url).loadData(Priority.HIGH, callback);

    callbackCaptor
        .getValue()
        .onRedirectReceived(
            firstRequest,
            responseInfo(url.toStringUrl(), 302),
            "https://origin-b.example/img.png");

    verify(firstRequest).followRedirect();
    verify(firstRequest, never()).cancel();
    verify(requestFactory, times(1)).newRequest(anyString(), anyInt(), anyMap(), any());
  }

  @Test
  public void onRedirectReceived_crossOriginWithSensitiveHeaders_stripsAndStartsFollowUp()
      throws Exception {
    ChromiumRequestSerializer serializer =
        new ChromiumRequestSerializer(requestFactory, /* dataLogger= */ null, executor);
    LazyHeaders headers =
        new LazyHeaders.Builder()
            .addHeader("Authorization", "Bearer top-secret")
            .addHeader("proxy-authorization", "Basic proxy")
            .addHeader("Cookie", "a=1")
            .addHeader("COOKIE2", "$Version=1")
            .addHeader("X-Public", "keep-me")
            .build();
    GlideUrl url = new GlideUrl("https://auth.example/image.png", headers);
    String redirectTarget = "https://cdn.other.example/image.png";

    @SuppressWarnings("unchecked")
    ArgumentCaptor<Map<String, String>> headersCaptor = ArgumentCaptor.forClass(Map.class);
    ArgumentCaptor<Callback> callbackCaptor = ArgumentCaptor.forClass(Callback.class);
    when(requestFactory.newRequest(
            anyString(), anyInt(), headersCaptor.capture(), callbackCaptor.capture()))
        .thenReturn(requestBuilder);

    @SuppressWarnings("unchecked")
    DataCallback<ByteBuffer> callback = mock(DataCallback.class);
    new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, url).loadData(Priority.HIGH, callback);

    Callback jobCallback = callbackCaptor.getValue();
    UrlResponseInfo redirectInfo = responseInfo(url.toStringUrl(), 302);
    jobCallback.onRedirectReceived(firstRequest, redirectInfo, redirectTarget);

    verify(firstRequest).cancel();
    verify(firstRequest, never()).followRedirect();
    verify(secondRequest).start();

    Map<String, String> followUpHeaders = headersCaptor.getAllValues().get(1);
    assertThat(followUpHeaders).containsEntry("X-Public", "keep-me");
    assertThat(followUpHeaders).doesNotContainKey("Authorization");
    assertThat(followUpHeaders).doesNotContainKey("proxy-authorization");
    assertThat(followUpHeaders).doesNotContainKey("Cookie");
    assertThat(followUpHeaders).doesNotContainKey("COOKIE2");

    // Late onCanceled from the superseded firstRequest must not cancel or fail the follow-up.
    jobCallback.onCanceled(firstRequest, redirectInfo);

    // Redirecting back to original origin must NOT re-add stripped sensitive headers.
    String backToOrigin = "https://auth.example/final.png";
    jobCallback.onRedirectReceived(secondRequest, responseInfo(redirectTarget, 307), backToOrigin);
    verify(secondRequest).followRedirect();
    verify(requestFactory, times(2)).newRequest(anyString(), anyInt(), anyMap(), any());

    succeedRequest(
        secondRequest,
        jobCallback,
        responseInfo(backToOrigin, 200, "content-length", "4"),
        "body");
    drainExecutor();

    ArgumentCaptor<ByteBuffer> resultCaptor = ArgumentCaptor.forClass(ByteBuffer.class);
    verify(callback).onDataReady(resultCaptor.capture());
    byte[] bytes = new byte[resultCaptor.getValue().remaining()];
    resultCaptor.getValue().get(bytes);
    assertThat(new String(bytes, StandardCharsets.UTF_8)).isEqualTo("body");
  }

  @Test
  public void onRedirectReceived_lateCanceledAfterFollowUpFinishes_doesNotPoisonNextPooledJob()
      throws Exception {
    ChromiumRequestSerializer serializer =
        new ChromiumRequestSerializer(requestFactory, /* dataLogger= */ null, executor);
    LazyHeaders headers = new LazyHeaders.Builder().addHeader("Authorization", "secret").build();
    GlideUrl firstUrl = new GlideUrl("https://a.example/1.png", headers);
    String redirectUrl = "https://b.example/1.png";
    UrlRequest thirdRequest = mock(UrlRequest.class);
    when(requestBuilder.build()).thenReturn(firstRequest, secondRequest, thirdRequest);

    ArgumentCaptor<Callback> callbackCaptor = ArgumentCaptor.forClass(Callback.class);
    when(requestFactory.newRequest(anyString(), anyInt(), anyMap(), callbackCaptor.capture()))
        .thenReturn(requestBuilder);

    @SuppressWarnings("unchecked")
    DataCallback<ByteBuffer> firstCallback = mock(DataCallback.class);
    new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, firstUrl)
        .loadData(Priority.HIGH, firstCallback);

    Callback firstJobCallback = callbackCaptor.getValue();
    UrlResponseInfo redirectInfo = responseInfo(firstUrl.toStringUrl(), 302);
    firstJobCallback.onRedirectReceived(firstRequest, redirectInfo, redirectUrl);
    verify(secondRequest).start();

    // Finish secondRequest BEFORE firstRequest delivers its delayed onCanceled().
    succeedRequest(
        secondRequest,
        firstJobCallback,
        responseInfo(redirectUrl, 200, "content-length", "2"),
        "ok");
    verify(firstCallback, timeout(2000)).onDataReady(any(ByteBuffer.class));

    // Delayed onCanceled(firstRequest) must be ignored cleanly.
    firstJobCallback.onCanceled(firstRequest, redirectInfo);

    // Subsequent unrelated request must complete normally without getting cancelled.
    GlideUrl secondUrl = new GlideUrl("https://c.example/2.png");
    @SuppressWarnings("unchecked")
    DataCallback<ByteBuffer> secondCallback = mock(DataCallback.class);
    new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, secondUrl)
        .loadData(Priority.HIGH, secondCallback);
    Callback nextJobCallback = callbackCaptor.getAllValues().get(2);
    succeedRequest(
        thirdRequest,
        nextJobCallback,
        responseInfo(secondUrl.toStringUrl(), 200, "content-length", "2"),
        "hi");
    drainExecutor();

    verify(thirdRequest, never()).cancel();
    verify(secondCallback).onDataReady(any(ByteBuffer.class));
  }

  @Test
  public void onRedirectReceived_withOptOutOption_followsCrossOriginRedirectWithHeaders()
      throws Exception {
    Options optOut = Options.builder().setStripSensitiveHeadersOnCrossOriginRedirects(false).build();
    ChromiumRequestSerializer serializer =
        new ChromiumRequestSerializer(requestFactory, /* dataLogger= */ null, executor, optOut);
    LazyHeaders headers = new LazyHeaders.Builder().addHeader("Authorization", "secret").build();
    GlideUrl url = new GlideUrl("https://a.example/img.png", headers);
    ArgumentCaptor<Callback> callbackCaptor = ArgumentCaptor.forClass(Callback.class);
    when(requestFactory.newRequest(anyString(), anyInt(), anyMap(), callbackCaptor.capture()))
        .thenReturn(requestBuilder);

    @SuppressWarnings("unchecked")
    DataCallback<ByteBuffer> callback = mock(DataCallback.class);
    new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, url).loadData(Priority.HIGH, callback);

    callbackCaptor
        .getValue()
        .onRedirectReceived(
            firstRequest,
            responseInfo(url.toStringUrl(), 302),
            "https://b.example/img.png");

    verify(firstRequest).followRedirect();
    verify(firstRequest, never()).cancel();
    verify(requestFactory, times(1)).newRequest(anyString(), anyInt(), anyMap(), any());
  }

  @Test
  public void onRedirectReceived_crossOriginFollowUpThrows_failsCleanlyAndCleansJobs()
      throws Exception {
    ChromiumRequestSerializer serializer =
        new ChromiumRequestSerializer(requestFactory, /* dataLogger= */ null, executor);
    LazyHeaders headers = new LazyHeaders.Builder().addHeader("Authorization", "secret").build();
    GlideUrl url = new GlideUrl("https://a.example/img.png", headers);
    String redirectTarget = "https://b.example/img.png";
    IllegalArgumentException followUpError = new IllegalArgumentException("bad redirect");

    ArgumentCaptor<Callback> callbackCaptor = ArgumentCaptor.forClass(Callback.class);
    when(requestFactory.newRequest(anyString(), anyInt(), anyMap(), callbackCaptor.capture()))
        .thenReturn(requestBuilder);
    doThrow(followUpError).when(secondRequest).start();

    @SuppressWarnings("unchecked")
    DataCallback<ByteBuffer> callback = mock(DataCallback.class);
    new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, url).loadData(Priority.HIGH, callback);

    UrlResponseInfo redirectInfo = responseInfo(url.toStringUrl(), 302);
    callbackCaptor.getValue().onRedirectReceived(firstRequest, redirectInfo, redirectTarget);
    callbackCaptor.getValue().onCanceled(firstRequest, redirectInfo);

    verify(callback, timeout(2000)).onLoadFailed(followUpError);

    // Retry for the same URL must start a brand-new request rather than hanging on dead Job.
    UrlRequest thirdRequest = mock(UrlRequest.class);
    when(requestBuilder.build()).thenReturn(thirdRequest);
    @SuppressWarnings("unchecked")
    DataCallback<ByteBuffer> retryCallback = mock(DataCallback.class);
    new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, url)
        .loadData(Priority.HIGH, retryCallback);
    verify(thirdRequest).start();
  }

  @Test
  public void onRedirectReceived_synchronousCrossOriginRedirectInsideStart_keepsFollowUpActive()
      throws Exception {
    ChromiumRequestSerializer serializer =
        new ChromiumRequestSerializer(requestFactory, /* dataLogger= */ null, executor);
    LazyHeaders headers = new LazyHeaders.Builder().addHeader("Authorization", "secret").build();
    GlideUrl url = new GlideUrl("https://a.example/img.png", headers);
    String redirectTarget = "https://b.example/img.png";

    ArgumentCaptor<Callback> callbackCaptor = ArgumentCaptor.forClass(Callback.class);
    when(requestFactory.newRequest(anyString(), anyInt(), anyMap(), callbackCaptor.capture()))
        .thenReturn(requestBuilder);

    doAnswer(
            invocation -> {
              callbackCaptor
                  .getValue()
                  .onRedirectReceived(firstRequest, responseInfo(url.toStringUrl(), 302), redirectTarget);
              return null;
            })
        .when(firstRequest)
        .start();

    ChromiumUrlFetcher<ByteBuffer> fetcher =
        new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, url);
    @SuppressWarnings("unchecked")
    DataCallback<ByteBuffer> callback = mock(DataCallback.class);
    fetcher.loadData(Priority.HIGH, callback);

    verify(firstRequest, times(1)).cancel();
    verify(secondRequest).start();
    verify(secondRequest, never()).cancel();

    // Cancelling the fetcher must cancel secondRequest (not overwritten by firstRequest).
    fetcher.cancel();
    verify(secondRequest).cancel();
  }

  @Test
  public void onRedirectReceived_crossOriginConcurrentCancelDuringFollowUpBuild_cancelsFollowUp()
      throws Exception {
    Options discardOptions = Options.builder().setDiscardBuffersOnCancel(true).build();
    ChromiumRequestSerializer serializer =
        new ChromiumRequestSerializer(
            requestFactory, /* dataLogger= */ null, executor, discardOptions);
    LazyHeaders headers = new LazyHeaders.Builder().addHeader("Authorization", "secret").build();
    GlideUrl url = new GlideUrl("https://a.example/img.png", headers);
    String redirectTarget = "https://b.example/img.png";

    ChromiumUrlFetcher<ByteBuffer> fetcher =
        new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, url);
    UrlRequest.Builder secondBuilder = mock(UrlRequest.Builder.class);
    when(secondBuilder.build())
        .thenAnswer(
            invocation -> {
              fetcher.cancel();
              return secondRequest;
            });

    ArgumentCaptor<Callback> callbackCaptor = ArgumentCaptor.forClass(Callback.class);
    when(requestFactory.newRequest(anyString(), anyInt(), anyMap(), callbackCaptor.capture()))
        .thenReturn(requestBuilder, secondBuilder);

    @SuppressWarnings("unchecked")
    DataCallback<ByteBuffer> callback = mock(DataCallback.class);
    fetcher.loadData(Priority.HIGH, callback);

    UrlResponseInfo redirectInfo = responseInfo(url.toStringUrl(), 302);
    callbackCaptor.getValue().onRedirectReceived(firstRequest, redirectInfo, redirectTarget);

    verify(firstRequest).cancel();
    verify(secondRequest).start();
    verify(secondRequest).cancel();
  }

  @Test
  public void onRedirectReceived_ipv6AndBackslashAuthorityEdgeCases_enforcedCorrectly()
      throws Exception {
    ChromiumRequestSerializer serializer =
        new ChromiumRequestSerializer(requestFactory, /* dataLogger= */ null, executor);
    LazyHeaders headers = new LazyHeaders.Builder().addHeader("Cookie", "a=1").build();

    // 1. Same IPv6 host & port -> followRedirect()
    GlideUrl ipv6Url = new GlideUrl("http://[::1]:8080/a", headers);
    ArgumentCaptor<Callback> callbackCaptor = ArgumentCaptor.forClass(Callback.class);
    when(requestFactory.newRequest(anyString(), anyInt(), anyMap(), callbackCaptor.capture()))
        .thenReturn(requestBuilder);
    @SuppressWarnings("unchecked")
    DataCallback<ByteBuffer> cb1 = mock(DataCallback.class);
    new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, ipv6Url).loadData(Priority.HIGH, cb1);
    callbackCaptor
        .getValue()
        .onRedirectReceived(firstRequest, responseInfo(ipv6Url.toStringUrl(), 302), "http://[::1]:8080/b");
    verify(firstRequest).followRedirect();

    // 2. Backslash in authority -> fail closed (strip sensitive headers & restart)
    UrlRequest reqA = mock(UrlRequest.class);
    UrlRequest reqB = mock(UrlRequest.class);
    when(requestBuilder.build()).thenReturn(reqA, reqB);
    GlideUrl normalUrl = new GlideUrl("https://good.example/a", headers);
    @SuppressWarnings("unchecked")
    DataCallback<ByteBuffer> cb2 = mock(DataCallback.class);
    new ChromiumUrlFetcher<>(serializer, IDENTITY_PARSER, normalUrl).loadData(Priority.HIGH, cb2);
    callbackCaptor
        .getAllValues()
        .get(1)
        .onRedirectReceived(
            reqA, responseInfo(normalUrl.toStringUrl(), 302), "https://good.example\\@evil.example/b");
    verify(reqA).cancel();
    verify(reqB).start();
  }

  @Test
  public void chromiumUrlLoader_optionsDefaultsToStripSensitiveHeadersEnabled() {
    Options defaults = Options.builder().build();
    assertThat(defaults.stripSensitiveHeadersOnCrossOriginRedirects()).isTrue();
    assertThat(defaults.guardActiveJobEviction()).isFalse();
    assertThat(defaults.discardBuffersOnCancel()).isFalse();

    // Verify public factories construct loaders cleanly with default and opt-out options.
    ModelLoader<GlideUrl, ByteBuffer> loader =
        new ChromiumUrlLoader.ByteBufferFactory(requestFactory, /* dataLogger= */ null)
            .build(mock(MultiModelLoaderFactory.class));
    assertThat(loader.handles(new GlideUrl("https://example.com/a"))).isTrue();
  }

  @Test
  public void cronetRequestFactoryImpl_reusesDirectExecutorAndFiltersReservedHeaders() {
    CronetEngine engine = mock(CronetEngine.class);
    UrlRequest.Builder builder1 = mock(UrlRequest.Builder.class);
    UrlRequest.Builder builder2 = mock(UrlRequest.Builder.class);
    ArgumentCaptor<Executor> executorCaptor = ArgumentCaptor.forClass(Executor.class);
    when(engine.newUrlRequestBuilder(anyString(), any(Callback.class), executorCaptor.capture()))
        .thenReturn(builder1, builder2);

    CronetRequestFactoryImpl factory = new CronetRequestFactoryImpl(() -> engine);
    Callback cb = mock(Callback.class);
    Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    headers.put("Accept-Encoding", "gzip");
    headers.put("User-Agent", "test");
    headers.put("Authorization", "Bearer token");

    factory.newRequest("https://example.com/1", UrlRequest.Builder.REQUEST_PRIORITY_LOW, headers, cb);
    factory.newRequest("https://example.com/2", UrlRequest.Builder.REQUEST_PRIORITY_HIGHEST, headers, cb);

    assertThat(executorCaptor.getAllValues().get(0))
        .isSameInstanceAs(executorCaptor.getAllValues().get(1));
    verify(builder1).addHeader("Authorization", "Bearer token");
    verify(builder1, never()).addHeader(eq("Accept-Encoding"), anyString());
    verify(builder1, never()).addHeader(eq("User-Agent"), anyString());
  }

  private void succeedRequest(
      UrlRequest targetRequest, Callback urlCallback, UrlResponseInfo info, String body)
      throws Exception {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    ByteBuffer buffer = ByteBuffer.allocateDirect(bytes.length + 1);
    buffer.put(bytes);
    urlCallback.onResponseStarted(targetRequest, info);
    urlCallback.onReadCompleted(targetRequest, info, buffer);
    urlCallback.onSucceeded(targetRequest, info);
  }

  private void drainExecutor() throws InterruptedException {
    executor.shutdown();
    assertThat(executor.awaitTermination(2, TimeUnit.SECONDS)).isTrue();
  }

  private static UrlResponseInfo responseInfo(String url, int statusCode, String... headerPairs) {
    final List<Map.Entry<String, String>> list = new ArrayList<>();
    final Map<String, List<String>> map = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    for (int i = 0; i + 1 < headerPairs.length; i += 2) {
      String key = headerPairs[i];
      String value = headerPairs[i + 1];
      list.add(new SimpleImmutableEntry<>(key, value));
      map.put(key, Collections.singletonList(value));
    }
    return new UrlResponseInfo() {
      @Override
      public String getUrl() {
        return url;
      }

      @Override
      public List<String> getUrlChain() {
        return Collections.singletonList(url);
      }

      @Override
      public int getHttpStatusCode() {
        return statusCode;
      }

      @Override
      public String getHttpStatusText() {
        return statusCode >= 200 && statusCode < 300 ? "OK" : "Error";
      }

      @Override
      public List<Map.Entry<String, String>> getAllHeadersAsList() {
        return list;
      }

      @Override
      public Map<String, List<String>> getAllHeaders() {
        return map;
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
