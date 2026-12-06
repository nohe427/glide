package com.bumptech.glide.corebridge;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.annotation.RestrictTo.Scope;
import com.bumptech.glide.core.load.CoreKey;
import com.bumptech.glide.core.load.KeyDigest;
import com.bumptech.glide.load.Key;
import java.security.MessageDigest;

/**
 * Zero-allocation {@link ThreadLocal}-backed bridge between Glide's Java {@link MessageDigest}-based
 * {@link Key} API and {@code :glide-core}'s {@link KeyDigest} / {@link CoreKey} API.
 *
 * <p>Re-entrant calls on the same thread safely save and restore the active delegate reference.
 */
@RestrictTo(Scope.LIBRARY_GROUP)
public final class JvmMessageDigestKeyDigest {
  private static final ThreadLocal<DelegatingMessageDigest> MESSAGE_DIGEST_BRIDGE =
      new ThreadLocal<DelegatingMessageDigest>() {
        @Override
        protected DelegatingMessageDigest initialValue() {
          return new DelegatingMessageDigest();
        }
      };

  private static final ThreadLocal<DelegatingKeyDigest> KEY_DIGEST_BRIDGE =
      new ThreadLocal<DelegatingKeyDigest>() {
        @Override
        protected DelegatingKeyDigest initialValue() {
          return new DelegatingKeyDigest();
        }
      };

  private JvmMessageDigestKeyDigest() {
    // Utility class.
  }

  /**
   * Feeds {@code key}'s disk cache key bytes into {@code digest} without allocating a wrapper
   * object per call.
   */
  public static void updateDiskCacheKey(@NonNull Key key, @NonNull KeyDigest digest) {
    DelegatingMessageDigest adapter = MESSAGE_DIGEST_BRIDGE.get();
    KeyDigest previous = adapter.setTarget(digest);
    try {
      key.updateDiskCacheKey(adapter);
    } finally {
      adapter.setTarget(previous);
    }
  }

  /**
   * Feeds {@code coreKey}'s disk cache key bytes into {@code messageDigest} without allocating a
   * wrapper object per call.
   */
  public static void updateDiskCacheKey(
      @NonNull CoreKey coreKey, @NonNull MessageDigest messageDigest) {
    if (coreKey instanceof Key) {
      ((Key) coreKey).updateDiskCacheKey(messageDigest);
      return;
    }
    DelegatingKeyDigest adapter = KEY_DIGEST_BRIDGE.get();
    MessageDigest previous = adapter.setTarget(messageDigest);
    try {
      coreKey.updateDiskCacheKey(adapter);
    } finally {
      adapter.setTarget(previous);
    }
  }

  private static final class DelegatingMessageDigest extends MessageDigest {
    private static final byte[] EMPTY_DIGEST = new byte[0];
    @Nullable private KeyDigest target;

    DelegatingMessageDigest() {
      super("GlideKeyDigestBridge");
    }

    @Nullable
    KeyDigest setTarget(@Nullable KeyDigest nextTarget) {
      KeyDigest previous = target;
      target = nextTarget;
      return previous;
    }

    @Override
    protected void engineUpdate(byte input) {
      if (target != null) {
        target.updateByte(input);
      }
    }

    @Override
    protected void engineUpdate(byte[] input, int offset, int len) {
      if (target != null && len > 0) {
        target.update(input, offset, len);
      }
    }

    @Override
    protected byte[] engineDigest() {
      return EMPTY_DIGEST;
    }

    @Override
    protected void engineReset() {
      // No-op: Key.updateDiskCacheKey forbids calling reset().
    }
  }

  private static final class DelegatingKeyDigest implements KeyDigest {
    @Nullable private MessageDigest target;

    DelegatingKeyDigest() {
      // Instantiated per thread via ThreadLocal.
    }

    @Nullable
    MessageDigest setTarget(@Nullable MessageDigest nextTarget) {
      MessageDigest previous = target;
      target = nextTarget;
      return previous;
    }

    @Override
    public void update(@NonNull byte[] bytes, int offset, int length) {
      if (target != null && length > 0) {
        target.update(bytes, offset, length);
      }
    }

    @Override
    public void updateByte(byte b) {
      if (target != null) {
        target.update(b);
      }
    }

    @Override
    public void updateInt(int v) {
      if (target != null) {
        target.update((byte) (v >>> 24));
        target.update((byte) (v >>> 16));
        target.update((byte) (v >>> 8));
        target.update((byte) v);
      }
    }

    @Override
    public void updateUtf8(@NonNull String s) {
      if (target != null) {
        target.update(s.getBytes(Key.CHARSET));
      }
    }
  }
}
