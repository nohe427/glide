package com.bumptech.glide.integration.volley;

import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.android.volley.Cache;
import com.android.volley.NetworkResponse;
import com.android.volley.Request;
import com.android.volley.RequestQueue;
import com.android.volley.Response;
import com.android.volley.VolleyError;
import com.android.volley.toolbox.HttpHeaderParser;
import com.bumptech.glide.Priority;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.model.GlideUrl;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Map;

/**
 * A DataFetcher backed by volley for fetching images via http.
 *
 * @deprecated The Volley integration is deprecated. Use {@code :glide-ktor} ({@code
 *     com.github.bumptech.glide:glide-ktor}) for Kotlin Multiplatform, or {@code
 *     :integration:okhttp3} ({@code com.github.bumptech.glide:okhttp3-integration}) on Android.
 */
// Public API.
@Deprecated
@SuppressWarnings({"WeakerAccess", "deprecation"})
public class VolleyStreamFetcher implements DataFetcher<InputStream> {
  private static final String TAG = "VolleyStreamFetcher";
  public static final VolleyRequestFactory DEFAULT_REQUEST_FACTORY =
      new VolleyRequestFactory() {
        @Override
        public Request<byte[]> create(
            String url,
            DataCallback<? super InputStream> callback,
            Request.Priority priority,
            Map<String, String> headers) {
          return new GlideRequest(url, callback, priority, headers);
        }
      };

  private final RequestQueue requestQueue;
  private final VolleyRequestFactory requestFactory;
  private final GlideUrl url;
  private volatile Request<byte[]> request;
  private volatile boolean isCancelled;

  /**
   * Creates a {@link VolleyStreamFetcher} using the given {@link RequestQueue} and {@link GlideUrl}.
   *
   * <p>Caller-supplied queues must use a redirect-safe HTTP stack such as {@link
   * RedirectSafeHurlStack} so sensitive request headers ({@code Authorization}, {@code
   * Proxy-Authorization}, {@code Cookie}, {@code Cookie2}) are stripped across cross-origin
   * redirects.
   */
  @SuppressWarnings("unused")
  public VolleyStreamFetcher(RequestQueue requestQueue, GlideUrl url) {
    this(requestQueue, url, DEFAULT_REQUEST_FACTORY);
  }

  /**
   * Creates a {@link VolleyStreamFetcher} using the given {@link RequestQueue}, {@link GlideUrl},
   * and {@link VolleyRequestFactory}.
   *
   * <p>Caller-supplied queues must use a redirect-safe HTTP stack such as {@link
   * RedirectSafeHurlStack} so sensitive request headers ({@code Authorization}, {@code
   * Proxy-Authorization}, {@code Cookie}, {@code Cookie2}) are stripped across cross-origin
   * redirects.
   */
  public VolleyStreamFetcher(
      RequestQueue requestQueue, GlideUrl url, VolleyRequestFactory requestFactory) {
    this.requestQueue = requestQueue;
    this.url = url;
    this.requestFactory = requestFactory;
  }

  @Override
  public void loadData(
      @NonNull Priority priority, @NonNull DataCallback<? super InputStream> callback) {
    if (isCancelled) {
      return;
    }
    String requestUrl = url.toStringUrl();
    Map<String, String> headers = url.getHeaders();
    if (isCancelled) {
      return;
    }
    Request<byte[]> created =
        requestFactory.create(requestUrl, callback, glideToVolleyPriority(priority), headers);
    request = created;
    if (isCancelled) {
      if (created != null) {
        created.cancel();
      }
      return;
    }
    requestQueue.add(created);
  }

  @Override
  public void cleanup() {
    // Do nothing.
  }

  @Override
  public void cancel() {
    isCancelled = true;
    Request<byte[]> local = request;
    if (local != null) {
      local.cancel();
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

  private static Request.Priority glideToVolleyPriority(@NonNull Priority priority) {
    switch (priority) {
      case LOW:
        return Request.Priority.LOW;
      case HIGH:
        return Request.Priority.HIGH;
      case IMMEDIATE:
        return Request.Priority.IMMEDIATE;
      default:
        return Request.Priority.NORMAL;
    }
  }

  /**
   * Default {@link com.android.volley.Request} implementation for Glide that receives errors and
   * results on volley's background thread.
   */
  // Public API.
  @SuppressWarnings("unused")
  public static class GlideRequest extends Request<byte[]> {
    private static final Comparator<String> NULL_SAFE_STRING_COMPARATOR =
        new Comparator<String>() {
          @Override
          public int compare(String left, String right) {
            if (left == null) {
              return right == null ? 0 : -1;
            }
            if (right == null) {
              return 1;
            }
            return left.compareTo(right);
          }
        };

    private volatile DataCallback<? super InputStream> callback;
    private final Priority priority;
    private final Map<String, String> headers;

    public GlideRequest(String url, DataCallback<? super InputStream> callback, Priority priority) {
      this(url, callback, priority, Collections.<String, String>emptyMap());
    }

    // setShouldCache(boolean) is final on Request and only mutates mShouldCache before returning
    // this; no overridable method is called.
    @SuppressWarnings("this-escape")
    public GlideRequest(
        String url,
        DataCallback<? super InputStream> callback,
        Priority priority,
        Map<String, String> headers) {
      super(Method.GET, url, null);
      this.callback = callback;
      this.priority = priority;
      this.headers = headers != null ? headers : Collections.<String, String>emptyMap();
      // Glide manages disk/memory caching via DiskCacheStrategy and GlideUrl; disable Volley's
      // URL-only cache by default to prevent double disk caching, header-blind hits, and
      // soft-TTL re-dispatching.
      setShouldCache(false);
    }

    @Override
    public Map<String, String> getHeaders() {
      return headers;
    }

    @Override
    public String getCacheKey() {
      String baseKey = super.getCacheKey();
      Map<String, String> requestHeaders = getHeaders();
      if (requestHeaders == null || requestHeaders.isEmpty()) {
        return baseKey;
      }
      return buildCacheKey(baseKey, requestHeaders);
    }

    @Override
    public Priority getPriority() {
      return priority;
    }

    @Override
    public void cancel() {
      super.cancel();
      if (callback != null) {
        synchronized (this) {
          callback = null;
        }
      }
    }

    @Override
    protected VolleyError parseNetworkError(VolleyError volleyError) {
      deliverFailure(volleyError);
      return super.parseNetworkError(volleyError);
    }

    @Override
    public void deliverError(VolleyError error) {
      deliverFailure(error);
      super.deliverError(error);
    }

    @Override
    protected Response<byte[]> parseNetworkResponse(NetworkResponse response) {
      DataCallback<? super InputStream> localCallback = takeCallback();
      if (response == null || response.data == null) {
        VolleyError error = new VolleyError("Null response");
        if (localCallback != null) {
          localCallback.onLoadFailed(error);
        }
        return Response.error(error);
      }
      if (localCallback != null) {
        localCallback.onDataReady(new ByteArrayInputStream(response.data));
      }
      Cache.Entry cacheEntry = shouldCache() ? HttpHeaderParser.parseCacheHeaders(response) : null;
      return Response.success(response.data, cacheEntry);
    }

    @Override
    protected void deliverResponse(byte[] response) {
      DataCallback<? super InputStream> localCallback = takeCallback();
      if (localCallback != null) {
        if (response != null) {
          localCallback.onDataReady(new ByteArrayInputStream(response));
        } else {
          localCallback.onLoadFailed(new VolleyError("Null response"));
        }
      }
    }

    private void deliverFailure(@Nullable VolleyError error) {
      DataCallback<? super InputStream> localCallback = takeCallback();
      if (localCallback != null) {
        if (Log.isLoggable(TAG, Log.DEBUG)) {
          Log.d(TAG, "Volley failed to retrieve response", error);
        }
        localCallback.onLoadFailed(
            error != null ? error : new VolleyError("Unknown Volley error"));
      }
    }

    @Nullable
    private DataCallback<? super InputStream> takeCallback() {
      if (callback == null) {
        return null;
      }
      synchronized (this) {
        DataCallback<? super InputStream> local = callback;
        if (local == null || isCanceled()) {
          callback = null;
          return null;
        }
        callback = null;
        return local;
      }
    }

    private static String buildCacheKey(String baseKey, Map<String, String> requestHeaders) {
      int size = requestHeaders.size();
      if (size == 1) {
        Map.Entry<String, String> entry = requestHeaders.entrySet().iterator().next();
        String key = entry.getKey();
        String value = entry.getValue();
        StringBuilder sb =
            new StringBuilder(
                baseKey.length()
                    + (key != null ? key.length() : 4)
                    + (value != null ? value.length() : 4)
                    + 16);
        sb.append(baseKey);
        appendHeader(sb, key, value);
        return sb.toString();
      }
      String[] keys = requestHeaders.keySet().toArray(new String[size]);
      Arrays.sort(keys, NULL_SAFE_STRING_COMPARATOR);
      StringBuilder sb = new StringBuilder(baseKey.length() + size * 32);
      sb.append(baseKey);
      for (String key : keys) {
        appendHeader(sb, key, requestHeaders.get(key));
      }
      return sb.toString();
    }

    private static void appendHeader(
        StringBuilder sb, @Nullable String key, @Nullable String value) {
      sb.append('\0');
      if (key == null) {
        sb.append("null");
      } else {
        sb.append(key.length()).append(':').append(key);
      }
      sb.append('=');
      if (value == null) {
        sb.append("null");
      } else {
        sb.append(value.length()).append(':').append(value);
      }
    }
  }
}
