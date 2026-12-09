package com.bumptech.glide.load.engine;

import static com.bumptech.glide.tests.Util.anyResource;
import static com.bumptech.glide.tests.Util.isADataSource;
import static com.bumptech.glide.tests.Util.mockResource;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import androidx.annotation.GuardedBy;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.GlideBuilder.EnableActiveResourceReleaseRaceFix;
import com.bumptech.glide.GlideContext;
import com.bumptech.glide.GlideExperimentsTestUtil;
import com.bumptech.glide.Priority;
import com.bumptech.glide.Registry;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.EncodeStrategy;
import com.bumptech.glide.load.Encoder;
import com.bumptech.glide.load.Key;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.ResourceDecoder;
import com.bumptech.glide.load.ResourceEncoder;
import com.bumptech.glide.load.Transformation;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.data.DataRewinder;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.load.engine.cache.DiskCache;
import com.bumptech.glide.load.engine.cache.DiskCacheAdapter;
import com.bumptech.glide.load.engine.cache.LruResourceCache;
import com.bumptech.glide.load.engine.cache.MemoryCache;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.load.engine.executor.MockGlideExecutor;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.model.ModelLoaderFactory;
import com.bumptech.glide.load.model.MultiModelLoaderFactory;
import com.bumptech.glide.load.resource.SimpleResource;
import com.bumptech.glide.request.ResourceCallback;
import com.bumptech.glide.signature.ObjectKey;
import com.bumptech.glide.tests.BackgroundUtil;
import com.bumptech.glide.util.Executors;
import com.bumptech.glide.util.Preconditions;
import com.bumptech.glide.util.pool.FactoryPools;
import com.bumptech.glide.util.pool.GlidePool;
import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;

@RunWith(JUnit4.class)
@SuppressWarnings("unchecked")
public class EngineTest {
  private EngineTestHarness harness;

  @Before
  public void setUp() {
    harness = new EngineTestHarness();
  }

  @Test
  public void newRunnerIsCreatedAndPostedWithNoExistingLoad() {
    harness.doLoad();

    verify(harness.job).start((DecodeJob) any());
  }

  @Test
  public void callbackIsAddedToNewEngineJobWithNoExistingLoad() {
    harness.doLoad();

    verify(harness.job).addCallback(eq(harness.cb), any(Executor.class));
  }

  @Test
  public void loadStatusIsReturnedForNewLoad() {
    assertNotNull(harness.doLoad());
  }

  @Test
  public void engineJobReceivesRemoveCallbackFromLoadStatus() {
    Engine.LoadStatus loadStatus = harness.doLoad();
    loadStatus.cancel();

    verify(harness.job).removeCallback(eq(harness.cb));
  }

  @Test
  public void newRunnerIsAddedToRunnersMap() {
    harness.doLoad();

    assertThat(harness.jobs.getAll()).containsKey(harness.cacheKey);
  }

  @Test
  public void newRunnerIsNotCreatedAndPostedWithExistingLoad() {
    harness.doLoad();
    harness.doLoad();

    verify(harness.job, times(1)).start((DecodeJob) any());
  }

  @Test
  public void callbackIsAddedToExistingRunnerWithExistingLoad() {
    harness.doLoad();

    ResourceCallback newCallback = mock(ResourceCallback.class);
    harness.cb = newCallback;
    harness.doLoad();

    verify(harness.job).addCallback(eq(newCallback), any(Executor.class));
  }

  @Test
  public void loadStatusIsReturnedForExistingJob() {
    harness.doLoad();
    Engine.LoadStatus loadStatus = harness.doLoad();

    assertNotNull(loadStatus);
  }

  @Test
  public void resourceIsReturnedFromActiveResourcesIfPresent() {
    harness.activeResources.activate(harness.cacheKey, harness.resource);

    harness.doLoad();

    verify(harness.cb)
        .onResourceReady(eq(harness.resource), eq(DataSource.MEMORY_CACHE), eq(false));
  }

  @Test
  public void resourceIsAcquiredIfReturnedFromActiveResources() {
    harness.activeResources.activate(harness.cacheKey, harness.resource);

    harness.doLoad();

    verify(harness.resource).acquire();
  }

  @Test
  public void load_withReleaseRaceFix_acquiresActiveResourceIfInUse() {
    when(harness.glideContext.getExperiments())
        .thenReturn(
            GlideExperimentsTestUtil.withExperiment(new EnableActiveResourceReleaseRaceFix()));
    when(harness.resource.acquireIfInUse()).thenReturn(true);
    harness.activeResources.activate(harness.cacheKey, harness.resource);

    harness.doLoad();

    verify(harness.resource).acquireIfInUse();
    verify(harness.resource, never()).acquire();
    verify(harness.cb)
        .onResourceReady(eq(harness.resource), eq(DataSource.MEMORY_CACHE), eq(false));
  }

  @Test
  public void newLoadIsNotStartedIfResourceIsActive() {
    harness.activeResources.activate(harness.cacheKey, harness.resource);

    harness.doLoad();

    verify(harness.job, never()).start(anyDecodeJobOrNull());
  }

  @Test
  public void nullLoadStatusIsReturnedIfResourceIsActive() {
    harness.activeResources.activate(harness.cacheKey, harness.resource);

    assertNull(harness.doLoad());
  }

  @Test
  public void load_withResourceInActiveResources_doesNotCheckMemoryCache() {
    harness.activeResources.activate(harness.cacheKey, harness.resource);

    harness.doLoad();

    verify(harness.cb)
        .onResourceReady(eq(harness.resource), eq(DataSource.MEMORY_CACHE), eq(false));
    verify(harness.cache, never()).remove(any(Key.class));
  }

  @Test
  public void activeResourcesIsNotCheckedIfNotMemoryCacheable() {
    harness.activeResources.activate(harness.cacheKey, harness.resource);

    harness.isMemoryCacheable = false;
    harness.doLoad();

    verify(harness.resource, never()).acquire();
    verify(harness.job).start((DecodeJob) any());
  }

  @Test
  public void cacheIsCheckedIfMemoryCacheable() {
    when(harness.cache.remove(eq(harness.cacheKey))).thenReturn(harness.resource);

    harness.doLoad();

    verify(harness.cb)
        .onResourceReady(eq(harness.resource), eq(DataSource.MEMORY_CACHE), eq(false));
  }

  @Test
  public void cacheIsNotCheckedIfNotMemoryCacheable() {
    when(harness.cache.remove(eq(harness.cacheKey))).thenReturn(harness.resource);

    harness.isMemoryCacheable = false;
    harness.doLoad();

    verify(harness.job).start((DecodeJob) any());
  }

  @Test
  public void resourceIsReturnedFromCacheIfPresent() {
    when(harness.cache.remove(eq(harness.cacheKey))).thenReturn(harness.resource);

    harness.doLoad();

    verify(harness.cb)
        .onResourceReady(eq(harness.resource), eq(DataSource.MEMORY_CACHE), eq(false));
  }

  @Test
  public void handlesNonEngineResourcesFromCacheIfPresent() {
    final Object expected = new Object();
    @SuppressWarnings("rawtypes")
    Resource fromCache = mockResource();
    when(fromCache.get()).thenReturn(expected);
    when(harness.cache.remove(eq(harness.cacheKey))).thenReturn(fromCache);

    doAnswer(
            new Answer<Void>() {
              @Override
              public Void answer(InvocationOnMock invocationOnMock) {
                Resource<?> resource = (Resource<?>) invocationOnMock.getArguments()[0];
                assertEquals(expected, resource.get());
                return null;
              }
            })
        .when(harness.cb)
        .onResourceReady(anyResource(), isADataSource(), anyBoolean());

    harness.doLoad();

    verify(harness.cb).onResourceReady(anyResource(), isADataSource(), anyBoolean());
  }

  @Test
  public void resourceIsAddedToActiveResourceIfReturnedFromCache() {
    when(harness.cache.remove(eq(harness.cacheKey))).thenReturn(harness.resource);

    harness.doLoad();
    EngineResource<?> activeResource = harness.activeResources.get(harness.cacheKey);
    assertThat(activeResource).isEqualTo(harness.resource);
  }

  @Test
  public void resourceIsAcquiredIfReturnedFromCache() {
    when(harness.cache.remove(eq(harness.cacheKey))).thenReturn(harness.resource);

    harness.doLoad();

    verify(harness.resource).acquire();
  }

  @Test
  public void newLoadIsNotStartedIfResourceIsCached() {
    when(harness.cache.remove(eq(harness.cacheKey))).thenReturn(harness.resource);

    harness.doLoad();

    verify(harness.job, never()).start(anyDecodeJobOrNull());
  }

  @Test
  public void nullLoadStatusIsReturnedForCachedResource() {
    when(harness.cache.remove(eq(harness.cacheKey))).thenReturn(harness.resource);

    Engine.LoadStatus loadStatus = harness.doLoad();
    assertNull(loadStatus);
  }

  @Test
  public void runnerIsRemovedFromRunnersOnEngineNotifiedJobComplete() {
    harness.doLoad();

    harness.callOnEngineJobComplete();

    assertThat(harness.jobs.getAll()).doesNotContainKey(harness.cacheKey);
  }

  @Test
  public void engineIsNotSetAsResourceListenerIfResourceIsNullOnJobComplete() {
    harness.doLoad();

    harness.getEngine().onEngineJobComplete(harness.job, harness.cacheKey, /* resource= */ null);
  }

  @Test
  public void resourceIsAddedToActiveResourcesOnEngineComplete() {
    when(harness.resource.isMemoryCacheable()).thenReturn(true);
    harness.callOnEngineJobComplete();

    EngineResource<?> resource = harness.activeResources.get(harness.cacheKey);
    assertThat(harness.resource).isEqualTo(resource);
  }

  @Test
  public void doesNotPutNullResourceInActiveResourcesOnEngineComplete() {
    harness.getEngine().onEngineJobComplete(harness.job, harness.cacheKey, /* resource= */ null);
    assertThat(harness.activeResources.get(harness.cacheKey)).isNull();
  }

  @Test
  public void doesNotPutResourceThatIsNotCacheableInActiveResourcesOnEngineComplete() {
    when(harness.resource.isMemoryCacheable()).thenReturn(false);
    harness.callOnEngineJobComplete();
    assertThat(harness.activeResources.get(harness.cacheKey)).isNull();
  }

  @Test
  public void runnerIsRemovedFromRunnersOnEngineNotifiedJobCancel() {
    harness.doLoad();

    harness.getEngine().onEngineJobCancelled(harness.job, harness.cacheKey);

    assertThat(harness.jobs.getAll()).doesNotContainKey(harness.cacheKey);
  }

  @Test
  public void jobIsNotRemovedFromJobsIfOldJobIsCancelled() {
    harness.doLoad();

    harness.getEngine().onEngineJobCancelled(mock(EngineJob.class), harness.cacheKey);

    assertEquals(harness.job, harness.jobs.get(harness.cacheKey, harness.onlyRetrieveFromCache));
  }

  @Test
  public void resourceIsAddedToCacheOnReleased() {
    final Object expected = new Object();
    when(harness.resource.isMemoryCacheable()).thenReturn(true);
    when(harness.resource.get()).thenReturn(expected);
    doAnswer(
            new Answer<Void>() {
              @Override
              public Void answer(InvocationOnMock invocationOnMock) {
                Resource<?> resource = (Resource<?>) invocationOnMock.getArguments()[1];
                assertEquals(expected, resource.get());
                return null;
              }
            })
        .when(harness.cache)
        .put(eq(harness.cacheKey), anyResource());

    harness.getEngine().onResourceReleased(harness.cacheKey, harness.resource);

    verify(harness.cache).put(eq(harness.cacheKey), anyResource());
  }

  @Test
  public void resourceIsNotAddedToCacheOnReleasedIfNotCacheable() {
    when(harness.resource.isMemoryCacheable()).thenReturn(false);
    harness.getEngine().onResourceReleased(harness.cacheKey, harness.resource);

    verify(harness.cache, never()).put(eq(harness.cacheKey), eq(harness.resource));
  }

  @Test
  public void resourceIsRecycledIfNotCacheableWhenReleased() {
    when(harness.resource.isMemoryCacheable()).thenReturn(false);
    harness.getEngine().onResourceReleased(harness.cacheKey, harness.resource);
    verify(harness.resourceRecycler).recycle(eq(harness.resource), eq(false));
  }

  @Test
  public void resourceIsRemovedFromActiveResourcesWhenReleased() {
    harness.activeResources.activate(harness.cacheKey, harness.resource);

    harness.getEngine().onResourceReleased(harness.cacheKey, harness.resource);

    assertThat(harness.activeResources.get(harness.cacheKey)).isNull();
  }

  @Test
  public void engineAddedAsListenerToMemoryCache() {
    harness.getEngine();
    verify(harness.cache).setResourceRemovedListener(eq(harness.getEngine()));
  }

  @Test
  public void resourceIsRecycledWhenRemovedFromCache() {
    harness.getEngine().onResourceRemoved(harness.resource);
    verify(harness.resourceRecycler).recycle(eq(harness.resource), eq(true));
  }

  @Test
  public void jobIsPutInJobWithCacheKeyWithRelevantIds() {
    harness.doLoad();

    assertThat(harness.jobs.getAll()).containsEntry(harness.cacheKey, harness.job);
  }

  @Test
  public void keyFactoryIsGivenNecessaryArguments() {
    harness.doLoad();

    verify(harness.keyFactory)
        .buildKey(
            eq(harness.model),
            eq(harness.signature),
            eq(harness.width),
            eq(harness.height),
            eq(Object.class),
            eq(Object.class),
            eq(harness.transformations),
            eq(harness.options));
  }

  @Test
  public void factoryIsGivenNecessaryArguments() {
    harness.doLoad();

    verify(harness.engineJobFactory)
        .build(
            eq(harness.cacheKey),
            eq(true) /*isMemoryCacheable*/,
            eq(false) /*useUnlimitedSourceGeneratorPool*/,
            /* useAnimationPool= */ eq(false),
            /* onlyRetrieveFromCache= */ eq(false));
  }

  @Test
  public void factoryIsGivenNecessaryArgumentsWithUnlimitedPool() {
    harness.useUnlimitedSourceGeneratorPool = true;
    harness.doLoad();

    verify(harness.engineJobFactory)
        .build(
            eq(harness.cacheKey),
            eq(true) /*isMemoryCacheable*/,
            eq(true) /*useUnlimitedSourceGeneratorPool*/,
            /* useAnimationPool= */ eq(false),
            /* onlyRetrieveFromCache= */ eq(false));
  }

  @Test
  public void releaseReleasesEngineResource() {
    EngineResource<Object> engineResource = mock(EngineResource.class);
    harness.getEngine().release(engineResource);
    verify(engineResource).release();
  }

  @Test
  public void throwsIfAskedToReleaseNonEngineResource() {
    Engine engine = harness.getEngine();
    Resource<?> resource = mockResource();

    assertThrows(IllegalArgumentException.class, () -> engine.release(resource));
  }

  @Test
  public void load_whenCalledOnBackgroundThread_doesNotThrow() throws InterruptedException {
    BackgroundUtil.testInBackground(
        new BackgroundUtil.BackgroundTester() {
          @Override
          public void runTest() {
            harness.doLoad();
          }
        });
  }

  @Test
  public void load_afterResourceIsLoadedInActiveResources_returnsFromMemoryCache() {
    when(harness.resource.isMemoryCacheable()).thenReturn(true);
    doAnswer(
            new Answer<Object>() {
              @Override
              public Object answer(InvocationOnMock invocationOnMock) {
                harness.callOnEngineJobComplete();
                return null;
              }
            })
        .when(harness.job)
        .start(anyDecodeJobOrNull());
    harness.doLoad();
    harness.doLoad();
    verify(harness.cb).onResourceReady(any(Resource.class), eq(DataSource.MEMORY_CACHE), eq(false));
  }

  @Test
  public void load_afterResourceIsLoadedAndReleased_returnsFromMemoryCache() {
    harness.cache = new LruResourceCache(100);
    when(harness.resource.isMemoryCacheable()).thenReturn(true);
    doAnswer(
            new Answer<Object>() {
              @Override
              public Object answer(InvocationOnMock invocationOnMock) {
                harness.callOnEngineJobComplete();
                return null;
              }
            })
        .when(harness.job)
        .start(anyDecodeJobOrNull());
    harness.doLoad();
    harness.getEngine().onResourceReleased(harness.cacheKey, harness.resource);
    harness.doLoad();
    verify(harness.cb).onResourceReady(any(Resource.class), eq(DataSource.MEMORY_CACHE), eq(false));
  }

  @Test
  public void load_withOnlyRetrieveFromCache_andPreviousNormalLoad_startsNewLoad() {
    EngineJob<?> first = harness.job;
    harness.doLoad();
    EngineJob<?> second = mock(EngineJob.class);
    harness.job = second;
    harness.onlyRetrieveFromCache = true;
    harness.doLoad();

    verify(first).start(anyDecodeJobOrNull());
    verify(second).start(anyDecodeJobOrNull());
  }

  @Test
  public void load_withNormalLoad_afterPreviousRetrieveFromCache_startsNewLoad() {
    EngineJob<?> first = harness.job;
    harness.onlyRetrieveFromCache = true;
    harness.doLoad();
    EngineJob<?> second = mock(EngineJob.class);
    harness.job = second;
    harness.onlyRetrieveFromCache = false;
    harness.doLoad();

    verify(first).start(anyDecodeJobOrNull());
    verify(second).start(anyDecodeJobOrNull());
  }

  @Test
  public void load_afterFinishedOnlyRetrieveFromCache_withPendingNormal_doesNotStartNewLoad() {
    EngineJob<?> firstNormal = harness.job;
    harness.doLoad();

    harness.job = mock(EngineJob.class);
    harness.onlyRetrieveFromCache = true;
    harness.doLoad();
    harness.callOnEngineJobComplete();

    EngineJob<?> secondNormal = mock(EngineJob.class);
    harness.job = secondNormal;
    harness.onlyRetrieveFromCache = false;
    harness.doLoad();

    verify(firstNormal).start(anyDecodeJobOrNull());
    verify(secondNormal, never()).start(anyDecodeJobOrNull());
  }

  @Test
  public void load_afterCancelledOnlyRetrieveFromCache_withPendingNormal_doesNotStartNewLoad() {
    EngineJob<?> firstNormal = harness.job;
    harness.doLoad();

    harness.job = mock(EngineJob.class);
    harness.onlyRetrieveFromCache = true;
    harness.doLoad();
    harness.getEngine().onEngineJobCancelled(harness.job, harness.cacheKey);

    EngineJob<?> secondNormal = mock(EngineJob.class);
    harness.job = secondNormal;
    harness.onlyRetrieveFromCache = false;
    harness.doLoad();

    verify(firstNormal).start(anyDecodeJobOrNull());
    verify(secondNormal, never()).start(anyDecodeJobOrNull());
  }

  @Test
  public void load_withOnlyRetrieveFromCache_withOtherRetrieveFromCachePending_doesNotStartNew() {
    harness.onlyRetrieveFromCache = true;
    harness.doLoad();

    EngineJob<?> second = mock(EngineJob.class);
    harness.job = second;
    harness.doLoad();

    verify(second, never()).start(anyDecodeJobOrNull());
  }

  @Test
  public void load_withOnlyRetrieveFromCache_afterPreviousFinishedOnlyFromCacheLoad_startsNew() {
    harness.onlyRetrieveFromCache = true;
    harness.doLoad();
    harness.callOnEngineJobComplete();

    EngineJob<?> second = mock(EngineJob.class);
    harness.job = second;
    harness.doLoad();

    verify(second).start(anyDecodeJobOrNull());
  }

  @Test
  public void load_withOnlyRetrieveFromCache_afterPreviousCancelledOnlyFromCacheLoad_startsNew() {
    harness.onlyRetrieveFromCache = true;
    harness.doLoad();
    harness.getEngine().onEngineJobCancelled(harness.job, harness.cacheKey);

    EngineJob<?> second = mock(EngineJob.class);
    harness.job = second;
    harness.doLoad();

    verify(second).start(anyDecodeJobOrNull());
  }

  @Test
  public void onEngineJobComplete_withOldJobForKey_doesNotRemoveJob() {
    harness.doLoad();
    harness
        .getEngine()
        .onEngineJobComplete(mock(EngineJob.class), harness.cacheKey, harness.resource);

    harness.job = mock(EngineJob.class);
    harness.doLoad();

    verify(harness.job, never()).start(anyDecodeJobOrNull());
  }

  @Test
  public void onEngineJobCancelled_withOldJobForKey_doesNotRemoveJob() {
    harness.doLoad();
    harness.getEngine().onEngineJobCancelled(mock(EngineJob.class), harness.cacheKey);

    harness.job = mock(EngineJob.class);
    harness.doLoad();

    verify(harness.job, never()).start(anyDecodeJobOrNull());
  }

  @Test
  public void onEngineJobComplete_withOnlyRetrieveFromCacheAndOldJobForKey_doesNotRemoveJob() {
    harness.onlyRetrieveFromCache = true;
    harness.doLoad();
    harness
        .getEngine()
        .onEngineJobComplete(mock(EngineJob.class), harness.cacheKey, harness.resource);

    harness.job = mock(EngineJob.class);
    harness.doLoad();

    verify(harness.job, never()).start(anyDecodeJobOrNull());
  }

  @Test
  public void onEngineJobCancelled_withOnlyRetrieveFromCacheAndOldJobForKey_doesNotRemoveJob() {
    harness.onlyRetrieveFromCache = true;
    harness.doLoad();
    harness.getEngine().onEngineJobCancelled(mock(EngineJob.class), harness.cacheKey);

    harness.job = mock(EngineJob.class);
    harness.doLoad();

    verify(harness.job, never()).start(anyDecodeJobOrNull());
  }

  @Test
  public void onResourceReleased_staleSupersededResourceDoesNotWipeActiveOrPoisonCache() {
    harness.cache = new LruResourceCache(100);
    Engine engine = harness.getEngine();
    Resource<Object> raw1 = mockResource();
    when(raw1.get()).thenReturn(new Object());
    when(raw1.getSize()).thenReturn(10);
    EngineResource<Object> stale =
        new EngineResource<>(
            raw1, /* isMemoryCacheable= */ true, /* isRecyclable= */ true, harness.cacheKey, engine);
    stale.acquire();
    harness.activeResources.activate(harness.cacheKey, stale);

    Resource<Object> raw2 = mockResource();
    when(raw2.get()).thenReturn(new Object());
    when(raw2.getSize()).thenReturn(10);
    EngineResource<Object> replacement =
        new EngineResource<>(
            raw2, /* isMemoryCacheable= */ true, /* isRecyclable= */ true, harness.cacheKey, engine);
    replacement.acquire();
    harness.activeResources.activate(harness.cacheKey, replacement);

    // Simulate stale dropping its hold and calling onResourceReleased while replacement is active.
    stale.release();

    assertThat(harness.activeResources.get(harness.cacheKey)).isSameInstanceAs(replacement);
    assertThat(harness.cache.getCurrentSize()).isEqualTo(0L);
    verify(harness.resourceRecycler).recycle(eq(stale), eq(false));

    // Also test stale release arriving AFTER replacement was already moved to memory cache.
    EngineResource<Object> stale2 =
        new EngineResource<>(
            raw1, /* isMemoryCacheable= */ true, /* isRecyclable= */ true, harness.cacheKey, engine);
    stale2.acquire();
    harness.activeResources.activate(harness.cacheKey, stale2);
    harness.activeResources.activate(harness.cacheKey, replacement);
    replacement.release();
    assertThat(harness.activeResources.get(harness.cacheKey)).isNull();

    stale2.release();
    assertThat(harness.cache.remove(harness.cacheKey)).isSameInstanceAs(replacement);
    verify(harness.resourceRecycler).recycle(eq(stale2), eq(false));
  }

  @Test
  public void onResourceReleased_nonCacheableDoesNotDeactivateActiveCacheableResource() {
    Engine engine = harness.getEngine();
    EngineResource<Object> cacheable =
        new EngineResource<>(
            mockResource(),
            /* isMemoryCacheable= */ true,
            /* isRecyclable= */ true,
            harness.cacheKey,
            engine);
    cacheable.acquire();
    harness.activeResources.activate(harness.cacheKey, cacheable);

    EngineResource<Object> nonCacheable =
        new EngineResource<>(
            mockResource(),
            /* isMemoryCacheable= */ false,
            /* isRecyclable= */ true,
            harness.cacheKey,
            engine);
    nonCacheable.acquire();
    nonCacheable.release();

    assertThat(harness.activeResources.get(harness.cacheKey)).isSameInstanceAs(cacheable);
    verify(harness.resourceRecycler).recycle(eq(nonCacheable), eq(false));
  }

  @Test
  public void onResourceReleased_synchronizesOnEngineLock() throws InterruptedException {
    final CountDownLatch enteredPut = new CountDownLatch(1);
    final CountDownLatch proceedPut = new CountDownLatch(1);
    final CountDownLatch probeDone = new CountDownLatch(1);
    final AtomicBoolean probeBlockedWhilePutHeld = new AtomicBoolean(false);
    harness.cache = mock(MemoryCache.class);
    doAnswer(
            invocation -> {
              enteredPut.countDown();
              assertThat(proceedPut.await(5, TimeUnit.SECONDS)).isTrue();
              return null;
            })
        .when(harness.cache)
        .put(eq(harness.cacheKey), anyResource());
    when(harness.resource.isMemoryCacheable()).thenReturn(true);

    final Engine engine = harness.getEngine();
    ExecutorService executor = java.util.concurrent.Executors.newFixedThreadPool(2);
    try {
      executor.execute(
          () -> engine.onResourceReleased(harness.cacheKey, harness.resource));
      assertThat(enteredPut.await(5, TimeUnit.SECONDS)).isTrue();

      Thread probeThread =
          new Thread(
              () -> {
                engine.onEngineJobCancelled(harness.job, harness.cacheKey);
                probeDone.countDown();
              });
      probeThread.start();

      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (probeThread.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline) {
        Thread.yield();
      }
      probeBlockedWhilePutHeld.set(probeDone.getCount() == 1L);
      assertThat(probeBlockedWhilePutHeld.get()).isTrue();

      proceedPut.countDown();
      assertThat(probeDone.await(5, TimeUnit.SECONDS)).isTrue();
      probeThread.join(TimeUnit.SECONDS.toMillis(5));
    } finally {
      proceedPut.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  public void onResourceReleased_gcReaperSupersededByActivation_preservesReplacementAndCache()
      throws InterruptedException {
    final CountDownLatch reaperEntered = new CountDownLatch(1);
    final CountDownLatch proceedReaper = new CountDownLatch(1);
    final CountDownLatch reaperDone = new CountDownLatch(1);
    final LruResourceCache cache = new LruResourceCache(100);
    final ActiveResources activeResources =
        new ActiveResources(/* isActiveResourceRetentionAllowed= */ true);
    final Engine engine =
        new Engine(
            cache,
            mock(DiskCache.Factory.class),
            MockGlideExecutor.newMainThreadExecutor(),
            MockGlideExecutor.newMainThreadExecutor(),
            MockGlideExecutor.newMainThreadExecutor(),
            MockGlideExecutor.newMainThreadExecutor(),
            harness.jobs,
            harness.keyFactory,
            activeResources,
            harness.engineJobFactory,
            harness.decodeJobFactory,
            harness.resourceRecycler,
            /* isActiveResourceRetentionAllowed= */ true);
    final AtomicBoolean intercepted = new AtomicBoolean(false);
    activeResources.setListener(
        (key, released) -> {
          if (key.equals(harness.cacheKey) && intercepted.compareAndSet(false, true)) {
            reaperEntered.countDown();
            try {
              assertThat(proceedReaper.await(5, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              throw new AssertionError(e);
            }
            engine.onResourceReleased(key, released);
            reaperDone.countDown();
          } else {
            engine.onResourceReleased(key, released);
          }
        });

    try {
      Resource<Object> raw1 = mockResource();
      when(raw1.getSize()).thenReturn(10);
      EngineResource<Object> first =
          new EngineResource<>(
              raw1,
              /* isMemoryCacheable= */ true,
              /* isRecyclable= */ true,
              harness.cacheKey,
              engine);
      first.acquire();
      activeResources.activate(harness.cacheKey, first);
      ActiveResources.ResourceWeakReference weakRef =
          activeResources.activeEngineResources.get(harness.cacheKey);
      weakRef.clear();
      weakRef.enqueue();

      assertThat(reaperEntered.await(5, TimeUnit.SECONDS)).isTrue();

      Resource<Object> raw2 = mockResource();
      when(raw2.getSize()).thenReturn(20);
      EngineResource<Object> replacement =
          new EngineResource<>(
              raw2,
              /* isMemoryCacheable= */ true,
              /* isRecyclable= */ true,
              harness.cacheKey,
              engine);
      replacement.acquire();
      activeResources.activate(harness.cacheKey, replacement);
      replacement.release();
      assertThat(cache.getCurrentSize()).isEqualTo(20L);

      proceedReaper.countDown();
      assertThat(reaperDone.await(5, TimeUnit.SECONDS)).isTrue();

      assertThat(cache.getCurrentSize()).isEqualTo(20L);
      assertThat(cache.remove(harness.cacheKey)).isSameInstanceAs(replacement);
    } finally {
      proceedReaper.countDown();
      engine.shutdown();
    }
  }

  @Test
  public void
      load_whenSourceExecutorRejectsOnStart_doesNotStrandJobFailsCallbackAndFutureLoadSucceeds()
          throws Exception {
    RealEngineRejectHarness h = new RealEngineRejectHarness(/* asyncFetcher= */ false);
    try {
      h.sourceRejector.set(() -> new RejectedExecutionException("source executor shutdown"));

      RecordingCallback failedCb = new RecordingCallback();
      h.load("key-start-reject", DiskCacheStrategy.NONE, failedCb);

      assertThat(failedCb.awaitFailed()).isNotNull();
      assertThat(failedCb.failed.get().getRootCauses().get(0))
          .isInstanceOf(RejectedExecutionException.class);
      assertThat(h.jobs.getAll()).isEmpty();
      assertThat(h.jobs.get(h.buildKey("key-start-reject"), false)).isNull();
      h.assertPooledJobsReleasedAndReused();

      // Re-enable executor and verify a subsequent load for the same key succeeds.
      h.sourceRejector.set(null);
      RecordingCallback okCb = new RecordingCallback();
      h.load("key-start-reject", DiskCacheStrategy.NONE, okCb);
      assertThat(okCb.awaitReady()).isEqualTo("decoded:key-start-reject");
      ((EngineResource<?>) okCb.ready.get()).release();
      assertThat(h.jobs.getAll()).isEmpty();
      h.assertPooledJobsReleasedAndReused();
    } finally {
      h.shutdown();
    }
  }

  @Test
  public void
      load_whenDiskCacheExecutorThrowsOomOnStart_doesNotStrandJobAndFutureLoadSucceeds()
          throws Exception {
    RealEngineRejectHarness h = new RealEngineRejectHarness(/* asyncFetcher= */ false);
    try {
      h.diskCacheRejector.set(() -> new OutOfMemoryError("pthread_create failed"));

      RecordingCallback failedCb = new RecordingCallback();
      h.load("key-oom-start", DiskCacheStrategy.ALL, failedCb);

      assertThat(failedCb.awaitFailed()).isNotNull();
      assertThat(failedCb.failed.get().getRootCauses().get(0))
          .isInstanceOf(OutOfMemoryError.class);
      assertThat(h.jobs.getAll()).isEmpty();
      h.assertPooledJobsReleasedAndReused();

      h.diskCacheRejector.set(null);
      RecordingCallback okCb = new RecordingCallback();
      h.load("key-oom-start", DiskCacheStrategy.ALL, okCb);
      assertThat(okCb.awaitReady()).isEqualTo("decoded:key-oom-start");
      ((EngineResource<?>) okCb.ready.get()).release();
      assertThat(h.jobs.getAll()).isEmpty();
      h.assertPooledJobsReleasedAndReused();
    } finally {
      h.shutdown();
    }
  }

  @Test
  public void
      load_whenAsyncFetcherReschedulesCacheableDataAndExecutorRejects_cleansUpAndRecovers()
          throws Exception {
    RealEngineRejectHarness h = new RealEngineRejectHarness(/* asyncFetcher= */ true);
    try {
      RecordingCallback cb1 = new RecordingCallback();
      RecordingCallback cb2 = new RecordingCallback();
      h.load("key-async-cacheable", DiskCacheStrategy.DATA, cb1);
      assertThat(h.fetchStarted.await(5, TimeUnit.SECONDS)).isTrue();
      // Co-subscriber attaches while load is in flight.
      h.load("key-async-cacheable", DiskCacheStrategy.DATA, cb2);
      assertThat(h.workerIdle.await(5, TimeUnit.SECONDS)).isTrue();

      h.sourceRejector.set(() -> new RejectedExecutionException("source rejected reschedule"));
      Throwable fetcherThrown =
          h.deliverAsyncResultOnFetcherThread(
              () -> h.pendingDataCallback.get().onDataReady("payload"));

      assertThat(fetcherThrown).isNull();
      assertThat(h.workerUncaught.get()).isNull();
      assertThat(h.fetcherCleanupCount.get()).isEqualTo(1);
      assertThat(h.jobs.getAll()).isEmpty();
      assertThat(cb1.awaitFailed()).isNotNull();
      assertThat(cb2.awaitFailed()).isNotNull();
      h.assertPooledJobsReleasedAndReused();

      h.sourceRejector.set(null);
      h.asyncFetcherMode.set(false);
      RecordingCallback okCb = new RecordingCallback();
      h.load("key-async-cacheable", DiskCacheStrategy.DATA, okCb);
      assertThat(okCb.awaitReady()).isEqualTo("decoded:key-async-cacheable");
      ((EngineResource<?>) okCb.ready.get()).release();
      assertThat(h.jobs.getAll()).isEmpty();
      h.assertPooledJobsReleasedAndReused();
    } finally {
      h.shutdown();
    }
  }

  @Test
  public void
      load_whenAsyncFetcherReschedulesDecodeDataAndExecutorRejects_cleansUpAndRecovers()
          throws Exception {
    RealEngineRejectHarness h = new RealEngineRejectHarness(/* asyncFetcher= */ true);
    try {
      RecordingCallback cb = new RecordingCallback();
      h.load("key-async-decode", DiskCacheStrategy.NONE, cb);
      assertThat(h.fetchStarted.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(h.workerIdle.await(5, TimeUnit.SECONDS)).isTrue();

      h.sourceRejector.set(() -> new RejectedExecutionException("source rejected decode"));
      Throwable fetcherThrown =
          h.deliverAsyncResultOnFetcherThread(
              () -> h.pendingDataCallback.get().onDataReady("payload"));

      assertThat(fetcherThrown).isNull();
      assertThat(h.workerUncaught.get()).isNull();
      assertThat(h.fetcherCleanupCount.get()).isEqualTo(1);
      assertThat(h.jobs.getAll()).isEmpty();
      assertThat(cb.awaitFailed()).isNotNull();
      assertThat(cb.failed.get().getRootCauses().get(0))
          .isInstanceOf(RejectedExecutionException.class);
      h.assertPooledJobsReleasedAndReused();

      h.sourceRejector.set(null);
      h.asyncFetcherMode.set(false);
      RecordingCallback okCb = new RecordingCallback();
      h.load("key-async-decode", DiskCacheStrategy.NONE, okCb);
      assertThat(okCb.awaitReady()).isEqualTo("decoded:key-async-decode");
      ((EngineResource<?>) okCb.ready.get()).release();
      assertThat(h.jobs.getAll()).isEmpty();
      h.assertPooledJobsReleasedAndReused();
    } finally {
      h.shutdown();
    }
  }

  @Test
  public void
      load_whenAsyncFetcherFailsAndRescheduleRejects_doesNotEscapeAndFutureLoadSucceeds()
          throws Exception {
    RealEngineRejectHarness h = new RealEngineRejectHarness(/* asyncFetcher= */ true);
    try {
      RecordingCallback cb = new RecordingCallback();
      h.load("key-async-fail", DiskCacheStrategy.NONE, cb);
      assertThat(h.fetchStarted.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(h.workerIdle.await(5, TimeUnit.SECONDS)).isTrue();

      h.sourceRejector.set(() -> new RejectedExecutionException("source rejected failure"));
      Throwable fetcherThrown =
          h.deliverAsyncResultOnFetcherThread(
              () -> h.pendingDataCallback.get().onLoadFailed(new IOException("network down")));

      assertThat(fetcherThrown).isNull();
      assertThat(h.workerUncaught.get()).isNull();
      assertThat(h.fetcherCleanupCount.get()).isEqualTo(1);
      assertThat(h.jobs.getAll()).isEmpty();
      assertThat(cb.awaitFailed()).isNotNull();
      List<Throwable> causes = cb.failed.get().getRootCauses();
      assertThat(causes).hasSize(2);
      assertThat(causes.get(0)).isInstanceOf(IOException.class);
      assertThat(causes.get(1)).isInstanceOf(RejectedExecutionException.class);
      h.assertPooledJobsReleasedAndReused();

      h.sourceRejector.set(null);
      h.asyncFetcherMode.set(false);
      RecordingCallback okCb = new RecordingCallback();
      h.load("key-async-fail", DiskCacheStrategy.NONE, okCb);
      assertThat(okCb.awaitReady()).isEqualTo("decoded:key-async-fail");
      ((EngineResource<?>) okCb.ready.get()).release();
      assertThat(h.jobs.getAll()).isEmpty();
      h.assertPooledJobsReleasedAndReused();
    } finally {
      h.shutdown();
    }
  }

  @Test
  public void
      load_whenCancelledBeforeAsyncRescheduleRejects_cleansUpWithoutNotifyingCallback()
          throws Exception {
    RealEngineRejectHarness h = new RealEngineRejectHarness(/* asyncFetcher= */ true);
    try {
      RecordingCallback cb = new RecordingCallback();
      Engine.LoadStatus loadStatus = h.load("key-async-cancel", DiskCacheStrategy.DATA, cb);
      assertThat(h.fetchStarted.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(h.workerIdle.await(5, TimeUnit.SECONDS)).isTrue();

      loadStatus.cancel();
      assertThat(h.jobs.getAll()).isEmpty();

      h.sourceRejector.set(() -> new RejectedExecutionException("source rejected after cancel"));
      Throwable fetcherThrown =
          h.deliverAsyncResultOnFetcherThread(
              () -> h.pendingDataCallback.get().onDataReady("late-payload"));

      assertThat(fetcherThrown).isNull();
      assertThat(h.workerUncaught.get()).isNull();
      assertThat(h.fetcherCleanupCount.get()).isEqualTo(1);
      assertThat(h.jobs.getAll()).isEmpty();
      assertThat(cb.failed.get()).isNull();
      assertThat(cb.ready.get()).isNull();
      h.assertPooledJobsReleasedAndReused();

      h.sourceRejector.set(null);
      h.asyncFetcherMode.set(false);
      RecordingCallback okCb = new RecordingCallback();
      h.load("key-async-cancel", DiskCacheStrategy.DATA, okCb);
      assertThat(okCb.awaitReady()).isEqualTo("decoded:key-async-cancel");
      ((EngineResource<?>) okCb.ready.get()).release();
      assertThat(h.jobs.getAll()).isEmpty();
      h.assertPooledJobsReleasedAndReused();
    } finally {
      h.shutdown();
    }
  }

  @Test
  public void
      load_whenSyncDiskCacheMissReschedulesToRejectedSourceExecutor_failsCleanlyWithoutStranding()
          throws Exception {
    RealEngineRejectHarness h = new RealEngineRejectHarness(/* asyncFetcher= */ false);
    try {
      h.sourceRejector.set(() -> new RejectedExecutionException("source shutdown mid-job"));
      RecordingCallback cb = new RecordingCallback();
      h.load("key-sync-reschedule", DiskCacheStrategy.ALL, cb);

      assertThat(cb.awaitFailed()).isNotNull();
      assertThat(cb.failed.get().getRootCauses().get(0))
          .isInstanceOf(RejectedExecutionException.class);
      // Await background EngineJob/DecodeJob pool release before inspecting pools or shutting down.
      h.assertPooledJobsReleasedAndReused();
      assertThat(h.workerUncaught.get()).isNull();
      assertThat(h.jobs.getAll()).isEmpty();

      h.sourceRejector.set(null);
      RecordingCallback okCb = new RecordingCallback();
      h.load("key-sync-reschedule", DiskCacheStrategy.ALL, okCb);
      assertThat(okCb.awaitReady()).isEqualTo("decoded:key-sync-reschedule");
      ((EngineResource<?>) okCb.ready.get()).release();
      assertThat(h.jobs.getAll()).isEmpty();
      h.assertPooledJobsReleasedAndReused();
    } finally {
      h.shutdown();
    }
  }

  private static final class RecordingCallback implements ResourceCallback {
    private final Object lock = new Object();
    private final CountDownLatch done = new CountDownLatch(1);
    final AtomicReference<Resource<?>> ready = new AtomicReference<>();
    final AtomicReference<GlideException> failed = new AtomicReference<>();

    @Override
    public void onResourceReady(
        Resource<?> resource, DataSource dataSource, boolean isLoadedFromAlternateCacheKey) {
      ready.set(resource);
      done.countDown();
    }

    @Override
    public void onLoadFailed(GlideException e) {
      failed.set(e);
      done.countDown();
    }

    @Override
    public Object getLock() {
      return lock;
    }

    Object awaitReady() throws InterruptedException {
      assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(failed.get()).isNull();
      assertThat(ready.get()).isNotNull();
      return ready.get().get();
    }

    GlideException awaitFailed() throws InterruptedException {
      assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(ready.get()).isNull();
      assertThat(failed.get()).isNotNull();
      return failed.get();
    }
  }

  private static final class RealEngineRejectHarness {
    final Jobs jobs = new Jobs();
    final EngineKeyFactory keyFactory = new EngineKeyFactory();
    final ActiveResources activeResources =
        new ActiveResources(/* isActiveResourceRetentionAllowed= */ false);
    final LruResourceCache memoryCache = new LruResourceCache(/* size= */ 100);
    final ResourceRecycler resourceRecycler = new ResourceRecycler();
    final AtomicReference<Supplier<Throwable>> diskCacheRejector = new AtomicReference<>();
    final AtomicReference<Supplier<Throwable>> sourceRejector = new AtomicReference<>();
    final AtomicReference<Throwable> workerUncaught = new AtomicReference<>();
    final AtomicBoolean asyncFetcherMode;
    final AtomicInteger fetcherCleanupCount = new AtomicInteger();
    final CountDownLatch fetchStarted = new CountDownLatch(1);
    final CountDownLatch workerIdle = new CountDownLatch(1);
    final AtomicReference<DataFetcher.DataCallback<? super String>> pendingDataCallback =
        new AtomicReference<>();
    final ExecutorService workerPool = java.util.concurrent.Executors.newSingleThreadExecutor();
    final GlideExecutor diskCacheExecutor;
    final GlideExecutor sourceExecutor;
    final TrackingEngineJobFactory engineJobFactory;
    final TrackingDecodeJobFactory decodeJobFactory;
    final TrackingGlidePool<EngineJob<?>> engineJobPool;
    final TrackingGlidePool<DecodeJob<?>> decodeJobPool;
    final EngineJob<?> expectedEngineJob;
    final DecodeJob<?> expectedDecodeJob;
    final Engine engine;
    final GlideContext glideContext = mock(GlideContext.class);
    private long expectedEngineJobReleases;
    private long expectedDecodeJobReleases;

    RealEngineRejectHarness(boolean asyncFetcher) {
      this.asyncFetcherMode = new AtomicBoolean(asyncFetcher);
      diskCacheExecutor =
          MockGlideExecutor.newTestExecutor(
              new ControllableExecutorService(
                  workerPool, diskCacheRejector, workerUncaught, /* idleLatch= */ null));
      sourceExecutor =
          MockGlideExecutor.newTestExecutor(
              new ControllableExecutorService(
                  workerPool, sourceRejector, workerUncaught, workerIdle));

      Registry registry = new Registry();
      registry.prepend(
          String.class,
          new Encoder<String>() {
            @Override
            public boolean encode(
                @NonNull String data, @NonNull File file, @NonNull Options options) {
              return false;
            }
          });
      registry.append(
          String.class,
          new ResourceEncoder<String>() {
            @NonNull
            @Override
            public EncodeStrategy getEncodeStrategy(@NonNull Options options) {
              return EncodeStrategy.TRANSFORMED;
            }

            @Override
            public boolean encode(
                @NonNull Resource<String> data, @NonNull File file, @NonNull Options options) {
              return false;
            }
          });
      registry.append(
          String.class,
          String.class,
          new ModelLoaderFactory<String, String>() {
            @NonNull
            @Override
            public ModelLoader<String, String> build(
                @NonNull MultiModelLoaderFactory multiFactory) {
              return new ModelLoader<String, String>() {
                @NonNull
                @Override
                public LoadData<String> buildLoadData(
                    @NonNull String model, int width, int height, @NonNull Options options) {
                  return new LoadData<>(
                      new ObjectKey(model),
                      new DataFetcher<String>() {
                        @Override
                        public void loadData(
                            @NonNull Priority priority,
                            @NonNull DataCallback<? super String> callback) {
                          if (asyncFetcherMode.get()) {
                            pendingDataCallback.set(callback);
                            fetchStarted.countDown();
                          } else {
                            callback.onDataReady(model);
                          }
                        }

                        @Override
                        public void cleanup() {
                          fetcherCleanupCount.incrementAndGet();
                        }

                        @Override
                        public void cancel() {}

                        @NonNull
                        @Override
                        public Class<String> getDataClass() {
                          return String.class;
                        }

                        @NonNull
                        @Override
                        public DataSource getDataSource() {
                          return DataSource.REMOTE;
                        }
                      });
                }

                @Override
                public boolean handles(@NonNull String model) {
                  return true;
                }
              };
            }

            @Override
            public void teardown() {}
          });
      registry.register(
          new DataRewinder.Factory<String>() {
            @NonNull
            @Override
            public DataRewinder<String> build(@NonNull String data) {
              return new DataRewinder<String>() {
                @NonNull
                @Override
                public String rewindAndGet() {
                  return data;
                }

                @Override
                public void cleanup() {}
              };
            }

            @NonNull
            @Override
            public Class<String> getDataClass() {
              return String.class;
            }
          });
      registry.append(
          String.class,
          String.class,
          new ResourceDecoder<String, String>() {
            @Override
            public boolean handles(@NonNull String source, @NonNull Options options) {
              return true;
            }

            @Nullable
            @Override
            public Resource<String> decode(
                @NonNull String source, int width, int height, @NonNull Options options) {
              return new SimpleResource<>("decoded:" + source);
            }
          });

      when(glideContext.getRegistry()).thenReturn(registry);
      when(glideContext.getArrayPool()).thenReturn(new LruArrayPool());
      when(glideContext.getExperiments()).thenReturn(GlideExperimentsTestUtil.empty());

      DecodeJob.DiskCacheProvider diskCacheProvider = DiskCacheAdapter::new;
      decodeJobFactory = new TrackingDecodeJobFactory(diskCacheProvider);
      decodeJobPool = decodeJobFactory.trackingPool;
      EngineJobListener[] listenerHolder = new EngineJobListener[1];
      EngineResource.ResourceListener[] resourceListenerHolder =
          new EngineResource.ResourceListener[1];
      engineJobFactory =
          new TrackingEngineJobFactory(
              diskCacheExecutor,
              sourceExecutor,
              sourceExecutor,
              sourceExecutor,
              new EngineJobListener() {
                @Override
                public void onEngineJobComplete(
                    EngineJob<?> job, EngineKey key, EngineResource<?> resource) {
                  listenerHolder[0].onEngineJobComplete(job, key, resource);
                }

                @Override
                public void onEngineJobCancelled(EngineJob<?> job, EngineKey key) {
                  listenerHolder[0].onEngineJobCancelled(job, key);
                }
              },
              (key, resource) -> resourceListenerHolder[0].onResourceReleased(key, resource));
      engineJobPool = engineJobFactory.trackingPool;
      engine =
          new Engine(
              memoryCache,
              new DiskCacheAdapter.Factory(),
              diskCacheExecutor,
              sourceExecutor,
              sourceExecutor,
              sourceExecutor,
              jobs,
              keyFactory,
              activeResources,
              engineJobFactory,
              decodeJobFactory,
              resourceRecycler,
              /* isActiveResourceRetentionAllowed= */ false);
      listenerHolder[0] = engine;
      resourceListenerHolder[0] = engine;
      expectedEngineJob = engineJobPool.acquire();
      expectedDecodeJob = decodeJobPool.acquire();
      engineJobPool.release(expectedEngineJob);
      decodeJobPool.release(expectedDecodeJob);
      expectedEngineJobReleases = engineJobPool.getReleaseCount();
      expectedDecodeJobReleases = decodeJobPool.getReleaseCount();
    }

    /**
     * Waits deterministically until both {@link EngineJob} and {@link DecodeJob} have finished
     * returning to their pools after callback notification, then verifies the primed instances are
     * reused and released back.
     */
    void assertPooledJobsReleasedAndReused() throws InterruptedException {
      expectedEngineJobReleases++;
      expectedDecodeJobReleases++;
      assertThat(engineJobPool.awaitReleased(expectedEngineJobReleases, 5, TimeUnit.SECONDS))
          .isTrue();
      assertThat(decodeJobPool.awaitReleased(expectedDecodeJobReleases, 5, TimeUnit.SECONDS))
          .isTrue();
      EngineJob<?> pooledEngineJob = engineJobPool.acquire();
      DecodeJob<?> pooledDecodeJob = null;
      try {
        pooledDecodeJob = decodeJobPool.acquire();
        assertThat(pooledEngineJob).isSameInstanceAs(expectedEngineJob);
        assertThat(pooledDecodeJob).isSameInstanceAs(expectedDecodeJob);
      } finally {
        engineJobPool.release(pooledEngineJob);
        expectedEngineJobReleases++;
        if (pooledDecodeJob != null) {
          decodeJobPool.release(pooledDecodeJob);
          expectedDecodeJobReleases++;
        }
      }
    }

    EngineKey buildKey(String model) {
      return keyFactory.buildKey(
          model,
          new ObjectKey("sig"),
          100,
          100,
          String.class,
          String.class,
          Collections.emptyMap(),
          new Options());
    }

    Engine.LoadStatus load(String model, DiskCacheStrategy strategy, ResourceCallback cb) {
      return engine.load(
          glideContext,
          model,
          new ObjectKey("sig"),
          100,
          100,
          String.class,
          String.class,
          Priority.NORMAL,
          strategy,
          Collections.emptyMap(),
          /* isTransformationRequired= */ false,
          /* isScaleOnlyOrNoTransform= */ true,
          new Options(),
          /* isMemoryCacheable= */ false,
          /* useUnlimitedSourceExecutorPool= */ false,
          /* useAnimationPool= */ false,
          /* onlyRetrieveFromCache= */ false,
          cb,
          Executors.directExecutor());
    }

    Throwable deliverAsyncResultOnFetcherThread(Runnable action) throws InterruptedException {
      AtomicReference<Throwable> thrown = new AtomicReference<>();
      Thread fetcherThread =
          new Thread(
              () -> {
                try {
                  action.run();
                } catch (Throwable t) {
                  thrown.set(t);
                }
              });
      fetcherThread.setUncaughtExceptionHandler((t, e) -> thrown.set(e));
      fetcherThread.start();
      fetcherThread.join(TimeUnit.SECONDS.toMillis(5));
      assertThat(fetcherThread.isAlive()).isFalse();
      return thrown.get();
    }

    void shutdown() {
      engine.shutdown();
      workerPool.shutdownNow();
    }
  }

  private static final class TrackingEngineJobFactory extends Engine.EngineJobFactory {
    final TrackingGlidePool<EngineJob<?>> trackingPool;

    TrackingEngineJobFactory(
        GlideExecutor diskCacheExecutor,
        GlideExecutor sourceExecutor,
        GlideExecutor sourceUnlimitedExecutor,
        GlideExecutor animationExecutor,
        EngineJobListener engineJobListener,
        EngineResource.ResourceListener resourceListener) {
      super(
          diskCacheExecutor,
          sourceExecutor,
          sourceUnlimitedExecutor,
          animationExecutor,
          engineJobListener,
          resourceListener);
      this.trackingPool =
          TrackingGlidePool.create(
              pool ->
                  new EngineJob<>(
                      diskCacheExecutor,
                      sourceExecutor,
                      sourceUnlimitedExecutor,
                      animationExecutor,
                      engineJobListener,
                      resourceListener,
                      pool));
    }

    @Override
    <R> EngineJob<R> build(
        EngineKey key,
        boolean isMemoryCacheable,
        boolean useUnlimitedSourceGeneratorPool,
        boolean useAnimationPool,
        boolean onlyRetrieveFromCache) {
      @SuppressWarnings("unchecked")
      EngineJob<R> result = Preconditions.checkNotNull((EngineJob<R>) trackingPool.acquire());
      return result.init(
          key,
          isMemoryCacheable,
          useUnlimitedSourceGeneratorPool,
          useAnimationPool,
          onlyRetrieveFromCache);
    }
  }

  private static final class TrackingDecodeJobFactory extends Engine.DecodeJobFactory {
    final TrackingGlidePool<DecodeJob<?>> trackingPool;
    private int creationOrder;

    TrackingDecodeJobFactory(DecodeJob.DiskCacheProvider diskCacheProvider) {
      super(diskCacheProvider);
      this.trackingPool =
          TrackingGlidePool.create(pool -> new DecodeJob<>(diskCacheProvider, pool));
    }

    @Override
    <R> DecodeJob<R> build(
        GlideContext glideContext,
        EngineKey engineKey,
        Object model,
        Key signature,
        int width,
        int height,
        Class<?> resourceClass,
        Class<R> transcodeClass,
        Map<Class<?>, Transformation<?>> transformations,
        Options options,
        DiskCacheStrategy diskCacheStrategy,
        boolean isTransformationRequired,
        boolean isScaleOnlyOrNoTransform,
        boolean onlyRetrieveFromCache,
        DecodeJob.Callback<R> callback,
        Priority priority) {
      @SuppressWarnings("unchecked")
      DecodeJob<R> result = Preconditions.checkNotNull((DecodeJob<R>) trackingPool.acquire());
      return result.init(
          glideContext,
          engineKey,
          model,
          signature,
          width,
          height,
          resourceClass,
          transcodeClass,
          transformations,
          options,
          diskCacheStrategy,
          isTransformationRequired,
          isScaleOnlyOrNoTransform,
          onlyRetrieveFromCache,
          callback,
          priority,
          creationOrder++);
    }
  }

  /**
   * {@link GlidePool} wrapper that tracks active acquisitions and completed releases so async tests
   * can deterministically await pool return without sleeping or polling.
   */
  private static final class TrackingGlidePool<T extends FactoryPools.Poolable>
      implements GlidePool<T> {
    private static final int MAX_POOL_SIZE = 150;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition releasedCondition = lock.newCondition();
    private final GlidePool<T> delegate;

    @GuardedBy("lock")
    private int activeCount;

    @GuardedBy("lock")
    private long releaseCount;

    private TrackingGlidePool(GlidePool<T> delegate) {
      this.delegate = delegate;
    }

    static <T extends FactoryPools.Poolable> TrackingGlidePool<T> create(
        Function<GlidePool<T>, T> instanceFactory) {
      AtomicReference<TrackingGlidePool<T>> poolRef = new AtomicReference<>();
      TrackingGlidePool<T> trackingPool =
          new TrackingGlidePool<>(
              FactoryPools.threadSafeGlidePool(
                  MAX_POOL_SIZE, () -> instanceFactory.apply(poolRef.get())));
      poolRef.set(trackingPool);
      return trackingPool;
    }

    @Nullable
    @Override
    public T acquire() {
      lock.lock();
      try {
        T instance = delegate.acquire();
        activeCount++;
        return instance;
      } finally {
        lock.unlock();
      }
    }

    @Override
    public boolean release(@NonNull T instance) {
      lock.lock();
      try {
        boolean released = delegate.release(instance);
        if (activeCount <= 0) {
          throw new IllegalStateException("Unexpected release when no instance is active");
        }
        activeCount--;
        releaseCount++;
        releasedCondition.signalAll();
        return released;
      } finally {
        lock.unlock();
      }
    }

    boolean awaitReleased(long minReleaseCount, long timeout, TimeUnit unit)
        throws InterruptedException {
      long remainingNanos = unit.toNanos(timeout);
      lock.lock();
      try {
        while (activeCount > 0 || releaseCount < minReleaseCount) {
          if (remainingNanos <= 0L) {
            return false;
          }
          remainingNanos = releasedCondition.awaitNanos(remainingNanos);
        }
        return true;
      } finally {
        lock.unlock();
      }
    }

    long getReleaseCount() {
      lock.lock();
      try {
        return releaseCount;
      } finally {
        lock.unlock();
      }
    }
  }

  private static final class ControllableExecutorService extends AbstractExecutorService {
    private final ExecutorService delegate;
    private final AtomicReference<Supplier<Throwable>> rejector;
    private final AtomicReference<Throwable> uncaught;
    @Nullable private final CountDownLatch idleLatch;
    private volatile boolean isShutdown;

    ControllableExecutorService(
        ExecutorService delegate,
        AtomicReference<Supplier<Throwable>> rejector,
        AtomicReference<Throwable> uncaught,
        @Nullable CountDownLatch idleLatch) {
      this.delegate = delegate;
      this.rejector = rejector;
      this.uncaught = uncaught;
      this.idleLatch = idleLatch;
    }

    @Override
    public void shutdown() {
      isShutdown = true;
    }

    @NonNull
    @Override
    public List<Runnable> shutdownNow() {
      isShutdown = true;
      return Collections.emptyList();
    }

    @Override
    public boolean isShutdown() {
      return isShutdown;
    }

    @Override
    public boolean isTerminated() {
      return isShutdown;
    }

    @Override
    public boolean awaitTermination(long timeout, @NonNull TimeUnit unit) {
      return true;
    }

    @Override
    public void execute(@NonNull Runnable command) {
      Supplier<Throwable> failure = rejector.get();
      if (failure != null) {
        Throwable t = failure.get();
        if (t instanceof RuntimeException) {
          throw (RuntimeException) t;
        }
        if (t instanceof Error) {
          throw (Error) t;
        }
        throw new RuntimeException(t);
      }
      delegate.execute(
          () -> {
            try {
              command.run();
            } catch (Throwable t) {
              uncaught.compareAndSet(null, t);
            } finally {
              if (idleLatch != null) {
                idleLatch.countDown();
              }
            }
          });
    }
  }

  @SuppressWarnings("rawtypes")
  private static DecodeJob anyDecodeJobOrNull() {
    return any();
  }

  private static class EngineTestHarness {
    final EngineKey cacheKey = mock(EngineKey.class);
    final EngineKeyFactory keyFactory = mock(EngineKeyFactory.class);
    ResourceCallback cb = mock(ResourceCallback.class);

    @SuppressWarnings("rawtypes")
    final EngineResource resource = mock(EngineResource.class);

    final Jobs jobs = new Jobs();
    final ActiveResources activeResources =
        new ActiveResources(/* isActiveResourceRetentionAllowed= */ true);

    final int width = 100;
    final int height = 100;

    final Object model = new Object();
    MemoryCache cache = mock(MemoryCache.class);
    EngineJob<?> job;
    private Engine engine;
    final Engine.EngineJobFactory engineJobFactory = mock(Engine.EngineJobFactory.class);
    final Engine.DecodeJobFactory decodeJobFactory = mock(Engine.DecodeJobFactory.class);
    final ResourceRecycler resourceRecycler = mock(ResourceRecycler.class);
    final Key signature = mock(Key.class);
    final Map<Class<?>, Transformation<?>> transformations = new HashMap<>();
    final Options options = new Options();
    final GlideContext glideContext = mock(GlideContext.class);
    boolean isMemoryCacheable = true;
    boolean useUnlimitedSourceGeneratorPool = false;
    boolean onlyRetrieveFromCache = false;
    final boolean isScaleOnlyOrNoTransform = true;

    EngineTestHarness() {
      when(keyFactory.buildKey(
              eq(model),
              eq(signature),
              anyInt(),
              anyInt(),
              eq(Object.class),
              eq(Object.class),
              eq(transformations),
              eq(options)))
          .thenReturn(cacheKey);
      when(resource.getResource()).thenReturn(mock(Resource.class));
      when(glideContext.getExperiments()).thenReturn(GlideExperimentsTestUtil.empty());

      job = mock(EngineJob.class);
    }

    void callOnEngineJobComplete() {
      getEngine().onEngineJobComplete(job, cacheKey, resource);
    }

    Engine.LoadStatus doLoad() {
      when(engineJobFactory.build(
              eq(cacheKey), anyBoolean(), anyBoolean(), anyBoolean(), anyBoolean()))
          .thenReturn((EngineJob<Object>) job);
      when(job.onlyRetrieveFromCache()).thenReturn(onlyRetrieveFromCache);
      return getEngine()
          .load(
              glideContext,
              model,
              signature,
              width,
              height,
              Object.class /*resourceClass*/,
              Object.class /*transcodeClass*/,
              Priority.HIGH,
              DiskCacheStrategy.ALL,
              transformations,
              false /*isTransformationRequired*/,
              isScaleOnlyOrNoTransform,
              options,
              isMemoryCacheable,
              useUnlimitedSourceGeneratorPool,
              /* useAnimationPool= */ false,
              onlyRetrieveFromCache,
              cb,
              Executors.directExecutor());
    }

    Engine getEngine() {
      if (engine == null) {
        engine =
            new Engine(
                cache,
                mock(DiskCache.Factory.class),
                GlideExecutor.newDiskCacheExecutor(),
                MockGlideExecutor.newMainThreadExecutor(),
                MockGlideExecutor.newMainThreadExecutor(),
                MockGlideExecutor.newMainThreadExecutor(),
                jobs,
                keyFactory,
                activeResources,
                engineJobFactory,
                decodeJobFactory,
                resourceRecycler,
                /* isActiveResourceRetentionAllowed= */ true);
      }
      return engine;
    }
  }
}
