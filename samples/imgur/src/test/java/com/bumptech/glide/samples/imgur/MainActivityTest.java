package com.bumptech.glide.samples.imgur;

import static com.google.common.truth.Truth.assertThat;

import android.app.Application;
import android.content.pm.ApplicationInfo;
import android.content.res.XmlResourceParser;
import android.view.View;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.samples.imgur.api.Image;
import dagger.android.AndroidInjector;
import dagger.android.HasAndroidInjector;
import java.io.IOException;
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
import org.robolectric.shadows.ShadowToast;
import org.xmlpull.v1.XmlPullParser;
import rx.Observable;
import rx.Subscription;
import rx.plugins.RxJavaHooks;
import rx.schedulers.Schedulers;
import rx.subjects.PublishSubject;

/** Robolectric unit tests for {@link MainActivity} lifecycle, error/retry UI, and security. */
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

  @Test
  public void onError_whenAdapterEmpty_showsErrorAndRetriesOnClick() {
    AtomicInteger attempts = new AtomicInteger();
    Observable<List<Image>> retryableObservable =
        Observable.defer(
            () -> {
              if (attempts.incrementAndGet() == 1) {
                return Observable.error(new IOException("network unavailable"));
              }
              return Observable.just(Collections.singletonList(createImage("recovered")));
            });
    ApplicationProvider.<TestImgurApplication>getApplicationContext()
        .setFetchImagesObservable(retryableObservable);

    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).create();
    MainActivity activity = controller.get();
    ShadowLooper.idleMainLooper();

    RecyclerView recyclerView = activity.findViewById(R.id.recycler_view);
    View errorView = activity.findViewById(R.id.error_view);
    View retryButton = activity.findViewById(R.id.retry_button);

    assertThat(attempts.get()).isEqualTo(1);
    assertThat(errorView.getVisibility()).isEqualTo(View.VISIBLE);
    assertThat(recyclerView.getVisibility()).isEqualTo(View.GONE);
    assertThat(recyclerView.getAdapter().getItemCount()).isEqualTo(0);

    retryButton.performClick();
    ShadowLooper.idleMainLooper();

    assertThat(attempts.get()).isEqualTo(2);
    assertThat(errorView.getVisibility()).isEqualTo(View.GONE);
    assertThat(recyclerView.getVisibility()).isEqualTo(View.VISIBLE);
    assertThat(recyclerView.getAdapter().getItemCount()).isEqualTo(1);
    controller.destroy();
  }

  @Test
  public void onError_afterPartialDataLoaded_preservesLoadedItemsAndShowsToast() {
    PublishSubject<List<Image>> subject = PublishSubject.create();
    ApplicationProvider.<TestImgurApplication>getApplicationContext()
        .setFetchImagesObservable(subject);

    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).create();
    MainActivity activity = controller.get();

    subject.onNext(Collections.singletonList(createImage("page0")));
    ShadowLooper.idleMainLooper();
    subject.onError(new IOException("page1 timeout"));
    ShadowLooper.idleMainLooper();

    RecyclerView recyclerView = activity.findViewById(R.id.recycler_view);
    View errorView = activity.findViewById(R.id.error_view);

    assertThat(recyclerView.getVisibility()).isEqualTo(View.VISIBLE);
    assertThat(errorView.getVisibility()).isEqualTo(View.GONE);
    assertThat(recyclerView.getAdapter().getItemCount()).isEqualTo(1);
    assertThat(ShadowToast.getTextOfLatestToast())
        .isEqualTo(activity.getString(R.string.error_loading_images));
    controller.destroy();
  }

  @Test
  public void setData_whenNullOrNullEmission_normalizesToEmptyListWithoutNpe() {
    PublishSubject<List<Image>> subject = PublishSubject.create();
    ApplicationProvider.<TestImgurApplication>getApplicationContext()
        .setFetchImagesObservable(subject);

    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).create();
    MainActivity activity = controller.get();

    subject.onNext(Collections.singletonList(createImage("initial")));
    ShadowLooper.idleMainLooper();
    assertThat(activity.adapter.getItemCount()).isEqualTo(1);

    subject.onNext(null);
    ShadowLooper.idleMainLooper();
    assertThat(activity.adapter.getItemCount()).isEqualTo(0);

    activity.adapter.setData(Collections.singletonList(createImage("again")));
    assertThat(activity.adapter.getItemCount()).isEqualTo(1);
    activity.adapter.setData(null);
    assertThat(activity.adapter.getItemCount()).isEqualTo(0);
    controller.destroy();
  }

  @Test
  public void networkSecurityConfig_disallowsCleartextTrafficForImgur() throws Exception {
    Application app = ApplicationProvider.getApplicationContext();
    try (XmlResourceParser parser = app.getResources().getXml(R.xml.network_security_config)) {
      int eventType = parser.getEventType();
      boolean sawBaseConfig = false;
      while (eventType != XmlPullParser.END_DOCUMENT) {
        if (eventType == XmlPullParser.START_TAG) {
          String tagName = parser.getName();
          String cleartextAttr = parser.getAttributeValue(null, "cleartextTrafficPermitted");
          assertThat(cleartextAttr).isNotEqualTo("true");
          if ("base-config".equals(tagName)) {
            sawBaseConfig = true;
            assertThat(cleartextAttr).isEqualTo("false");
          }
        }
        eventType = parser.next();
      }
      assertThat(sawBaseConfig).isTrue();
    }
  }

  @Test
  @Config(sdk = {23, 34})
  public void applicationInfo_disallowsCleartextTrafficOnMinAndTargetSdk() {
    Application app = ApplicationProvider.getApplicationContext();
    assertThat(app.getApplicationInfo().flags & ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC)
        .isEqualTo(0);
  }

  @Test
  public void sanitizeImageUrl_upgradesImgurHttpLinksAndPreservesOthers() {
    assertThat(MainActivity.sanitizeImageUrl(null)).isNull();
    assertThat(MainActivity.sanitizeImageUrl("https://i.imgur.com/abc.jpg"))
        .isEqualTo("https://i.imgur.com/abc.jpg");
    assertThat(MainActivity.sanitizeImageUrl("http://i.imgur.com/abc.jpg"))
        .isEqualTo("https://i.imgur.com/abc.jpg");
    assertThat(MainActivity.sanitizeImageUrl("HTTP://imgur.com/abc.png"))
        .isEqualTo("https://imgur.com/abc.png");
    assertThat(MainActivity.sanitizeImageUrl("http://localhost:8080/test.jpg"))
        .isEqualTo("http://localhost:8080/test.jpg");
    assertThat(MainActivity.sanitizeImageUrl("http://notimgur.com/abc.jpg"))
        .isEqualTo("http://notimgur.com/abc.jpg");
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
