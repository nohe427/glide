package com.bumptech.glide.request.target;

import static com.bumptech.glide.RobolectricConstants.ROBOLECTRIC_SDK;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.view.ViewGroup;
import android.widget.ImageView;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.request.transition.Transition;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = ROBOLECTRIC_SDK)
public class ImageViewTargetTest {

  @Mock private AnimatedDrawable animatedDrawable;
  private ImageView view;
  private TestTarget target;
  private ColorDrawable drawable;

  @Before
  public void setUp() {
    MockitoAnnotations.initMocks(this);

    view = new ImageView(ApplicationProvider.getApplicationContext());
    target = new TestTarget(view);
    drawable = new ColorDrawable(Color.RED);
  }

  @Test
  public void returnsCurrentDrawable() {
    view.setImageDrawable(drawable);

    assertEquals(drawable, target.getCurrentDrawable());
  }

  @Test
  public void setsDrawableSetsDrawableOnView() {
    target.setDrawable(drawable);

    assertEquals(drawable, view.getDrawable());
  }

  @Test
  public void setsDrawableOnLoadStarted() {
    target.onLoadStarted(drawable);

    assertEquals(drawable, view.getDrawable());
  }

  @Test
  public void setDrawableOnLoadFailed() {
    target.onLoadFailed(drawable);

    assertEquals(drawable, view.getDrawable());
  }

  @Test
  public void setsDrawableOnLoadCleared() {
    target.onLoadCleared(drawable);

    assertEquals(drawable, view.getDrawable());
  }

  @Test
  public void setsDrawableOnViewInOnResourceReadyWhenAnimationReturnsFalse() {
    @SuppressWarnings("unchecked")
    Transition<Drawable> animation = mock(Transition.class);
    when(animation.transition(any(Drawable.class), eq(target))).thenReturn(false);
    Drawable resource = new ColorDrawable(Color.GRAY);
    target.onResourceReady(resource, animation);

    assertEquals(resource, target.resource);
  }

  @Test
  public void doesNotSetDrawableOnViewInOnResourceReadyWhenAnimationReturnsTrue() {
    Drawable resource = new ColorDrawable(Color.RED);
    @SuppressWarnings("unchecked")
    Transition<Drawable> animation = mock(Transition.class);
    when(animation.transition(eq(resource), eq(target))).thenReturn(true);
    target.onResourceReady(resource, animation);

    assertNull(target.resource);
  }

  @Test
  public void providesCurrentPlaceholderToAnimationIfPresent() {
    Drawable placeholder = new ColorDrawable(Color.BLACK);
    view.setImageDrawable(placeholder);

    @SuppressWarnings("unchecked")
    Transition<Drawable> animation = mock(Transition.class);

    target.onResourceReady(new ColorDrawable(Color.GREEN), animation);

    ArgumentCaptor<Drawable> drawableCaptor = ArgumentCaptor.forClass(Drawable.class);
    verify(animation).transition(drawableCaptor.capture(), eq(target));
    assertThat(((ColorDrawable) drawableCaptor.getValue()).getColor()).isEqualTo(Color.GREEN);
  }

  @Test
  public void onResourceReady_withAnimatableResource_startsAnimatableAfterSetResource() {
    AnimatedDrawable drawable = mock(AnimatedDrawable.class);
    ImageView view = mock(ImageView.class);
    target = new TestTarget(view);
    target.onResourceReady(drawable, /* transition= */ null);

    InOrder order = inOrder(view, drawable);
    order.verify(view).setImageDrawable(drawable);
    order.verify(drawable).start();
  }

  @Test
  public void onLoadCleared_withAnimatableDrawable_stopsDrawable() {
    target.onResourceReady(animatedDrawable, /* transition= */ null);
    verify(animatedDrawable).start();
    verify(animatedDrawable, never()).stop();

    target.onLoadCleared(/* placeholder= */ null);

    verify(animatedDrawable).stop();
  }

  @Test
  public void drawableThumbnailImageViewTarget_onLoadStarted_withFixedSizeView_doesNotThrow() {
    view.setLayoutParams(new ViewGroup.LayoutParams(100, 100));
    DrawableThumbnailImageViewTarget thumbnailTarget = new DrawableThumbnailImageViewTarget(view);

    thumbnailTarget.onLoadStarted(drawable);
    assertThat(view.getDrawable()).isEqualTo(drawable);

    thumbnailTarget.onLoadStarted(/* placeholder= */ null);
    assertThat(view.getDrawable()).isNull();
  }

  @Test
  public void drawableThumbnailImageViewTarget_onLoadFailed_withFixedSizeView_doesNotThrow() {
    view.setLayoutParams(new ViewGroup.LayoutParams(100, 100));
    DrawableThumbnailImageViewTarget thumbnailTarget = new DrawableThumbnailImageViewTarget(view);

    thumbnailTarget.onLoadFailed(drawable);
    assertThat(view.getDrawable()).isEqualTo(drawable);

    thumbnailTarget.onLoadFailed(/* errorDrawable= */ null);
    assertThat(view.getDrawable()).isNull();
  }

  @Test
  public void drawableThumbnailImageViewTarget_onLoadCleared_withFixedSizeView_doesNotThrow() {
    view.setLayoutParams(new ViewGroup.LayoutParams(100, 100));
    DrawableThumbnailImageViewTarget thumbnailTarget = new DrawableThumbnailImageViewTarget(view);

    thumbnailTarget.onResourceReady(drawable, /* transition= */ null);
    assertThat(view.getDrawable()).isInstanceOf(FixedSizeDrawable.class);

    thumbnailTarget.onLoadCleared(/* placeholder= */ null);
    assertThat(view.getDrawable()).isNull();
  }

  @Test
  public void thumbnailImageViewTarget_whenGetDrawableReturnsNull_setsNullDrawable() {
    view.setLayoutParams(new ViewGroup.LayoutParams(100, 100));
    ThumbnailImageViewTarget<Drawable> customTarget =
        new ThumbnailImageViewTarget<Drawable>(view) {
          @Override
          protected Drawable getDrawable(Drawable resource) {
            return null;
          }
        };

    customTarget.onResourceReady(drawable, /* transition= */ null);
    assertThat(view.getDrawable()).isNull();
  }

  @Test
  public void bitmapThumbnailImageViewTarget_onLoadCleared_withFixedSizeView_clearsDrawable() {
    view.setLayoutParams(new ViewGroup.LayoutParams(100, 100));
    BitmapThumbnailImageViewTarget thumbnailTarget = new BitmapThumbnailImageViewTarget(view);
    Bitmap bitmap = Bitmap.createBitmap(50, 50, Bitmap.Config.ARGB_8888);

    thumbnailTarget.onResourceReady(bitmap, /* transition= */ null);
    assertThat(view.getDrawable()).isInstanceOf(FixedSizeDrawable.class);

    thumbnailTarget.onLoadCleared(/* placeholder= */ null);
    assertThat(view.getDrawable()).isNull();
  }

  @Test
  public void fixedSizeDrawable_whenWrappedConstantStateIsNull_returnsNullConstantState() {
    Drawable noStateDrawable = mock(Drawable.class);
    when(noStateDrawable.getConstantState()).thenReturn(null);

    FixedSizeDrawable fixedSizeDrawable = new FixedSizeDrawable(noStateDrawable, 80, 120);

    assertThat(fixedSizeDrawable.getConstantState()).isNull();
    assertThat(fixedSizeDrawable.getIntrinsicWidth()).isEqualTo(80);
    assertThat(fixedSizeDrawable.getIntrinsicHeight()).isEqualTo(120);
  }

  @Test
  public void fixedSizeDrawable_withConstantState_newDrawablePreservesFixedSize() {
    FixedSizeDrawable fixedSizeDrawable = new FixedSizeDrawable(drawable, 80, 120);

    Drawable.ConstantState constantState = fixedSizeDrawable.getConstantState();
    assertThat(constantState).isNotNull();

    Drawable copy = constantState.newDrawable();
    assertThat(copy).isInstanceOf(FixedSizeDrawable.class);
    assertThat(copy.getIntrinsicWidth()).isEqualTo(80);
    assertThat(copy.getIntrinsicHeight()).isEqualTo(120);

    Drawable copyWithResources =
        constantState.newDrawable(ApplicationProvider.getApplicationContext().getResources());
    assertThat(copyWithResources).isInstanceOf(FixedSizeDrawable.class);
    assertThat(copyWithResources.getIntrinsicWidth()).isEqualTo(80);
    assertThat(copyWithResources.getIntrinsicHeight()).isEqualTo(120);
  }

  private abstract static class AnimatedDrawable extends Drawable implements Animatable {
    // Intentionally empty.
  }

  private static final class TestTarget extends ImageViewTarget<Drawable> {
    public Drawable resource;

    TestTarget(ImageView view) {
      super(view);
    }

    @Override
    protected void setResource(Drawable resource) {
      this.resource = resource;
      view.setImageDrawable(resource);
    }
  }
}
