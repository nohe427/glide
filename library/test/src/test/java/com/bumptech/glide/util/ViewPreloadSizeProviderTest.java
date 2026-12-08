package com.bumptech.glide.util;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertNull;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import androidx.test.core.app.ApplicationProvider;
import java.lang.ref.WeakReference;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = com.bumptech.glide.RobolectricConstants.ROBOLECTRIC_SDK)
public class ViewPreloadSizeProviderTest {

  private View view;
  private ViewPreloadSizeProvider<Object> provider;

  @Before
  public void setUp() {
    view = new View(ApplicationProvider.getApplicationContext());
    provider = new ViewPreloadSizeProvider<>();
  }

  @Test
  public void returnsNullFromGetPreloadSizeBeforeHasSize() {
    assertNull(provider.getPreloadSize(new Object(), 0, 0));
  }

  @Test
  public void returnsValidSizeFromGetPreloadSizeAfterHasSize() {
    int width = 4123;
    int height = 342;
    provider.onSizeReady(width, height);

    int[] size = provider.getPreloadSize(new Object(), 0, 0);
    assertThat(size).asList().containsExactly(width, height).inOrder();
  }

  @Test
  public void doesNotObtainSizeFromViewOnceSizeIsSet() {
    int width = 123;
    int height = 456;
    provider.onSizeReady(width, height);
    view.setLayoutParams(new ViewGroup.LayoutParams(1, 1));
    view.layout(0, 0, 1, 1);

    provider.setView(view);

    int[] size = provider.getPreloadSize(new Object(), 0, 0);
    assertThat(size).asList().containsExactly(width, height).inOrder();
  }

  @Test
  public void canObtainFixedSizeFromView() {
    int width = 123;
    int height = 456;
    view.setLayoutParams(new ViewGroup.LayoutParams(width, height));
    view.layout(0, 0, width, height);

    provider.setView(view);

    int[] size = provider.getPreloadSize(new Object(), 0, 0);
    assertThat(size).asList().containsExactly(width, height).inOrder();
  }

  @Test
  public void ignoresNewViewIfAlreadyWaitingOnSizeOfAnotherView() {
    provider.setView(view);

    View newView = new View(ApplicationProvider.getApplicationContext());
    newView.setLayoutParams(new ViewGroup.LayoutParams(100, 100));
    provider.setView(newView);

    assertNull(provider.getPreloadSize(new Object(), 0, 0));
  }

  @Test
  public void canObtainSizeFromViewWhenGivenViewInConstructor() {
    int width = 100;
    int height = 200;
    view.setLayoutParams(new ViewGroup.LayoutParams(width, height));
    view.layout(0, 0, width, height);

    provider = new ViewPreloadSizeProvider<>(view);

    int[] size = provider.getPreloadSize(new Object(), 0, 0);
    assertThat(size).asList().containsExactly(width, height).inOrder();
  }

  @Test
  public void setView_whenInitialViewDetachedBeforePreDraw_clearsTargetAndResolvesNextView() {
    Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
    FrameLayout parent = new FrameLayout(activity);
    activity.setContentView(parent);

    View firstView = new View(activity);
    firstView.setLayoutParams(
        new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    parent.addView(firstView);

    provider.setView(firstView);
    assertNull(provider.getPreloadSize(new Object(), 0, 0));

    parent.removeView(firstView);

    // Even if the detached first view later gets valid dimensions and pre-draws, its callback
    // and pre-draw listener were cleared on detach.
    parent.addView(firstView);
    firstView.setLayoutParams(new ViewGroup.LayoutParams(50, 60));
    firstView.layout(0, 0, 50, 60);
    firstView.getViewTreeObserver().dispatchOnPreDraw();
    assertNull(provider.getPreloadSize(new Object(), 0, 0));

    View secondView = new View(activity);
    secondView.setLayoutParams(new ViewGroup.LayoutParams(120, 240));
    secondView.layout(0, 0, 120, 240);
    provider.setView(secondView);

    int[] size = provider.getPreloadSize(new Object(), 0, 0);
    assertThat(size).asList().containsExactly(120, 240).inOrder();
  }

  @Test
  public void constructorWithView_whenDetachedBeforePreDraw_clearsTargetAndResolvesNextView() {
    Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
    FrameLayout parent = new FrameLayout(activity);
    activity.setContentView(parent);

    View firstView = new View(activity);
    firstView.setLayoutParams(
        new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    parent.addView(firstView);

    provider = new ViewPreloadSizeProvider<>(firstView);
    assertNull(provider.getPreloadSize(new Object(), 0, 0));

    parent.removeView(firstView);

    View secondView = new View(activity);
    secondView.setLayoutParams(new ViewGroup.LayoutParams(180, 320));
    secondView.layout(0, 0, 180, 320);
    provider.setView(secondView);

    int[] size = provider.getPreloadSize(new Object(), 0, 0);
    assertThat(size).asList().containsExactly(180, 320).inOrder();
  }

  @Test
  public void setView_whenInitialViewLaidOutZeroSized_allowsSubsequentViewToResolve() {
    Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
    FrameLayout parent = new FrameLayout(activity);
    activity.setContentView(parent);

    View zeroView = new View(activity);
    zeroView.setLayoutParams(
        new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    parent.addView(zeroView);

    provider.setView(zeroView);
    zeroView.layout(0, 0, 0, 0);
    assertNull(provider.getPreloadSize(new Object(), 0, 0));

    View validView = new View(activity);
    validView.setLayoutParams(new ViewGroup.LayoutParams(140, 210));
    validView.layout(0, 0, 140, 210);
    provider.setView(validView);

    int[] size = provider.getPreloadSize(new Object(), 0, 0);
    assertThat(size).asList().containsExactly(140, 210).inOrder();
  }

  @Test
  public void setView_whenInitialViewAlreadyLaidOutZeroSized_allowsSubsequentViewToResolve() {
    View zeroView = new View(ApplicationProvider.getApplicationContext());
    zeroView.setLayoutParams(
        new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    zeroView.layout(0, 0, 0, 0);

    provider.setView(zeroView);
    assertNull(provider.getPreloadSize(new Object(), 0, 0));

    View validView = new View(ApplicationProvider.getApplicationContext());
    validView.setLayoutParams(new ViewGroup.LayoutParams(110, 220));
    validView.layout(0, 0, 110, 220);
    provider.setView(validView);

    int[] size = provider.getPreloadSize(new Object(), 0, 0);
    assertThat(size).asList().containsExactly(110, 220).inOrder();
  }

  @Test
  public void setView_whenInitialViewIsGone_allowsSubsequentViewToResolve() {
    view.setVisibility(View.GONE);
    provider.setView(view);
    assertNull(provider.getPreloadSize(new Object(), 0, 0));

    View validView = new View(ApplicationProvider.getApplicationContext());
    validView.setLayoutParams(new ViewGroup.LayoutParams(150, 250));
    validView.layout(0, 0, 150, 250);
    provider.setView(validView);

    int[] size = provider.getPreloadSize(new Object(), 0, 0);
    assertThat(size).asList().containsExactly(150, 250).inOrder();
  }

  @Test
  public void setView_whenSameViewLaterGetsValidSize_resolvesSize() {
    provider.setView(view);
    assertNull(provider.getPreloadSize(new Object(), 0, 0));

    view.setLayoutParams(new ViewGroup.LayoutParams(90, 120));
    view.layout(0, 0, 90, 120);
    provider.setView(view);

    int[] size = provider.getPreloadSize(new Object(), 0, 0);
    assertThat(size).asList().containsExactly(90, 120).inOrder();
  }

  @Test
  public void onSizeReady_whilePendingViewAttached_clearsPendingTarget() {
    Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
    FrameLayout parent = new FrameLayout(activity);
    activity.setContentView(parent);

    View pendingView = new View(activity);
    pendingView.setLayoutParams(
        new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    parent.addView(pendingView);

    provider.setView(pendingView);
    provider.onSizeReady(300, 400);

    pendingView.setLayoutParams(new ViewGroup.LayoutParams(50, 60));
    pendingView.layout(0, 0, 50, 60);
    pendingView.getViewTreeObserver().dispatchOnPreDraw();

    int[] size = provider.getPreloadSize(new Object(), 0, 0);
    assertThat(size).asList().containsExactly(300, 400).inOrder();
  }

  @Test
  public void setView_whenInitialUnattachedViewNeverAttaches_allowsAttachedSubsequentView() {
    Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
    FrameLayout parent = new FrameLayout(activity);
    activity.setContentView(parent);

    View unattachedView = new View(activity);
    provider.setView(unattachedView);
    assertNull(provider.getPreloadSize(new Object(), 0, 0));

    View attachedView = new View(activity);
    attachedView.setLayoutParams(new ViewGroup.LayoutParams(80, 90));
    attachedView.layout(0, 0, 80, 90);
    parent.addView(attachedView);

    provider.setView(attachedView);

    int[] size = provider.getPreloadSize(new Object(), 0, 0);
    assertThat(size).asList().containsExactly(80, 90).inOrder();
  }

  @Test
  public void setView_whenInitialViewDetachedBeforePreDraw_doesNotLeakView() {
    Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
    FrameLayout parent = new FrameLayout(activity);
    activity.setContentView(parent);

    WeakReference<View> detachedViewRef = attachAndDetachPendingView(activity, parent);
    for (int i = 0; i < 10 && detachedViewRef.get() != null; i++) {
      System.gc();
    }
    assertNull(detachedViewRef.get());
  }

  private WeakReference<View> attachAndDetachPendingView(Activity activity, FrameLayout parent) {
    View pendingView = new View(activity);
    pendingView.setLayoutParams(
        new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    parent.addView(pendingView);
    provider.setView(pendingView);
    parent.removeView(pendingView);
    return new WeakReference<>(pendingView);
  }
}
