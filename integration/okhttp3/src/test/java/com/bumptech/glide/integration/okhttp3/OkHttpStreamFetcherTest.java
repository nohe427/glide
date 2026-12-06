package com.bumptech.glide.integration.okhttp3;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.Priority;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.HttpException;
import com.bumptech.glide.load.data.DataFetcher.DataCallback;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.LazyHeaders;
import com.bumptech.glide.util.ContentLengthInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSource;
import okio.Okio;
import okio.Timeout;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/** Pure-JVM unit tests for {@link OkHttpStreamFetcher}. */
@RunWith(JUnit4.class)
public final class OkHttpStreamFetcherTest {

  private static final String TEST_URL = "https://example.com/image.png";

  @Test
  public void loadData_on200Ok_wrapsResponseStreamInContentLengthInputStream() throws Exception {
    byte[] expectedBytes = "glide-okhttp-4.12-payload".getBytes(StandardCharsets.UTF_8);
    FakeCallFactory factory = new FakeCallFactory();
    OkHttpStreamFetcher fetcher = new OkHttpStreamFetcher(factory, new GlideUrl(TEST_URL));
    RecordingCallback callback = new RecordingCallback();

    fetcher.loadData(Priority.HIGH, callback);

    FakeCall call = factory.lastCall;
    assertThat(call).isNotNull();
    assertThat(call.enqueuedCallback).isSameInstanceAs(fetcher);

    Response response =
        new Response.Builder()
            .request(call.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(ResponseBody.create(expectedBytes, MediaType.get("image/png")))
            .build();
    call.enqueuedCallback.onResponse(call.asCall(), response);

    assertThat(callback.loadFailedCount).isEqualTo(0);
    assertThat(callback.dataReadyCount).isEqualTo(1);
    assertThat(callback.data).isInstanceOf(ContentLengthInputStream.class);
    assertThat(callback.data.available()).isEqualTo(expectedBytes.length);
    assertThat(readAllBytes(callback.data)).isEqualTo(expectedBytes);
  }

  @Test
  public void loadData_on200OkWithTruncatedBody_enforcesDeclaredContentLength() throws IOException {
    byte[] shortBytes = "short".getBytes(StandardCharsets.UTF_8);
    long declaredContentLength = shortBytes.length + 10L;
    TrackingResponseBody responseBody =
        new TrackingResponseBody(
            new ByteArrayInputStream(shortBytes), declaredContentLength, /* throwOnClose= */ false);

    FakeCallFactory factory = new FakeCallFactory();
    OkHttpStreamFetcher fetcher = new OkHttpStreamFetcher(factory, new GlideUrl(TEST_URL));
    RecordingCallback callback = new RecordingCallback();

    fetcher.loadData(Priority.NORMAL, callback);

    FakeCall call = factory.lastCall;
    Response response =
        new Response.Builder()
            .request(call.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(responseBody)
            .build();
    call.enqueuedCallback.onResponse(call.asCall(), response);

    assertThat(callback.data).isInstanceOf(ContentLengthInputStream.class);
    assertThrows(IOException.class, () -> readAllBytes(callback.data));
  }

  @Test
  public void loadData_propagatesAllGlideUrlHeadersOnOutgoingRequest() {
    LazyHeaders headers =
        new LazyHeaders.Builder()
            .setHeader("User-Agent", "GlideTestAgent/5.0")
            .addHeader("Authorization", "Bearer secret-token")
            .addHeader("X-Custom-Header", "custom-value")
            .addHeader("Accept", "image/webp,image/*")
            .build();
    GlideUrl glideUrl = new GlideUrl(TEST_URL, headers);
    FakeCallFactory factory = new FakeCallFactory();
    OkHttpStreamFetcher fetcher = new OkHttpStreamFetcher(factory, glideUrl);
    RecordingCallback callback = new RecordingCallback();

    fetcher.loadData(Priority.NORMAL, callback);

    assertThat(factory.lastCall).isNotNull();
    Request outgoingRequest = factory.lastCall.request();
    assertThat(outgoingRequest.url().toString()).isEqualTo(glideUrl.toStringUrl());
    Map<String, String> expectedHeaders = glideUrl.getHeaders();
    assertThat(expectedHeaders).isNotEmpty();
    for (Map.Entry<String, String> entry : expectedHeaders.entrySet()) {
      assertThat(outgoingRequest.header(entry.getKey())).isEqualTo(entry.getValue());
    }
  }

  @Test
  public void loadData_onNon2xxResponse_invokesOnLoadFailedWithHttpException() throws IOException {
    FakeCallFactory factory = new FakeCallFactory();
    OkHttpStreamFetcher fetcher = new OkHttpStreamFetcher(factory, new GlideUrl(TEST_URL));
    RecordingCallback callback = new RecordingCallback();

    fetcher.loadData(Priority.NORMAL, callback);

    FakeCall call = factory.lastCall;
    Response response =
        new Response.Builder()
            .request(call.request())
            .protocol(Protocol.HTTP_1_1)
            .code(404)
            .message("Not Found")
            .body(ResponseBody.create("missing", MediaType.get("text/plain")))
            .build();
    call.enqueuedCallback.onResponse(call.asCall(), response);

    assertThat(callback.dataReadyCount).isEqualTo(0);
    assertThat(callback.loadFailedCount).isEqualTo(1);
    assertThat(callback.error).isInstanceOf(HttpException.class);
    HttpException httpException = (HttpException) callback.error;
    assertThat(httpException.getStatusCode()).isEqualTo(404);
    assertThat(httpException.getMessage()).contains("Not Found");
  }

  @Test
  public void loadData_on500Response_invokesOnLoadFailedWithHttpException() throws IOException {
    FakeCallFactory factory = new FakeCallFactory();
    OkHttpStreamFetcher fetcher = new OkHttpStreamFetcher(factory, new GlideUrl(TEST_URL));
    RecordingCallback callback = new RecordingCallback();

    fetcher.loadData(Priority.LOW, callback);

    FakeCall call = factory.lastCall;
    Response response =
        new Response.Builder()
            .request(call.request())
            .protocol(Protocol.HTTP_1_1)
            .code(500)
            .message("Internal Server Error")
            .body(ResponseBody.create("error", MediaType.get("text/plain")))
            .build();
    call.enqueuedCallback.onResponse(call.asCall(), response);

    assertThat(callback.dataReadyCount).isEqualTo(0);
    assertThat(callback.loadFailedCount).isEqualTo(1);
    assertThat(callback.error).isInstanceOf(HttpException.class);
    HttpException httpException = (HttpException) callback.error;
    assertThat(httpException.getStatusCode()).isEqualTo(500);
    assertThat(httpException.getMessage()).contains("Internal Server Error");
  }

  @Test
  public void loadData_onNetworkIoException_invokesOnLoadFailedWithExactException() {
    FakeCallFactory factory = new FakeCallFactory();
    OkHttpStreamFetcher fetcher = new OkHttpStreamFetcher(factory, new GlideUrl(TEST_URL));
    RecordingCallback callback = new RecordingCallback();

    fetcher.loadData(Priority.IMMEDIATE, callback);

    IOException networkFailure = new IOException("connection reset");
    FakeCall call = factory.lastCall;
    call.enqueuedCallback.onFailure(call.asCall(), networkFailure);

    assertThat(callback.dataReadyCount).isEqualTo(0);
    assertThat(callback.loadFailedCount).isEqualTo(1);
    assertThat(callback.error).isSameInstanceAs(networkFailure);
  }

  @Test
  public void cleanup_closesStreamAndResponseBodyAndClearsCallback() throws IOException {
    byte[] payload = "cleanup-test".getBytes(StandardCharsets.UTF_8);
    TrackingResponseBody responseBody =
        new TrackingResponseBody(
            new ByteArrayInputStream(payload), payload.length, /* throwOnClose= */ false);

    FakeCallFactory factory = new FakeCallFactory();
    OkHttpStreamFetcher fetcher = new OkHttpStreamFetcher(factory, new GlideUrl(TEST_URL));
    RecordingCallback callback = new RecordingCallback();

    fetcher.loadData(Priority.NORMAL, callback);

    FakeCall call = factory.lastCall;
    Response response =
        new Response.Builder()
            .request(call.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(responseBody)
            .build();
    call.enqueuedCallback.onResponse(call.asCall(), response);

    fetcher.cleanup();

    assertThat(responseBody.streamClosed).isTrue();
    assertThat(responseBody.streamClosedBeforeBodyClose).isTrue();
    assertThat(responseBody.bodyClosed).isTrue();
    assertThrows(
        NullPointerException.class,
        () -> fetcher.onFailure(call.asCall(), new IOException("late failure")));
    assertThat(callback.loadFailedCount).isEqualTo(0);
  }

  @Test
  public void cleanup_whenStreamCloseThrowsIoException_ignoresErrorAndStillClosesResponseBody()
      throws IOException {
    byte[] payload = "close-throws".getBytes(StandardCharsets.UTF_8);
    TrackingResponseBody responseBody =
        new TrackingResponseBody(
            new ByteArrayInputStream(payload), payload.length, /* throwOnClose= */ true);

    FakeCallFactory factory = new FakeCallFactory();
    OkHttpStreamFetcher fetcher = new OkHttpStreamFetcher(factory, new GlideUrl(TEST_URL));
    RecordingCallback callback = new RecordingCallback();

    fetcher.loadData(Priority.NORMAL, callback);

    FakeCall call = factory.lastCall;
    Response response =
        new Response.Builder()
            .request(call.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(responseBody)
            .build();
    call.enqueuedCallback.onResponse(call.asCall(), response);

    fetcher.cleanup();

    assertThat(responseBody.streamClosed).isTrue();
    assertThat(responseBody.streamClosedBeforeBodyClose).isTrue();
    assertThat(responseBody.bodyClosed).isTrue();
    assertThrows(
        NullPointerException.class,
        () -> fetcher.onFailure(call.asCall(), new IOException("late failure")));
    assertThat(callback.loadFailedCount).isEqualTo(0);
  }

  @Test
  public void cleanup_beforeLoadData_isSafeNoOp() {
    FakeCallFactory factory = new FakeCallFactory();
    OkHttpStreamFetcher fetcher = new OkHttpStreamFetcher(factory, new GlideUrl(TEST_URL));

    fetcher.cleanup();

    assertThat(factory.lastCall).isNull();
  }

  @Test
  public void cancel_cancelsActiveCall() {
    FakeCallFactory factory = new FakeCallFactory();
    OkHttpStreamFetcher fetcher = new OkHttpStreamFetcher(factory, new GlideUrl(TEST_URL));
    RecordingCallback callback = new RecordingCallback();

    fetcher.loadData(Priority.NORMAL, callback);
    assertThat(factory.lastCall.isCanceled()).isFalse();

    fetcher.cancel();

    assertThat(factory.lastCall.isCanceled()).isTrue();
    assertThat(factory.lastCall.cancelCount).isEqualTo(1);
  }

  @Test
  public void cancel_beforeLoadData_isSafeNoOp() {
    FakeCallFactory factory = new FakeCallFactory();
    OkHttpStreamFetcher fetcher = new OkHttpStreamFetcher(factory, new GlideUrl(TEST_URL));

    fetcher.cancel();

    assertThat(factory.lastCall).isNull();
  }

  @Test
  public void cancel_afterCleanup_isSafe() throws IOException {
    byte[] payload = "cancel-after-cleanup".getBytes(StandardCharsets.UTF_8);
    TrackingResponseBody responseBody =
        new TrackingResponseBody(
            new ByteArrayInputStream(payload), payload.length, /* throwOnClose= */ false);

    FakeCallFactory factory = new FakeCallFactory();
    OkHttpStreamFetcher fetcher = new OkHttpStreamFetcher(factory, new GlideUrl(TEST_URL));
    RecordingCallback callback = new RecordingCallback();

    fetcher.loadData(Priority.NORMAL, callback);
    FakeCall call = factory.lastCall;
    Response response =
        new Response.Builder()
            .request(call.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(responseBody)
            .build();
    call.enqueuedCallback.onResponse(call.asCall(), response);

    fetcher.cleanup();
    fetcher.cancel();

    assertThat(call.isCanceled()).isTrue();
    assertThat(call.cancelCount).isEqualTo(1);
  }

  @Test
  public void getDataClass_returnsInputStreamClass() {
    OkHttpStreamFetcher fetcher =
        new OkHttpStreamFetcher(new FakeCallFactory(), new GlideUrl(TEST_URL));

    assertThat(fetcher.getDataClass()).isEqualTo(InputStream.class);
  }

  @Test
  public void getDataSource_returnsRemote() {
    OkHttpStreamFetcher fetcher =
        new OkHttpStreamFetcher(new FakeCallFactory(), new GlideUrl(TEST_URL));

    assertThat(fetcher.getDataSource()).isEqualTo(DataSource.REMOTE);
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

  private static final class RecordingCallback implements DataCallback<InputStream> {
    @Nullable InputStream data;
    @Nullable Exception error;
    int dataReadyCount;
    int loadFailedCount;

    @Override
    public void onDataReady(@Nullable InputStream data) {
      this.data = data;
      this.dataReadyCount++;
    }

    @Override
    public void onLoadFailed(@NonNull Exception e) {
      this.error = e;
      this.loadFailedCount++;
    }
  }

  private static final class FakeCallFactory implements Call.Factory {
    @Nullable FakeCall lastCall;

    @NonNull
    @Override
    public Call newCall(@NonNull Request request) {
      lastCall = new FakeCall(request);
      return lastCall.asCall();
    }
  }

  private static final class FakeCall {
    private final Request request;
    private final Call callProxy;
    @Nullable Callback enqueuedCallback;
    private boolean executed;
    private boolean canceled;
    int cancelCount;

    FakeCall(Request request) {
      this.request = request;
      this.callProxy =
          (Call)
              Proxy.newProxyInstance(
                  Call.class.getClassLoader(),
                  new Class<?>[] {Call.class},
                  (proxy, method, args) -> {
                    switch (method.getName()) {
                      case "request":
                        return this.request;
                      case "execute":
                        throw new UnsupportedOperationException(
                            "Synchronous execute() is not used by fetcher");
                      case "enqueue":
                        this.executed = true;
                        this.enqueuedCallback = (Callback) args[0];
                        return null;
                      case "cancel":
                        this.canceled = true;
                        this.cancelCount++;
                        return null;
                      case "isExecuted":
                        return this.executed;
                      case "isCanceled":
                        return this.canceled;
                      case "timeout":
                        return Timeout.NONE;
                      case "clone":
                        return new FakeCall(this.request).asCall();
                      case "equals":
                        return proxy == args[0];
                      case "hashCode":
                        return System.identityHashCode(proxy);
                      case "toString":
                        return "FakeCall(" + this.request.url() + ")";
                      default:
                        throw new UnsupportedOperationException(
                            "Unexpected Call method: " + method.getName());
                    }
                  });
    }

    Call asCall() {
      return callProxy;
    }

    Request request() {
      return request;
    }

    boolean isCanceled() {
      return canceled;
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
      return MediaType.get("application/octet-stream");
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
    public void close() {
      streamClosedBeforeBodyClose = streamClosed;
      bodyClosed = true;
      super.close();
    }
  }
}
