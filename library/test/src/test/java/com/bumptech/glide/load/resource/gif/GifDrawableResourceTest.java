package com.bumptech.glide.load.resource.gif;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;
import org.mockito.InOrder;

@RunWith(JUnit4.class)
public class GifDrawableResourceTest {
  private GifDrawable drawable;
  private GifDrawableResource resource;

  @Before
  public void setUp() {
    drawable = mock(GifDrawable.class);
    resource = new GifDrawableResource(drawable);
  }

  @Test
  public void returnsSizeFromDrawable() {
    final int size = 2134;
    when(drawable.getSize()).thenReturn(size);

    assertEquals(size, resource.getSize());
  }

  @Test
  public void stopsAndThenRecyclesDrawableWhenRecycled() {
    resource.recycle();

    InOrder inOrder = inOrder(drawable);
    inOrder.verify(drawable).stop();
    inOrder.verify(drawable).recycle();
  }
}
