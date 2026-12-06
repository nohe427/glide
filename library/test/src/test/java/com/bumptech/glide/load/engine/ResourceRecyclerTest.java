package com.bumptech.glide.load.engine;

import static com.bumptech.glide.tests.Util.mockResource;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.bumptech.glide.testutil.FakeMainThreadDispatcherRule;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;

@RunWith(JUnit4.class)
public class ResourceRecyclerTest {
  @Rule
  public final FakeMainThreadDispatcherRule mainThreadDispatcherRule =
      new FakeMainThreadDispatcherRule();

  private ResourceRecycler recycler;

  @Before
  public void setUp() {
    recycler = new ResourceRecycler();
  }

  @Test
  public void recycle_withoutForceNextFrame_recyclesResourceSynchronously() {
    Resource<?> resource = mockResource();
    mainThreadDispatcherRule.pause();
    recycler.recycle(resource, /* forceNextFrame= */ false);
    verify(resource).recycle();
  }

  @Test
  public void recycle_withForceNextFrame_postsRecycle() {
    Resource<?> resource = mockResource();
    mainThreadDispatcherRule.pause();
    recycler.recycle(resource, /* forceNextFrame= */ true);
    verify(resource, never()).recycle();
    mainThreadDispatcherRule.runAll();
    verify(resource).recycle();
  }

  @Test
  public void doesNotRecycleChildResourceSynchronously() {
    Resource<?> parent = mockResource();
    final Resource<?> child = mockResource();
    doAnswer(
            new Answer<Void>() {
              @Override
              public Void answer(InvocationOnMock invocationOnMock) throws Throwable {
                recycler.recycle(child, /* forceNextFrame= */ false);
                return null;
              }
            })
        .when(parent)
        .recycle();

    mainThreadDispatcherRule.pause();

    recycler.recycle(parent, /* forceNextFrame= */ false);

    verify(parent).recycle();
    verify(child, never()).recycle();

    mainThreadDispatcherRule.runOne();

    verify(child).recycle();
  }
}
