package com.bumptech.glide.integration.volley;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import com.android.volley.RequestQueue;
import com.android.volley.toolbox.Volley;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.model.ModelLoaderFactory;
import com.bumptech.glide.load.model.MultiModelLoaderFactory;
import java.io.InputStream;

/**
 * A simple model loader for fetching media over http/https using Volley.
 *
 * <p>When supplying a custom {@link RequestQueue}, callers are responsible for ensuring its
 * underlying HTTP stack disables automatic {@link java.net.HttpURLConnection} redirects and strips
 * sensitive headers ({@code Authorization}, {@code Proxy-Authorization}, {@code Cookie}, {@code
 * Cookie2}) across cross-origin redirects—for example, by constructing the queue with {@code
 * Volley.newRequestQueue(context, new RedirectSafeHurlStack())}.
 *
 * @deprecated The Volley integration is deprecated. Use {@code :glide-ktor} ({@code
 *     com.github.bumptech.glide:glide-ktor}) for Kotlin Multiplatform, or {@code
 *     :integration:okhttp3} ({@code com.github.bumptech.glide:okhttp3-integration}) on Android.
 */
@Deprecated
@SuppressWarnings("deprecation")
public class VolleyUrlLoader implements ModelLoader<GlideUrl, InputStream> {

  private final RequestQueue requestQueue;
  private final VolleyRequestFactory requestFactory;

  /**
   * Constructor for a new {@link VolleyUrlLoader} using the given {@link RequestQueue}.
   *
   * <p>Caller-supplied queues must use a redirect-safe stack such as {@link RedirectSafeHurlStack}
   * so sensitive request headers are stripped across cross-origin HTTP redirects.
   */
  // Public API.
  @SuppressWarnings("unused")
  public VolleyUrlLoader(RequestQueue requestQueue) {
    this(requestQueue, VolleyStreamFetcher.DEFAULT_REQUEST_FACTORY);
  }

  /**
   * Constructor for a new {@link VolleyUrlLoader} using the given {@link RequestQueue} and {@link
   * VolleyRequestFactory}.
   *
   * <p>Caller-supplied queues must use a redirect-safe stack such as {@link RedirectSafeHurlStack}
   * so sensitive request headers are stripped across cross-origin HTTP redirects.
   */
  // Public API.
  @SuppressWarnings("WeakerAccess")
  public VolleyUrlLoader(RequestQueue requestQueue, VolleyRequestFactory requestFactory) {
    this.requestQueue = requestQueue;
    this.requestFactory = requestFactory;
  }

  @Override
  public boolean handles(@NonNull GlideUrl url) {
    return true;
  }

  @Override
  public LoadData<InputStream> buildLoadData(
      @NonNull GlideUrl url, int width, int height, @NonNull Options options) {
    return new LoadData<>(url, new VolleyStreamFetcher(requestQueue, url, requestFactory));
  }

  /** The default factory for {@link VolleyUrlLoader}s. */
  // Public API.
  @SuppressWarnings({"WeakerAccess", "deprecation"})
  public static class Factory implements ModelLoaderFactory<GlideUrl, InputStream> {
    private static volatile RequestQueue internalQueue;

    private final VolleyRequestFactory requestFactory;
    private final RequestQueue requestQueue;

    /**
     * Constructor for a new Factory that runs requests using a static singleton request queue
     * backed by {@link RedirectSafeHurlStack}.
     */
    public Factory(Context context) {
      this(getInternalQueue(context));
    }

    /**
     * Constructor for a new Factory that runs requests using the given {@link RequestQueue}.
     *
     * <p>Callers passing a custom {@link RequestQueue} must configure it with a redirect-safe stack
     * (such as {@link RedirectSafeHurlStack}) to prevent forwarding {@code Authorization}, {@code
     * Proxy-Authorization}, {@code Cookie}, or {@code Cookie2} across cross-origin redirects.
     */
    public Factory(RequestQueue requestQueue) {
      this(requestQueue, VolleyStreamFetcher.DEFAULT_REQUEST_FACTORY);
    }

    /**
     * Constructor for a new Factory with a custom Volley request factory that runs requests using
     * the given {@link RequestQueue}.
     *
     * <p>Callers passing a custom {@link RequestQueue} must configure it with a redirect-safe stack
     * (such as {@link RedirectSafeHurlStack}) to prevent forwarding {@code Authorization}, {@code
     * Proxy-Authorization}, {@code Cookie}, or {@code Cookie2} across cross-origin redirects.
     */
    public Factory(RequestQueue requestQueue, VolleyRequestFactory requestFactory) {
      this.requestFactory = requestFactory;
      this.requestQueue = requestQueue;
    }

    @NonNull
    @Override
    public ModelLoader<GlideUrl, InputStream> build(MultiModelLoaderFactory factory) {
      return new VolleyUrlLoader(requestQueue, requestFactory);
    }

    @Override
    public void teardown() {
      // Do nothing.
    }

    @VisibleForTesting
    static RequestQueue newDefaultRequestQueue(Context context) {
      return Volley.newRequestQueue(context, new RedirectSafeHurlStack());
    }

    private static RequestQueue getInternalQueue(Context context) {
      if (internalQueue == null) {
        synchronized (Factory.class) {
          if (internalQueue == null) {
            internalQueue = newDefaultRequestQueue(context);
          }
        }
      }
      return internalQueue;
    }
  }
}
