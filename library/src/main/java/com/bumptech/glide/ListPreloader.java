package com.bumptech.glide;

import android.graphics.drawable.Drawable;
import android.widget.AbsListView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.request.Request;
import com.bumptech.glide.request.target.SizeReadyCallback;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.request.transition.Transition;
import com.bumptech.glide.util.Preconditions;
import com.bumptech.glide.util.Synthetic;
import java.util.List;

/**
 * Loads a few resources ahead in the direction of scrolling in any {@link AbsListView} so that
 * images are in the memory cache just before the corresponding view in created in the list. Gives
 * the appearance of an infinitely large image cache, depending on scrolling speed, cpu speed, and
 * cache size.
 *
 * <p>Must be put using {@link
 * AbsListView#setOnScrollListener(android.widget.AbsListView.OnScrollListener)}, or have its
 * corresponding methods called from another {@link android.widget.AbsListView.OnScrollListener} to
 * function.
 *
 * @param <T> The type of the model being displayed in the list.
 */
public class ListPreloader<T> implements AbsListView.OnScrollListener {
  private final int maxPreload;
  private final PreloadTargetQueue preloadTargetQueue;
  private final PreloadModelProvider<T> preloadModelProvider;
  private final PreloadSizeProvider<T> preloadDimensionProvider;

  private int lastEnd;
  private int lastStart;
  private int lastFirstVisible = -1;
  private int lastVisibleCount = -1;
  private int totalItemCount;

  private boolean isIncreasing = true;

  /**
   * An implementation of PreloadModelProvider should provide all the models that should be
   * preloaded.
   *
   * @param <U> The type of the model being preloaded.
   */
  public interface PreloadModelProvider<U> {

    /**
     * Returns a {@link List} of models that need to be loaded for the list to display adapter items
     * in positions between {@code start} and {@code end}.
     *
     * <p>{@code position} is the position in the view. If the view contains a mix of types (e.g.
     * headers and images) then not every view position will actually have any model to return here.
     * If that's the case for the given {@code position}, then return an empty list.
     *
     * <p>A list of any size can be returned so there can be multiple models per adapter position.
     *
     * <p>Every model returned by this method is expected to produce a valid {@link RequestBuilder}
     * in {@link #getPreloadRequestBuilder(Object)}. If that's not possible for any set of models,
     * avoid including them in the {@link List} returned by this method.
     *
     * <p>Although it's acceptable for the returned {@link List} to contain {@code null} models,
     * it's best to filter them from the list instead of adding {@code null} to avoid unnecessary
     * logic and expanding the size of the {@link List}
     *
     * @param position The adapter position.
     */
    @NonNull
    List<U> getPreloadItems(int position);

    /**
     * Returns a {@link RequestBuilder} for a given item on which {@link
     * RequestBuilder#load(Object)}} has been called or {@code null} if no valid load can be
     * started.
     *
     * <p>For the preloader to be effective, the {@link RequestBuilder} returned here must use
     * exactly the same size and set of options as the {@link RequestBuilder} used when the ``View``
     * is bound. You may need to specify a size in both places to ensure that the width and height
     * match exactly. If so, you can use {@link
     * com.bumptech.glide.request.RequestOptions#override(int, int)} to do so.
     *
     * <p>The target and context will be provided by the preloader.
     *
     * <p>If {@link RequestBuilder#load(Object)} is not called by this method, the preloader will
     * trigger a {@link RuntimeException}. If you don't want to load a particular item or position,
     * filter it from the list returned by {@link #getPreloadItems(int)}.
     *
     * @param item The model to load.
     */
    @Nullable
    RequestBuilder<?> getPreloadRequestBuilder(@NonNull U item);
  }

  /**
   * An implementation of PreloadSizeProvider should provide the size of the view in the list where
   * the resources will be displayed.
   *
   * @param <T> The type of the model the size should be provided for.
   */
  public interface PreloadSizeProvider<T> {

    /**
     * Returns the size of the view in the list where the resources will be displayed in pixels in
     * the format [x, y], or {@code null} if no size is currently available.
     *
     * <p>Note - The dimensions returned here must precisely match those of the view in the list.
     *
     * <p>If this method returns {@code null}, then no request will be started for the given item.
     *
     * @param item A model
     */
    @Nullable
    int[] getPreloadSize(@NonNull T item, int adapterPosition, int perItemPosition);
  }

  /**
   * Constructor for {@link com.bumptech.glide.ListPreloader} that accepts interfaces for providing
   * the dimensions of images to preload, the list of models to preload for a given position, and
   * the request to use to load images.
   *
   * @param preloadModelProvider Provides models to load and requests capable of loading them.
   * @param preloadDimensionProvider Provides the dimensions of images to load.
   * @param maxPreload Maximum number of items to preload.
   */
  public ListPreloader(
      @NonNull RequestManager requestManager,
      @NonNull PreloadModelProvider<T> preloadModelProvider,
      @NonNull PreloadSizeProvider<T> preloadDimensionProvider,
      int maxPreload) {
    Preconditions.checkArgument(maxPreload >= 0, "maxPreload must be >= 0");
    this.preloadModelProvider = preloadModelProvider;
    this.preloadDimensionProvider = preloadDimensionProvider;
    this.maxPreload = maxPreload;
    preloadTargetQueue =
        new PreloadTargetQueue(requestManager, maxPreload == 0 ? 0 : maxPreload + 1);
  }

  @Override
  public void onScrollStateChanged(AbsListView absListView, int scrollState) {
    // Do nothing.
  }

  @Override
  public void onScroll(
      AbsListView absListView, int firstVisible, int visibleCount, int totalCount) {
    if (maxPreload == 0) {
      return;
    }
    int clampedTotalCount = totalCount > 0 ? totalCount : 0;
    if (clampedTotalCount == 0 || firstVisible < 0) {
      handleEmptyOrNegativeScroll(clampedTotalCount);
      return;
    }

    int clampedVisibleCount = visibleCount > 0 ? visibleCount : 0;
    int prevTotalCount = totalItemCount;
    totalItemCount = clampedTotalCount;

    if (clampedTotalCount < prevTotalCount) {
      handleAdapterShrink(clampedTotalCount);
    }

    if (firstVisible > lastFirstVisible) {
      preload(firstVisible + clampedVisibleCount, true);
    } else if (firstVisible < lastFirstVisible) {
      preload(firstVisible, false);
    } else if (clampedTotalCount != prevTotalCount || clampedVisibleCount != lastVisibleCount) {
      handleFixedFirstVisibleChange(clampedVisibleCount, clampedTotalCount > prevTotalCount);
    }
    lastFirstVisible = firstVisible;
    lastVisibleCount = clampedVisibleCount;
  }

  private void handleEmptyOrNegativeScroll(int clampedTotalCount) {
    if (lastFirstVisible != -1 || totalItemCount != 0) {
      resetPreloadState();
    }
    totalItemCount = clampedTotalCount;
  }

  private void handleAdapterShrink(int clampedTotalCount) {
    preloadTargetQueue.cancelOutOfBounds(clampedTotalCount);
    lastStart = Math.min(lastStart, clampedTotalCount);
    lastEnd = Math.min(lastEnd, clampedTotalCount);
  }

  private void handleFixedFirstVisibleChange(int clampedVisibleCount, boolean grew) {
    if (isIncreasing) {
      preload(lastFirstVisible + clampedVisibleCount, true);
    } else if (lastFirstVisible == 0 && grew) {
      preload(clampedVisibleCount, true);
    }
  }

  private void resetPreloadState() {
    totalItemCount = 0;
    cancelAll();
    lastStart = 0;
    lastEnd = 0;
    lastFirstVisible = -1;
    lastVisibleCount = -1;
    isIncreasing = true;
  }

  private void preload(int start, boolean increasing) {
    if (isIncreasing != increasing) {
      isIncreasing = increasing;
      cancelAll();
    }
    preload(start, start + (increasing ? maxPreload : -maxPreload));
  }

  private void preload(int from, int to) {
    int start;
    int end;
    int windowStart;
    int windowEnd;
    if (from < to) {
      windowStart = Math.min(totalItemCount, Math.max(0, from));
      end = Math.min(totalItemCount, to);
      windowEnd = end;
      start = Math.max(lastEnd, from);
      start = Math.min(totalItemCount, Math.max(0, start));
    } else {
      start = Math.max(0, to);
      windowStart = Math.min(totalItemCount, start);
      windowEnd = Math.min(totalItemCount, Math.max(0, from));
      end = Math.min(totalItemCount, Math.min(lastStart, from));
      start = Math.min(totalItemCount, start);
    }
    preloadTargetQueue.windowStart = windowStart;
    preloadTargetQueue.windowEnd = windowEnd;

    if (from < to) {
      // Increasing
      for (int i = start; i < end; i++) {
        preloadAdapterPosition(
            preloadModelProvider.getPreloadItems(i), /* position= */ i, /* isIncreasing= */ true);
      }
      if (start < end || to > lastEnd) {
        lastStart = start;
        lastEnd = Math.max(start, end);
      }
    } else {
      // Decreasing
      for (int i = end - 1; i >= start; i--) {
        preloadAdapterPosition(
            preloadModelProvider.getPreloadItems(i), /* position= */ i, /* isIncreasing= */ false);
      }
      if (start < end || to < lastStart) {
        lastStart = Math.min(start, end);
        lastEnd = end;
      }
    }
    if (preloadTargetQueue.mayHaveExcess) {
      preloadTargetQueue.trimExcessOutsideWindow();
    }
  }

  private void preloadAdapterPosition(List<T> items, int position, boolean isIncreasing) {
    final int numItems = items.size();
    if (isIncreasing) {
      for (int i = 0; i < numItems; ++i) {
        preloadItem(items.get(i), position, i);
      }
    } else {
      for (int i = numItems - 1; i >= 0; --i) {
        preloadItem(items.get(i), position, i);
      }
    }
  }

  @SuppressWarnings("unchecked")
  private void preloadItem(@Nullable T item, int position, int perItemPosition) {
    if (item == null) {
      return;
    }
    int[] dimensions = preloadDimensionProvider.getPreloadSize(item, position, perItemPosition);
    if (dimensions == null) {
      return;
    }
    RequestBuilder<Object> preloadRequestBuilder =
        (RequestBuilder<Object>) preloadModelProvider.getPreloadRequestBuilder(item);
    if (preloadRequestBuilder == null) {
      return;
    }

    preloadRequestBuilder.into(preloadTargetQueue.next(dimensions[0], dimensions[1], position));
  }

  private void cancelAll() {
    preloadTargetQueue.cancelAll();
  }

  private static final class PreloadTargetQueue {
    private final RequestManager requestManager;
    private final int baseCapacity;
    private PreloadTarget[] ring;
    private int head;
    private int count;
    @Synthetic int windowStart;
    @Synthetic int windowEnd;
    @Synthetic boolean mayHaveExcess;

    // The loop is short and the only point is to create the objects.
    @SuppressWarnings("PMD.AvoidInstantiatingObjectsInLoops")
    PreloadTargetQueue(RequestManager requestManager, int baseCapacity) {
      this.requestManager = requestManager;
      this.baseCapacity = baseCapacity;
      ring = new PreloadTarget[baseCapacity];
      for (int i = 0; i < baseCapacity; i++) {
        ring[i] = new PreloadTarget();
      }
      count = baseCapacity;
    }

    public PreloadTarget next(int width, int height, int position) {
      PreloadTarget result;
      if (count == ring.length) {
        result = ring[head];
        if (result.position >= windowStart && result.position < windowEnd) {
          result = appendNewTarget();
        } else {
          int nextHead = head + 1;
          head = nextHead == ring.length ? 0 : nextHead;
        }
      } else {
        result = nextFromNonFullRing();
      }
      result.photoWidth = width;
      result.photoHeight = height;
      result.position = position;
      return result;
    }

    private PreloadTarget nextFromNonFullRing() {
      if (count == 0) {
        return appendNewTarget();
      }
      PreloadTarget result = ring[head];
      if (result.position >= windowStart && result.position < windowEnd) {
        return appendNewTarget();
      }
      ring[head] = null;
      int nextHead = head + 1;
      head = nextHead == ring.length ? 0 : nextHead;
      int tail = head + count - 1;
      if (tail >= ring.length) {
        tail -= ring.length;
      }
      ring[tail] = result;
      return result;
    }

    private PreloadTarget appendNewTarget() {
      if (count == ring.length) {
        int newLen = ring.length + Math.max(4, ring.length >> 1);
        PreloadTarget[] grown = new PreloadTarget[newLen];
        int firstPart = count - head;
        System.arraycopy(ring, head, grown, 0, firstPart);
        if (head > 0) {
          System.arraycopy(ring, 0, grown, firstPart, head);
        }
        ring = grown;
        head = 0;
      }
      int tail = head + count;
      if (tail >= ring.length) {
        tail -= ring.length;
      }
      PreloadTarget added = new PreloadTarget();
      ring[tail] = added;
      count++;
      mayHaveExcess = count > baseCapacity;
      return added;
    }

    @Synthetic
    void cancelAll() {
      int len = ring.length;
      if (len == baseCapacity && count == baseCapacity) {
        for (int i = 0; i < count; i++) {
          PreloadTarget target = ring[i];
          if (target.position != PreloadTarget.INVALID_POSITION) {
            clearTarget(target);
          }
        }
        head = 0;
        mayHaveExcess = false;
        return;
      }
      PreloadTarget[] compacted = new PreloadTarget[baseCapacity];
      int reused = 0;
      for (int i = 0; i < count; i++) {
        int idx = head + i;
        if (idx >= len) {
          idx -= len;
        }
        PreloadTarget target = ring[idx];
        if (target.position != PreloadTarget.INVALID_POSITION) {
          clearTarget(target);
        }
        if (reused < baseCapacity) {
          compacted[reused++] = target;
        }
      }
      ring = compacted;
      head = 0;
      count = reused;
      mayHaveExcess = false;
    }

    @Synthetic
    void cancelOutOfBounds(int newTotalCount) {
      int len = ring.length;
      int kept = 0;
      int cleared = 0;
      for (int i = 0; i < count; i++) {
        int idx = head + i;
        if (idx >= len) {
          idx -= len;
        }
        PreloadTarget target = ring[idx];
        if (target.position >= newTotalCount) {
          clearTarget(target);
          cleared++;
        } else if (target.position != PreloadTarget.INVALID_POSITION) {
          kept++;
        }
      }
      if (cleared == 0) {
        return;
      }
      int desiredFree = Math.max(0, baseCapacity - kept);
      int newCount = kept + desiredFree;
      int newLen = Math.max(baseCapacity, newCount);
      PreloadTarget[] compacted = new PreloadTarget[newLen];
      int freePos = 0;
      int keptPos = desiredFree;
      for (int i = 0; i < count; i++) {
        int idx = head + i;
        if (idx >= len) {
          idx -= len;
        }
        PreloadTarget target = ring[idx];
        if (target.position == PreloadTarget.INVALID_POSITION) {
          if (freePos < desiredFree) {
            compacted[freePos++] = target;
          }
        } else {
          compacted[keptPos++] = target;
        }
      }
      ring = compacted;
      head = 0;
      count = newCount;
      mayHaveExcess = count > baseCapacity;
    }

    @Synthetic
    void trimExcessOutsideWindow() {
      int len = ring.length;
      while (count > baseCapacity) {
        PreloadTarget target = ring[head];
        if (target.position >= windowStart && target.position < windowEnd) {
          if (len > count) {
            compactRing(count);
          }
          return;
        }
        clearTarget(target);
        ring[head] = null;
        int nextHead = head + 1;
        head = nextHead == len ? 0 : nextHead;
        count--;
      }
      if (len > baseCapacity) {
        compactRing(baseCapacity);
      }
      mayHaveExcess = false;
    }

    private void compactRing(int targetLen) {
      PreloadTarget[] compacted = new PreloadTarget[targetLen];
      int firstPart = Math.min(count, ring.length - head);
      System.arraycopy(ring, head, compacted, 0, firstPart);
      if (count > firstPart) {
        System.arraycopy(ring, 0, compacted, firstPart, count - firstPart);
      }
      ring = compacted;
      head = 0;
    }

    private void clearTarget(PreloadTarget target) {
      requestManager.clear(target);
      target.photoWidth = 0;
      target.photoHeight = 0;
      target.position = PreloadTarget.INVALID_POSITION;
    }
  }

  private static final class PreloadTarget implements Target<Object> {
    @Synthetic static final int INVALID_POSITION = -1;
    @Synthetic int photoHeight;
    @Synthetic int photoWidth;
    @Synthetic int position = INVALID_POSITION;
    @Nullable private Request request;

    @Synthetic
    PreloadTarget() {}

    @Override
    public void onLoadStarted(@Nullable Drawable placeholder) {
      // Do nothing.
    }

    @Override
    public void onLoadFailed(@Nullable Drawable errorDrawable) {
      // Do nothing.
    }

    @Override
    public void onResourceReady(
        @NonNull Object resource, @Nullable Transition<? super Object> transition) {
      // Do nothing.
    }

    @Override
    public void onLoadCleared(@Nullable Drawable placeholder) {
      // Do nothing.
    }

    @Override
    public void getSize(@NonNull SizeReadyCallback cb) {
      cb.onSizeReady(photoWidth, photoHeight);
    }

    @Override
    public void removeCallback(@NonNull SizeReadyCallback cb) {
      // Do nothing because we don't retain references to SizeReadyCallbacks.
    }

    @Override
    public void setRequest(@Nullable Request request) {
      this.request = request;
    }

    @Nullable
    @Override
    public Request getRequest() {
      return request;
    }

    @Override
    public void onStart() {
      // Do nothing.
    }

    @Override
    public void onStop() {
      // Do nothing.
    }

    @Override
    public void onDestroy() {
      // Do nothing.
    }
  }
}
