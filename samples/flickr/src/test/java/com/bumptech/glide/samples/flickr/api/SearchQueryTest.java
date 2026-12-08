package com.bumptech.glide.samples.flickr.api;

import static com.google.common.truth.Truth.assertThat;

import android.os.Parcel;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Unit tests for {@link SearchQuery} Parcelable serialization, equality, and hashCode. */
@RunWith(RobolectricTestRunner.class)
public final class SearchQueryTest {

  @Before
  public void setUp() {
    Api.setApiKey("test-query-key");
  }

  @After
  public void tearDown() {
    Api.resetApiKeyForTest();
  }

  @Test
  public void parcelRoundTrip_preservesRequireSafeOverQualityAndQueryString() {
    SearchQuery safeQuery = new SearchQuery("airplane").requireSafeOverQuality();
    SearchQuery restoredSafe = roundTripParcel(safeQuery);
    assertThat(restoredSafe.isSafeOverQualityRequired()).isTrue();
    assertThat(restoredSafe.getDescription()).isEqualTo("airplane");
    assertThat(restoredSafe.getUrl()).contains("&is_commons=1");
    assertThat(restoredSafe).isEqualTo(safeQuery);
    assertThat(restoredSafe.hashCode()).isEqualTo(safeQuery.hashCode());

    SearchQuery standardQuery = new SearchQuery("airplane");
    SearchQuery restoredStandard = roundTripParcel(standardQuery);
    assertThat(restoredStandard.isSafeOverQualityRequired()).isFalse();
    assertThat(restoredStandard.getDescription()).isEqualTo("airplane");
    assertThat(restoredStandard.getUrl()).doesNotContain("&is_commons=1");
    assertThat(restoredStandard).isEqualTo(standardQuery);
    assertThat(restoredStandard).isNotEqualTo(restoredSafe);

    SearchQuery nullTextSafe = new SearchQuery(null).requireSafeOverQuality();
    SearchQuery restoredNullSafe = roundTripParcel(nullTextSafe);
    assertThat(restoredNullSafe.isSafeOverQualityRequired()).isTrue();
    assertThat(restoredNullSafe.getDescription()).isNull();
    assertThat(restoredNullSafe).isEqualTo(nullTextSafe);
  }

  @Test
  public void equalsAndHashCode_differentiateSafeModeAndHandleNullQueryString() {
    SearchQuery safe = new SearchQuery("airplane").requireSafeOverQuality();
    SearchQuery safeCopy = new SearchQuery("airplane").requireSafeOverQuality();
    SearchQuery unsafe = new SearchQuery("airplane");

    assertThat(safe).isEqualTo(safe);
    assertThat(safe).isEqualTo(safeCopy);
    assertThat(safe.hashCode()).isEqualTo(safeCopy.hashCode());
    assertThat(safe).isNotEqualTo(unsafe);
    assertThat(unsafe).isNotEqualTo(safe);
    assertThat(safe.hashCode()).isNotEqualTo(unsafe.hashCode());
    assertThat(safe.equals(null)).isFalse();
    assertThat(safe.equals("airplane")).isFalse();

    SearchQuery nullA = new SearchQuery(null);
    SearchQuery nullB = new SearchQuery(null);
    SearchQuery nullSafe = new SearchQuery(null).requireSafeOverQuality();
    assertThat(nullA).isEqualTo(nullB);
    assertThat(nullA.hashCode()).isEqualTo(nullB.hashCode());
    assertThat(nullA).isNotEqualTo(nullSafe);
    assertThat(nullA).isNotEqualTo(unsafe);
    assertThat(unsafe).isNotEqualTo(nullA);
  }

  private static SearchQuery roundTripParcel(SearchQuery original) {
    Parcel parcel = Parcel.obtain();
    try {
      original.writeToParcel(parcel, 0);
      parcel.setDataPosition(0);
      return SearchQuery.CREATOR.createFromParcel(parcel);
    } finally {
      parcel.recycle();
    }
  }
}
