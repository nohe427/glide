package com.bumptech.glide;

import static com.bumptech.glide.RobolectricConstants.ROBOLECTRIC_SDK;
import static com.bumptech.glide.tests.BackgroundUtil.testInBackground;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.app.Application;
import android.content.Context;
import android.graphics.drawable.Drawable;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.manager.ConnectivityMonitor;
import com.bumptech.glide.manager.ConnectivityMonitor.ConnectivityListener;
import com.bumptech.glide.manager.ConnectivityMonitorFactory;
import com.bumptech.glide.manager.Lifecycle;
import com.bumptech.glide.manager.RequestManagerTreeNode;
import com.bumptech.glide.manager.RequestTracker;
import com.bumptech.glide.request.Request;
import com.bumptech.glide.request.target.CustomTarget;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.request.transition.Transition;
import com.bumptech.glide.tests.BackgroundUtil;
import com.bumptech.glide.tests.TearDownGlide;
import java.io.File;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = ROBOLECTRIC_SDK)
public class RequestManagerTest {
  @Rule public TearDownGlide tearDownGlide = new TearDownGlide();

  @Mock private Lifecycle lifecycle = mock(Lifecycle.class);
  @Mock private RequestManagerTreeNode treeNode = mock(RequestManagerTreeNode.class);

  private RequestManager manager;
  private ConnectivityMonitor connectivityMonitor;
  private RequestTracker requestTracker;
  private ConnectivityListener connectivityListener;
  private Application context;
  private CustomTarget<Drawable> target;

  @Before
  public void setUp() {
    MockitoAnnotations.initMocks(this);
    context = ApplicationProvider.getApplicationContext();
    connectivityMonitor = mock(ConnectivityMonitor.class);
    ConnectivityMonitorFactory factory = mock(ConnectivityMonitorFactory.class);
    when(factory.build(isA(Context.class), isA(ConnectivityMonitor.ConnectivityListener.class)))
        .thenAnswer(
            new Answer<ConnectivityMonitor>() {
              @Override
              public ConnectivityMonitor answer(InvocationOnMock invocation) {
                connectivityListener = (ConnectivityListener) invocation.getArguments()[1];
                return connectivityMonitor;
              }
            });

    target =
        new CustomTarget<Drawable>() {
          @Override
          public void onResourceReady(
              @NonNull Drawable resource, @Nullable Transition<? super Drawable> transition) {
            // Empty.
          }

          @Override
          public void onLoadCleared(@Nullable Drawable placeholder) {}
        };

    requestTracker = mock(RequestTracker.class);
    manager =
        new RequestManager(
            Glide.get(ApplicationProvider.getApplicationContext()),
            lifecycle,
            treeNode,
            requestTracker,
            factory,
            context);
  }

  @Test
  public void pauseRequestsPausesRequests() {
    manager.pauseRequests();

    verify(requestTracker).pauseRequests();
  }

  @Test
  public void resumeRequestsResumesRequests() {
    manager.resumeRequests();

    verify(requestTracker).resumeRequests();
  }

  @Test
  public void pausesRequestsOnStop() {
    manager.onStart();
    manager.onStop();

    verify(requestTracker).pauseRequests();
  }

  @Test
  public void resumesRequestsOnStart() {
    manager.onStart();

    verify(requestTracker).resumeRequests();
  }

  @Test
  public void clearsRequestsOnDestroy() {
    manager.onDestroy();

    verify(requestTracker).clearRequests();
  }

  @Test
  public void addsConnectivityMonitorToLifecycleWhenConstructed() {
    verify(lifecycle).addListener(eq(connectivityMonitor));
  }

  @Test
  public void addsSelfToLifecycleWhenConstructed() {
    verify(lifecycle).addListener(eq(manager));
  }

  @Test
  public void restartsRequestOnConnected() {
    connectivityListener.onConnectivityChanged(true);

    verify(requestTracker).restartRequests();
  }

  @Test
  public void doesNotRestartRequestsOnDisconnected() {
    connectivityListener.onConnectivityChanged(false);

    verify(requestTracker, never()).restartRequests();
  }

  @Test
  public void resumeRequests_whenCalledOnBackgroundThread_doesNotThrow()
      throws InterruptedException {
    testInBackground(
        new BackgroundUtil.BackgroundTester() {
          @Override
          public void runTest() {
            manager.resumeRequests();
          }
        });
  }

  @Test
  public void pauseRequests_whenCalledOnBackgroundThread_doesNotThrow()
      throws InterruptedException {
    testInBackground(
        new BackgroundUtil.BackgroundTester() {
          @Override
          public void runTest() {
            manager.pauseRequests();
          }
        });
  }

  @Test
  public void delegatesIsPausedToRequestTracker() {
    when(requestTracker.isPaused()).thenReturn(true);
    assertTrue(manager.isPaused());
    when(requestTracker.isPaused()).thenReturn(false);
    assertFalse(manager.isPaused());
  }

  @Test
  public void clear_withRequestStartedInSiblingManager_doesNotThrow() {
    final RequestManager child1 =
        new RequestManager(
            Glide.get(context),
            lifecycle,
            new RequestManagerTreeNode() {
              @NonNull
              @Override
              public Set<RequestManager> getDescendants() {
                return Collections.emptySet();
              }
            },
            context);
    final RequestManager child2 =
        new RequestManager(
            Glide.get(context),
            lifecycle,
            new RequestManagerTreeNode() {
              @NonNull
              @Override
              public Set<RequestManager> getDescendants() {
                return Collections.emptySet();
              }
            },
            context);
    RequestManager unused =
        new RequestManager(
            Glide.get(context),
            lifecycle,
            new RequestManagerTreeNode() {
              @NonNull
              @Override
              public Set<RequestManager> getDescendants() {
                return new HashSet<>(java.util.Arrays.asList(child1, child2));
              }
            },
            context);

    File file = new File("fake");
    child1.load(file).into(target);
    child2.clear(target);
  }

  @Test
  public void clear_withRequestStartedInChildManager_doesNotThrow() {
    final RequestManager child =
        new RequestManager(
            Glide.get(context),
            lifecycle,
            new RequestManagerTreeNode() {
              @NonNull
              @Override
              public Set<RequestManager> getDescendants() {
                return Collections.emptySet();
              }
            },
            context);
    RequestManager parent =
        new RequestManager(
            Glide.get(context),
            lifecycle,
            new RequestManagerTreeNode() {
              @NonNull
              @Override
              public Set<RequestManager> getDescendants() {
                return Collections.singleton(child);
              }
            },
            context);

    File file = new File("fake");
    child.load(file).into(target);
    parent.clear(target);
  }

  @Test
  public void clear_withRequestStartedInParentManager_doesNotThrow() {
    final RequestManager child =
        new RequestManager(
            Glide.get(context),
            lifecycle,
            new RequestManagerTreeNode() {
              @NonNull
              @Override
              public Set<RequestManager> getDescendants() {
                return Collections.emptySet();
              }
            },
            context);
    RequestManager parent =
        new RequestManager(
            Glide.get(context),
            lifecycle,
            new RequestManagerTreeNode() {
              @NonNull
              @Override
              public Set<RequestManager> getDescendants() {
                return Collections.singleton(child);
              }
            },
            context);

    File file = new File("fake");

    parent.load(file).into(target);
    child.clear(target);
  }

  @Test
  public void onDestroy_concurrentWithClearFromAnotherManager_doesNotDeadlock() throws Exception {
    Glide glide = Glide.get(context);
    Lifecycle destroyLifecycle = mock(Lifecycle.class);
    final RequestManager managerToDestroy =
        new RequestManager(glide, destroyLifecycle, treeNode, context);
    final RequestManager clearingManager =
        new RequestManager(glide, mock(Lifecycle.class), treeNode, context);

    @SuppressWarnings("unchecked")
    final Target<Drawable> foreignTarget = mock(Target.class);
    final Request foreignRequest = mock(Request.class);
    when(foreignTarget.getRequest()).thenReturn(foreignRequest);

    final CountDownLatch inManagerUntrack = new CountDownLatch(1);
    final CountDownLatch allowUntrackFinish = new CountDownLatch(1);
    when(requestTracker.clearAndRemove(foreignRequest))
        .thenAnswer(
            new Answer<Boolean>() {
              @Override
              public Boolean answer(InvocationOnMock invocation) throws Throwable {
                inManagerUntrack.countDown();
                assertTrue(allowUntrackFinish.await(5, TimeUnit.SECONDS));
                return false;
              }
            });

    final CountDownLatch inManagerDestroy = new CountDownLatch(1);
    final CountDownLatch allowDestroyFinish = new CountDownLatch(1);
    doAnswer(
            new Answer<Void>() {
              @Override
              public Void answer(InvocationOnMock invocation) throws Throwable {
                inManagerDestroy.countDown();
                assertTrue(allowDestroyFinish.await(5, TimeUnit.SECONDS));
                return null;
              }
            })
        .when(destroyLifecycle)
        .removeListener(managerToDestroy);

    final AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread destroyThread =
        new Thread(
            new Runnable() {
              @Override
              public void run() {
                try {
                  managerToDestroy.onDestroy();
                } catch (Throwable t) {
                  failure.compareAndSet(null, t);
                }
              }
            });
    Thread clearThread =
        new Thread(
            new Runnable() {
              @Override
              public void run() {
                try {
                  clearingManager.clear(foreignTarget);
                } catch (Throwable t) {
                  failure.compareAndSet(null, t);
                }
              }
            });

    destroyThread.start();
    clearThread.start();

    assertTrue(inManagerDestroy.await(5, TimeUnit.SECONDS));
    assertTrue(inManagerUntrack.await(5, TimeUnit.SECONDS));

    allowDestroyFinish.countDown();
    allowUntrackFinish.countDown();

    destroyThread.join(5000);
    clearThread.join(5000);

    assertFalse("Potential deadlock in onDestroy()", destroyThread.isAlive());
    assertFalse("Potential deadlock in clear()", clearThread.isAlive());
    assertNull(failure.get());
    verify(foreignTarget).setRequest(null);
    verify(foreignRequest).clear();
  }

  @Test
  public void onDestroy_andClearStressAcrossThreads_doesNotDeadlockOrThrow() throws Exception {
    final Glide glide = Glide.get(context);
    final int pairs = 20;
    final AtomicReference<Throwable> failure = new AtomicReference<>();

    for (int i = 0; i < pairs; i++) {
      final RequestManager victim =
          new RequestManager(glide, mock(Lifecycle.class), treeNode, context);
      final RequestManager other =
          new RequestManager(glide, mock(Lifecycle.class), treeNode, context);
      @SuppressWarnings("unchecked")
      final Target<Drawable> ownedTarget = mock(Target.class);
      final Request ownedRequest = mock(Request.class);
      final AtomicReference<Request> targetRequest = new AtomicReference<>(ownedRequest);
      when(ownedTarget.getRequest())
          .thenAnswer(
              new Answer<Request>() {
                @Override
                public Request answer(InvocationOnMock invocation) {
                  return targetRequest.get();
                }
              });
      doAnswer(
              new Answer<Void>() {
                @Override
                public Void answer(InvocationOnMock invocation) {
                  targetRequest.set((Request) invocation.getArguments()[0]);
                  return null;
                }
              })
          .when(ownedTarget)
          .setRequest(ArgumentMatchers.<Request>any());
      victim.track(ownedTarget, ownedRequest);

      final CountDownLatch pairStart = new CountDownLatch(1);
      Thread destroyThread =
          new Thread(
              new Runnable() {
                @Override
                public void run() {
                  try {
                    assertTrue(pairStart.await(5, TimeUnit.SECONDS));
                    victim.onDestroy();
                  } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                  }
                }
              });
      Thread clearThread =
          new Thread(
              new Runnable() {
                @Override
                public void run() {
                  try {
                    assertTrue(pairStart.await(5, TimeUnit.SECONDS));
                    other.clear(ownedTarget);
                  } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                  }
                }
              });
      destroyThread.start();
      clearThread.start();
      pairStart.countDown();
      destroyThread.join(5000);
      clearThread.join(5000);
      assertFalse("Deadlock in concurrent onDestroy", destroyThread.isAlive());
      assertFalse("Deadlock in concurrent clear", clearThread.isAlive());
      assertNull(targetRequest.get());
    }
    assertNull(failure.get());
  }
}
