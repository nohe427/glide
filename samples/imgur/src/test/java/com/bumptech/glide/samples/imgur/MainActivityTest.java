package com.bumptech.glide.samples.imgur;

import static com.google.common.truth.Truth.assertThat;

import android.app.Application;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.samples.imgur.api.Image;
import dagger.android.AndroidInjector;
import dagger.android.HasAndroidInjector;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;
import rx.Observable;
import rx.Subscription;
import rx.plugins.RxJavaHooks;
import rx.schedulers.Schedulers;
import rx.subjects.PublishSubject;

/** Robolectric unit tests for {@link MainActivity} RxJava subscription lifecycle. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = MainActivityTest.TestImgurApplication.class)
public final class MainActivityTest {

  @Before
  public void setUp() {
    RxJavaHooks.setOnNewThreadScheduler(scheduler -> Schedulers.immediate());
  }

  @After
  public void tearDown() {
    RxJavaHooks.reset();
  }

  @Test
  public void onDestroy_unsubscribesActiveSubscriptionAndIgnoresLaterEmissions() {
    PublishSubject<List<Image>> subject = PublishSubject.create();
    AtomicInteger unsubscribeCount = new AtomicInteger();
    Observable<List<Image>> observable = subject.doOnUnsubscribe(unsubscribeCount::incrementAndGet);
    ApplicationProvider.<TestImgurApplication>getApplicationContext()
        .setFetchImagesObservable(observable);

    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).create();
    MainActivity activity = controller.get();
    RecyclerView recyclerView = activity.findViewById(R.id.recycler_view);

    assertThat(subject.hasObservers()).isTrue();
    Subscription retainedSubscription = activity.subscription;
    assertThat(retainedSubscription).isNotNull();
    assertThat(retainedSubscription.isUnsubscribed()).isFalse();

    subject.onNext(Collections.singletonList(createImage("first")));
    ShadowLooper.idleMainLooper();
    assertThat(recyclerView.getAdapter()).isNotNull();
    assertThat(recyclerView.getAdapter().getItemCount()).isEqualTo(1);

    controller.destroy();

    assertThat(retainedSubscription.isUnsubscribed()).isTrue();
    assertThat(activity.subscription).isNull();
    assertThat(subject.hasObservers()).isFalse();
    assertThat(unsubscribeCount.get()).isEqualTo(1);

    subject.onNext(Arrays.asList(createImage("first"), createImage("second")));
    ShadowLooper.idleMainLooper();
    assertThat(recyclerView.getAdapter().getItemCount()).isEqualTo(1);
  }

  @Test
  public void onDestroy_whenObservableAlreadyCompleted_completesWithoutExtraUnsubscribe() {
    PublishSubject<List<Image>> subject = PublishSubject.create();
    AtomicInteger unsubscribeCount = new AtomicInteger();
    Observable<List<Image>> observable = subject.doOnUnsubscribe(unsubscribeCount::incrementAndGet);
    ApplicationProvider.<TestImgurApplication>getApplicationContext()
        .setFetchImagesObservable(observable);

    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).create();
    MainActivity activity = controller.get();

    subject.onCompleted();
    ShadowLooper.idleMainLooper();

    assertThat(activity.subscription).isNotNull();
    assertThat(activity.subscription.isUnsubscribed()).isTrue();
    assertThat(unsubscribeCount.get()).isEqualTo(1);

    controller.destroy();

    assertThat(activity.subscription).isNull();
    assertThat(unsubscribeCount.get()).isEqualTo(1);
  }

  @Test
  public void onDestroy_whenSubscriptionAlreadyUnsubscribed_doesNotCallUnsubscribeAgain() {
    ApplicationProvider.<TestImgurApplication>getApplicationContext()
        .setFetchImagesObservable(PublishSubject.create());

    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).create();
    MainActivity activity = controller.get();
    assertThat(activity.subscription).isNotNull();
    activity.subscription.unsubscribe();

    AtomicInteger extraUnsubscribeCalls = new AtomicInteger();
    activity.subscription =
        new Subscription() {
          @Override
          public void unsubscribe() {
            extraUnsubscribeCalls.incrementAndGet();
          }

          @Override
          public boolean isUnsubscribed() {
            return true;
          }
        };

    controller.destroy();

    assertThat(extraUnsubscribeCalls.get()).isEqualTo(0);
    assertThat(activity.subscription).isNull();
  }

  @Test
  public void onDestroy_whenSubscriptionIsNull_completesWithoutError() {
    ApplicationProvider.<TestImgurApplication>getApplicationContext()
        .setFetchImagesObservable(PublishSubject.create());

    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).create();
    MainActivity activity = controller.get();
    assertThat(activity.subscription).isNotNull();
    activity.subscription.unsubscribe();
    activity.subscription = null;

    controller.destroy();

    assertThat(activity.subscription).isNull();
  }

  private static Image createImage(String title) {
    Image image = new Image();
    image.title = title;
    image.link = "https://example.com/" + title + ".jpg";
    return image;
  }

  /** Test application providing a controllable observable for {@link MainActivity}. */
  public static final class TestImgurApplication extends Application
      implements HasAndroidInjector {
    private Observable<List<Image>> fetchImagesObservable = Observable.empty();

    void setFetchImagesObservable(Observable<List<Image>> fetchImagesObservable) {
      this.fetchImagesObservable = fetchImagesObservable;
    }

    @Override
    public AndroidInjector<Object> androidInjector() {
      return instance -> {
        if (instance instanceof MainActivity) {
          ((MainActivity) instance).fetchImagesObservable = fetchImagesObservable;
        }
      };
    }
  }
}
