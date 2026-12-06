package com.bumptech.glide.corebridge;

import static com.google.common.truth.Truth.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.Glide;
import com.bumptech.glide.GlideBuilder;
import com.bumptech.glide.core.GlideCore;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.engine.cache.MemoryCache;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InOrder;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Verifies Glide's lazy {@link GlideCore} integration hook and strict {@code #687} clear order. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public final class GlideCoreIntegrationHookTest {

  @After
  public void tearDown() {
    Glide.tearDown();
  }

  @Test
  public void glide_getGlideCore_returnsSingletonSharingLruArrayPool() {
    Context context = ApplicationProvider.getApplicationContext();
    LruArrayPool arrayPool = new LruArrayPool(1024 * 1024);
    Glide.init(context, new GlideBuilder().setArrayPool(arrayPool));

    Glide glide = Glide.get(context);
    GlideCore first = glide.getGlideCore();
    GlideCore second = glide.getGlideCore();

    assertThat(first).isSameInstanceAs(second);
    assertThat(first.getArrayPool()).isSameInstanceAs(arrayPool.getCoreArrayPool());
  }

  @Test
  public void glide_clearMemory_preservesIssue687OrderMemoryCacheBeforePools() {
    Context context = ApplicationProvider.getApplicationContext();
    MemoryCache memoryCache = mock(MemoryCache.class);
    BitmapPool bitmapPool = mock(BitmapPool.class);
    LruArrayPool arrayPool = new LruArrayPool(1024);
    Glide.init(
        context,
        new GlideBuilder()
            .setMemoryCache(memoryCache)
            .setBitmapPool(bitmapPool)
            .setArrayPool(arrayPool));

    Glide.get(context).clearMemory();

    InOrder order = inOrder(memoryCache, bitmapPool);
    order.verify(memoryCache).clearMemory();
    order.verify(bitmapPool).clearMemory();
  }
}
