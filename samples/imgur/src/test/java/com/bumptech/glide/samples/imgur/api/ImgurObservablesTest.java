package com.bumptech.glide.samples.imgur.api;

import static com.google.common.truth.Truth.assertThat;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;
import rx.Observable;
import rx.observers.TestSubscriber;

/** Unit tests for {@link ImgurObservables}. */
@RunWith(JUnit4.class)
public final class ImgurObservablesTest {

  @Test
  public void getHotViralImages_whenInitialFetchFails_doesNotCacheErrorAndSucceedsOnRetry() {
    AtomicInteger page0Calls = new AtomicInteger();
    AtomicInteger page1Calls = new AtomicInteger();
    ImgurService service =
        new FakeImgurService() {
          @Override
          public Observable<Gallery> getHotViral(int page) {
            if (page == 0) {
              int attempt = page0Calls.incrementAndGet();
              if (attempt == 1) {
                return Observable.error(new IOException("offline"));
              }
              return Observable.just(gallery(image("p0", false)));
            }
            if (page == 1) {
              page1Calls.incrementAndGet();
              return Observable.just(gallery(image("p1", false)));
            }
            return Observable.just(emptyGallery());
          }
        };

    Observable<List<Image>> observable = new ImgurObservables(service).getHotViralImages(3);

    TestSubscriber<List<Image>> firstAttempt = TestSubscriber.create();
    observable.subscribe(firstAttempt);
    firstAttempt.assertError(IOException.class);
    assertThat(page0Calls.get()).isEqualTo(1);
    assertThat(page1Calls.get()).isEqualTo(0);

    TestSubscriber<List<Image>> retryAttempt = TestSubscriber.create();
    observable.subscribe(retryAttempt);
    retryAttempt.assertNoErrors();
    retryAttempt.assertCompleted();
    List<List<Image>> emissions = retryAttempt.getOnNextEvents();
    assertThat(emissions).hasSize(2);
    assertThat(idsOf(emissions.get(1))).containsExactly("p0", "p1").inOrder();
    assertThat(page0Calls.get()).isEqualTo(2);
    assertThat(page1Calls.get()).isEqualTo(1);

    // Subsequent subscription after success hits the completed cache without new service calls.
    TestSubscriber<List<Image>> cachedAttempt = TestSubscriber.create();
    observable.subscribe(cachedAttempt);
    cachedAttempt.assertNoErrors();
    cachedAttempt.assertCompleted();
    assertThat(cachedAttempt.getOnNextEvents()).hasSize(1);
    assertThat(idsOf(cachedAttempt.getOnNextEvents().get(0)))
        .containsExactly("p0", "p1")
        .inOrder();
    assertThat(page0Calls.get()).isEqualTo(2);
    assertThat(page1Calls.get()).isEqualTo(1);
  }

  @Test
  public void getHotViralImages_whenLaterPageFails_doesNotCachePartialResult() {
    AtomicInteger page0Calls = new AtomicInteger();
    AtomicInteger page1Calls = new AtomicInteger();
    ImgurService service =
        new FakeImgurService() {
          @Override
          public Observable<Gallery> getHotViral(int page) {
            if (page == 0) {
              page0Calls.incrementAndGet();
              return Observable.just(gallery(image("p0", false)));
            }
            if (page == 1) {
              int attempt = page1Calls.incrementAndGet();
              if (attempt == 1) {
                return Observable.error(new IOException("rate limited"));
              }
              return Observable.just(gallery(image("p1", false)));
            }
            return Observable.just(emptyGallery());
          }
        };

    Observable<List<Image>> observable = new ImgurObservables(service).getHotViralImages(3);

    TestSubscriber<List<Image>> firstAttempt = TestSubscriber.create();
    observable.subscribe(firstAttempt);
    firstAttempt.assertError(IOException.class);
    assertThat(firstAttempt.getOnNextEvents()).hasSize(1);

    TestSubscriber<List<Image>> retryAttempt = TestSubscriber.create();
    observable.subscribe(retryAttempt);
    retryAttempt.assertNoErrors();
    retryAttempt.assertCompleted();
    assertThat(idsOf(retryAttempt.getOnNextEvents().get(1)))
        .containsExactly("p0", "p1")
        .inOrder();
    assertThat(page0Calls.get()).isEqualTo(2);
    assertThat(page1Calls.get()).isEqualTo(2);
  }

  @Test
  public void getHotViralImages_whenGalleryOrDataIsNull_completesWithoutNpe() {
    AtomicInteger page2Calls = new AtomicInteger();
    ImgurService service =
        new FakeImgurService() {
          @Override
          public Observable<Gallery> getHotViral(int page) {
            if (page == 0) {
              return Observable.just(null);
            }
            page2Calls.incrementAndGet();
            return Observable.just(gallery(image("never", false)));
          }
        };

    TestSubscriber<List<Image>> nullGallerySubscriber = TestSubscriber.create();
    new ImgurObservables(service).getHotViralImages(3).subscribe(nullGallerySubscriber);
    nullGallerySubscriber.assertNoErrors();
    nullGallerySubscriber.assertCompleted();
    nullGallerySubscriber.assertNoValues();
    assertThat(page2Calls.get()).isEqualTo(0);

    ImgurService nullDataService =
        new FakeImgurService() {
          @Override
          public Observable<Gallery> getHotViral(int page) {
            if (page == 0) {
              return Observable.just(gallery(image("p0", false)));
            }
            if (page == 1) {
              return Observable.just(new Gallery()); // gallery.data is null
            }
            page2Calls.incrementAndGet();
            return Observable.just(gallery(image("never", false)));
          }
        };

    TestSubscriber<List<Image>> nullDataSubscriber = TestSubscriber.create();
    new ImgurObservables(nullDataService).getHotViralImages(4).subscribe(nullDataSubscriber);
    nullDataSubscriber.assertNoErrors();
    nullDataSubscriber.assertCompleted();
    assertThat(nullDataSubscriber.getOnNextEvents()).hasSize(1);
    assertThat(idsOf(nullDataSubscriber.getOnNextEvents().get(0))).containsExactly("p0");
    assertThat(page2Calls.get()).isEqualTo(0);
  }

  @Test
  public void getHotViralImages_whenMiddlePageHasOnlyAlbums_preservesOrderAndRemainingPages() {
    ImgurService service =
        new FakeImgurService() {
          @Override
          public Observable<Gallery> getHotViral(int page) {
            if (page == 0) {
              return Observable.just(
                  galleryFromUnmodifiable(
                      Arrays.asList(image("p0_a", false), image("p0_album", true))));
            }
            if (page == 1) {
              // All-album page with unmodifiable list: must NOT terminate pagination or throw UOE.
              return Observable.just(
                  galleryFromUnmodifiable(
                      Arrays.asList(image("p1_album1", true), image("p1_album2", true))));
            }
            if (page == 2) {
              return Observable.just(
                  galleryFromUnmodifiable(
                      Arrays.asList(null, image("p2_album", true), image("p2_b", false))));
            }
            return Observable.just(emptyGallery());
          }
        };

    TestSubscriber<List<Image>> subscriber = TestSubscriber.create();
    new ImgurObservables(service).getHotViralImages(5).subscribe(subscriber);

    subscriber.assertNoErrors();
    subscriber.assertCompleted();
    List<List<Image>> emissions = subscriber.getOnNextEvents();
    assertThat(emissions).hasSize(2);
    assertThat(idsOf(emissions.get(0))).containsExactly("p0_a");
    assertThat(idsOf(emissions.get(1))).containsExactly("p0_a", "p2_b").inOrder();
  }

  @Test
  public void getHotViralImages_withBackpressure_respectsDemandAcrossAlbumOnlyPages() {
    ImgurService service =
        new FakeImgurService() {
          @Override
          public Observable<Gallery> getHotViral(int page) {
            if (page == 0) {
              return Observable.just(gallery(image("p0", false)));
            }
            if (page == 1) {
              return Observable.just(gallery(image("p1_album", true)));
            }
            if (page == 2) {
              return Observable.just(gallery(image("p2", false)));
            }
            return Observable.just(emptyGallery());
          }
        };

    TestSubscriber<List<Image>> subscriber = TestSubscriber.create(0);
    new ImgurObservables(service).getHotViralImages(3).subscribe(subscriber);

    subscriber.assertNoValues();
    subscriber.requestMore(1);
    subscriber.assertValueCount(1);
    assertThat(idsOf(subscriber.getOnNextEvents().get(0))).containsExactly("p0");

    subscriber.requestMore(1);
    subscriber.assertValueCount(2);
    subscriber.assertCompleted();
    assertThat(idsOf(subscriber.getOnNextEvents().get(1))).containsExactly("p0", "p2").inOrder();
  }

  @Test
  public void getHotViralImages_whenTakeUnsubscribesEarly_doesNotCachePartialList() {
    AtomicInteger calls = new AtomicInteger();
    ImgurService service =
        new FakeImgurService() {
          @Override
          public Observable<Gallery> getHotViral(int page) {
            calls.incrementAndGet();
            return Observable.just(gallery(image("p" + page, false)));
          }
        };

    Observable<List<Image>> observable = new ImgurObservables(service).getHotViralImages(3);

    TestSubscriber<List<Image>> partial = TestSubscriber.create();
    observable.take(1).subscribe(partial);
    partial.assertCompleted();
    partial.assertValueCount(1);
    assertThat(idsOf(partial.getOnNextEvents().get(0))).containsExactly("p0");

    TestSubscriber<List<Image>> full = TestSubscriber.create();
    observable.subscribe(full);
    full.assertCompleted();
    full.assertValueCount(3);
    assertThat(idsOf(full.getOnNextEvents().get(2)))
        .containsExactly("p0", "p1", "p2")
        .inOrder();
    assertThat(calls.get()).isEqualTo(4);
  }

  @Test
  public void getHotViralImages_whenMaxPagesNonPositive_returnsEmptyWithoutCallingService() {
    AtomicInteger calls = new AtomicInteger();
    ImgurService service =
        new FakeImgurService() {
          @Override
          public Observable<Gallery> getHotViral(int page) {
            calls.incrementAndGet();
            return Observable.just(emptyGallery());
          }
        };

    TestSubscriber<List<Image>> zero = TestSubscriber.create();
    new ImgurObservables(service).getHotViralImages(0).subscribe(zero);
    zero.assertCompleted();
    zero.assertNoValues();

    TestSubscriber<List<Image>> negative = TestSubscriber.create();
    new ImgurObservables(service).getHotViralImages(-2).subscribe(negative);
    negative.assertCompleted();
    negative.assertNoValues();

    assertThat(calls.get()).isEqualTo(0);
  }

  private static Gallery gallery(Image... images) {
    Gallery gallery = new Gallery();
    gallery.data = new ArrayList<>(Arrays.asList(images));
    return gallery;
  }

  private static Gallery galleryFromUnmodifiable(List<Image> images) {
    Gallery gallery = new Gallery();
    gallery.data = Collections.unmodifiableList(images);
    return gallery;
  }

  private static Gallery emptyGallery() {
    Gallery gallery = new Gallery();
    gallery.data = Collections.emptyList();
    return gallery;
  }

  private static Image image(String title, boolean isAlbum) {
    Image image = new Image();
    image.title = title;
    image.link = "https://i.imgur.com/" + title + ".jpg";
    image.is_album = isAlbum;
    return image;
  }

  private static List<String> idsOf(List<Image> images) {
    List<String> titles = new ArrayList<>(images.size());
    for (Image image : images) {
      titles.add(image.title);
    }
    return titles;
  }

  private abstract static class FakeImgurService implements ImgurService {
    @Override
    public Observable<Gallery> getHot(Sort sort, int page) {
      throw new AssertionError("Unexpected getHot call");
    }

    @Override
    public Observable<Gallery> getGallery(Section section, Sort sort, int page) {
      throw new AssertionError("Unexpected getGallery call");
    }
  }
}
