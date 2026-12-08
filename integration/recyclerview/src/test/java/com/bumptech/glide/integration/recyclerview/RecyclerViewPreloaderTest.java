package com.bumptech.glide.integration.recyclerview;

import static com.google.common.truth.Truth.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import android.app.Activity;
import android.content.Context;
import android.view.View;
import android.view.View.MeasureSpec;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.StaggeredGridLayoutManager;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.Glide;
import com.bumptech.glide.ListPreloader.PreloadModelProvider;
import com.bumptech.glide.ListPreloader.PreloadSizeProvider;
import com.bumptech.glide.RequestBuilder;
import com.bumptech.glide.RequestManager;
import com.bumptech.glide.request.target.Target;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;

/** Integration unit tests for {@link RecyclerViewPreloader} with Robolectric {@link RecyclerView}. */
@RunWith(RobolectricTestRunner.class)
public final class RecyclerViewPreloaderTest {

  private static final int VIEW_WIDTH = 300;
  private static final int VIEW_HEIGHT = 300;

  private Context context;
  private RequestManager requestManager;
  @SuppressWarnings("unchecked")
  private RequestBuilder<Object> requestBuilder;
  private List<Integer> preloadedPositions;
  private RecordingProviders providers;

  @Before
  @SuppressWarnings("unchecked")
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    requestManager = mock(RequestManager.class);
    requestBuilder = mock(RequestBuilder.class);
    preloadedPositions = new ArrayList<>();
    providers = new RecordingProviders(preloadedPositions, requestBuilder);
  }

  @After
  public void tearDown() {
    Glide.tearDown();
  }

  @Test
  public void linearLayout_multipleVisibleItems_preloadsAheadWithoutVisibleOverlap() {
    RecyclerViewPreloader<Object> preloader =
        new RecyclerViewPreloader<>(requestManager, providers, providers, /* maxPreload= */ 3);
    RecyclerView recyclerView = createRecyclerView(new LinearLayoutManager(context), 20, 100);
    recyclerView.addOnScrollListener(preloader);

    layoutRecyclerView(recyclerView);
    assertThat(preloadedPositions).containsExactly(3, 4, 5).inOrder();
    preloadedPositions.clear();

    recyclerView.scrollBy(0, 100);
    assertThat(preloadedPositions).containsExactly(6).inOrder();
  }

  @Test
  public void linearLayout_singleLargeVisibleItem_maxPreloadOne_preloadsNextItem() {
    RecyclerViewPreloader<Object> preloader =
        new RecyclerViewPreloader<>(requestManager, providers, providers, /* maxPreload= */ 1);
    RecyclerView recyclerView = createRecyclerView(new LinearLayoutManager(context), 10, VIEW_HEIGHT);
    recyclerView.addOnScrollListener(preloader);

    layoutRecyclerView(recyclerView);
    assertThat(preloadedPositions).containsExactly(1).inOrder();
    preloadedPositions.clear();

    recyclerView.scrollBy(0, VIEW_HEIGHT);
    assertThat(preloadedPositions).containsExactly(2).inOrder();
  }

  @Test
  public void linearLayout_scrollForwardThenBackward_preloadsIncreasingThenDecreasing() {
    RecyclerViewPreloader<Object> preloader =
        new RecyclerViewPreloader<>(requestManager, providers, providers, /* maxPreload= */ 2);
    RecyclerView recyclerView = createRecyclerView(new LinearLayoutManager(context), 20, 100);
    recyclerView.addOnScrollListener(preloader);

    layoutRecyclerView(recyclerView);
    assertThat(preloadedPositions).containsExactly(3, 4).inOrder();
    preloadedPositions.clear();

    recyclerView.scrollBy(0, 400);
    // Items 4, 5, 6 are now visible; ahead preload window with maxPreload=2 is [7, 8].
    assertThat(preloadedPositions).containsExactly(7, 8).inOrder();
    preloadedPositions.clear();

    recyclerView.scrollBy(0, -100);
    // Items 3, 4, 5 are now visible (firstVisible decreased 4 -> 3); backward window is [2, 1].
    assertThat(preloadedPositions).containsExactly(2, 1).inOrder();
  }

  @Test
  public void linearLayout_visibleToEmptyToVisible_clearsAndRestartsPreloading() {
    RecyclerViewPreloader<Object> preloader =
        new RecyclerViewPreloader<>(requestManager, providers, providers, /* maxPreload= */ 3);
    FixedSizeAdapter adapter = new FixedSizeAdapter(20, 100);
    RecyclerView recyclerView = new RecyclerView(context);
    recyclerView.setLayoutManager(new LinearLayoutManager(context));
    recyclerView.setAdapter(adapter);
    recyclerView.addOnScrollListener(preloader);

    layoutRecyclerView(recyclerView);
    assertThat(preloadedPositions).containsExactly(3, 4, 5).inOrder();
    preloadedPositions.clear();

    // Clear the adapter and re-layout so RecyclerView has NO_POSITION and itemCount == 0.
    adapter.setItemCount(0);
    adapter.notifyDataSetChanged();
    layoutRecyclerView(recyclerView);
    preloader.onScrolled(recyclerView, 0, 0);

    verify(requestManager, times(3)).clear(any(Target.class));
    assertThat(preloadedPositions).isEmpty();

    // Repopulate the same item count at position 0..2 and verify preloading restarts.
    adapter.setItemCount(20);
    adapter.notifyDataSetChanged();
    layoutRecyclerView(recyclerView);

    assertThat(preloadedPositions).containsExactly(3, 4, 5).inOrder();
  }

  @Test
  public void gridLayout_preloadsItemsAfterLastVisibleGridCell() {
    RecyclerViewPreloader<Object> preloader =
        new RecyclerViewPreloader<>(requestManager, providers, providers, /* maxPreload= */ 2);
    RecyclerView recyclerView = createRecyclerView(new GridLayoutManager(context, 2), 20, 150);
    recyclerView.addOnScrollListener(preloader);

    layoutRecyclerView(recyclerView);

    // 2 columns x 2 rows (150px each inside 300px viewport) => items 0..3 visible; ahead is 4, 5.
    assertThat(preloadedPositions).containsExactly(4, 5).inOrder();
  }

  @Test
  public void onScrolled_nullLayoutManagerAdapterOrStaggered_doesNotThrow() {
    RecyclerViewPreloader<Object> preloader =
        new RecyclerViewPreloader<>(requestManager, providers, providers, /* maxPreload= */ 3);
    RecyclerView recyclerView = new RecyclerView(context);

    preloader.onScrolled(recyclerView, 0, 10);

    recyclerView.setLayoutManager(new LinearLayoutManager(context));
    preloader.onScrolled(recyclerView, 0, 10);

    recyclerView.setLayoutManager(
        new StaggeredGridLayoutManager(2, StaggeredGridLayoutManager.VERTICAL));
    recyclerView.setAdapter(new FixedSizeAdapter(10, 100));
    preloader.onScrolled(recyclerView, 0, 10);

    assertThat(preloadedPositions).isEmpty();
  }

  @Test
  public void convenienceConstructors_activityFragmentActivityAndFragment_constructCleanly() {
    ActivityController<FragmentActivity> controller =
        Robolectric.buildActivity(FragmentActivity.class).create().start().resume();
    FragmentActivity fragmentActivity = controller.get();
    Fragment supportFragment = new Fragment();
    fragmentActivity
        .getSupportFragmentManager()
        .beginTransaction()
        .add(supportFragment, "test")
        .commitNow();

    Activity activity = fragmentActivity;
    RecyclerViewPreloader<Object> fromActivity =
        new RecyclerViewPreloader<>(activity, providers, providers, 2);
    RecyclerViewPreloader<Object> fromFragmentActivity =
        new RecyclerViewPreloader<>(fragmentActivity, providers, providers, 2);
    RecyclerViewPreloader<Object> fromSupportFragment =
        new RecyclerViewPreloader<>(supportFragment, providers, providers, 2);

    RecyclerView recyclerView = createRecyclerView(new LinearLayoutManager(context), 10, 100);
    layoutRecyclerView(recyclerView);
    fromActivity.onScrolled(recyclerView, 0, 10);
    fromFragmentActivity.onScrolled(recyclerView, 0, 10);
    fromSupportFragment.onScrolled(recyclerView, 0, 10);

    // Each preloader should have requested ahead items 3 and 4 (total 6 invocations).
    assertThat(preloadedPositions).containsExactly(3, 4, 3, 4, 3, 4).inOrder();
    controller.destroy();
  }

  private RecyclerView createRecyclerView(
      RecyclerView.LayoutManager layoutManager, int itemCount, int itemHeight) {
    RecyclerView recyclerView = new RecyclerView(context);
    recyclerView.setLayoutManager(layoutManager);
    recyclerView.setAdapter(new FixedSizeAdapter(itemCount, itemHeight));
    return recyclerView;
  }

  private static void layoutRecyclerView(RecyclerView recyclerView) {
    recyclerView.measure(
        MeasureSpec.makeMeasureSpec(VIEW_WIDTH, MeasureSpec.EXACTLY),
        MeasureSpec.makeMeasureSpec(VIEW_HEIGHT, MeasureSpec.EXACTLY));
    recyclerView.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT);
  }

  private static final class FixedSizeAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
    private int itemCount;
    private final int itemHeight;

    FixedSizeAdapter(int itemCount, int itemHeight) {
      this.itemCount = itemCount;
      this.itemHeight = itemHeight;
    }

    void setItemCount(int itemCount) {
      this.itemCount = itemCount;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
      View view = new View(parent.getContext());
      return new RecyclerView.ViewHolder(view) {};
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
      holder.itemView.setLayoutParams(
          new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, itemHeight));
    }

    @Override
    public int getItemCount() {
      return itemCount;
    }
  }

  private static final class RecordingProviders
      implements PreloadModelProvider<Object>, PreloadSizeProvider<Object> {
    private final List<Integer> preloadedPositions;
    private final RequestBuilder<Object> requestBuilder;

    RecordingProviders(
        List<Integer> preloadedPositions, RequestBuilder<Object> requestBuilder) {
      this.preloadedPositions = preloadedPositions;
      this.requestBuilder = requestBuilder;
    }

    @NonNull
    @Override
    public List<Object> getPreloadItems(int position) {
      preloadedPositions.add(position);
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
