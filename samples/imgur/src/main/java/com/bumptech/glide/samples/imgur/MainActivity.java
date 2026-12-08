package com.bumptech.glide.samples.imgur;

import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.bumptech.glide.samples.imgur.api.Image;
import dagger.android.AndroidInjection;
import java.util.Collections;
import java.util.List;
import javax.inject.Inject;
import javax.inject.Named;
import rx.Observable;
import rx.Observer;
import rx.Subscription;
import rx.android.schedulers.AndroidSchedulers;
import rx.schedulers.Schedulers;

/** Displays images and GIFs from Imgur in a scrollable list of cards. */
public final class MainActivity extends AppCompatActivity {

  private static final String TAG = "ImgurMainActivity";

  @Inject
  @Named("hotViralImages")
  Observable<List<Image>> fetchImagesObservable;

  private RecyclerView recyclerView;
  private View errorView;
  @VisibleForTesting ImgurImageAdapter adapter;
  @VisibleForTesting @Nullable Subscription subscription;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    AndroidInjection.inject(this);
    super.onCreate(savedInstanceState);
    setContentView(R.layout.activity_main);
    recyclerView = findViewById(R.id.recycler_view);
    errorView = findViewById(R.id.error_view);
    View retryButton = findViewById(R.id.retry_button);
    retryButton.setOnClickListener(v -> loadImages());

    recyclerView.setHasFixedSize(true);
    LinearLayoutManager layoutManager = new LinearLayoutManager(this);
    recyclerView.setLayoutManager(layoutManager);
    adapter = new ImgurImageAdapter();
    recyclerView.setAdapter(adapter);

    loadImages();
  }

  @Override
  protected void onDestroy() {
    super.onDestroy();
    unsubscribe();
  }

  private void loadImages() {
    unsubscribe();
    errorView.setVisibility(View.GONE);
    recyclerView.setVisibility(View.VISIBLE);
    subscription =
        fetchImagesObservable
            .subscribeOn(Schedulers.newThread())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe(
                new Observer<List<Image>>() {
                  @Override
                  public void onCompleted() {}

                  @Override
                  public void onError(Throwable e) {
                    Log.w(TAG, "Failed to load Imgur images", e);
                    if (adapter.getItemCount() == 0) {
                      recyclerView.setVisibility(View.GONE);
                      errorView.setVisibility(View.VISIBLE);
                    } else {
                      Toast.makeText(
                              MainActivity.this,
                              R.string.error_loading_images,
                              Toast.LENGTH_SHORT)
                          .show();
                    }
                  }

                  @Override
                  public void onNext(List<Image> images) {
                    errorView.setVisibility(View.GONE);
                    recyclerView.setVisibility(View.VISIBLE);
                    adapter.setData(images);
                  }
                });
  }

  private void unsubscribe() {
    if (subscription != null && !subscription.isUnsubscribed()) {
      subscription.unsubscribe();
    }
    subscription = null;
  }

  @VisibleForTesting
  @Nullable
  static String sanitizeImageUrl(@Nullable String url) {
    if (url != null && url.regionMatches(true, 0, "http://", 0, 7)) {
      int hostEnd = findHostEnd(url, 7);
      String host = url.substring(7, hostEnd);
      if (host.equalsIgnoreCase("imgur.com")
          || host.length() > 10
              && host.regionMatches(true, host.length() - 10, ".imgur.com", 0, 10)) {
        return "https://" + url.substring(7);
      }
    }
    return url;
  }

  private static int findHostEnd(String url, int start) {
    int length = url.length();
    for (int i = start; i < length; i++) {
      char ch = url.charAt(i);
      if (ch == '/' || ch == '?' || ch == '#' || ch == ':') {
        return i;
      }
    }
    return length;
  }

  @VisibleForTesting
  static final class ImgurImageAdapter
      extends RecyclerView.Adapter<ImgurImageAdapter.ViewHolder> {

    private List<Image> images = Collections.emptyList();

    public void setData(@Nullable List<Image> images) {
      this.images = images != null ? images : Collections.emptyList();
      notifyDataSetChanged();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
      return new ViewHolder(
          LayoutInflater.from(parent.getContext()).inflate(R.layout.image_card, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
      Image image = images.get(position);
      if (image == null) {
        holder.title.setText(null);
        ImgurGlide.with(holder.imageView).clear(holder.imageView);
        return;
      }
      holder.title.setText(TextUtils.isEmpty(image.title) ? image.description : image.title);
      ImgurGlide.with(holder.imageView).load(sanitizeImageUrl(image.link)).into(holder.imageView);
    }

    @Override
    public int getItemCount() {
      return images.size();
    }

    static final class ViewHolder extends RecyclerView.ViewHolder {

      private final ImageView imageView;
      private final TextView title;

      ViewHolder(View itemView) {
        super(itemView);
        imageView = itemView.findViewById(R.id.image);
        title = itemView.findViewById(R.id.title);
      }
    }
  }
}
