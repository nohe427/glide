package com.bumptech.glide.util.pool;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.platform.android.AndroidGlideTracer;
import com.bumptech.glide.util.Synthetic;

/**
 * Internal tracing SPI that decouples {@link GlideTrace} from {@code androidx.tracing.Trace}.
 *
 * <p>Android backend resolution is deferred until tracing is actually invoked so disabled tracing
 * incurs zero classloading or probing overhead on hot paths.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class GlideTracer {
  private static final Backend NO_OP_BACKEND = new NoOpBackend();
  @Nullable private static volatile Backend customBackend;
  private static volatile boolean customBackendInstalled;

  private GlideTracer() {
    // Utility class.
  }

  /** Platform tracing backend implementation. */
  @RestrictTo(Scope.LIBRARY_GROUP)
  public interface Backend {
    void beginSection(@NonNull String tag);

    void beginAsyncSection(@NonNull String tag, int cookie);

    void endAsyncSection(@NonNull String tag, int cookie);

    void endSection();
  }

  /** Returns {@code true} if a custom tracing backend is currently installed. */
  public static boolean hasCustomBackend() {
    return customBackendInstalled;
  }

  /** Installs a custom tracing backend, or restores the default backend if {@code null}. */
  public static void setBackend(@Nullable Backend newBackend) {
    if (newBackend == null) {
      resetBackend();
    } else {
      customBackend = newBackend;
      customBackendInstalled = true;
    }
  }

  /** Restores the default platform tracing backend. */
  public static void resetBackend() {
    customBackendInstalled = false;
    customBackend = null;
  }

  public static void beginSection(@NonNull String tag) {
    getBackend().beginSection(tag);
  }

  public static void beginAsyncSection(@NonNull String tag, int cookie) {
    getBackend().beginAsyncSection(tag, cookie);
  }

  public static void endAsyncSection(@NonNull String tag, int cookie) {
    getBackend().endAsyncSection(tag, cookie);
  }

  public static void endSection() {
    getBackend().endSection();
  }

  @NonNull
  private static Backend getBackend() {
    Backend override = customBackend;
    return override != null ? override : DefaultBackendHolder.DEFAULT_BACKEND;
  }

  @Synthetic
  static Backend resolveDefaultBackend() {
    try {
      Backend androidBackend = AndroidGlideTracer.tryCreate();
      if (androidBackend != null) {
        return androidBackend;
      }
    } catch (RuntimeException | LinkageError ignored) {
      // Fall back to pure-JVM no-op tracer when androidx.tracing.Trace is unavailable or unmocked.
    }
    return NO_OP_BACKEND;
  }

  private static final class DefaultBackendHolder {
    @Synthetic static final Backend DEFAULT_BACKEND = resolveDefaultBackend();

    private DefaultBackendHolder() {
      // Holder class.
    }
  }

  private static final class NoOpBackend implements Backend {
    @Synthetic
    NoOpBackend() {}

    @Override
    public void beginSection(@NonNull String tag) {
      // No-op on pure JVM unless a custom Backend is installed.
    }

    @Override
    public void beginAsyncSection(@NonNull String tag, int cookie) {
      // No-op on pure JVM unless a custom Backend is installed.
    }

    @Override
    public void endAsyncSection(@NonNull String tag, int cookie) {
      // No-op on pure JVM unless a custom Backend is installed.
    }

    @Override
    public void endSection() {
      // No-op on pure JVM unless a custom Backend is installed.
    }
  }
}
