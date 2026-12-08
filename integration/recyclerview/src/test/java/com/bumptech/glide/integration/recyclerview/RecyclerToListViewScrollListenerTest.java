package com.bumptech.glide.integration.recyclerview;

import static com.google.common.truth.Truth.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.ListView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.StaggeredGridLayoutManager;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.ListPreloader;
import com.bumptech.glide.ListPreloader.PreloadModelProvider;
import com.bumptech.glide.ListPreloader.PreloadSizeProvider;
import com.bumptech.glide.RequestBuilder;
import com.bumptech.glide.RequestManager;
import com.bumptech.glide.request.target.Target;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.robolectric.RobolectricTestRunner;

/** Unit tests for {@link RecyclerToListViewScrollListener}. */
@RunWith(RobolectricTestRunner.class)
public final class RecyclerToListViewScrollListenerTest {

  private AbsListView.OnScrollListener mockScrollListener;
  private RecyclerView mockRecyclerView;
  private LinearLayoutManager mockLayoutManager;
  private RecyclerView.Adapter<?> mockAdapter;
  private RecyclerToListViewScrollListener listener;

  @Before
  public void setUp() {
    mockScrollListener = mock(AbsListView.OnScrollListener.class);
    mockRecyclerView = mock(RecyclerView.class);
    mockLayoutManager = mock(LinearLayoutManager.class);
    mockAdapter = mock(RecyclerView.Adapter.class);
    when(mockRecyclerView.getLayoutManager()).thenReturn(mockLayoutManager);
    when(mockRecyclerView.getAdapter()).thenReturn(mockAdapter);
    listener = new RecyclerToListViewScrollListener(mockScrollListener);
  }

  @Test
  public void onScrolled_multipleVisibleItems_computesInclusiveVisibleCount() {
    when(mockAdapter.getItemCount()).thenReturn(20);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(0);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(2);

    listener.onScrolled(mockRecyclerView, 0, 10);

    verify(mockScrollListener).onScroll(null, 0, 3, 20);
  }

  @Test
  public void onScrolled_singleVisibleItem_computesVisibleCountOfOne() {
    when(mockAdapter.getItemCount()).thenReturn(10);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(4);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(4);

    listener.onScrolled(mockRecyclerView, 0, 10);

    verify(mockScrollListener).onScroll(null, 4, 1, 10);
  }

  @Test
  public void onScrolled_singleItemAdapter_computesVisibleCountOfOne() {
    when(mockAdapter.getItemCount()).thenReturn(1);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(0);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(0);

    listener.onScrolled(mockRecyclerView, 0, 0);

    verify(mockScrollListener).onScroll(null, 0, 1, 1);
  }

  @Test
  public void onScrolled_reversedVisibleEndpoints_computesInclusiveVisibleCount() {
    when(mockAdapter.getItemCount()).thenReturn(20);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(5);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(2);

    listener.onScrolled(mockRecyclerView, 0, 10);

    verify(mockScrollListener).onScroll(null, 5, 4, 20);
  }

  @Test
  public void onScrolled_withListPreloader_singleVisibleItem_preloadsAheadNotVisibleItem() {
    RecordingPreloadHarness harness = new RecordingPreloadHarness(/* maxPreload= */ 1);
    RecyclerToListViewScrollListener preloaderListener =
        new RecyclerToListViewScrollListener(harness.listPreloader);

    when(mockAdapter.getItemCount()).thenReturn(10);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(0);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(0);

    preloaderListener.onScrolled(mockRecyclerView, 0, 10);

    assertThat(harness.requestedPositions).containsExactly(1).inOrder();
  }

  @Test
  public void onScrolled_withListPreloader_threeVisibleItems_preloadsFullAheadWindow() {
    RecordingPreloadHarness harness = new RecordingPreloadHarness(/* maxPreload= */ 3);
    RecyclerToListViewScrollListener preloaderListener =
        new RecyclerToListViewScrollListener(harness.listPreloader);

    when(mockAdapter.getItemCount()).thenReturn(20);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(0);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(2);

    preloaderListener.onScrolled(mockRecyclerView, 0, 10);

    // Items 0, 1, 2 are visible so preload window must be [3, 6), not [2, 5).
    assertThat(harness.requestedPositions).containsExactly(3, 4, 5).inOrder();
  }

  @Test
  public void onScrolled_initialEmptyAndNoPosition_doesNotInvokeScrollListener() {
    when(mockAdapter.getItemCount()).thenReturn(0);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(RecyclerView.NO_POSITION);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(RecyclerView.NO_POSITION);

    listener.onScrolled(mockRecyclerView, 0, 0);

    verifyNoInteractions(mockScrollListener);
  }

  @Test
  public void onScrolled_initialEmptyWithStalePositions_doesNotInvokeScrollListener() {
    when(mockAdapter.getItemCount()).thenReturn(0);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(0);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(0);

    listener.onScrolled(mockRecyclerView, 0, 0);

    verifyNoInteractions(mockScrollListener);
  }

  @Test
  public void onScrolled_visibleToEmptyWithStalePositions_resetsAndRePreloads() {
    RecordingPreloadHarness harness = new RecordingPreloadHarness(/* maxPreload= */ 3);
    RecyclerToListViewScrollListener preloaderListener =
        new RecyclerToListViewScrollListener(harness.listPreloader);

    when(mockAdapter.getItemCount()).thenReturn(20);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(0);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(2);
    preloaderListener.onScrolled(mockRecyclerView, 0, 10);
    assertThat(harness.requestedPositions).containsExactly(3, 4, 5).inOrder();
    harness.requestedPositions.clear();

    when(mockAdapter.getItemCount()).thenReturn(0);
    preloaderListener.onScrolled(mockRecyclerView, 0, 0);
    verify(harness.requestManager, times(3)).clear(any(Target.class));

    when(mockAdapter.getItemCount()).thenReturn(20);
    preloaderListener.onScrolled(mockRecyclerView, 0, 0);
    assertThat(harness.requestedPositions).containsExactly(3, 4, 5).inOrder();
  }

  @Test
  public void onScrolled_nonEmptyAdapterWithNoPosition_doesNotEmitNegativeOrBogusCount() {
    when(mockAdapter.getItemCount()).thenReturn(20);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(RecyclerView.NO_POSITION);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(RecyclerView.NO_POSITION);
    listener.onScrolled(mockRecyclerView, 0, 0);

    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(5);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(RecyclerView.NO_POSITION);
    listener.onScrolled(mockRecyclerView, 0, 0);

    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(RecyclerView.NO_POSITION);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(5);
    listener.onScrolled(mockRecyclerView, 0, 0);

    verifyNoInteractions(mockScrollListener);
  }

  @Test
  public void onScrolled_afterVisible_transientNoPositionWithNonEmptyAdapter_preservesPreloadState() {
    RecordingPreloadHarness harness = new RecordingPreloadHarness(/* maxPreload= */ 3);
    RecyclerToListViewScrollListener preloaderListener =
        new RecyclerToListViewScrollListener(harness.listPreloader);

    when(mockAdapter.getItemCount()).thenReturn(20);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(5);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(7);
    preloaderListener.onScrolled(mockRecyclerView, 0, 10);
    assertThat(harness.requestedPositions).containsExactly(8, 9, 10).inOrder();
    harness.requestedPositions.clear();

    // Transient NO_POSITION while adapter still has 20 items must not trigger reverse preload.
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(RecyclerView.NO_POSITION);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(RecyclerView.NO_POSITION);
    preloaderListener.onScrolled(mockRecyclerView, 0, 0);

    verify(harness.requestManager, never()).clear(any(Target.class));
    assertThat(harness.requestedPositions).isEmpty();

    // Forward scroll from 5 to 6 must continue forward preloading cleanly.
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(6);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(8);
    preloaderListener.onScrolled(mockRecyclerView, 0, 10);

    assertThat(harness.requestedPositions).containsExactly(11).inOrder();
  }

  @Test
  public void onScrolled_visibleToEmptyToVisibleSameRange_resetsAndRePreloads() {
    RecordingPreloadHarness harness = new RecordingPreloadHarness(/* maxPreload= */ 3);
    RecyclerToListViewScrollListener preloaderListener =
        new RecyclerToListViewScrollListener(harness.listPreloader);

    when(mockAdapter.getItemCount()).thenReturn(20);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(0);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(2);
    preloaderListener.onScrolled(mockRecyclerView, 0, 10);
    assertThat(harness.requestedPositions).containsExactly(3, 4, 5).inOrder();
    harness.requestedPositions.clear();

    // Adapter becomes empty: active targets are cleared without forwarding -1.
    when(mockAdapter.getItemCount()).thenReturn(0);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(RecyclerView.NO_POSITION);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(RecyclerView.NO_POSITION);
    preloaderListener.onScrolled(mockRecyclerView, 0, 0);
    preloaderListener.onScrolled(mockRecyclerView, 0, 0);

    verify(harness.requestManager, times(3)).clear(any(Target.class));
    assertThat(harness.requestedPositions).isEmpty();

    // Repopulate with identical visible range (0..2, 20): must preload [3, 4, 5] again.
    when(mockAdapter.getItemCount()).thenReturn(20);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(0);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(2);
    preloaderListener.onScrolled(mockRecyclerView, 0, 0);

    assertThat(harness.requestedPositions).containsExactly(3, 4, 5).inOrder();
  }

  @Test
  public void onScrolled_visibleAtOffsetToEmptyToZero_doesNotTriggerReversePreload() {
    RecordingPreloadHarness harness = new RecordingPreloadHarness(/* maxPreload= */ 3);
    RecyclerToListViewScrollListener preloaderListener =
        new RecyclerToListViewScrollListener(harness.listPreloader);

    when(mockAdapter.getItemCount()).thenReturn(20);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(5);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(7);
    preloaderListener.onScrolled(mockRecyclerView, 0, 10);
    assertThat(harness.requestedPositions).containsExactly(8, 9, 10).inOrder();
    harness.requestedPositions.clear();

    when(mockAdapter.getItemCount()).thenReturn(0);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(RecyclerView.NO_POSITION);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(RecyclerView.NO_POSITION);
    preloaderListener.onScrolled(mockRecyclerView, 0, 0);
    verify(harness.requestManager, times(3)).clear(any(Target.class));

    when(mockAdapter.getItemCount()).thenReturn(20);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(0);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(2);
    preloaderListener.onScrolled(mockRecyclerView, 0, 0);

    assertThat(harness.requestedPositions).containsExactly(3, 4, 5).inOrder();
  }

  @Test
  public void onScrolled_visibleToEmptyToVisible_emitsCleanZeroTupleOnce() {
    when(mockAdapter.getItemCount()).thenReturn(20);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(0);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(2);
    listener.onScrolled(mockRecyclerView, 0, 10);

    when(mockAdapter.getItemCount()).thenReturn(0);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(RecyclerView.NO_POSITION);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(RecyclerView.NO_POSITION);
    listener.onScrolled(mockRecyclerView, 0, 0);
    listener.onScrolled(mockRecyclerView, 0, 0);

    when(mockAdapter.getItemCount()).thenReturn(20);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(0);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(2);
    listener.onScrolled(mockRecyclerView, 0, 0);

    InOrder inOrder = Mockito.inOrder(mockScrollListener);
    inOrder.verify(mockScrollListener).onScroll(null, 0, 3, 20);
    inOrder.verify(mockScrollListener).onScroll(null, 0, 0, 0);
    inOrder.verify(mockScrollListener).onScroll(null, 0, 3, 20);
    inOrder.verifyNoMoreInteractions();
  }

  @Test
  public void onScrolled_nullLayoutManager_returnsEarlyWithoutThrowing() {
    when(mockRecyclerView.getLayoutManager()).thenReturn(null);

    listener.onScrolled(mockRecyclerView, 0, 10);

    verifyNoInteractions(mockScrollListener);
    verify(mockRecyclerView, never()).getAdapter();
  }

  @Test
  public void onScrolled_nonLinearLayoutManager_returnsEarlyWithoutThrowing() {
    StaggeredGridLayoutManager staggered =
        new StaggeredGridLayoutManager(2, StaggeredGridLayoutManager.VERTICAL);
    when(mockRecyclerView.getLayoutManager()).thenReturn(staggered);

    listener.onScrolled(mockRecyclerView, 0, 10);

    verifyNoInteractions(mockScrollListener);
    verify(mockRecyclerView, never()).getAdapter();
  }

  @Test
  public void onScrolled_gridLayoutManager_forwardsVisibleRange() {
    Context context = ApplicationProvider.getApplicationContext();
    GridLayoutManager gridLayoutManager = new GridLayoutManager(context, 3);
    GridLayoutManager spyGrid = Mockito.spy(gridLayoutManager);
    when(spyGrid.findFirstVisibleItemPosition()).thenReturn(0);
    when(spyGrid.findLastVisibleItemPosition()).thenReturn(5);
    when(mockRecyclerView.getLayoutManager()).thenReturn(spyGrid);
    when(mockAdapter.getItemCount()).thenReturn(30);

    listener.onScrolled(mockRecyclerView, 0, 20);

    verify(mockScrollListener).onScroll(null, 0, 6, 30);
  }

  @Test
  public void onScrolled_nullAdapter_returnsEarlyWithoutThrowing() {
    when(mockRecyclerView.getAdapter()).thenReturn(null);

    listener.onScrolled(mockRecyclerView, 0, 10);

    verifyNoInteractions(mockScrollListener);
    verify(mockLayoutManager, never()).findFirstVisibleItemPosition();
    verify(mockLayoutManager, never()).findLastVisibleItemPosition();
  }

  @Test
  public void onScrolled_cachesLayoutManagerAndAdapterGettersPerCall() {
    when(mockAdapter.getItemCount()).thenReturn(20);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(1);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(3);

    listener.onScrolled(mockRecyclerView, 0, 10);

    verify(mockRecyclerView, times(1)).getLayoutManager();
    verify(mockRecyclerView, times(1)).getAdapter();
    verify(mockAdapter, times(1)).getItemCount();
    verify(mockLayoutManager, times(1)).findFirstVisibleItemPosition();
    verify(mockLayoutManager, times(1)).findLastVisibleItemPosition();
  }

  @Test
  public void onScrolled_unchangedWindow_deduplicatesNotifications() {
    when(mockAdapter.getItemCount()).thenReturn(20);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(2);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(4);

    listener.onScrolled(mockRecyclerView, 0, 5);
    listener.onScrolled(mockRecyclerView, 0, 5);
    listener.onScrolled(mockRecyclerView, 0, 5);

    verify(mockScrollListener, times(1)).onScroll(isNull(), anyInt(), anyInt(), anyInt());
    verify(mockScrollListener).onScroll(null, 2, 3, 20);
    verifyNoMoreInteractions(mockScrollListener);
  }

  @Test
  public void onScrolled_onlyVisibleCountOrItemCountChanges_notifiesListener() {
    when(mockAdapter.getItemCount()).thenReturn(20);
    when(mockLayoutManager.findFirstVisibleItemPosition()).thenReturn(2);
    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(4);
    listener.onScrolled(mockRecyclerView, 0, 5);

    when(mockLayoutManager.findLastVisibleItemPosition()).thenReturn(5);
    listener.onScrolled(mockRecyclerView, 0, 5);

    when(mockAdapter.getItemCount()).thenReturn(25);
    listener.onScrolled(mockRecyclerView, 0, 5);

    InOrder inOrder = Mockito.inOrder(mockScrollListener);
    inOrder.verify(mockScrollListener).onScroll(null, 2, 3, 20);
    inOrder.verify(mockScrollListener).onScroll(null, 2, 4, 20);
    inOrder.verify(mockScrollListener).onScroll(null, 2, 4, 25);
    inOrder.verifyNoMoreInteractions();
  }

  @Test
  public void onScrollStateChanged_mapsRecyclerViewStatesToListViewStates() {
    listener.onScrollStateChanged(mockRecyclerView, RecyclerView.SCROLL_STATE_DRAGGING);
    listener.onScrollStateChanged(mockRecyclerView, RecyclerView.SCROLL_STATE_IDLE);
    listener.onScrollStateChanged(mockRecyclerView, RecyclerView.SCROLL_STATE_SETTLING);
    listener.onScrollStateChanged(mockRecyclerView, 999);

    InOrder inOrder = Mockito.inOrder(mockScrollListener);
    inOrder
        .verify(mockScrollListener)
        .onScrollStateChanged(null, ListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL);
    inOrder
        .verify(mockScrollListener)
        .onScrollStateChanged(null, ListView.OnScrollListener.SCROLL_STATE_IDLE);
    inOrder
        .verify(mockScrollListener)
        .onScrollStateChanged(null, ListView.OnScrollListener.SCROLL_STATE_FLING);
    inOrder
        .verify(mockScrollListener)
        .onScrollStateChanged(null, RecyclerToListViewScrollListener.UNKNOWN_SCROLL_STATE);
    inOrder.verifyNoMoreInteractions();
  }

  @Test
  public void onScrolled_realRecyclerViewWithoutAdapterOrLayoutManager_doesNotThrow() {
    Context context = ApplicationProvider.getApplicationContext();
    RecyclerView recyclerView = new RecyclerView(context);

    listener.onScrolled(recyclerView, 0, 10);

    recyclerView.setLayoutManager(new LinearLayoutManager(context));
    listener.onScrolled(recyclerView, 0, 10);

    recyclerView.setLayoutManager(null);
    recyclerView.setAdapter(new FixedAdapter(10));
    listener.onScrolled(recyclerView, 0, 10);

    verifyNoInteractions(mockScrollListener);
  }

  private static final class FixedAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
    private final int count;

    FixedAdapter(int count) {
      this.count = count;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
      return new RecyclerView.ViewHolder(new android.view.View(parent.getContext())) {};
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
      // No-op.
    }

    @Override
    public int getItemCount() {
      return count;
    }
  }

  private static final class RecordingPreloadHarness
      implements PreloadModelProvider<Object>, PreloadSizeProvider<Object> {
    final RequestManager requestManager = mock(RequestManager.class);
    @SuppressWarnings("unchecked")
    final RequestBuilder<Object> requestBuilder = mock(RequestBuilder.class);
    final List<Integer> requestedPositions = new ArrayList<>();
    final ListPreloader<Object> listPreloader;

    RecordingPreloadHarness(int maxPreload) {
      listPreloader = new ListPreloader<>(requestManager, this, this, maxPreload);
    }

    @NonNull
    @Override
    public List<Object> getPreloadItems(int position) {
      requestedPositions.add(position);
      return Collections.singletonList(position);
    }

    @Nullable
    @Override
    public RequestBuilder<?> getPreloadRequestBuilder(@NonNull Object item) {
      return requestBuilder;
    }

    @Nullable
    @Override
    public int[] getPreloadSize(@NonNull Object item, int adapterPosition, int perItemPosition) {
      return new int[] {100, 100};
    }
  }
}
