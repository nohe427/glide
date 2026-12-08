package com.bumptech.glide.load.engine.executor;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import androidx.annotation.NonNull;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public class GlideExecutorTest {

  @Test
  public void onExecuteDecorator_isCalledAndCanDecorateRunnable() throws InterruptedException {
    final CountDownLatch decoratorCalled = new CountDownLatch(1);
    final CountDownLatch decoratedRunnableExecuted = new CountDownLatch(1);

    GlideExecutor executor =
        GlideExecutor.newDiskCacheBuilder()
            .experimentalSetOnExecuteDecorator(
                new Function<Runnable, Runnable>() {
                  @Override
                  public Runnable apply(Runnable runnable) {
                    decoratorCalled.countDown();
                    return new Runnable() {
                      @Override
                      public void run() {
                        decoratedRunnableExecuted.countDown();
                        runnable.run();
                      }
                    };
                  }
                })
            .build();

    final CountDownLatch originalRunnableExecuted = new CountDownLatch(1);
    executor.execute(
        new Runnable() {
          @Override
          public void run() {
            originalRunnableExecuted.countDown();
          }
        });

    assertThat(decoratorCalled.await(100, TimeUnit.MILLISECONDS)).isTrue();
    assertThat(decoratedRunnableExecuted.await(100, TimeUnit.MILLISECONDS)).isTrue();
    assertThat(originalRunnableExecuted.await(100, TimeUnit.MILLISECONDS)).isTrue();

    executor.shutdown();
    executor.awaitTermination(500, TimeUnit.MILLISECONDS);
  }

  @Test
  public void onExecuteDecorator_notDecorated_decoratorNotCalled() throws InterruptedException {
    final CountDownLatch decoratorCalled = new CountDownLatch(1);
    final CountDownLatch decoratedRunnableExecuted = new CountDownLatch(1);

    GlideExecutor executor = GlideExecutor.newDiskCacheBuilder().build();

    final CountDownLatch originalRunnableExecuted = new CountDownLatch(1);
    executor.execute(
        new Runnable() {
          @Override
          public void run() {
            originalRunnableExecuted.countDown();
          }
        });

    assertThat(decoratorCalled.await(100, TimeUnit.MILLISECONDS)).isFalse();
    assertThat(decoratedRunnableExecuted.await(100, TimeUnit.MILLISECONDS)).isFalse();
    assertThat(originalRunnableExecuted.await(100, TimeUnit.MILLISECONDS)).isTrue();

    executor.shutdown();
    executor.awaitTermination(500, TimeUnit.MILLISECONDS);
  }

  @Test
  public void loadsAreExecutedInOrder() throws InterruptedException {
    final List<Integer> resultPriorities = Collections.synchronizedList(new ArrayList<Integer>());
    CountDownLatch latch = new CountDownLatch(1);
    GlideExecutor executor = GlideExecutor.newDiskCacheExecutor();
    for (int i = 5; i > 0; i--) {
      executor.execute(
          new MockRunnable(
              i,
              new MockRunnable.OnRun() {
                @Override
                public void onRun(int priority) {
                  try {
                    latch.await();
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(e);
                  }
                  resultPriorities.add(priority);
                }
              }));
    }
    latch.countDown();

    executor.shutdown();
    executor.awaitTermination(500, TimeUnit.MILLISECONDS);

    // Since no jobs are queued, the first item added will be run immediately, regardless of
    // priority.
    assertThat(resultPriorities).containsExactly(5, 1, 2, 3, 4).inOrder();
  }

  @Test
  public void newUnlimitedSourceBuilder_executesTasksSuccessfully() throws InterruptedException {
    final CountDownLatch executed = new CountDownLatch(1);
    GlideExecutor executor = GlideExecutor.newUnlimitedSourceBuilder().build();

    executor.execute(
        new Runnable() {
          @Override
          public void run() {
            executed.countDown();
          }
        });

    assertThat(executed.await(100, TimeUnit.MILLISECONDS)).isTrue();
    executor.shutdown();
    executor.awaitTermination(500, TimeUnit.MILLISECONDS);
  }

  @Test
  public void newUnlimitedSourceBuilder_customStrategy_handlesException()
      throws InterruptedException {
    final AtomicReference<Throwable> handledThrowable = new AtomicReference<>();
    final CountDownLatch latch = new CountDownLatch(1);
    GlideExecutor executor =
        GlideExecutor.newUnlimitedSourceBuilder()
            .setUncaughtThrowableStrategy(
                new GlideExecutor.UncaughtThrowableStrategy() {
                  @Override
                  public void handle(Throwable t) {
                    handledThrowable.set(t);
                    latch.countDown();
                  }
                })
            .build();

    final RuntimeException expectedException = new RuntimeException("test uncaught throwable");
    executor.execute(
        new Runnable() {
          @Override
          public void run() {
            throw expectedException;
          }
        });

    assertThat(latch.await(1, TimeUnit.SECONDS)).isTrue();
    assertThat(handledThrowable.get()).isSameInstanceAs(expectedException);
    executor.shutdown();
    executor.awaitTermination(500, TimeUnit.MILLISECONDS);
  }

  @Test
  public void newUnlimitedSourceBuilder_setThreadCount_throwsUnsupportedOperationException() {
    assertThrows(
        UnsupportedOperationException.class,
        () -> GlideExecutor.newUnlimitedSourceBuilder().setThreadCount(1));
  }

  @Test
  public void onExecuteDecorator_nonComparableWrapperWithQueuedTasks_preservesPriorityOrder()
      throws InterruptedException {
    final List<Integer> resultPriorities = Collections.synchronizedList(new ArrayList<Integer>());
    final CountDownLatch latch = new CountDownLatch(1);
    final CountDownLatch decoratorCalled = new CountDownLatch(5);
    GlideExecutor executor =
        GlideExecutor.newDiskCacheBuilder()
            .experimentalSetOnExecuteDecorator(
                new Function<Runnable, Runnable>() {
                  @Override
                  public Runnable apply(final Runnable runnable) {
                    decoratorCalled.countDown();
                    // Plain non-Comparable lambda/anonymous Runnable wrapper.
                    return new Runnable() {
                      @Override
                      public void run() {
                        runnable.run();
                      }
                    };
                  }
                })
            .build();

    for (int i = 5; i > 0; i--) {
      executor.execute(
          new MockRunnable(
              i,
              new MockRunnable.OnRun() {
                @Override
                public void onRun(int priority) {
                  try {
                    latch.await();
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(e);
                  }
                  resultPriorities.add(priority);
                }
              }));
    }
    latch.countDown();

    assertThat(decoratorCalled.await(1, TimeUnit.SECONDS)).isTrue();
    executor.shutdown();
    assertThat(executor.awaitTermination(1, TimeUnit.SECONDS)).isTrue();

    assertThat(resultPriorities).containsExactly(5, 1, 2, 3, 4).inOrder();
  }

  @Test
  public void onExecuteDecorator_mixedNonComparableAndPassthrough_preservesPriorityOrder()
      throws InterruptedException {
    final List<Integer> resultPriorities = Collections.synchronizedList(new ArrayList<Integer>());
    final CountDownLatch latch = new CountDownLatch(1);
    final AtomicReference<Boolean> shouldWrap = new AtomicReference<>(true);
    GlideExecutor executor =
        GlideExecutor.newDiskCacheBuilder()
            .experimentalSetOnExecuteDecorator(
                new Function<Runnable, Runnable>() {
                  @Override
                  public Runnable apply(final Runnable runnable) {
                    boolean wrap = shouldWrap.getAndSet(!shouldWrap.get());
                    if (!wrap) {
                      return runnable;
                    }
                    return new Runnable() {
                      @Override
                      public void run() {
                        runnable.run();
                      }
                    };
                  }
                })
            .build();

    for (int i = 5; i > 0; i--) {
      executor.execute(
          new MockRunnable(
              i,
              new MockRunnable.OnRun() {
                @Override
                public void onRun(int priority) {
                  try {
                    latch.await();
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(e);
                  }
                  resultPriorities.add(priority);
                }
              }));
    }
    latch.countDown();

    executor.shutdown();
    assertThat(executor.awaitTermination(1, TimeUnit.SECONDS)).isTrue();

    assertThat(resultPriorities).containsExactly(5, 1, 2, 3, 4).inOrder();
  }

  @Test
  public void onExecuteDecorator_withUnlimitedExecutor_executesNonComparableWrapper()
      throws InterruptedException {
    final CountDownLatch executed = new CountDownLatch(3);
    GlideExecutor executor =
        GlideExecutor.newUnlimitedSourceBuilder()
            .experimentalSetOnExecuteDecorator(
                new Function<Runnable, Runnable>() {
                  @Override
                  public Runnable apply(final Runnable runnable) {
                    return new Runnable() {
                      @Override
                      public void run() {
                        runnable.run();
                      }
                    };
                  }
                })
            .build();

    for (int i = 0; i < 3; i++) {
      executor.execute(
          new MockRunnable(
              i,
              new MockRunnable.OnRun() {
                @Override
                public void onRun(int priority) {
                  executed.countDown();
                }
              }));
    }

    assertThat(executed.await(1, TimeUnit.SECONDS)).isTrue();
    executor.shutdown();
    assertThat(executor.awaitTermination(1, TimeUnit.SECONDS)).isTrue();
  }

  @Test
  public void onExecuteDecorator_comparableWrapper_preservesOrderWithoutDoubleWrapping()
      throws InterruptedException {
    final List<Integer> resultPriorities = Collections.synchronizedList(new ArrayList<Integer>());
    final CountDownLatch latch = new CountDownLatch(1);
    GlideExecutor executor =
        GlideExecutor.newDiskCacheBuilder()
            .experimentalSetOnExecuteDecorator(
                new Function<Runnable, Runnable>() {
                  @Override
                  public Runnable apply(final Runnable runnable) {
                    return new ComparableDelegatingRunnable(runnable);
                  }
                })
            .build();

    for (int i = 5; i > 0; i--) {
      executor.execute(
          new MockRunnable(
              i,
              new MockRunnable.OnRun() {
                @Override
                public void onRun(int priority) {
                  try {
                    latch.await();
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(e);
                  }
                  resultPriorities.add(priority);
                }
              }));
    }
    latch.countDown();

    executor.shutdown();
    assertThat(executor.awaitTermination(1, TimeUnit.SECONDS)).isTrue();

    assertThat(resultPriorities).containsExactly(5, 1, 2, 3, 4).inOrder();
  }

  private static final class ComparableDelegatingRunnable
      implements Runnable, Comparable<ComparableDelegatingRunnable> {
    private final Runnable delegate;

    ComparableDelegatingRunnable(Runnable delegate) {
      this.delegate = delegate;
    }

    @Override
    public void run() {
      delegate.run();
    }

    @SuppressWarnings("unchecked")
    @Override
    public int compareTo(@NonNull ComparableDelegatingRunnable other) {
      return ((Comparable<Object>) delegate).compareTo(other.delegate);
    }
  }

  private static final class MockRunnable implements Runnable, Comparable<MockRunnable> {
    private final int priority;
    private final OnRun onRun;

    @Override
    public int compareTo(@NonNull MockRunnable another) {
      return priority - another.priority;
    }

    interface OnRun {
      void onRun(int priority);
    }

    MockRunnable(int priority, OnRun onRun) {
      this.priority = priority;
      this.onRun = onRun;
    }

    @Override
    public void run() {
      onRun.onRun(priority);
    }
  }
}
