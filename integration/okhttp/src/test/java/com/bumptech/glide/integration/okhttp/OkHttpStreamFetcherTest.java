package com.bumptech.glide.integration.okhttp;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.Priority;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.HttpException;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.data.DataFetcher.DataCallback;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.LazyHeaders;
import com.bumptech.glide.load.model.ModelLoader.LoadData;
import com.bumptech.glide.util.ContentLengthInputStream;
import com.squareup.okhttp.MediaType;
import com.squareup.okhttp.OkHttpClient;
import com.squareup.okhttp.Protocol;
import com.squareup.okhttp.Request;
import com.squareup.okhttp.Response;
import com.squareup.okhttp.ResponseBody;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import okio.BufferedSource;
import okio.Okio;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/** Pure-JVM unit tests for {@link OkHttpStreamFetcher} and {@link OkHttpUrlLoader}. */
@RunWith(JUnit4.class)
@SuppressWarnings("deprecation")
public final class OkHttpStreamFetcherTest {

  private static final String TEST_URL = "https://example.com/image.png";

  @Test
  public void loadData_on200Ok_wrapsResponseStreamInContentLengthInputStream() throws Exception {
    byte[] expectedBytes = "glide-okhttp-2.7.5-payload".getBytes(StandardCharsets.UTF_8);
    OkHttpClient client = new OkHttpClient();
    client
        .interceptors()
        .add(
            chain ->
                new Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(ResponseBody.create(MediaType.parse("image/png"), expectedBytes))
                    .build());

    OkHttpStreamFetcher fetcher = new OkHttpStreamFetcher(client, new GlideUrl(TEST_URL));
    SyncCallback callback = new SyncCallback();

    fetcher.loadData(Priority.HIGH, callback);
    callback.await();
    try {
      assertThat(callback.error).isNull();
      assertThat(callback.dataReadyCount).isEqualTo(1);
      assertThat(callback.data).isInstanceOf(ContentLengthInputStream.class);
      assertThat(callback.data.available()).isEqualTo(expectedBytes.length);
      assertThat(readAllBytes(callback.data)).isEqualTo(expectedBytes);
    } finally {
      fetcher.cleanup();
    }
  }

  @Test
  public void loadData_on200OkWithTruncatedBody_enforcesDeclaredContentLength() throws Exception {
    byte[] shortBytes = "short".getBytes(StandardCharsets.UTF_8);
    long declaredContentLength = shortBytes.length + 10L;
    TrackingResponseBody responseBody =
        new TrackingResponseBody(
            new ByteArrayInputStream(shortBytes), declaredContentLength, /* throwOnClose= */ false);

    OkHttpClient client = new OkHttpClient();
    client
        .interceptors()
        .add(
            chain ->
                new Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(responseBody)
                    .build());

    OkHttpStreamFetcher fetcher = new OkHttpStreamFetcher(client, new GlideUrl(TEST_URL));
    SyncCallback callback = new SyncCallback();

    fetcher.loadData(Priority.NORMAL, callback);
    callback.await();
    try {
      assertThat(callback.data).isInstanceOf(ContentLengthInputStream.class);
      assertThrows(IOException.class, () -> readAllBytes(callback.data));
    } finally {
      fetcher.cleanup();
    }
  }

  @Test
  public void loadData_propagatesAllGlideUrlHeadersOnOutgoingRequest() throws Exception {
    LazyHeaders headers =
        new LazyHeaders.Builder()
            .setHeader("User-Agent", "GlideTestAgent/5.0")
            .addHeader("Authorization", "Bearer secret-token")
            .addHeader("X-Custom-Header", "custom-value")
            .addHeader("Accept", "image/webp,image/*")
            .build();
    GlideUrl glideUrl = new GlideUrl(TEST_URL, headers);
    AtomicReference<Request> capturedRequest = new AtomicReference<>();

    OkHttpClient client = new OkHttpClient();
    client
        .interceptors()
        .add(
            chain -> {
              capturedRequest.set(chain.request());
              return new Response.Builder()
                  .request(chain.request())
                  .protocol(Protocol.HTTP_1_1)
                  .code(200)
                  .message("OK")
                  .body(ResponseBody.create(MediaType.parse("text/plain"), "ok"))
                  .build();
            });

    OkHttpStreamFetcher fetcher = new OkHttpStreamFetcher(client, glideUrl);
    SyncCallback callback = new SyncCallback();

    fetcher.loadData(Priority.NORMAL, callback);
    callback.await();
    try {
      Request outgoingRequest = capturedRequest.get();
      assertThat(outgoingRequest).isNotNull();
      assertThat(outgoingRequest.urlString()).isEqualTo(glideUrl.toStringUrl());
      Map<String, String> expectedHeaders = glideUrl.getHeaders();
      assertThat(expectedHeaders).isNotEmpty();
      for (Map.Entry<String, String> entry : expectedHeaders.entrySet()) {
        assertThat(outgoingRequest.header(entry.getKey())).isEqualTo(entry.getValue());
      }
    } finally {
      fetcher.cleanup();
    }
  }

  @Test
  public void loadData_on404And500Responses_invokesOnLoadFailedWithHttpException() throws Exception {
    int[] errorCodes = new int[] {404, 500};
    String[] errorMessages = new String[] {"Not Found", "Internal Server Error"};

    for (int i = 0; i < errorCodes.length; i++) {
      int code = errorCodes[i];
      String message = errorMessages[i];
      OkHttpClient client = new OkHttpClient();
      client
          .interceptors()
          .add(
              chain ->
                  new Response.Builder()
                      .request(chain.request())
                      .protocol(Protocol.HTTP_1_1)
                      .code(code)
                      .message(message)
                      .body(ResponseBody.create(MediaType.parse("text/plain"), "error"))
                      .build());

      OkHttpStreamFetcher fetcher = new OkHttpStreamFetcher(client, new GlideUrl(TEST_URL));
      SyncCallback callback = new SyncCallback();

      fetcher.loadData(Priority.NORMAL, callback);
      callback.await();
      try {
        assertThat(callback.dataReadyCount).isEqualTo(0);
        assertThat(callback.loadFailedCount).isEqualTo(1);
        assertThat(callback.error).isInstanceOf(HttpException.class);
        HttpException httpException = (HttpException) callback.error;
        assertThat(httpException.getStatusCode()).isEqualTo(code);
        assertThat(httpException.getMessage()).contains(message);
      } finally {
        fetcher.cleanup();
      }
    }
  }

  @Test
  public void loadData_onNetworkIoException_invokesOnLoadFailedWithExactException()
      throws Exception {
    IOException networkFailure = new IOException("connection reset");
    OkHttpClient client = new OkHttpClient();
    client
        .interceptors()
        .add(
            chain -> {
              throw networkFailure;
            });

    OkHttpStreamFetcher fetcher = new OkHttpStreamFetcher(client, new GlideUrl(TEST_URL));
    SyncCallback callback = new SyncCallback();

    fetcher.loadData(Priority.IMMEDIATE, callback);
    callback.await();
    try {
      assertThat(callback.dataReadyCount).isEqualTo(0);
      assertThat(callback.loadFailedCount).isEqualTo(1);
      assertThat(callback.error).isSameInstanceAs(networkFailure);
    } finally {
      fetcher.cleanup();
    }
  }

  @Test
  public void cleanup_closesStreamAndResponseBodyAndClearsCallback() throws Exception {
    byte[] payload = "cleanup-test".getBytes(StandardCharsets.UTF_8);
    TrackingResponseBody responseBody =
        new TrackingResponseBody(
            new ByteArrayInputStream(payload), payload.length, /* throwOnClose= */ false);

    OkHttpClient client = new OkHttpClient();
    client
        .interceptors()
        .add(
            chain ->
                new Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(responseBody)
                    .build());

    OkHttpStreamFetcher fetcher = new OkHttpStreamFetcher(client, new GlideUrl(TEST_URL));
    SyncCallback callback = new SyncCallback();

    fetcher.loadData(Priority.NORMAL, callback);
    callback.await();
    fetcher.cleanup();

    assertThat(responseBody.streamClosed).isTrue();
    assertThat(responseBody.streamClosedBeforeBodyClose).isTrue();
    assertThat(responseBody.bodyClosed).isTrue();
    assertThrows(
        NullPointerException.class,
        () -> fetcher.onRequestFailure(new IOException("late failure")));
    assertThat(callback.loadFailedCount).isEqualTo(0);
  }

  @Test
  public void cleanup_whenStreamCloseThrowsIoException_ignoresErrorAndStillClosesResponseBody()
      throws Exception {
    byte[] payload = "close-throws".getBytes(StandardCharsets.UTF_8);
    TrackingResponseBody responseBody =
        new TrackingResponseBody(
            new ByteArrayInputStream(payload), payload.length, /* throwOnClose= */ true);

    OkHttpClient client = new OkHttpClient();
    client
        .interceptors()
        .add(
            chain ->
                new Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(responseBody)
                    .build());

    OkHttpStreamFetcher fetcher = new OkHttpStreamFetcher(client, new GlideUrl(TEST_URL));
    SyncCallback callback = new SyncCallback();

    fetcher.loadData(Priority.NORMAL, callback);
    callback.await();
    fetcher.cleanup();

    assertThat(responseBody.streamClosed).isTrue();
    assertThat(responseBody.streamClosedBeforeBodyClose).isTrue();
    assertThat(responseBody.bodyClosed).isTrue();
    assertThrows(
        NullPointerException.class,
        () -> fetcher.onRequestFailure(new IOException("late failure")));
    assertThat(callback.loadFailedCount).isEqualTo(0);
  }

  @Test
  public void cleanup_beforeLoadData_isSafeNoOp() {
    OkHttpStreamFetcher fetcher =
        new OkHttpStreamFetcher(new OkHttpClient(), new GlideUrl(TEST_URL));

    fetcher.cleanup();
  }

  @Test
  public void cancel_beforeLoadData_cancelsEnqueuedCallWithoutNetworkRequest() throws Exception {
    OkHttpClient client = new OkHttpClient();
    final boolean[] networkInterceptorCalled = new boolean[1];
    client
        .networkInterceptors()
        .add(
            chain -> {
              networkInterceptorCalled[0] = true;
              return chain.proceed(chain.request());
            });

    OkHttpStreamFetcher fetcher =
        new OkHttpStreamFetcher(client, new GlideUrl("http://127.0.0.1:1/image.png"));
    SyncCallback callback = new SyncCallback();

    fetcher.cancel();
    fetcher.loadData(Priority.NORMAL, callback);
    callback.await();
    try {
      assertThat(callback.error).isInstanceOf(IOException.class);
      assertThat(callback.error.getMessage()).isEqualTo("Canceled");
      assertThat(networkInterceptorCalled[0]).isFalse();
    } finally {
      fetcher.cleanup();
    }
  }

  @Test
  public void cancel_duringActiveCall_invokesOnLoadFailedWithCanceledIoException()
      throws Exception {
    OkHttpClient client = new OkHttpClient();
    final OkHttpStreamFetcher[] fetcherHolder = new OkHttpStreamFetcher[1];
    client
        .interceptors()
        .add(
            chain -> {
              fetcherHolder[0].cancel();
              return new Response.Builder()
                  .request(chain.request())
                  .protocol(Protocol.HTTP_1_1)
                  .code(200)
                  .message("OK")
                  .body(ResponseBody.create(MediaType.parse("text/plain"), "ok"))
                  .build();
            });

    OkHttpStreamFetcher fetcher = new OkHttpStreamFetcher(client, new GlideUrl(TEST_URL));
    fetcherHolder[0] = fetcher;
    SyncCallback callback = new SyncCallback();

    fetcher.loadData(Priority.NORMAL, callback);
    callback.await();
    try {
      assertThat(callback.error).isInstanceOf(IOException.class);
      assertThat(callback.error.getMessage()).isEqualTo("Canceled");
    } finally {
      fetcher.cleanup();
    }
  }

  @Test
  public void getDataClass_returnsInputStreamClass() {
    OkHttpStreamFetcher fetcher =
        new OkHttpStreamFetcher(new OkHttpClient(), new GlideUrl(TEST_URL));

    assertThat(fetcher.getDataClass()).isEqualTo(InputStream.class);
  }

  @Test
  public void getDataSource_returnsRemote() {
    OkHttpStreamFetcher fetcher =
        new OkHttpStreamFetcher(new OkHttpClient(), new GlideUrl(TEST_URL));

    assertThat(fetcher.getDataSource()).isEqualTo(DataSource.REMOTE);
  }

  @Test
  public void urlLoader_handlesGlideUrlAndBuildsLoadData() {
    OkHttpUrlLoader loader = (OkHttpUrlLoader) new OkHttpUrlLoader.Factory().build(null);
    GlideUrl glideUrl = new GlideUrl(TEST_URL);

    assertThat(loader.handles(glideUrl)).isTrue();
    LoadData<InputStream> loadData = loader.buildLoadData(glideUrl, 100, 100, new Options());
    assertThat(loadData).isNotNull();
    assertThat(loadData.sourceKey).isEqualTo(glideUrl);
    assertThat(loadData.fetcher).isInstanceOf(OkHttpStreamFetcher.class);
  }

  private static byte[] readAllBytes(InputStream inputStream) throws IOException {
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    byte[] buffer = new byte[1024];
    int read;
    while ((read = inputStream.read(buffer)) != -1) {
      output.write(buffer, 0, read);
    }
    return output.toByteArray();
  }

  private static final class SyncCallback implements DataCallback<InputStream> {
    private final CountDownLatch latch = new CountDownLatch(1);
    @Nullable InputStream data;
    @Nullable Exception error;
    int dataReadyCount;
    int loadFailedCount;

    @Override
    public void onDataReady(@Nullable InputStream data) {
      this.data = data;
      this.dataReadyCount++;
      latch.countDown();
    }

    @Override
    public void onLoadFailed(@NonNull Exception e) {
      this.error = e;
      this.loadFailedCount++;
      latch.countDown();
    }

    void await() throws InterruptedException {
      assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
    }
  }

  private static final class TrackingResponseBody extends ResponseBody {
    private final long contentLength;
    private final BufferedSource bufferedSource;
    boolean streamClosed;
    boolean streamClosedBeforeBodyClose;
    boolean bodyClosed;

    TrackingResponseBody(InputStream delegate, long contentLength, boolean throwOnClose) {
      this.contentLength = contentLength;
      InputStream trackingStream =
          new InputStream() {
            @Override
            public int read() throws IOException {
              return delegate.read();
            }

            @Override
            public int read(@NonNull byte[] b, int off, int len) throws IOException {
              return delegate.read(b, off, len);
            }

            @Override
            public int available() throws IOException {
              return delegate.available();
            }

            @Override
            public void close() throws IOException {
              streamClosed = true;
              delegate.close();
              if (throwOnClose) {
                throw new IOException("simulated stream close failure");
              }
            }
          };
      this.bufferedSource = Okio.buffer(Okio.source(trackingStream));
    }

    @Nullable
    @Override
    public MediaType contentType() {
      return MediaType.parse("application/octet-stream");
    }

    @Override
    public long contentLength() {
      return contentLength;
    }

    @NonNull
    @Override
    public BufferedSource source() {
      return bufferedSource;
    }

    @Override
    public void close() throws IOException {
      streamClosedBeforeBodyClose = streamClosed;
      bodyClosed = true;
      super.close();
    }
  }
}
