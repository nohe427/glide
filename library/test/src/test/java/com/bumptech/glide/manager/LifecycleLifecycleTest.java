package com.bumptech.glide.manager;

import static com.google.common.truth.Truth.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import androidx.annotation.NonNull;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle.Event;
import androidx.lifecycle.Lifecycle.State;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LifecycleRegistry;
import java.util.ArrayList;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;
import org.mockito.InOrder;

/**
 * Pure-JVM unit tests for {@link LifecycleLifecycle} verifying {@link DefaultLifecycleObserver}
 * callbacks, observer cleanup on destroy, and sticky state notifications in {@link
 * LifecycleLifecycle#addListener(LifecycleListener)}.
 */
@RunWith(JUnit4.class)
public final class LifecycleLifecycleTest {

  private LifecycleRegistry lifecycleRegistry;
  private LifecycleLifecycle glideLifecycle;

  @Before
  public void setUp() {
    TestLifecycleOwner owner = new TestLifecycleOwner();
    lifecycleRegistry = LifecycleRegistry.createUnsafe(owner);
    owner.lifecycle = lifecycleRegistry;
    glideLifecycle = new LifecycleLifecycle(lifecycleRegistry);
  }

  @Test
  public void implementsDefaultLifecycleObserver_andRegistersWithLifecycle() {
    assertThat(glideLifecycle).isInstanceOf(DefaultLifecycleObserver.class);
    assertThat(lifecycleRegistry.getObserverCount()).isEqualTo(1);
  }

  @Test
  public void lifecycleEvents_dispatchStartStopDestroy_andRemoveObserverOnDestroy() {
    LifecycleListener listener = mock(LifecycleListener.class);
    glideLifecycle.addListener(listener);
    // Initial state is INITIALIZED (< STARTED), so addListener delivers sticky onStop.
    verify(listener).onStop();

    lifecycleRegistry.handleLifecycleEvent(Event.ON_CREATE);
    lifecycleRegistry.handleLifecycleEvent(Event.ON_START);
    lifecycleRegistry.handleLifecycleEvent(Event.ON_RESUME);
    lifecycleRegistry.handleLifecycleEvent(Event.ON_PAUSE);
    lifecycleRegistry.handleLifecycleEvent(Event.ON_STOP);
    lifecycleRegistry.handleLifecycleEvent(Event.ON_DESTROY);

    InOrder order = inOrder(listener);
    order.verify(listener).onStop();
    order.verify(listener).onStart();
    order.verify(listener).onStop();
    order.verify(listener).onDestroy();
    order.verifyNoMoreInteractions();

    assertThat(lifecycleRegistry.getObserverCount()).isEqualTo(0);
  }

  @Test
  public void addListener_whenCreated_notifiesStop() {
    lifecycleRegistry.setCurrentState(State.CREATED);

    LifecycleListener listener = mock(LifecycleListener.class);
    glideLifecycle.addListener(listener);

    verify(listener).onStop();
    verify(listener, never()).onStart();
    verify(listener, never()).onDestroy();
  }

  @Test
  public void addListener_whenStartedOrResumed_notifiesStart() {
    lifecycleRegistry.setCurrentState(State.STARTED);
    LifecycleListener startedListener = mock(LifecycleListener.class);
    glideLifecycle.addListener(startedListener);
    verify(startedListener).onStart();
    verify(startedListener, never()).onStop();
    verify(startedListener, never()).onDestroy();

    lifecycleRegistry.setCurrentState(State.RESUMED);
    LifecycleListener resumedListener = mock(LifecycleListener.class);
    glideLifecycle.addListener(resumedListener);
    verify(resumedListener).onStart();
    verify(resumedListener, never()).onStop();
    verify(resumedListener, never()).onDestroy();
  }

  @Test
  public void addListener_whenDestroyed_notifiesDestroy() {
    lifecycleRegistry.setCurrentState(State.CREATED);
    lifecycleRegistry.setCurrentState(State.DESTROYED);

    LifecycleListener listener = mock(LifecycleListener.class);
    glideLifecycle.addListener(listener);

    verify(listener).onDestroy();
    verify(listener, never()).onStart();
    verify(listener, never()).onStop();
  }

  @Test
  public void removeListener_preventsSubsequentCallbacks() {
    LifecycleListener listener = mock(LifecycleListener.class);
    glideLifecycle.addListener(listener);
    verify(listener, times(1)).onStop();

    glideLifecycle.removeListener(listener);
    lifecycleRegistry.handleLifecycleEvent(Event.ON_CREATE);
    lifecycleRegistry.handleLifecycleEvent(Event.ON_START);
    lifecycleRegistry.handleLifecycleEvent(Event.ON_STOP);
    lifecycleRegistry.handleLifecycleEvent(Event.ON_DESTROY);

    verify(listener, never()).onStart();
    verify(listener, times(1)).onStop();
    verify(listener, never()).onDestroy();
  }

  @Test
  public void listenerRemovingSelfDuringCallback_doesNotThrowConcurrentModification() {
    final List<String> events = new ArrayList<>();
    LifecycleListener selfRemoving =
        new LifecycleListener() {
          @Override
          public void onStart() {
            events.add("start");
            glideLifecycle.removeListener(this);
          }

          @Override
          public void onStop() {
            events.add("stop");
          }

          @Override
          public void onDestroy() {
            events.add("destroy");
          }
        };
    glideLifecycle.addListener(selfRemoving);
    lifecycleRegistry.handleLifecycleEvent(Event.ON_CREATE);
    lifecycleRegistry.handleLifecycleEvent(Event.ON_START);
    lifecycleRegistry.handleLifecycleEvent(Event.ON_STOP);

    assertThat(events).containsExactly("stop", "start").inOrder();
  }

  private static final class TestLifecycleOwner implements LifecycleOwner {
    LifecycleRegistry lifecycle;

    @NonNull
    @Override
    public androidx.lifecycle.Lifecycle getLifecycle() {
      return lifecycle;
    }
  }
}
