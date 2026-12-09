package com.bumptech.glide.integration.okhttp;

import android.util.Log;
import androidx.annotation.NonNull;
import com.bumptech.glide.Priority;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.HttpException;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.util.ContentLengthInputStream;
import com.bumptech.glide.util.Preconditions;
import com.squareup.okhttp.Call;
import com.squareup.okhttp.Callback;
import com.squareup.okhttp.HttpUrl;
import com.squareup.okhttp.OkHttpClient;
import com.squareup.okhttp.Request;
import com.squareup.okhttp.Response;
import com.squareup.okhttp.ResponseBody;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.ProtocolException;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Fetches an {@link InputStream} using the okhttp library.
 *
 * @deprecated OkHttp 2.7.5 is end-of-life. Use {@code :integration:okhttp3} ({@code
 *     com.github.bumptech.glide:okhttp3-integration}, {@code
 *     com.bumptech.glide.integration.okhttp3.OkHttpStreamFetcher}) on Android, or {@code
 *     :glide-ktor} ({@code com.github.bumptech.glide:glide-ktor}) for Kotlin Multiplatform.
 */
@Deprecated
public class OkHttpStreamFetcher implements DataFetcher<InputStream> {
  private static final String TAG = "OkHttpFetcher";
  private static final int MAX_REDIRECTS = 20;
  private static final Map<OkHttpClient, OkHttpClient> NO_REDIRECT_CLIENT_CACHE =
      new WeakHashMap<>();
  private static volatile CachedNoRedirectClient lastNoRedirectClient;

  private final OkHttpClient client;
  private final GlideUrl url;
  private InputStream stream;
  private ResponseBody responseBody;
  private DataCallback<? super InputStream> callback;
  // call may be accessed on the main thread while the object is in use on other threads. All other
  // accesses to variables may occur on different threads, but only one at a time.
  private volatile Call call;
  private volatile boolean isCancelled;

  // Public API.
  @SuppressWarnings("WeakerAccess")
  public OkHttpStreamFetcher(OkHttpClient client, GlideUrl url) {
    this.client = client;
    this.url = url;
  }

  @Override
  public void loadData(
      @NonNull Priority priority, @NonNull final DataCallback<? super InputStream> callback) {
    Request.Builder requestBuilder = new Request.Builder().url(url.toStringUrl());
    boolean hasCrossOriginSensitiveHeaders = false;
    Map<String, String> headers = url.getHeaders();
    if (!headers.isEmpty()) {
      for (Map.Entry<String, String> headerEntry : headers.entrySet()) {
        String key = headerEntry.getKey();
        if (!hasCrossOriginSensitiveHeaders && isOkHttpPreservedSensitiveHeader(key)) {
          hasCrossOriginSensitiveHeaders = true;
        }
        requestBuilder.addHeader(key, headerEntry.getValue());
      }
    }
    Request request = requestBuilder.build();
    this.callback = callback;

    OkHttpClient callClient = client;
    Callback callCallback;
    if (hasCrossOriginSensitiveHeaders && client != null && client.getFollowRedirects()) {
      OkHttpClient noRedirectClient = getOrCreateNoRedirectClient(client);
      callClient = noRedirectClient;
      callCallback =
          new RedirectCallback(
              this, noRedirectClient, client.getFollowSslRedirects(), request);
    } else {
      callCallback = new DirectCallback(this);
    }

    call = callClient.newCall(request);
    if (isCancelled) {
      call.cancel();
    }
    call.enqueue(callCallback);
  }

  @Override
  public void cleanup() {
    try {
      if (stream != null) {
        stream.close();
      }
    } catch (IOException e) {
      // Ignored
    }
    if (responseBody != null) {
      try {
        responseBody.close();
      } catch (IOException e) {
        // Ignored.
      }
    }
    callback = null;
  }

  @Override
  public void cancel() {
    isCancelled = true;
    Call local = call;
    if (local != null) {
      local.cancel();
    }
  }

  void onRequestFailure(IOException e) {
    if (Log.isLoggable(TAG, Log.DEBUG)) {
      Log.d(TAG, "OkHttp failed to obtain result", e);
    }
    callback.onLoadFailed(e);
  }

  void onRequestResponse(Response response) {
    responseBody = response.body();
    if (response.isSuccessful()) {
      try {
        long contentLength = Preconditions.checkNotNull(responseBody).contentLength();
        stream = ContentLengthInputStream.obtain(responseBody.byteStream(), contentLength);
        callback.onDataReady(stream);
      } catch (IOException e) {
        if (Log.isLoggable(TAG, Log.DEBUG)) {
          Log.d(TAG, "OkHttp failed to read response body", e);
        }
        callback.onLoadFailed(e);
      }
    } else {
      callback.onLoadFailed(new HttpException(response.message(), response.code()));
    }
  }

  boolean isCanceled() {
    return isCancelled;
  }

  void onRedirectFailed(IOException e) {
    callback.onLoadFailed(e);
  }

  void enqueueRedirectCall(Call nextCall, Callback redirectCallback) {
    call = nextCall;
    if (isCancelled) {
      nextCall.cancel();
      callback.onLoadFailed(new IOException("Canceled"));
      return;
    }
    nextCall.enqueue(redirectCallback);
  }

  static boolean isOkHttpPreservedSensitiveHeader(String headerName) {
    if (headerName == null) {
      return false;
    }
    switch (headerName.length()) {
      case 6:
        return "Cookie".equalsIgnoreCase(headerName);
      case 7:
        return "Cookie2".equalsIgnoreCase(headerName);
      case 19:
        return "Proxy-Authorization".equalsIgnoreCase(headerName);
      default:
        return false;
    }
  }

  static boolean isRedirectStatusCode(int statusCode) {
    switch (statusCode) {
      case 300:
      case 301:
      case 302:
      case 303:
      case 307:
      case 308:
        return true;
      default:
        return false;
    }
  }

  static boolean isSameOrigin(HttpUrl a, HttpUrl b) {
    return a.port() == b.port() && a.scheme().equals(b.scheme()) && a.host().equals(b.host());
  }

  static OkHttpClient getOrCreateNoRedirectClient(OkHttpClient client) {
    CachedNoRedirectClient last = lastNoRedirectClient;
    if (last != null && last.source.get() == client) {
      return last.noRedirect;
    }
    synchronized (NO_REDIRECT_CLIENT_CACHE) {
      OkHttpClient cached = NO_REDIRECT_CLIENT_CACHE.get(client);
      if (cached == null) {
        cached = client.clone();
        cached.setFollowRedirects(false);
        cached.setFollowSslRedirects(false);
        NO_REDIRECT_CLIENT_CACHE.put(client, cached);
      }
      lastNoRedirectClient = new CachedNoRedirectClient(client, cached);
      return cached;
    }
  }

  private static final class CachedNoRedirectClient {
    final WeakReference<OkHttpClient> source;
    final OkHttpClient noRedirect;

    CachedNoRedirectClient(OkHttpClient source, OkHttpClient noRedirect) {
      this.source = new WeakReference<>(source);
      this.noRedirect = noRedirect;
    }
  }

  @SuppressWarnings("deprecation")
  private static final class DirectCallback implements Callback {
    private final OkHttpStreamFetcher fetcher;

    DirectCallback(OkHttpStreamFetcher fetcher) {
      this.fetcher = fetcher;
    }

    @Override
    public void onFailure(Request request, IOException e) {
      fetcher.onRequestFailure(e);
    }

    @Override
    public void onResponse(Response response) {
      fetcher.onRequestResponse(response);
    }
  }

  @SuppressWarnings("deprecation")
  private static final class RedirectCallback implements Callback {
    private final OkHttpStreamFetcher fetcher;
    private final OkHttpClient redirectClient;
    private final boolean followSslRedirects;
    private Request currentRequest;
    private int redirectCount;
    private boolean sensitiveHeadersStripped;

    RedirectCallback(
        OkHttpStreamFetcher fetcher,
        OkHttpClient redirectClient,
        boolean followSslRedirects,
        Request initialRequest) {
      this.fetcher = fetcher;
      this.redirectClient = redirectClient;
      this.followSslRedirects = followSslRedirects;
      this.currentRequest = initialRequest;
    }

    @Override
    public void onFailure(Request request, IOException e) {
      fetcher.onRequestFailure(e);
    }

    @Override
    public void onResponse(Response response) {
      if (!response.isSuccessful()
          && isRedirectStatusCode(response.code())
          && maybeFollowRedirect(response)) {
        return;
      }
      fetcher.onRequestResponse(response);
    }

    private boolean maybeFollowRedirect(@NonNull Response response) {
      String location = response.header("Location");
      if (location == null || location.isEmpty()) {
        return false;
      }
      HttpUrl currentUrl = response.request().httpUrl();
      HttpUrl nextUrl = currentUrl.resolve(location);
      if (nextUrl == null) {
        return false;
      }
      if (!followSslRedirects && !nextUrl.scheme().equals(currentUrl.scheme())) {
        return false;
      }

      ResponseBody body = response.body();
      if (body != null) {
        try {
          body.close();
        } catch (IOException e) {
          // Ignored.
        }
      }

      if (fetcher.isCanceled()) {
        fetcher.onRedirectFailed(new IOException("Canceled"));
        return true;
      }

      if (redirectCount >= MAX_REDIRECTS) {
        fetcher.onRedirectFailed(
            new ProtocolException("Too many follow-up requests: " + (redirectCount + 1)));
        return true;
      }
      redirectCount++;

      Request.Builder nextBuilder = currentRequest.newBuilder().url(nextUrl);
      if (!sensitiveHeadersStripped && !isSameOrigin(currentUrl, nextUrl)) {
        nextBuilder.removeHeader("Authorization");
        nextBuilder.removeHeader("Proxy-Authorization");
        nextBuilder.removeHeader("Cookie");
        nextBuilder.removeHeader("Cookie2");
        sensitiveHeadersStripped = true;
      }
      Request nextRequest = nextBuilder.build();
      currentRequest = nextRequest;

      fetcher.enqueueRedirectCall(redirectClient.newCall(nextRequest), this);
      return true;
    }
  }

  @NonNull
  @Override
  public Class<InputStream> getDataClass() {
    return InputStream.class;
  }

  @NonNull
  @Override
  public DataSource getDataSource() {
    return DataSource.REMOTE;
  }
}
