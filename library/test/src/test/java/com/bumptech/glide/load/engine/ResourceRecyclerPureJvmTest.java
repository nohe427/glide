package com.bumptech.glide.load.engine;

import static com.bumptech.glide.tests.Util.mockResource;
import static com.google.common.truth.Truth.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import androidx.annotation.NonNull;
import com.bumptech.glide.util.MainThreadDispatcher;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;

/** Pure-JVM (non-Robolectric) tests for {@link ResourceRecycler}. */
@RunWith(JUnit4.class)
public final class ResourceRecyclerPureJvmTest {

  private ResourceRecycler recycler;

  @Before
  public void setUp() {
    MainThreadDispatcher.resetBackend();
    recycler = new ResourceRecycler();
  }

  @After
  public void tearDown() {
    MainThreadDispatcher.resetBackend();
  }

  @Test
  public void recycle_defaultPureJvmFallback_doesNotThrowMethodNotMocked()
      throws InterruptedException {
    Resource<?> syncResource = mockResource();
    recycler.recycle(syncResource, /* forceNextFrame= */ false);
    verify(syncResource).recycle();

    final CountDownLatch asyncRecycled = new CountDownLatch(1);
    Resource<?> asyncResource = mockResource();
    doAnswer(
            new Answer<Void>() {
              @Override
              public Void answer(InvocationOnMock invocation) {
                asyncRecycled.countDown();
                return null;
              }
            })
        .when(asyncResource)
        .recycle();

    recycler.recycle(asyncResource, /* forceNextFrame= */ true);
    assertThat(asyncRecycled.await(5, TimeUnit.SECONDS)).isTrue();
    verify(asyncResource).recycle();
  }

  @Test
  public void recycle_withForceNextFrame_postsToMainThreadDispatcher() {
    QueuingDispatcher dispatcher = new QueuingDispatcher();
    MainThreadDispatcher.setBackend(dispatcher);

    Resource<?> resource = mockResource();
    recycler.recycle(resource, /* forceNextFrame= */ true);
    verify(resource, never()).recycle();

    dispatcher.runAll();
    verify(resource).recycle();
  }

  @Test
  public void recycle_recursiveChildRecycle_isPostedInsteadOfSynchronous() {
    QueuingDispatcher dispatcher = new QueuingDispatcher();
    MainThreadDispatcher.setBackend(dispatcher);

    Resource<?> parent = mockResource();
    final Resource<?> child = mockResource();
    doAnswer(
            new Answer<Void>() {
              @Override
              public Void answer(InvocationOnMock invocation) {
                recycler.recycle(child, /* forceNextFrame= */ false);
                return null;
              }
            })
        .when(parent)
        .recycle();

    recycler.recycle(parent, /* forceNextFrame= */ false);
    verify(parent).recycle();
    verify(child, never()).recycle();

    dispatcher.runNext();
    verify(child).recycle();
  }

  private static final class QueuingDispatcher implements MainThreadDispatcher.Backend {
    final Deque<Runnable> queue = new ArrayDeque<>();

    @Override
    public void post(@NonNull Runnable runnable) {
      queue.addLast(runnable);
    }

    @Override
    public void postAtFrontOfQueue(@NonNull Runnable runnable) {
      queue.addFirst(runnable);
    }

    @Override
    public void removeCallbacks(@NonNull Runnable runnable) {
      boolean removed = true;
      while (removed) {
        removed = queue.remove(runnable);
      }
    }

    @Override
    public boolean isOnMainThread() {
      return false;
    }

    void runNext() {
      Runnable next = queue.pollFirst();
      if (next != null) {
        next.run();
      }
    }

    void runAll() {
      while (!queue.isEmpty()) {
        queue.removeFirst().run();
      }
    }
  }
}
