package com.bumptech.glide.integration.cronet;

import android.util.Log;
import androidx.annotation.GuardedBy;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import com.bumptech.glide.Priority;
import com.bumptech.glide.integration.cronet.ChromiumUrlLoader.Options;
import com.bumptech.glide.load.HttpException;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.load.engine.executor.GlideExecutor.UncaughtThrowableStrategy;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.load.model.Headers;
import com.google.common.base.Preconditions;
import com.google.common.base.Supplier;
import com.google.common.base.Suppliers;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import org.chromium.net.CronetException;
import org.chromium.net.UrlRequest;
import org.chromium.net.UrlRequest.Callback;
import org.chromium.net.UrlResponseInfo;

/**
 * Ensures that two simultaneous requests for exactly the same url make only a single http request.
 *
 * <p>Requests are started by Glide on multiple threads in a thread pool. An arbitrary number of
 * threads may attempt to start or cancel requests for one or more urls at once. Our goal is to
 * ensure:
 * <li>
 *
 *     <ul>
 *       A new request is made to cronet if a url is requested and no cronet request for that url is
 *       in progress
 *     </ul>
 *
 *     <ul>
 *       Subsequent requests for in progress urls do not make new requests to cronet, but are
 *       notified when the existing cronet request completes.
 *     </ul>
 *
 *     <ul>
 *       Cancelling a single request does not cancel the cronet request if multiple requests for the
 *       url have been made, but cancelling all requests for a url does cancel the cronet request.
 *     </ul>
 */
final class ChromiumRequestSerializer {
  private static final String TAG = "ChromiumSerializer";
  private static final int DEFAULT_HTTP_PORT = 80;
  private static final int DEFAULT_HTTPS_PORT = 443;
  private static final int MIN_PORT = 1;
  private static final int MAX_PORT = 65535;
  private static final int INVALID_PORT = -2;
  private static final Map<String, String> DEFAULT_GLIDE_HEADERS = Headers.DEFAULT.getHeaders();

  private static final Map<Priority, Integer> GLIDE_TO_CHROMIUM_PRIORITY =
      new EnumMap<>(Priority.class);
  // Memoized so that all callers can share an instance.
  // Suppliers.memoize() is thread safe. See google3/java/com/google/common/base/Suppliers.java
  private static final Supplier<Executor> GLIDE_EXECUTOR_SUPPLIER =
      Suppliers.memoize(
          new Supplier<Executor>() {
            @Override
            public GlideExecutor get() {
              // Allow network operations, but use a single thread. See b/37684357.
              return GlideExecutor.newSourceExecutor(
                  1 /*threadCount*/, "chromium-serializer", UncaughtThrowableStrategy.DEFAULT);
            }
          });

  private abstract static class PriorityRunnable implements Runnable, Comparable<PriorityRunnable> {

    private final int priority;

    private PriorityRunnable(Priority priority) {
      this.priority = priority.ordinal();
    }

    @Override
    public final int compareTo(PriorityRunnable another) {
      if (another.priority > this.priority) {
        return -1;
      } else if (another.priority < this.priority) {
        return 1;
      }
      return 0;
    }
  }

  static {
    GLIDE_TO_CHROMIUM_PRIORITY.put(Priority.IMMEDIATE, UrlRequest.Builder.REQUEST_PRIORITY_HIGHEST);
    GLIDE_TO_CHROMIUM_PRIORITY.put(Priority.HIGH, UrlRequest.Builder.REQUEST_PRIORITY_MEDIUM);
    GLIDE_TO_CHROMIUM_PRIORITY.put(Priority.NORMAL, UrlRequest.Builder.REQUEST_PRIORITY_LOW);
    GLIDE_TO_CHROMIUM_PRIORITY.put(Priority.LOW, UrlRequest.Builder.REQUEST_PRIORITY_LOWEST);
  }

  private final JobPool jobPool;

  @GuardedBy("this")
  private final Map<GlideUrl, Job> jobs = new HashMap<>();

  private final CronetRequestFactory requestFactory;
  @Nullable private final DataLogger dataLogger;
  private final Options options;
  private final BufferQueue.BufferAllocator bufferAllocator;

  ChromiumRequestSerializer(
      CronetRequestFactory requestFactory,
      @Nullable DataLogger dataLogger,
      @Nullable final GlideExecutor executor) {
    this(requestFactory, dataLogger, executor, Options.DEFAULT);
  }

  ChromiumRequestSerializer(
      CronetRequestFactory requestFactory,
      @Nullable DataLogger dataLogger,
      @Nullable final GlideExecutor executor,
      Options options) {
    this(requestFactory, dataLogger, executor, options, ByteBuffer::allocateDirect);
  }

  ChromiumRequestSerializer(
      CronetRequestFactory requestFactory,
      @Nullable DataLogger dataLogger,
      @Nullable final GlideExecutor executor,
      Options options,
      BufferQueue.BufferAllocator bufferAllocator) {
    this.requestFactory = requestFactory;
    this.dataLogger = dataLogger;
    this.options = Preconditions.checkNotNull(options);
    this.bufferAllocator = Preconditions.checkNotNull(bufferAllocator);
    if (executor == null) {
      this.jobPool = new JobPool(GLIDE_EXECUTOR_SUPPLIER);
    } else {
      this.jobPool =
          new JobPool(
              new Supplier<Executor>() {
                @Override
                public Executor get() {
                  return executor;
                }
              });
    }
  }

  void startRequest(Priority priority, GlideUrl glideUrl, Listener listener) {
    boolean startNewRequest = false;
    Job job;
    final int jobGeneration;
    final int expectedRequestToken;
    synchronized (this) {
      job = jobs.get(glideUrl);
      if (job == null) {
        startNewRequest = true;
        boolean unpooled = options.discardBuffersOnCancel();
        job = unpooled ? jobPool.createUnpooled(glideUrl) : jobPool.get(glideUrl);
        job.priority = priority;
        jobs.put(glideUrl, job);
      }
      jobGeneration = job.addListenerAndGetGeneration(listener);
      expectedRequestToken = job.currentRequestToken();
    }

    if (startNewRequest) {
      boolean started = false;
      try {
        if (Log.isLoggable(TAG, Log.VERBOSE)) {
          Log.v(TAG, "Fetching image url using cronet" + " url: " + glideUrl);
        }
        final UrlRequest cronetRequest =
            requestFactory
                .newRequest(
                    glideUrl.toStringUrl(),
                    GLIDE_TO_CHROMIUM_PRIORITY.get(priority),
                    glideUrl.getHeaders(),
                    job)
                .build();
        cronetRequest.start();
        started = true;

        // It's possible we will be cancelled between adding the job to the job list and starting
        // the corresponding request. We don't want to hold a lock while starting the request,
        // because starting the request may block for a while and we need cancellation to happen
        // quickly (it happens on the main thread). Publish cronetRequest or detect pre-start
        // cancellation under ChromiumRequestSerializer.this, checking jobGeneration and
        // expectedRequestToken in case start() already finished, redirected cross-origin, or
        // returned this Job to jobPool.
        if (job.publishRequestOrShouldCancel(jobGeneration, expectedRequestToken, cronetRequest)) {
          cronetRequest.cancel();
        }
      } catch (RuntimeException e) {
        if (!started) {
          job.failBeforeStart(jobGeneration, e);
        } else {
          throw e;
        }
      } catch (Throwable t) {
        if (!started) {
          job.failBeforeStart(jobGeneration, new RuntimeException(t));
        }
        throw t;
      }
    }
  }

  void cancelRequest(GlideUrl glideUrl, Listener listener) {
    cancelRequest(glideUrl, listener, /* beforeRemoveListener= */ null);
  }

  @VisibleForTesting
  void cancelRequest(
      GlideUrl glideUrl, Listener listener, @Nullable Runnable beforeRemoveListener) {
    final Job job;
    synchronized (this) {
      job = jobs.get(glideUrl);
    }
    if (beforeRemoveListener != null) {
      beforeRemoveListener.run();
    }
    // Jobs may be cancelled before they are started.
    if (job != null) {
      job.removeListener(listener);
    }
  }

  private boolean guardJobIdentity() {
    return options.guardActiveJobEviction() || options.discardBuffersOnCancel();
  }

  @Nullable
  private static Exception getExceptionIfFailed(
      @Nullable UrlResponseInfo info, @Nullable Exception e, boolean wasCancelled) {
    if (wasCancelled) {
      return null;
    } else if (e != null) {
      return e;
    } else if (info == null) {
      return new HttpException(HttpException.UNKNOWN);
    } else {
      int statusCode = info.getHttpStatusCode();
      if (statusCode < 200 || statusCode >= 300) {
        return new HttpException(statusCode);
      }
    }
    return null;
  }

  private static boolean isSensitiveHeader(String headerName) {
    return "Authorization".equalsIgnoreCase(headerName)
        || "Proxy-Authorization".equalsIgnoreCase(headerName)
        || "Cookie".equalsIgnoreCase(headerName)
        || "Cookie2".equalsIgnoreCase(headerName);
  }

  private static boolean containsSensitiveHeaders(Map<String, String> headers) {
    for (String key : headers.keySet()) {
      if (isSensitiveHeader(key)) {
        return true;
      }
    }
    return false;
  }

  private static Map<String, String> stripSensitiveHeaders(Map<String, String> headers) {
    Map<String, String> sanitized = null;
    for (Map.Entry<String, String> entry : headers.entrySet()) {
      if (!isSensitiveHeader(entry.getKey())) {
        if (sanitized == null) {
          sanitized = new HashMap<>(headers.size());
        }
        sanitized.put(entry.getKey(), entry.getValue());
      }
    }
    return sanitized != null ? sanitized : Collections.emptyMap();
  }

  private static boolean isSameOrigin(@Nullable String urlA, @Nullable String urlB) {
    if (urlA == null || urlB == null || urlA.isEmpty() || urlB.isEmpty()) {
      return false;
    }
    int schemeEndA = urlA.indexOf(':');
    if (schemeEndA <= 0
        || schemeEndA + 3 >= urlA.length()
        || urlA.charAt(schemeEndA + 1) != '/'
        || urlA.charAt(schemeEndA + 2) != '/') {
      return false;
    }
    int defaultPort = defaultPortForScheme(urlA, schemeEndA);
    if (defaultPort < 0 && !isValidScheme(urlA, schemeEndA)) {
      return false;
    }
    int authorityStart = schemeEndA + 3;
    if (authorityStart >= urlB.length()
        || !urlA.regionMatches(/* ignoreCase= */ true, 0, urlB, 0, authorityStart)) {
      return false;
    }
    long originA = parseOriginHostPort(urlA, authorityStart, defaultPort);
    if (originA < 0L) {
      return false;
    }
    long originB = parseOriginHostPort(urlB, authorityStart, defaultPort);
    if (originB < 0L) {
      return false;
    }
    int hostStartA = (int) (originA >>> 42);
    int hostEndA = (int) ((originA >>> 21) & 0x1FFFFFL);
    int portA = ((int) originA & 0x1FFFF) - 2;
    int hostStartB = (int) (originB >>> 42);
    int hostEndB = (int) ((originB >>> 21) & 0x1FFFFFL);
    int portB = ((int) originB & 0x1FFFF) - 2;
    int hostLenA = hostEndA - hostStartA;
    int hostLenB = hostEndB - hostStartB;
    return portA == portB
        && hostLenA == hostLenB
        && urlA.regionMatches(/* ignoreCase= */ true, hostStartA, urlB, hostStartB, hostLenA);
  }

  private static boolean isValidScheme(String url, int schemeEnd) {
    if (!isAsciiLetter(url.charAt(0))) {
      return false;
    }
    for (int i = 1; i < schemeEnd; i++) {
      char c = url.charAt(i);
      if (isAsciiLetter(c) || isAsciiDigit(c) || c == '+' || c == '-' || c == '.') {
        continue;
      }
      return false;
    }
    return true;
  }

  private static boolean isAsciiLetter(char c) {
    if (c >= 'a' && c <= 'z') {
      return true;
    }
    return c >= 'A' && c <= 'Z';
  }

  private static boolean isAsciiDigit(char c) {
    return c >= '0' && c <= '9';
  }

  private static int defaultPortForScheme(String url, int schemeEnd) {
    if (schemeEnd == 4 && url.regionMatches(/* ignoreCase= */ true, 0, "http", 0, 4)) {
      return DEFAULT_HTTP_PORT;
    }
    if (schemeEnd == 5 && url.regionMatches(/* ignoreCase= */ true, 0, "https", 0, 5)) {
      return DEFAULT_HTTPS_PORT;
    }
    return -1;
  }

  // Single-pass authority parser. Packs hostStart (21b), hostEnd (21b), port+2 (17b) into >= 0
  // long, or -1L if malformed/too long (failing closed as cross-origin).
  private static long parseOriginHostPort(String url, int authorityStart, int defaultPort) {
    int len = url.length();
    if (len > 0x1FFFFF) {
      return -1L;
    }
    int authEnd = len;
    int hostStart = authorityStart;
    int colonIndex = -1;
    int openBracketIndex = -1;
    int closeBracketIndex = -1;
    boolean sawAt = false;
    boolean sawInvalidHostChar = false;

    for (int i = authorityStart; i < len; i++) {
      char c = url.charAt(i);
      if (c == '/' || c == '?' || c == '#') {
        authEnd = i;
        break;
      }
      if (isInvalidAuthorityChar(c)) {
        return -1L;
      }
      if (c == '@') {
        if (sawAt) {
          // Reject ambiguous multiple '@' in authority to prevent parser-differential bypasses.
          return -1L;
        }
        sawAt = true;
        hostStart = i + 1;
        colonIndex = -1;
        openBracketIndex = -1;
        closeBracketIndex = -1;
        sawInvalidHostChar = false;
      } else if (c == ':') {
        if (colonIndex < 0 && (openBracketIndex < 0 || closeBracketIndex >= 0)) {
          colonIndex = i;
        } else if (openBracketIndex < 0) {
          sawInvalidHostChar = true;
        }
      } else if (c == '[') {
        if (i != hostStart) {
          sawInvalidHostChar = true;
        }
        openBracketIndex = i;
      } else if (c == ']') {
        if (openBracketIndex < 0 || closeBracketIndex >= 0) {
          sawInvalidHostChar = true;
        } else {
          closeBracketIndex = i;
        }
      }
    }

    if (sawInvalidHostChar || authEnd <= hostStart) {
      return -1L;
    }

    int hostEnd;
    int port;
    if (url.charAt(hostStart) == '[') {
      if (closeBracketIndex <= hostStart + 1) {
        return -1L;
      }
      hostEnd = closeBracketIndex + 1;
      if (hostEnd == authEnd) {
        port = defaultPort;
      } else if (url.charAt(hostEnd) == ':') {
        port = parsePort(url, hostEnd + 1, authEnd, defaultPort);
      } else {
        return -1L;
      }
    } else {
      if (openBracketIndex >= 0 || closeBracketIndex >= 0) {
        return -1L;
      }
      if (colonIndex < 0) {
        hostEnd = authEnd;
        port = defaultPort;
      } else {
        hostEnd = colonIndex;
        port = parsePort(url, colonIndex + 1, authEnd, defaultPort);
      }
      if (hostEnd <= hostStart) {
        return -1L;
      }
    }

    if (port == INVALID_PORT) {
      return -1L;
    }
    return ((long) hostStart << 42) | ((long) hostEnd << 21) | (long) (port + 2);
  }

  private static boolean isInvalidAuthorityChar(char c) {
    if (c < '\u007f') {
      return c == '\\' || c <= ' ';
    }
    return c <= '\u009f' || Character.isWhitespace(c);
  }

  private static int parsePort(String url, int start, int end, int defaultPort) {
    if (start == end) {
      return defaultPort;
    }
    int port = 0;
    for (int i = start; i < end; i++) {
      char c = url.charAt(i);
      if (!isAsciiDigit(c)) {
        return INVALID_PORT;
      }
      port = port * 10 + (c - '0');
      if (port > MAX_PORT) {
        return INVALID_PORT;
      }
    }
    return port >= MIN_PORT ? port : INVALID_PORT;
  }

  private static final class RedirectState {
    @Nullable UrlRequest supersededRequest;
    @Nullable String currentUrl;
    @Nullable Map<String, String> currentHeaders;
    int requestToken;
  }

  /**
   * Manages a single cronet request for a single url with one or more active listeners.
   *
   * <p>Cronet requests are cancelled when all listeners are removed.
   */
  private class Job extends Callback {
    private final List<Listener> listeners = new ArrayList<>(2);

    private GlideUrl glideUrl;
    private Priority priority;

    private long startTime;

    // Incremented in clearListeners() each time this Job is returned to JobPool for reuse so
    // startRequest() can detect if a fast-finishing request already recycled this Job.
    @GuardedBy("ChromiumRequestSerializer.this")
    private int generation;

    @GuardedBy("ChromiumRequestSerializer.this")
    @Nullable
    private UrlRequest request;

    // Lazily allocated only when a cross-origin redirect with sensitive headers occurs.
    @Nullable private volatile RedirectState redirectState;

    private long endTimeMs;
    private long responseStartTimeMs;

    @GuardedBy("ChromiumRequestSerializer.this")
    private boolean isCancelled;

    @GuardedBy("ChromiumRequestSerializer.this")
    private boolean isFinished;

    private BufferQueue.Builder builder;

    @GuardedBy("ChromiumRequestSerializer.this")
    @Nullable
    private BufferQueue.DiscardableBuilder discardableBuilder;

    private final Supplier<Executor> executorSupplier;

    Job(Supplier<Executor> executorSupplier) {
      this.executorSupplier = executorSupplier;
    }

    void init(GlideUrl glideUrl) {
      synchronized (ChromiumRequestSerializer.this) {
        isCancelled = false;
        isFinished = false;
        request = null;
        if (redirectState != null) {
          redirectState = null;
        }
        discardableBuilder = null;
      }
      startTime = System.currentTimeMillis();
      responseStartTimeMs = 0;
      endTimeMs = 0;
      this.glideUrl = glideUrl;
    }

    int currentRequestToken() {
      RedirectState state = redirectState;
      return state != null ? state.requestToken : 0;
    }

    private boolean isSupersededRedirect(UrlRequest urlRequest) {
      RedirectState state = redirectState;
      return state != null && urlRequest == state.supersededRequest;
    }

    int addListenerAndGetGeneration(Listener listener) {
      synchronized (ChromiumRequestSerializer.this) {
        listeners.add(listener);
        return generation;
      }
    }

    boolean publishRequestOrShouldCancel(
        int expectedGeneration, int expectedToken, UrlRequest cronetRequest) {
      synchronized (ChromiumRequestSerializer.this) {
        if (isFinished
            || generation != expectedGeneration
            || currentRequestToken() != expectedToken) {
          // 1. isFinished / generation mismatch means cronetRequest has already completed, failed,
          //    or been cancelled and possibly recycled in jobPool.
          // 2. requestToken mismatch means a cross-origin redirect already cancelled this request
          //    and replaced it with a follow-up request.
          // In either case we must not overwrite this.request or cancel the new request.
          return false;
        }
        if (isCancelled) {
          return true;
        }
        request = cronetRequest;
        return false;
      }
    }

    void failBeforeStart(int expectedGeneration, Exception e) {
      final List<Listener> listenersToNotify;
      final boolean returnToPool;
      synchronized (ChromiumRequestSerializer.this) {
        if (isFinished || generation != expectedGeneration) {
          return;
        }
        isFinished = true;
        request = null;
        listenersToNotify =
            listeners.isEmpty() ? Collections.emptyList() : new ArrayList<>(listeners);
        listeners.clear();
        if (jobs.get(glideUrl) == this) {
          jobs.remove(glideUrl);
        }
        RedirectState state = redirectState;
        returnToPool =
            !options.discardBuffersOnCancel()
                && (state == null || state.supersededRequest == null);
      }
      try {
        notifyFailure(e, listenersToNotify);
      } finally {
        if (returnToPool) {
          builder = null;
          jobPool.put(this);
        }
      }
    }

    void removeListener(Listener listener) {
      UrlRequest requestToCancel = null;
      BufferQueue.DiscardableBuilder builderToDiscard = null;
      synchronized (ChromiumRequestSerializer.this) {
        // Note: multiple cancellation calls + a subsequent request for a url may mean we fail to
        // remove the listener here because that listener is actually for a previous request. Since
        // that race is harmless, we simply ignore it.
        if (isFinished || isCancelled) {
          return;
        }
        boolean removed = listeners.remove(listener);
        if (guardJobIdentity() && !removed) {
          return;
        }
        if (listeners.isEmpty()) {
          isCancelled = true;
          if (options.discardBuffersOnCancel()) {
            builderToDiscard = discardableBuilder;
            discardableBuilder = null;
          }
          requestToCancel = request;
          request = null;
          // Only remove the entry if it still maps to this Job (see onRequestFinished).
          if (!guardJobIdentity() || jobs.get(glideUrl) == this) {
            jobs.remove(glideUrl);
          }
        }
      }

      if (builderToDiscard != null) {
        builderToDiscard.discard();
      }
      // The request may not have started yet, so requestToCancel may be null.
      if (requestToCancel != null) {
        requestToCancel.cancel();
      }
    }

    @Override
    public void onRedirectReceived(
        UrlRequest urlRequest, UrlResponseInfo urlResponseInfo, String newLocationUrl)
        throws Exception {
      RedirectState state = redirectState;
      if (state != null && urlRequest == state.supersededRequest) {
        return;
      }
      if (options.discardBuffersOnCancel() && isCancelled()) {
        urlRequest.cancel();
        return;
      }
      if (!options.stripSensitiveHeadersOnCrossOriginRedirects()) {
        urlRequest.followRedirect();
        return;
      }
      Map<String, String> headers =
          state != null && state.currentHeaders != null
              ? state.currentHeaders
              : glideUrl.getHeaders();
      if (headers == DEFAULT_GLIDE_HEADERS
          || headers.isEmpty()
          || !containsSensitiveHeaders(headers)) {
        urlRequest.followRedirect();
        return;
      }
      String sourceUrl =
          urlResponseInfo != null && urlResponseInfo.getUrl() != null
              ? urlResponseInfo.getUrl()
              : resolveFallbackRedirectSourceUrl();
      if (isSameOrigin(sourceUrl, newLocationUrl)) {
        urlRequest.followRedirect();
        return;
      }
      restartWithoutSensitiveHeaders(
          urlRequest, urlResponseInfo, newLocationUrl, stripSensitiveHeaders(headers));
    }

    private String resolveFallbackRedirectSourceUrl() {
      String existingRedirectUrl;
      synchronized (ChromiumRequestSerializer.this) {
        RedirectState lockedState = redirectState;
        existingRedirectUrl = lockedState != null ? lockedState.currentUrl : null;
      }
      return existingRedirectUrl != null ? existingRedirectUrl : glideUrl.toStringUrl();
    }

    private void restartWithoutSensitiveHeaders(
        UrlRequest urlRequest,
        @Nullable UrlResponseInfo urlResponseInfo,
        String newLocationUrl,
        Map<String, String> sanitizedHeaders) {
      final int expectedGeneration;
      final int expectedToken;
      final Priority reqPriority;
      synchronized (ChromiumRequestSerializer.this) {
        RedirectState lockedState = redirectState;
        if (isFinished || isSupersededRedirect(urlRequest)) {
          return;
        }
        if (isCancelled) {
          urlRequest.cancel();
          return;
        }
        if (lockedState == null) {
          lockedState = new RedirectState();
          redirectState = lockedState;
        }
        lockedState.supersededRequest = urlRequest;
        lockedState.requestToken++;
        lockedState.currentHeaders = sanitizedHeaders;
        lockedState.currentUrl = newLocationUrl;
        request = null;
        expectedToken = lockedState.requestToken;
        expectedGeneration = generation;
        reqPriority = priority;
      }

      urlRequest.cancel();
      boolean started = false;
      try {
        final UrlRequest followUpRequest =
            requestFactory
                .newRequest(
                    newLocationUrl,
                    GLIDE_TO_CHROMIUM_PRIORITY.get(reqPriority),
                    sanitizedHeaders,
                    this)
                .build();
        followUpRequest.start();
        started = true;
        if (publishRequestOrShouldCancel(expectedGeneration, expectedToken, followUpRequest)) {
          followUpRequest.cancel();
        }
      } catch (RuntimeException e) {
        if (!started) {
          dispatchRedirectStartFailure(urlResponseInfo, e);
        } else {
          throw e;
        }
      } catch (Throwable t) {
        if (!started) {
          dispatchRedirectStartFailure(urlResponseInfo, new RuntimeException(t));
        }
        throw t;
      }
    }

    @Override
    public void onResponseStarted(UrlRequest urlRequest, UrlResponseInfo info) {
      if (isSupersededRedirect(urlRequest)) {
        return;
      }
      responseStartTimeMs = System.currentTimeMillis();
      if (options.discardBuffersOnCancel()) {
        if (isCancelled()) {
          urlRequest.cancel();
          return;
        }
        BufferQueue.DiscardableBuilder newBuilder = BufferQueue.discardableBuilder(bufferAllocator);
        ByteBuffer firstBuffer = newBuilder.getFirstBuffer(info);
        boolean cancelled;
        boolean supersededOrFinished;
        synchronized (ChromiumRequestSerializer.this) {
          supersededOrFinished = isSupersededRedirect(urlRequest) || isFinished;
          cancelled = isCancelled;
          if (!supersededOrFinished && !cancelled) {
            discardableBuilder = newBuilder;
          }
        }
        if (supersededOrFinished || cancelled) {
          newBuilder.discard();
          if (cancelled) {
            urlRequest.cancel();
          }
          return;
        }
        urlRequest.read(firstBuffer);
        return;
      }
      builder = BufferQueue.builder();
      urlRequest.read(builder.getFirstBuffer(info));
    }

    @Override
    public void onReadCompleted(
        UrlRequest urlRequest, UrlResponseInfo urlResponseInfo, ByteBuffer byteBuffer)
        throws Exception {
      if (isSupersededRedirect(urlRequest)) {
        return;
      }
      if (options.discardBuffersOnCancel()) {
        BufferQueue.DiscardableBuilder localBuilder;
        synchronized (ChromiumRequestSerializer.this) {
          if (isSupersededRedirect(urlRequest) || isFinished) {
            return;
          }
          localBuilder = isCancelled ? null : discardableBuilder;
        }
        if (localBuilder != null) {
          ByteBuffer next = null;
          try {
            next = localBuilder.getNextBuffer(byteBuffer);
          } catch (IllegalStateException e) {
            // Expected when removeListener() concurrently calls discard() while getNextBuffer() is
            // running outside the serializer lock; fall through to cancel the Cronet request
            // cleanly instead of propagating a CallbackException to Cronet.
            if (!isCancelled()) {
              throw e;
            }
          }
          if (next != null && !isCancelled()) {
            urlRequest.read(next);
            return;
          }
        }
        urlRequest.cancel();
        return;
      }
      urlRequest.read(builder.getNextBuffer(byteBuffer));
    }

    @Override
    public void onSucceeded(UrlRequest urlRequest, final UrlResponseInfo info) {
      if (isSupersededRedirect(urlRequest)) {
        clearSupersededRedirectRequest(urlRequest);
        return;
      }
      boolean cancelled = options.discardBuffersOnCancel() && isCancelled();
      executorSupplier
          .get()
          .execute(
              new PriorityRunnable(completionPriority(cancelled)) {
                @Override
                public void run() {
                  if (options.discardBuffersOnCancel()) {
                    BufferQueue.DiscardableBuilder localBuilder = claimBuilderForSucceeded();
                    if (localBuilder == null) {
                      onRequestFinished(
                          info, /* e= */ null, /* wasCancelled= */ true, /* buffer= */ null);
                      return;
                    }
                    ByteBuffer coalesced = localBuilder.build().coalesceToBuffer();
                    onRequestFinished(info, /* e= */ null, /* wasCancelled= */ false, coalesced);
                    return;
                  }
                  onRequestFinished(
                      info,
                      /* e= */ null,
                      /* wasCancelled= */ false,
                      builder.build().coalesceToBuffer());
                }
              });
    }

    @Override
    public void onFailed(
        UrlRequest urlRequest, final UrlResponseInfo urlResponseInfo, final CronetException e) {
      if (isSupersededRedirect(urlRequest)) {
        clearSupersededRedirectRequest(urlRequest);
        return;
      }
      if (options.discardBuffersOnCancel()) {
        discardBuilder();
      }
      executorSupplier
          .get()
          .execute(
              new PriorityRunnable(completionPriority(/* expedite= */ true)) {
                @Override
                public void run() {
                  onRequestFinished(
                      urlResponseInfo, e, /* wasCancelled= */ false, /* buffer= */ null);
                }
              });
    }

    @Override
    public void onCanceled(UrlRequest urlRequest, @Nullable final UrlResponseInfo urlResponseInfo) {
      if (isSupersededRedirect(urlRequest)) {
        clearSupersededRedirectRequest(urlRequest);
        return;
      }
      if (options.discardBuffersOnCancel()) {
        discardBuilder();
      }
      executorSupplier
          .get()
          .execute(
              new PriorityRunnable(completionPriority(/* expedite= */ true)) {
                @Override
                public void run() {
                  onRequestFinished(
                      urlResponseInfo, /* e= */ null, /* wasCancelled= */ true, /* buffer= */ null);
                }
              });
    }

    private void clearSupersededRedirectRequest(UrlRequest urlRequest) {
      synchronized (ChromiumRequestSerializer.this) {
        RedirectState state = redirectState;
        if (state != null && state.supersededRequest == urlRequest) {
          state.supersededRequest = null;
        }
      }
    }

    private void dispatchRedirectStartFailure(
        @Nullable final UrlResponseInfo info, final Exception e) {
      executorSupplier
          .get()
          .execute(
              new PriorityRunnable(completionPriority(/* expedite= */ true)) {
                @Override
                public void run() {
                  onRequestFinished(info, e, /* wasCancelled= */ false, /* buffer= */ null);
                }
              });
    }

    private boolean isCancelled() {
      synchronized (ChromiumRequestSerializer.this) {
        return isCancelled;
      }
    }

    private void discardBuilder() {
      BufferQueue.DiscardableBuilder toDiscard;
      synchronized (ChromiumRequestSerializer.this) {
        toDiscard = discardableBuilder;
        discardableBuilder = null;
      }
      if (toDiscard != null) {
        toDiscard.discard();
      }
    }

    private Priority completionPriority(boolean expedite) {
      return options.discardBuffersOnCancel() && expedite ? Priority.IMMEDIATE : priority;
    }

    @Nullable
    private BufferQueue.DiscardableBuilder claimBuilderForSucceeded() {
      synchronized (ChromiumRequestSerializer.this) {
        BufferQueue.DiscardableBuilder builderToClaim = discardableBuilder;
        discardableBuilder = null;
        return builderToClaim;
      }
    }

    private void onRequestFinished(
        @Nullable UrlResponseInfo info,
        @Nullable Exception e,
        boolean wasCancelled,
        @Nullable ByteBuffer buffer) {
      final List<Listener> listenersToNotify;
      final boolean hasPendingSupersededRedirect;
      synchronized (ChromiumRequestSerializer.this) {
        if (isFinished) {
          return;
        }
        isFinished = true;
        request = null;
        RedirectState state = redirectState;
        hasPendingSupersededRedirect = state != null && state.supersededRequest != null;
        if (options.discardBuffersOnCancel()) {
          wasCancelled = wasCancelled || isCancelled;
        }
        listenersToNotify =
            listeners.isEmpty() ? Collections.emptyList() : new ArrayList<>(listeners);
        listeners.clear();
        // When a Job is cancelled, removeListener() removes glideUrl from jobs immediately on the
        // caller thread, while Cronet invokes onCanceled() (or a racing completion callback)
        // asynchronously later. If glideUrl was requested again in that window, jobs.get(glideUrl)
        // already points to the newer active Job and must not be evicted by this finishing Job.
        if (!guardJobIdentity() || jobs.get(glideUrl) == this) {
          jobs.remove(glideUrl);
        }
      }

      Exception exception = getExceptionIfFailed(info, e, wasCancelled);
      boolean isSuccess = exception == null && !wasCancelled;

      endTimeMs = System.currentTimeMillis();

      maybeLogResult(isSuccess, exception, wasCancelled, buffer);
      if (isSuccess) {
        notifySuccess(buffer, listenersToNotify);
      } else {
        notifyFailure(exception, listenersToNotify);
      }

      if (dataLogger != null) {
        dataLogger.logNetworkData(info, startTime, responseStartTimeMs, endTimeMs);
      }
      if (options.discardBuffersOnCancel()) {
        discardBuilder();
        return;
      }
      builder = null;

      if (!hasPendingSupersededRedirect) {
        jobPool.put(this);
      }
    }

    private void notifySuccess(ByteBuffer buffer, List<Listener> listenersToNotify) {
      ByteBuffer toNotify = buffer;
      /* Locking here isn't necessary and is potentially dangerous. There's an optimization in
       * Glide that avoids re-posting results if the callback onRequestComplete triggers is called
       * on the calling thread. If that were ever to happen here (the request is cached in memory?),
       * this might block all requests for a while. Snapshotting and clearing listeners under
       * ChromiumRequestSerializer.this in onRequestFinished avoids holding the lock during
       * callbacks while preventing concurrent removeListener() mutations from racing with iteration. */
      for (int i = 0, size = listenersToNotify.size(); i < size; i++) {
        Listener listener = listenersToNotify.get(i);
        listener.onRequestComplete(toNotify);
        toNotify = (ByteBuffer) toNotify.asReadOnlyBuffer().position(0);
      }
    }

    private void notifyFailure(Exception exception, List<Listener> listenersToNotify) {
      /* Locking here isn't necessary and is potentially dangerous. There's an optimization in
       * Glide that avoids re-posting results if the callback onRequestComplete triggers is called
       * on the calling thread. If that were ever to happen here (the request is cached in memory?),
       * this might block all requests for a while. Snapshotting and clearing listeners under
       * ChromiumRequestSerializer.this in onRequestFinished avoids holding the lock during
       * callbacks while preventing concurrent removeListener() mutations from racing with iteration. */
      for (int i = 0, size = listenersToNotify.size(); i < size; i++) {
        Listener listener = listenersToNotify.get(i);
        listener.onRequestFailed(exception);
      }
    }

    private void maybeLogResult(
        boolean isSuccess, Exception exception, boolean wasCancelled, ByteBuffer buffer) {
      if (isSuccess && Log.isLoggable(TAG, Log.VERBOSE)) {
        Log.v(
            TAG,
            "Successfully completed request"
                + ", url: "
                + glideUrl
                + ", duration: "
                + (System.currentTimeMillis() - startTime)
                + ", file size: "
                + (buffer.limit() / 1024)
                + "kb");
      } else if (!isSuccess && Log.isLoggable(TAG, Log.WARN) && !wasCancelled) {
        Log.w(TAG, "Request failed, url: " + glideUrl, exception);
      }
    }

    /**
     * Resets state when {@link JobPool#put(Job)} returns this {@link Job} to the pool for reuse.
     */
    private void clearListeners() {
      synchronized (ChromiumRequestSerializer.this) {
        generation++;
        listeners.clear();
        request = null;
        if (redirectState != null) {
          redirectState = null;
        }
        isCancelled = false;
      }
    }
  }

  private class JobPool {
    private static final int MAX_POOL_SIZE = 50;
    private final ArrayDeque<Job> pool = new ArrayDeque<>();
    private final Supplier<Executor> executorSupplier;

    public JobPool(Supplier<Executor> executorSupplier) {
      this.executorSupplier = executorSupplier;
    }

    Job createUnpooled(GlideUrl glideUrl) {
      Job job = new Job(executorSupplier);
      job.init(glideUrl);
      return job;
    }

    public synchronized Job get(GlideUrl glideUrl) {
      Job job = pool.poll();
      if (job == null) {
        job = new Job(executorSupplier);
      }
      job.init(glideUrl);
      return job;
    }

    public void put(Job job) {
      job.clearListeners();
      synchronized (this) {
        if (pool.size() < MAX_POOL_SIZE) {
          pool.offer(job);
        }
      }
    }
  }

  interface Listener {
    void onRequestComplete(ByteBuffer byteBuffer);

    void onRequestFailed(@Nullable Exception e);
  }
}
