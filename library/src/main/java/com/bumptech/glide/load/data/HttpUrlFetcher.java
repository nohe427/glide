package com.bumptech.glide.load.data;

import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import com.bumptech.glide.Priority;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.HttpException;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.util.ContentLengthInputStream;
import com.bumptech.glide.util.GlideLogger;
import com.bumptech.glide.util.LogTime;
import com.bumptech.glide.util.Synthetic;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLConnection;
import java.util.HashMap;
import java.util.Map;

/** A DataFetcher that retrieves an {@link java.io.InputStream} for a Url. */
public class HttpUrlFetcher implements DataFetcher<InputStream> {
  private static final String TAG = "HttpUrlFetcher";
  private static final int MAXIMUM_REDIRECTS = 5;
  @VisibleForTesting static final String REDIRECT_HEADER_FIELD = "Location";

  @VisibleForTesting
  static final HttpUrlConnectionFactory DEFAULT_CONNECTION_FACTORY =
      new DefaultHttpUrlConnectionFactory();

  /** Returned when a connection error prevented us from receiving an http error. */
  @VisibleForTesting static final int INVALID_STATUS_CODE = -1;

  private final GlideUrl glideUrl;
  private final int timeout;
  private final HttpUrlConnectionFactory connectionFactory;
  private final boolean stripSensitiveHeadersOnCrossOriginRedirects;

  private HttpURLConnection urlConnection;
  private InputStream stream;
  private volatile boolean isCancelled;

  public HttpUrlFetcher(GlideUrl glideUrl, int timeout) {
    this(glideUrl, timeout, /* stripSensitiveHeadersOnCrossOriginRedirects= */ true);
  }

  /**
   * stripSensitiveHeadersOnCrossOriginRedirects is part of an experiment and the constructor can be
   * removed in a future version.
   */
  public HttpUrlFetcher(
      GlideUrl glideUrl, int timeout, boolean stripSensitiveHeadersOnCrossOriginRedirects) {
    this(
        glideUrl, timeout, DEFAULT_CONNECTION_FACTORY, stripSensitiveHeadersOnCrossOriginRedirects);
  }

  @VisibleForTesting
  HttpUrlFetcher(GlideUrl glideUrl, int timeout, HttpUrlConnectionFactory connectionFactory) {
    this(
        glideUrl,
        timeout,
        connectionFactory,
        /* stripSensitiveHeadersOnCrossOriginRedirects= */ true);
  }

  @VisibleForTesting
  HttpUrlFetcher(
      GlideUrl glideUrl,
      int timeout,
      HttpUrlConnectionFactory connectionFactory,
      boolean stripSensitiveHeadersOnCrossOriginRedirects) {
    this.glideUrl = glideUrl;
    this.timeout = timeout;
    this.connectionFactory = connectionFactory;
    this.stripSensitiveHeadersOnCrossOriginRedirects = stripSensitiveHeadersOnCrossOriginRedirects;
  }

  @Override
  public void loadData(
      @NonNull Priority priority, @NonNull DataCallback<? super InputStream> callback) {
    long startTime = LogTime.getLogTime();
    try {
      InputStream result = loadDataWithRedirects(glideUrl.toURL(), 0, null, glideUrl.getHeaders());
      callback.onDataReady(result);
    } catch (IOException e) {
      if (GlideLogger.isLoggable(TAG, GlideLogger.DEBUG)) {
        GlideLogger.d(TAG, "Failed to load data for url", e);
      }
      callback.onLoadFailed(e);
    } finally {
      if (GlideLogger.isLoggable(TAG, GlideLogger.VERBOSE)) {
        GlideLogger.v(
            TAG, "Finished http url fetcher fetch in " + LogTime.getElapsedMillis(startTime));
      }
    }
  }

  private InputStream loadDataWithRedirects(
      URL url, int redirects, URL lastUrl, Map<String, String> headers) throws HttpException {
    if (isCancelled) {
      return null;
    }
    validateHttpProtocol(url, INVALID_STATUS_CODE);
    if (redirects >= MAXIMUM_REDIRECTS) {
      throw new HttpException(
          "Too many (> " + MAXIMUM_REDIRECTS + ") redirects!", INVALID_STATUS_CODE);
    } else {
      // Comparing the URLs using .equals performs additional network I/O and is generally broken.
      // See http://michaelscharf.blogspot.com/2006/11/javaneturlequals-and-hashcode-make.html.
      try {
        if (lastUrl != null && url.toURI().equals(lastUrl.toURI())) {
          throw new HttpException("In re-direct loop", INVALID_STATUS_CODE);
        }
      } catch (URISyntaxException e) {
        // Do nothing, this is best effort.
      }
    }

    urlConnection = buildAndConfigureConnection(url, headers);

    try {
      // Connect explicitly to avoid errors in decoders if connection fails.
      urlConnection.connect();
      // Set the stream so that it's closed in cleanup to avoid resource leaks. See #2352.
      stream = urlConnection.getInputStream();
    } catch (IOException e) {
      throw new HttpException(
          "Failed to connect or obtain data", getHttpStatusCodeOrInvalid(urlConnection), e);
    }

    if (isCancelled) {
      return null;
    }

    final int statusCode = getHttpStatusCodeOrInvalid(urlConnection);
    if (isHttpOk(statusCode)) {
      return getStreamForSuccessfulRequest(urlConnection);
    } else if (isHttpRedirect(statusCode)) {
      String redirectUrlString = urlConnection.getHeaderField(REDIRECT_HEADER_FIELD);
      if (redirectUrlString == null || redirectUrlString.isEmpty()) {
        throw new HttpException("Received empty or null redirect url", statusCode);
      }
      URL redirectUrl;
      try {
        redirectUrl = new URL(url, redirectUrlString);
      } catch (MalformedURLException e) {
        cleanup();
        throw new HttpException("Bad redirect url: " + redirectUrlString, statusCode, e);
      }
      // Closing the stream specifically is required to avoid leaking ResponseBodys in addition
      // to disconnecting the url connection below. See #2352.
      cleanup();
      validateHttpProtocol(redirectUrl, statusCode);
      Map<String, String> redirectHeaders =
          stripSensitiveHeadersOnCrossOriginRedirects
              ? getRedirectHeaders(url, redirectUrl, headers)
              : headers;
      return loadDataWithRedirects(redirectUrl, redirects + 1, url, redirectHeaders);
    } else if (statusCode == INVALID_STATUS_CODE) {
      throw new HttpException(statusCode);
    } else {
      try {
        throw new HttpException(urlConnection.getResponseMessage(), statusCode);
      } catch (IOException e) {
        throw new HttpException("Failed to get a response message", statusCode, e);
      }
    }
  }

  @Synthetic
  static void validateHttpProtocol(URL url, int statusCode) throws HttpException {
    String protocol = url.getProtocol();
    if (!"http".equalsIgnoreCase(protocol) && !"https".equalsIgnoreCase(protocol)) {
      throw new HttpException("Unsupported URL protocol: " + protocol, statusCode);
    }
  }

  private static Map<String, String> getRedirectHeaders(
      URL currentUrl, URL redirectUrl, Map<String, String> headers) {
    if (headers.isEmpty() || isSameOrigin(currentUrl, redirectUrl)) {
      return headers;
    }
    Map<String, String> sanitizedHeaders = new HashMap<>();
    for (Map.Entry<String, String> entry : headers.entrySet()) {
      if (!isSensitiveHeader(entry.getKey())) {
        sanitizedHeaders.put(entry.getKey(), entry.getValue());
      }
    }
    return sanitizedHeaders;
  }

  private static boolean isSensitiveHeader(String headerName) {
    return "Authorization".equalsIgnoreCase(headerName)
        || "Proxy-Authorization".equalsIgnoreCase(headerName)
        || "Cookie".equalsIgnoreCase(headerName)
        || "Cookie2".equalsIgnoreCase(headerName);
  }

  private static boolean isSameOrigin(URL a, URL b) {
    String hostA = a.getHost() == null ? "" : a.getHost();
    String hostB = b.getHost() == null ? "" : b.getHost();
    int portA = a.getPort() == -1 ? a.getDefaultPort() : a.getPort();
    int portB = b.getPort() == -1 ? b.getDefaultPort() : b.getPort();
    return a.getProtocol().equalsIgnoreCase(b.getProtocol())
        && hostA.equalsIgnoreCase(hostB)
        && portA == portB;
  }

  private static int getHttpStatusCodeOrInvalid(HttpURLConnection urlConnection) {
    try {
      return urlConnection.getResponseCode();
    } catch (IOException e) {
      if (GlideLogger.isLoggable(TAG, GlideLogger.DEBUG)) {
        GlideLogger.d(TAG, "Failed to get a response code", e);
      }
    }
    return INVALID_STATUS_CODE;
  }

  private HttpURLConnection buildAndConfigureConnection(URL url, Map<String, String> headers)
      throws HttpException {
    HttpURLConnection urlConnection;
    try {
      urlConnection = connectionFactory.build(url);
    } catch (IOException e) {
      throw new HttpException("URL.openConnection threw", /* statusCode= */ 0, e);
    }
    for (Map.Entry<String, String> headerEntry : headers.entrySet()) {
      urlConnection.addRequestProperty(headerEntry.getKey(), headerEntry.getValue());
    }
    urlConnection.setConnectTimeout(timeout);
    urlConnection.setReadTimeout(timeout);
    urlConnection.setUseCaches(false);
    urlConnection.setDoInput(true);
    // Stop the urlConnection instance of HttpUrlConnection from following redirects so that
    // redirects will be handled by recursive calls to this method, loadDataWithRedirects.
    urlConnection.setInstanceFollowRedirects(false);
    return urlConnection;
  }

  // Referencing constants is less clear than a simple static method.
  private static boolean isHttpOk(int statusCode) {
    return statusCode / 100 == 2;
  }

  // Referencing constants is less clear than a simple static method.
  private static boolean isHttpRedirect(int statusCode) {
    return statusCode / 100 == 3;
  }

  private InputStream getStreamForSuccessfulRequest(HttpURLConnection urlConnection)
      throws HttpException {
    try {
      String contentEncoding = urlConnection.getContentEncoding();
      if (contentEncoding == null || contentEncoding.isEmpty()) {
        int contentLength = urlConnection.getContentLength();
        stream = ContentLengthInputStream.obtain(urlConnection.getInputStream(), contentLength);
      } else {
        if (GlideLogger.isLoggable(TAG, GlideLogger.DEBUG)) {
          GlideLogger.d(TAG, "Got non empty content encoding: " + contentEncoding);
        }
        stream = urlConnection.getInputStream();
      }
    } catch (IOException e) {
      throw new HttpException(
          "Failed to obtain InputStream", getHttpStatusCodeOrInvalid(urlConnection), e);
    }
    return stream;
  }

  @Override
  public void cleanup() {
    if (stream != null) {
      try {
        stream.close();
      } catch (IOException e) {
        // Ignore
      }
      stream = null;
    }
    if (urlConnection != null) {
      urlConnection.disconnect();
    }
    urlConnection = null;
  }

  @Override
  public void cancel() {
    // TODO: we should consider disconnecting the url connection here, but we can't do so
    // directly because cancel is often called on the main thread.
    isCancelled = true;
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

  interface HttpUrlConnectionFactory {
    HttpURLConnection build(URL url) throws IOException;
  }

  private static class DefaultHttpUrlConnectionFactory implements HttpUrlConnectionFactory {

    @Synthetic
    DefaultHttpUrlConnectionFactory() {}

    @Override
    public HttpURLConnection build(URL url) throws IOException {
      validateHttpProtocol(url, INVALID_STATUS_CODE);
      URLConnection connection = url.openConnection();
      if (!(connection instanceof HttpURLConnection)) {
        throw new HttpException(
            "Expected HttpURLConnection, got " + connection.getClass().getName(),
            INVALID_STATUS_CODE);
      }
      return (HttpURLConnection) connection;
    }
  }
}
