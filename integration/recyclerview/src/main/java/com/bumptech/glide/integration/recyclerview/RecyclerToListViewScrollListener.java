package com.bumptech.glide.integration.recyclerview;

import android.widget.AbsListView;
import android.widget.ListView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

/**
 * Converts {@link androidx.recyclerview.widget.RecyclerView.OnScrollListener} events to {@link
 * AbsListView} scroll events.
 *
 * <p>Requires that the recycler view be using a {@link LinearLayoutManager} subclass.
 */
// Public API.
@SuppressWarnings("WeakerAccess")
public final class RecyclerToListViewScrollListener extends RecyclerView.OnScrollListener {
  public static final int UNKNOWN_SCROLL_STATE = Integer.MIN_VALUE;
  private final AbsListView.OnScrollListener scrollListener;
  private int lastFirstVisible = -1;
  private int lastVisibleCount = -1;
  private int lastItemCount = -1;

  public RecyclerToListViewScrollListener(@NonNull AbsListView.OnScrollListener scrollListener) {
    this.scrollListener = scrollListener;
  }

  @Override
  public void onScrollStateChanged(RecyclerView recyclerView, int newState) {
    int listViewState;
    switch (newState) {
      case RecyclerView.SCROLL_STATE_DRAGGING:
        listViewState = ListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL;
        break;
      case RecyclerView.SCROLL_STATE_IDLE:
        listViewState = ListView.OnScrollListener.SCROLL_STATE_IDLE;
        break;
      case RecyclerView.SCROLL_STATE_SETTLING:
        listViewState = ListView.OnScrollListener.SCROLL_STATE_FLING;
        break;
      default:
        listViewState = UNKNOWN_SCROLL_STATE;
    }

    scrollListener.onScrollStateChanged(null /*view*/, listViewState);
  }

  @Override
  public void onScrolled(RecyclerView recyclerView, int dx, int dy) {
    RecyclerView.LayoutManager rawLayoutManager = recyclerView.getLayoutManager();
    if (!(rawLayoutManager instanceof LinearLayoutManager)) {
      return;
    }
    RecyclerView.Adapter<?> adapter = recyclerView.getAdapter();
    if (adapter == null) {
      return;
    }
    LinearLayoutManager layoutManager = (LinearLayoutManager) rawLayoutManager;
    int firstVisible = layoutManager.findFirstVisibleItemPosition();
    int lastVisible = layoutManager.findLastVisibleItemPosition();
    // Negative positions (including RecyclerView.NO_POSITION) indicate no laid-out items.
    if ((firstVisible | lastVisible) < 0) {
      if (lastFirstVisible != -1 && adapter.getItemCount() <= 0) {
        resetToEmpty();
      }
      return;
    }
    int visibleCount = Math.abs(lastVisible - firstVisible) + 1;
    int itemCount = adapter.getItemCount();

    if (firstVisible != lastFirstVisible
        || visibleCount != lastVisibleCount
        || itemCount != lastItemCount) {
      if (itemCount <= 0) {
        if (lastFirstVisible != -1) {
          resetToEmpty();
        }
        return;
      }
      scrollListener.onScroll(null, firstVisible, visibleCount, itemCount);
      lastFirstVisible = firstVisible;
      lastVisibleCount = visibleCount;
      lastItemCount = itemCount;
    }
  }

  private void resetToEmpty() {
    scrollListener.onScroll(null, 0, 0, 0);
    lastFirstVisible = -1;
    lastVisibleCount = -1;
    lastItemCount = 0;
  }
}
