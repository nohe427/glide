package com.bumptech.glide.load.engine.cache;

import androidx.annotation.NonNull;
import com.bumptech.glide.core.load.engine.cache.Sha256Digest;
import com.bumptech.glide.core.util.CoreLruCache;
import com.bumptech.glide.load.Key;
import com.bumptech.glide.util.Preconditions;
import com.bumptech.glide.util.Synthetic;
import com.bumptech.glide.util.Util;
import com.bumptech.glide.util.pool.FactoryPools;
import com.bumptech.glide.util.pool.GlidePool;
import com.bumptech.glide.util.pool.StateVerifier;

/**
 * A class that generates and caches safe and unique string file names from {@link
 * com.bumptech.glide.load.Key}s.
 */
// Public API.
@SuppressWarnings("WeakerAccess")
public class SafeKeyGenerator {
  private final CoreLruCache<Key, String> loadIdToSafeHash = new CoreLruCache<>(1000L);
  private final GlidePool<PoolableDigestContainer> digestPool =
      FactoryPools.threadSafeGlidePool(
          10,
          new FactoryPools.Factory<PoolableDigestContainer>() {
            @Override
            public PoolableDigestContainer create() {
              return new PoolableDigestContainer(new Sha256Digest());
            }
          });

  public String getSafeKey(Key key) {
    String safeKey = loadIdToSafeHash.get(key);
    if (safeKey == null) {
      safeKey = calculateHexStringDigest(key);
      loadIdToSafeHash.put(key, safeKey);
    }
    return safeKey;
  }

  private String calculateHexStringDigest(Key key) {
    PoolableDigestContainer container = Preconditions.checkNotNull(digestPool.acquire());
    boolean completed = false;
    try {
      key.updateDiskCacheKey(container.digest);
      // calling digest() will automatically reset()
      String result = Util.sha256BytesToHex(container.digest.digest());
      completed = true;
      return result;
    } finally {
      if (!completed) {
        container.digest.reset();
      }
      digestPool.release(container);
    }
  }

  private static final class PoolableDigestContainer implements FactoryPools.Poolable {

    @Synthetic final Sha256Digest digest;
    private final StateVerifier stateVerifier = StateVerifier.newInstance();

    PoolableDigestContainer(Sha256Digest digest) {
      this.digest = digest;
    }

    @NonNull
    @Override
    public StateVerifier getVerifier() {
      return stateVerifier;
    }
  }
}
