package com.bumptech.glide.load.resource.gif;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Looper;
import android.view.ViewParent;
import android.view.WindowManager;
import android.view.WindowManager.LayoutParams;
import android.widget.FrameLayout;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.Glide;
import com.bumptech.glide.GlideBuilder;
import com.bumptech.glide.instrumentation.R;
import com.bumptech.glide.load.engine.executor.GlideExecutor;
import com.bumptech.glide.load.resource.gif.GifDrawable.GifState;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.test.GlideApp;
import com.bumptech.glide.test.OverlayWindowSupport;
import com.bumptech.glide.util.Preconditions;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.GraphicsMode.Mode;
import org.robolectric.shadows.ShadowWindowManagerImpl;

/**
 * Robolectric regression tests for Issue #381 verifying non-focusable, non-touchable overlay
 * parameters and deterministic {@code WindowManager} / {@link GifDrawable} cleanup in {@code
 * finally}.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(Mode.NATIVE)
public final class GifDrawableOverlayRobolectricTest {
  private static final int NON_INTERACTIVE_FLAGS =
      LayoutParams.FLAG_NOT_FOCUSABLE | LayoutParams.FLAG_NOT_TOUCHABLE;
  private static final long TIMEOUT_MS = 10_000L;

  private Context context;
  private ShadowWindowManagerImpl shadowWindowManager;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    WindowManager windowManager =
        Preconditions.checkNotNull((WindowManager) context.getSystemService(Context.WINDOW_SERVICE));
    shadowWindowManager = (ShadowWindowManagerImpl) shadowOf(windowManager);
  }

  @After
  public void tearDown() {
    shadowOf(Looper.getMainLooper()).idle();
    Glide.tearDown();
  }

  @Test
  @SuppressWarnings("deprecation")
  public void createOverlayLayoutParams_setsNonInteractiveFlagsAndSdkSpecificWindowType() {
    LayoutParams api23 = OverlayWindowSupport.createOverlayLayoutParams(Build.VERSION_CODES.M);
    assertNonInteractiveMatchParentOverlay(api23, LayoutParams.TYPE_TOAST);

    LayoutParams api25 = OverlayWindowSupport.createOverlayLayoutParams(Build.VERSION_CODES.N_MR1);
    assertNonInteractiveMatchParentOverlay(api25, LayoutParams.TYPE_SYSTEM_ALERT);

    LayoutParams api26 = OverlayWindowSupport.createOverlayLayoutParams(Build.VERSION_CODES.O);
    assertNonInteractiveMatchParentOverlay(api26, LayoutParams.TYPE_APPLICATION_OVERLAY);

    LayoutParams api34 =
        OverlayWindowSupport.createOverlayLayoutParams(Build.VERSION_CODES.UPSIDE_DOWN_CAKE);
    assertNonInteractiveMatchParentOverlay(api34, LayoutParams.TYPE_APPLICATION_OVERLAY);
  }

  @Test
  public void loadGif_intoOverlayImageView_afterStop_restartsGifAndRemovesOverlayInFinally()
      throws Exception {
    OverlayRunSnapshot snapshot = runOverlayGifScenario(/* failAssertion= */ false, null);

    assertThat(snapshot.viewsWhileActive).isEqualTo(1);
    assertThat(snapshot.activeFlags & NON_INTERACTIVE_FLAGS).isEqualTo(NON_INTERACTIVE_FLAGS);
    assertThat(snapshot.wasRunningWhileActive).isTrue();
    assertThat(shadowWindowManager.getViews()).isEmpty();
    assertThat(snapshot.imageView.isAttachedToWindow()).isFalse();
    assertThat(snapshot.imageView.getParent()).isNull();
    assertThat(snapshot.drawableFromView).isNotNull();
    assertThat(snapshot.drawableFromView.isRunning()).isFalse();
    assertThat(snapshot.sourceGifDrawable.isRunning()).isFalse();
  }

  @Test
  public void loadGif_intoOverlayImageView_whenAssertionFails_stillRemovesOverlayInFinally() {
    AtomicReference<OverlayRunSnapshot> snapshotRef = new AtomicReference<>();

    AssertionError error =
        assertThrows(
            AssertionError.class,
            () -> runOverlayGifScenario(/* failAssertion= */ true, snapshotRef));

    assertThat(error).hasMessageThat().isEqualTo("Simulated assertion failure");
    OverlayRunSnapshot snapshot = Preconditions.checkNotNull(snapshotRef.get());
    assertThat(snapshot.viewsWhileActive).isEqualTo(1);
    assertThat(snapshot.activeFlags & NON_INTERACTIVE_FLAGS).isEqualTo(NON_INTERACTIVE_FLAGS);
    assertThat(snapshot.wasRunningWhileActive).isTrue();
    assertThat(shadowWindowManager.getViews()).isEmpty();
    assertThat(snapshot.imageView.isAttachedToWindow()).isFalse();
    assertThat(snapshot.imageView.getParent()).isNull();
    assertThat(snapshot.drawableFromView).isNotNull();
    assertThat(snapshot.drawableFromView.isRunning()).isFalse();
    assertThat(snapshot.sourceGifDrawable.isRunning()).isFalse();
  }

  @Test
  public void removeOverlayView_beforeFirstTraversal_removesViewImmediateDeterministically() {
    ImageView imageView = new ImageView(context);
    try {
      OverlayWindowSupport.addOverlayView(context, imageView);
      assertThat(imageView.isAttachedToWindow()).isFalse();
      ViewParent parentWhilePending = imageView.getParent();
      assertThat(parentWhilePending).isNotNull();
      assertThat(shadowWindowManager.getViews()).containsExactly(imageView);
    } finally {
      OverlayWindowSupport.cleanUpOverlay(context, imageView);
    }

    assertThat(shadowWindowManager.getViews()).isEmpty();
    assertThat(imageView.isAttachedToWindow()).isFalse();
    assertThat(imageView.getParent()).isNull();
  }

  @Test
  public void removeOverlayView_guardsNullUnattachedAlreadyRemovedAndNonWindowParentsSafely() {
    ImageView neverAdded = new ImageView(context);
    assertThat(OverlayWindowSupport.removeOverlayView(context, null)).isFalse();
    assertThat(OverlayWindowSupport.removeOverlayView(context, neverAdded)).isFalse();

    ImageView overlay = new ImageView(context);
    OverlayWindowSupport.addOverlayView(context, overlay);
    shadowOf(Looper.getMainLooper()).idle();
    assertThat(OverlayWindowSupport.removeOverlayView(context, overlay)).isTrue();
    // Second call after already removed must be a safe no-op rather than throwing.
    assertThat(OverlayWindowSupport.removeOverlayView(context, overlay)).isFalse();
    OverlayWindowSupport.cleanUpOverlay(context, overlay);
    assertThat(shadowWindowManager.getViews()).isEmpty();

    FrameLayout regularContainer = new FrameLayout(context);
    ImageView childInContainer = new ImageView(context);
    regularContainer.addView(childInContainer);
    assertThat(OverlayWindowSupport.removeOverlayView(context, childInContainer)).isFalse();
    assertThat(childInContainer.getParent()).isSameInstanceAs(regularContainer);
  }

  @Test
  public void overlayHelpers_whenCalledOffMainThread_throwIllegalArgumentException()
      throws Exception {
    ImageView imageView = new ImageView(context);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      Future<?> addFuture =
          executor.submit(
              () ->
                  assertThrows(
                      IllegalArgumentException.class,
                      () -> OverlayWindowSupport.addOverlayView(context, imageView)));
      Future<?> removeFuture =
          executor.submit(
              () ->
                  assertThrows(
                      IllegalArgumentException.class,
                      () -> OverlayWindowSupport.removeOverlayView(context, imageView)));
      Future<?> stopFuture =
          executor.submit(
              () ->
                  assertThrows(
                      IllegalArgumentException.class,
                      () -> OverlayWindowSupport.stopDrawable((Drawable) null)));
      Future<?> cleanupFuture =
          executor.submit(
              () ->
                  assertThrows(
                      IllegalArgumentException.class,
                      () -> OverlayWindowSupport.cleanUpOverlay(context, imageView)));

      addFuture.get(10, TimeUnit.SECONDS);
      removeFuture.get(10, TimeUnit.SECONDS);
      stopFuture.get(10, TimeUnit.SECONDS);
      cleanupFuture.get(10, TimeUnit.SECONDS);
    } finally {
      executor.shutdownNow();
    }
  }

  private static void assertNonInteractiveMatchParentOverlay(
      LayoutParams layoutParams, int expectedType) {
    assertThat(layoutParams.width).isEqualTo(LayoutParams.MATCH_PARENT);
    assertThat(layoutParams.height).isEqualTo(LayoutParams.MATCH_PARENT);
    assertThat(layoutParams.format).isEqualTo(PixelFormat.TRANSLUCENT);
    assertThat(layoutParams.type).isEqualTo(expectedType);
    assertThat(layoutParams.flags & NON_INTERACTIVE_FLAGS).isEqualTo(NON_INTERACTIVE_FLAGS);
  }

  private OverlayRunSnapshot runOverlayGifScenario(
      boolean failAssertion, @Nullable AtomicReference<OverlayRunSnapshot> snapshotOut)
      throws Exception {
    GifDrawable gifDrawable = loadStoppedGifWithPendingFrame();
    ImageView imageView = new ImageView(context);
    try {
      OverlayWindowSupport.addOverlayView(context, imageView);
      shadowOf(Looper.getMainLooper()).idle();
      int viewsWhileActive = shadowWindowManager.getViews().size();
      int activeFlags = ((LayoutParams) imageView.getLayoutParams()).flags;

      loadGifIntoImageView(gifDrawable, imageView);
      GifDrawable drawableFromView = (GifDrawable) imageView.getDrawable();
      boolean wasRunning = drawableFromView != null && drawableFromView.isRunning();
      OverlayRunSnapshot snapshot =
          new OverlayRunSnapshot(
              imageView,
              gifDrawable,
              drawableFromView,
              viewsWhileActive,
              activeFlags,
              wasRunning);
      if (snapshotOut != null) {
        snapshotOut.set(snapshot);
      }
      if (failAssertion) {
        throw new AssertionError("Simulated assertion failure");
      }
      return snapshot;
    } finally {
      clearFrameListener(gifDrawable);
      OverlayWindowSupport.cleanUpOverlay(context, imageView, gifDrawable);
    }
  }

  @NonNull
  private GifDrawable loadStoppedGifWithPendingFrame()
      throws InterruptedException, ExecutionException, TimeoutException {
    Glide.init(
        context,
        new GlideBuilder()
            .setSourceExecutor(GlideExecutor.newUnlimitedSourceExecutor())
            .setAnimationExecutor(GlideExecutor.newAnimationExecutor()));

    ExecutorService bg = Executors.newSingleThreadExecutor();
    GifDrawable gifDrawable;
    try {
      gifDrawable =
          bg.submit(
                  () ->
                      GlideApp.with(context)
                          .asGif()
                          .load(R.raw.dl_world_anim)
                          .submit(Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL)
                          .get())
              .get(10, TimeUnit.SECONDS);
    } finally {
      bg.shutdownNow();
    }

    CountDownLatch waitForGifFrame = new CountDownLatch(1);
    GifState gifState = (GifState) Preconditions.checkNotNull(gifDrawable.getConstantState());
    gifState.frameLoader.setOnEveryFrameReadyListener(waitForGifFrame::countDown);
    gifDrawable.start();
    gifDrawable.stop();

    long deadline = System.currentTimeMillis() + TIMEOUT_MS;
    while (waitForGifFrame.getCount() > 0 && System.currentTimeMillis() < deadline) {
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50));
      Thread.sleep(10);
    }
    assertThat(waitForGifFrame.getCount()).isEqualTo(0);
    return gifDrawable;
  }

  private void loadGifIntoImageView(GifDrawable gifDrawable, ImageView imageView)
      throws InterruptedException {
    GlideApp.with(context).load(gifDrawable).override(Target.SIZE_ORIGINAL).into(imageView);
    long loadDeadline = System.currentTimeMillis() + TIMEOUT_MS;
    while (imageView.getDrawable() == null && System.currentTimeMillis() < loadDeadline) {
      shadowOf(Looper.getMainLooper()).idle();
      Thread.sleep(10);
    }
    assertThat(imageView.getDrawable()).isInstanceOf(GifDrawable.class);
  }

  private static void clearFrameListener(@NonNull GifDrawable gifDrawable) {
    GifState gifState = (GifState) gifDrawable.getConstantState();
    if (gifState != null) {
      gifState.frameLoader.setOnEveryFrameReadyListener(null);
    }
  }

  private static final class OverlayRunSnapshot {
    final ImageView imageView;
    final GifDrawable sourceGifDrawable;
    @Nullable final GifDrawable drawableFromView;
    final int viewsWhileActive;
    final int activeFlags;
    final boolean wasRunningWhileActive;

    OverlayRunSnapshot(
        ImageView imageView,
        GifDrawable sourceGifDrawable,
        @Nullable GifDrawable drawableFromView,
        int viewsWhileActive,
        int activeFlags,
        boolean wasRunningWhileActive) {
      this.imageView = imageView;
      this.sourceGifDrawable = sourceGifDrawable;
      this.drawableFromView = drawableFromView;
      this.viewsWhileActive = viewsWhileActive;
      this.activeFlags = activeFlags;
      this.wasRunningWhileActive = wasRunningWhileActive;
    }
  }
}
