package com.bumptech.glide.samples.imgur.api;

import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.RandomAccess;
import rx.Observable;
import rx.Producer;
import rx.Subscriber;
import rx.functions.Func1;
import rx.plugins.RxJavaHooks;

/** Observables for retrieving metadata from Imgur's API. */
final class ImgurObservables {

  private final ImgurService imgurService;

  ImgurObservables(ImgurService imgurService) {
    this.imgurService = imgurService;
  }

  Observable<List<Image>> getHotViralImages(@SuppressWarnings("SameParameterValue") int maxPages) {
    if (maxPages <= 0) {
      return Observable.empty();
    }
    final Observable<Gallery> pages =
        Observable.range(0, maxPages)
            .concatMap(
                new Func1<Integer, Observable<Gallery>>() {
                  @Override
                  public Observable<Gallery> call(Integer page) {
                    return imgurService.getHotViral(page);
                  }
                });
    final SuccessCache cache = new SuccessCache();
    return Observable.unsafeCreate(
        new Observable.OnSubscribe<List<Image>>() {
          @Override
          public void call(Subscriber<? super List<Image>> child) {
            if (child.isUnsubscribed()) {
              return;
            }
            List<Image> cached = cache.value;
            if (cached != null) {
              Observable.just(cached).unsafeSubscribe(child);
              return;
            }
            GalleryAccumulatorSubscriber upstream =
                new GalleryAccumulatorSubscriber(child, cache);
            child.add(upstream);
            pages.unsafeSubscribe(upstream);
          }
        });
  }

  /**
   * Appends non-null, non-album images from {@code data} to {@code existing} without mutating
   * either input list. Returns {@code existing} unchanged if {@code data} contributes no entries.
   */
  @Nullable
  static List<Image> appendNonAlbumImages(@Nullable List<Image> existing, List<Image> data) {
    int size = data.size();
    List<Image> result = null;
    if (data instanceof RandomAccess) {
      for (int i = 0; i < size; i++) {
        Image image = data.get(i);
        if (image != null && !image.is_album) {
          result = addKeepingExisting(result, existing, image, size - i);
        }
      }
    } else {
      for (Image image : data) {
        if (image != null && !image.is_album) {
          result = addKeepingExisting(result, existing, image, size);
        }
      }
    }
    return result != null ? result : existing;
  }

  private static List<Image> addKeepingExisting(
      @Nullable List<Image> result,
      @Nullable List<Image> existing,
      Image image,
      int remainingCapacity) {
    if (result == null) {
      int existingSize = existing != null ? existing.size() : 0;
      result = new ArrayList<>(existingSize + remainingCapacity);
      if (existing != null) {
        result.addAll(existing);
      }
    }
    result.add(image);
    return result;
  }

  private static final class SuccessCache {
    volatile List<Image> value;

    void storeIfNonEmpty(@Nullable List<Image> images) {
      if (images != null && !images.isEmpty()) {
        value = Collections.unmodifiableList(images);
      }
    }
  }

  private static final class GalleryAccumulatorSubscriber extends Subscriber<Gallery> {
    private final Subscriber<? super List<Image>> child;
    private final SuccessCache cache;
    @Nullable private List<Image> accumulated;
    private boolean done;

    GalleryAccumulatorSubscriber(Subscriber<? super List<Image>> child, SuccessCache cache) {
      this.child = child;
      this.cache = cache;
      request(0);
    }

    @Override
    public void setProducer(Producer producer) {
      super.setProducer(producer);
      child.setProducer(producer);
    }

    @Override
    public void onNext(@Nullable Gallery gallery) {
      if (done || child.isUnsubscribed()) {
        return;
      }
      if (gallery == null || gallery.data == null || gallery.data.isEmpty()) {
        done = true;
        cache.storeIfNonEmpty(accumulated);
        child.onCompleted();
        unsubscribe();
        return;
      }
      List<Image> nextAccumulated = appendNonAlbumImages(accumulated, gallery.data);
      if (nextAccumulated == accumulated) {
        // Page had only albums/nulls; request another page so downstream demand stays satisfied.
        request(1);
        return;
      }
      accumulated = nextAccumulated;
      child.onNext(nextAccumulated);
    }

    @Override
    public void onError(Throwable e) {
      if (done) {
        RxJavaHooks.onError(e);
        return;
      }
      done = true;
      if (!child.isUnsubscribed()) {
        child.onError(e);
      }
    }

    @Override
    public void onCompleted() {
      if (done || child.isUnsubscribed()) {
        return;
      }
      done = true;
      cache.storeIfNonEmpty(accumulated);
      child.onCompleted();
    }
  }
}
