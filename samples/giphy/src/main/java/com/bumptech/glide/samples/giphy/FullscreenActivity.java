package com.bumptech.glide.samples.giphy;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.RequestBuilder;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.load.resource.gif.GifDrawable;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.target.Target;

/** An {@link android.app.Activity} for displaying full size original GIFs. */
public class FullscreenActivity extends Activity {
  private static final String EXTRA_RESULT_JSON = "result_json";
  private GifDrawable gifDrawable;

  public static Intent getIntent(Context context, @Nullable Api.GifResult result) {
    Intent intent = new Intent(context, FullscreenActivity.class);
    String resultJson = Api.toJson(result);
    if (resultJson != null) {
      intent.putExtra(EXTRA_RESULT_JSON, resultJson);
    }
    return intent;
  }

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);

    Intent intent = getIntent();
    String resultJson = intent != null ? intent.getStringExtra(EXTRA_RESULT_JSON) : null;
    final Api.GifResult result = Api.parseGifResult(resultJson);
    final String gifUrl = Api.getOriginalOrFallbackUrl(result);
    if (result == null || gifUrl == null) {
      finish();
      return;
    }

    setContentView(R.layout.fullscreen_activity);

    ImageView gifView = findViewById(R.id.fullscreen_gif);

    gifView.setOnClickListener(
        new View.OnClickListener() {
          @Override
          public void onClick(View view) {
            ClipboardManager clipboard =
                (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard != null) {
              ClipData clip = ClipData.newPlainText("giphy_url", gifUrl);
              clipboard.setPrimaryClip(clip);
            }

            if (gifDrawable != null) {
              if (gifDrawable.isRunning()) {
                gifDrawable.stop();
              } else {
                gifDrawable.start();
              }
            }
          }
        });

    RequestBuilder<Drawable> thumbnailRequest =
        GlideApp.with(this).load(result).decode(Bitmap.class);

    GlideApp.with(this)
        .load(gifUrl)
        .thumbnail(thumbnailRequest)
        .listener(
            new RequestListener<Drawable>() {
              @Override
              public boolean onLoadFailed(
                  @Nullable GlideException e,
                  @Nullable Object model,
                  @NonNull Target<Drawable> target,
                  boolean isFirstResource) {
                return false;
              }

              @Override
              public boolean onResourceReady(
                  @NonNull Drawable resource,
                  @NonNull Object model,
                  @NonNull Target<Drawable> target,
                  @NonNull DataSource dataSource,
                  boolean isFirstResource) {
                if (resource instanceof GifDrawable) {
                  gifDrawable = (GifDrawable) resource;
                } else {
                  gifDrawable = null;
                }
                return false;
              }
            })
        .into(gifView);
  }
}
