package com.bumptech.glide.samples.flickr;

import static com.google.common.truth.Truth.assertThat;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.os.Looper;
import androidx.fragment.app.FragmentActivity;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.Glide;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Unit tests for {@link FlickrPhotoGrid} span count calculation and narrow-viewport safety. */
@RunWith(RobolectricTestRunner.class)
public final class FlickrPhotoGridTest {

  private Context appContext;

  @Before
  public void setUp() {
    appContext = ApplicationProvider.getApplicationContext();
    Glide.tearDown();
  }

  @After
  public void tearDown() {
    Glide.with(appContext).onStop();
    Glide.with(appContext).onDestroy();
    shadowOf(Looper.getMainLooper()).idle();
    Glide.tearDown();
  }

  @Test
  public void calculateSpanCount_narrowOrInvalidDimensions_clampsToAtLeastOne() {
    assertThat(FlickrPhotoGrid.calculateSpanCount(100, 110, 5)).isEqualTo(1);
    assertThat(FlickrPhotoGrid.calculateSpanCount(0, 110, 5)).isEqualTo(1);
    assertThat(FlickrPhotoGrid.calculateSpanCount(-50, 110, 5)).isEqualTo(1);
    assertThat(FlickrPhotoGrid.calculateSpanCount(500, 0, 0)).isEqualTo(1);
    assertThat(FlickrPhotoGrid.calculateSpanCount(500, 0, 5)).isEqualTo(1);
    assertThat(FlickrPhotoGrid.calculateSpanCount(500, -10, 5)).isEqualTo(1);
    assertThat(FlickrPhotoGrid.calculateSpanCount(500, Integer.MAX_VALUE, 10)).isEqualTo(1);
    assertThat(FlickrPhotoGrid.calculateSpanCount(500, 100, 5)).isEqualTo(4);
    assertThat(FlickrPhotoGrid.calculateSpanCount(Integer.MAX_VALUE, 1, 0))
        .isEqualTo(Integer.MAX_VALUE);
  }

  @Test
  public void calculateRowCount_handlesSmallAndNonPositiveHeights() {
    assertThat(FlickrPhotoGrid.calculateRowCount(50, 110)).isEqualTo(1);
    assertThat(FlickrPhotoGrid.calculateRowCount(0, 110)).isEqualTo(1);
    assertThat(FlickrPhotoGrid.calculateRowCount(-100, 110)).isEqualTo(1);
    assertThat(FlickrPhotoGrid.calculateRowCount(500, 0)).isEqualTo(1);
    assertThat(FlickrPhotoGrid.calculateRowCount(500, -10)).isEqualTo(1);
    assertThat(FlickrPhotoGrid.calculateRowCount(500, 100)).isEqualTo(5);
  }

  @Test
  @Config(qualifiers = "w80dp-h160dp")
  public void onCreateView_viewportNarrowerThanPhotoCell_doesNotCrashAndUsesSingleSpan() {
    FragmentActivity activity = Robolectric.buildActivity(FragmentActivity.class).setup().get();
    FlickrPhotoGrid grid = FlickrPhotoGrid.newInstance(240, 10, true);

    activity
        .getSupportFragmentManager()
        .beginTransaction()
        .add(android.R.id.content, grid)
        .commitNow();

    GridLayoutManager layoutManager = grid.getLayoutManagerForTest();
    assertThat(layoutManager).isNotNull();
    assertThat(layoutManager.getSpanCount()).isEqualTo(1);
  }

  @Test
  public void onCreateView_zeroPhotoSize_doesNotThrowArithmeticException() {
    FragmentActivity activity = Robolectric.buildActivity(FragmentActivity.class).setup().get();
    FlickrPhotoGrid grid = FlickrPhotoGrid.newInstance(0, 5, false);

    activity
        .getSupportFragmentManager()
        .beginTransaction()
        .add(android.R.id.content, grid)
        .commitNow();

    GridLayoutManager layoutManager = grid.getLayoutManagerForTest();
    assertThat(layoutManager).isNotNull();
    assertThat(layoutManager.getSpanCount()).isEqualTo(1);
  }
}
