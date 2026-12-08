package com.bumptech.glide.samples.svg;

import static com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions.withCrossFade;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.graphics.drawable.PictureDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import com.bumptech.glide.RequestBuilder;
import java.lang.ref.WeakReference;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Displays an SVG image loaded from an android raw resource. */
public class MainActivity extends Activity {
  private static final String TAG = "SVGActivity";
  static final String NET_SVG_URL =
      "https://www.clker.com/cliparts/u/Z/2/b/a/6/android-toy-h.svg";
  private static final ExecutorService DEFAULT_DISK_CACHE_CLEAR_EXECUTOR =
      Executors.newSingleThreadExecutor(
          runnable -> {
            Thread thread = new Thread(runnable, "svg-disk-cache-clear");
            thread.setDaemon(true);
            return thread;
          });

  private final Handler mainHandler = new Handler(Looper.getMainLooper());
  private Executor diskCacheClearExecutor = DEFAULT_DISK_CACHE_CLEAR_EXECUTOR;
  private ImageView imageViewRes;
  private ImageView imageViewNet;
  private TextView scaleTypeButton;
  private RequestBuilder<PictureDrawable> requestBuilder;
  private Uri resUri;
  private Uri netUri;
  private int clearGeneration;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    setContentView(R.layout.activity_main);

    imageViewRes = (ImageView) findViewById(R.id.svg_image_view1);
    imageViewNet = (ImageView) findViewById(R.id.svg_image_view2);
    scaleTypeButton = (TextView) findViewById(R.id.button);

    resUri =
        Uri.parse(
            ContentResolver.SCHEME_ANDROID_RESOURCE
                + "://"
                + getPackageName()
                + "/"
                + R.raw.android_toy_h);
    netUri = Uri.parse(NET_SVG_URL);

    requestBuilder =
        GlideApp.with(this)
            .as(PictureDrawable.class)
            .placeholder(R.drawable.image_loading)
            .error(R.drawable.image_error)
            .transition(withCrossFade())
            .listener(new SvgSoftwareLayerSetter());
  }

  @Override
  protected void onStart() {
    super.onStart();
    reload();
  }

  @Override
  protected void onDestroy() {
    super.onDestroy();
    clearGeneration++;
    mainHandler.removeCallbacksAndMessages(null);
  }

  public void clearCache(View v) {
    Log.w(TAG, "clearing cache");
    if (isFinishing() || isDestroyed()) {
      return;
    }
    GlideRequests glideRequests = GlideApp.with(this);
    glideRequests.clear(imageViewRes);
    glideRequests.clear(imageViewNet);
    GlideApp.get(this).clearMemory();

    final int generation = ++clearGeneration;
    final Context appContext = getApplicationContext();
    final WeakReference<MainActivity> activityRef = new WeakReference<>(this);
    diskCacheClearExecutor.execute(
        () -> {
          GlideApp.get(appContext).clearDiskCache();
          mainHandler.post(
              () -> {
                MainActivity activity = activityRef.get();
                if (activity == null
                    || activity.isFinishing()
                    || activity.isDestroyed()
                    || activity.clearGeneration != generation) {
                  return;
                }
                activity.reload();
              });
        });
  }

  @VisibleForTesting
  void setDiskCacheClearExecutorForTest(@NonNull Executor executor) {
    this.diskCacheClearExecutor = executor;
  }

  @VisibleForTesting
  static Executor getDefaultDiskCacheClearExecutorForTest() {
    return DEFAULT_DISK_CACHE_CLEAR_EXECUTOR;
  }

  public void cycleScaleType(View v) {
    ImageView.ScaleType curr = imageViewRes.getScaleType();
    Log.w(TAG, "cycle: current=" + curr);
    ImageView.ScaleType[] all = ImageView.ScaleType.values();
    int nextOrdinal = (curr.ordinal() + 1) % all.length;
    ImageView.ScaleType next = all[nextOrdinal];
    Log.w(TAG, "cycle: next=" + next);
    imageViewRes.setScaleType(next);
    imageViewNet.setScaleType(next);
    reload();
  }

  private void reload() {
    if (isFinishing() || isDestroyed()) {
      return;
    }
    Log.w(TAG, "reloading");
    scaleTypeButton.setText(getString(R.string.scaleType, imageViewRes.getScaleType()));
    loadRes();
    loadNet();
  }

  private void loadRes() {
    requestBuilder.load(resUri).into(imageViewRes);
  }

  private void loadNet() {
    requestBuilder.load(netUri).into(imageViewNet);
  }
}
