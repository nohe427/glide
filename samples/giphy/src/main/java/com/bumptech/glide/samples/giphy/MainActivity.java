package com.bumptech.glide.samples.giphy;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.RecyclerView.RecyclerListener;
import androidx.recyclerview.widget.RecyclerView.ViewHolder;
import com.bumptech.glide.ListPreloader;
import com.bumptech.glide.RequestBuilder;
import com.bumptech.glide.integration.recyclerview.RecyclerViewPreloader;
import com.bumptech.glide.util.ViewPreloadSizeProvider;
import java.util.Collections;
import java.util.List;

/**
 * The primary activity in the Giphy sample that allows users to view trending animated GIFs from
 * Giphy's api.
 */
public class MainActivity extends Activity implements Api.Monitor {
  private GifAdapter adapter;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    setContentView(R.layout.activity_main);

    ImageView giphyLogoView = findViewById(R.id.giphy_logo_view);

    GlideApp.with(this).load(R.raw.large_giphy_logo).into(giphyLogoView);

    RecyclerView gifList = findViewById(R.id.gif_list);
    LinearLayoutManager layoutManager = new LinearLayoutManager(this);
    gifList.setLayoutManager(layoutManager);

    RequestBuilder<Drawable> gifItemRequest = GlideApp.with(this).asDrawable().fitCenter();

    ViewPreloadSizeProvider<Api.GifResult> preloadSizeProvider = new ViewPreloadSizeProvider<>();
    adapter = new GifAdapter(this, gifItemRequest, preloadSizeProvider);
    gifList.setAdapter(adapter);
    RecyclerViewPreloader<Api.GifResult> preloader =
        new RecyclerViewPreloader<>(GlideApp.with(this), adapter, preloadSizeProvider, 4);
    gifList.addOnScrollListener(preloader);
    gifList.addRecyclerListener(
        new RecyclerListener() {
          @Override
          public void onViewRecycled(ViewHolder holder) {
            // This is an optimization to reduce the memory usage of RecyclerView's recycled view
            // pool
            // and good practice when using Glide with RecyclerView.
            GifViewHolder gifViewHolder = (GifViewHolder) holder;
            GlideApp.with(MainActivity.this).clear(gifViewHolder.gifView);
          }
        });
  }

  @Override
  protected void onStart() {
    super.onStart();
    Api.get().addMonitor(this);
    if (adapter.getItemCount() == 0) {
      Api.get().getTrending(BuildConfig.GIPHY_API_KEY);
    }
  }

  @Override
  protected void onStop() {
    super.onStop();
    Api.get().removeMonitor(this);
  }

  @Override
  public void onSearchComplete(@Nullable Api.SearchResult result) {
    if (adapter != null) {
      adapter.setResults(result != null ? result.data : null);
    }
  }

  private static class GifAdapter extends RecyclerView.Adapter<GifViewHolder>
      implements ListPreloader.PreloadModelProvider<Api.GifResult> {
    private static final Api.GifResult[] EMPTY_RESULTS = new Api.GifResult[0];

    private final Activity activity;
    private final RequestBuilder<Drawable> requestBuilder;
    private final ViewPreloadSizeProvider<Api.GifResult> preloadSizeProvider;

    private Api.GifResult[] results = EMPTY_RESULTS;

    GifAdapter(
        Activity activity,
        RequestBuilder<Drawable> requestBuilder,
        ViewPreloadSizeProvider<Api.GifResult> preloadSizeProvider) {
      this.activity = activity;
      this.requestBuilder = requestBuilder;
      this.preloadSizeProvider = preloadSizeProvider;
    }

    void setResults(@Nullable Api.GifResult[] results) {
      if (results != null) {
        this.results = results;
      } else {
        this.results = EMPTY_RESULTS;
      }
      notifyDataSetChanged();
    }

    @Override
    public GifViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
      View view = activity.getLayoutInflater().inflate(R.layout.gif_list_item, parent, false);
      return new GifViewHolder(activity, view);
    }

    @Override
    public void onBindViewHolder(GifViewHolder holder, int position) {
      final Api.GifResult result = results[position];
      holder.bind(result);

      // clearOnDetach let's us stop animating GifDrawables that RecyclerView hasn't yet recycled
      // but that are currently off screen.
      requestBuilder.load(result).into(holder.gifView).clearOnDetach();

      preloadSizeProvider.setView(holder.gifView);
    }

    @Override
    public long getItemId(int i) {
      return 0;
    }

    @Override
    public int getItemCount() {
      return results.length;
    }

    @NonNull
    @Override
    public List<Api.GifResult> getPreloadItems(int position) {
      Api.GifResult item = results[position];
      return item != null ? Collections.singletonList(item) : Collections.emptyList();
    }

    @Nullable
    @Override
    public RequestBuilder<Drawable> getPreloadRequestBuilder(@NonNull Api.GifResult item) {
      return requestBuilder.load(item);
    }
  }

  private static class GifViewHolder extends RecyclerView.ViewHolder
      implements View.OnClickListener {
    private final Activity activity;
    private final ImageView gifView;
    @Nullable private Api.GifResult result;

    GifViewHolder(Activity activity, View itemView) {
      super(itemView);
      this.activity = activity;
      gifView = itemView.findViewById(R.id.gif_view);
      gifView.setOnClickListener(this);
    }

    void bind(@Nullable Api.GifResult result) {
      this.result = result;
    }

    @Override
    public void onClick(View view) {
      if (result == null) {
        return;
      }
      String gifUrl = Api.getFixedHeightOrFallbackUrl(result);
      if (gifUrl == null) {
        return;
      }
      ClipboardManager clipboard =
          (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
      if (clipboard != null) {
        ClipData clip = ClipData.newPlainText("giphy_url", gifUrl);
        clipboard.setPrimaryClip(clip);
      }

      Intent fullscreenIntent = FullscreenActivity.getIntent(activity, result);
      activity.startActivity(fullscreenIntent);
    }
  }
}
