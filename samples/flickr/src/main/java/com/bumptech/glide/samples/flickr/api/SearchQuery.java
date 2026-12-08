package com.bumptech.glide.samples.flickr.api;

import android.os.Parcel;
import java.util.Objects;

/** Wraps a search query string. */
public final class SearchQuery implements Query {
  public static final Creator<SearchQuery> CREATOR =
      new Creator<SearchQuery>() {
        @Override
        public SearchQuery createFromParcel(Parcel source) {
          return new SearchQuery(source);
        }

        @Override
        public SearchQuery[] newArray(int size) {
          return new SearchQuery[size];
        }
      };

  private final String queryString;
  private boolean requireSafeOverQuality;

  public SearchQuery(String queryString) {
    this.queryString = queryString;
  }

  /**
   * Requires the search to be as safe as possible, even if it substantially limits the results in a
   * way that might otherwise be unexpected.
   */
  public SearchQuery requireSafeOverQuality() {
    requireSafeOverQuality = true;
    return this;
  }

  public boolean isSafeOverQualityRequired() {
    return requireSafeOverQuality;
  }

  private SearchQuery(Parcel in) {
    queryString = in.readString();
    requireSafeOverQuality = in.readByte() != 0;
  }

  @Override
  public void writeToParcel(Parcel dest, int flags) {
    dest.writeString(queryString);
    dest.writeByte((byte) (requireSafeOverQuality ? 1 : 0));
  }

  @Override
  public int describeContents() {
    return 0;
  }

  @Override
  public String getDescription() {
    return queryString;
  }

  @Override
  public String getUrl() {
    return Api.getSearchUrl(queryString, requireSafeOverQuality);
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof SearchQuery)) {
      return false;
    }
    SearchQuery other = (SearchQuery) o;
    return requireSafeOverQuality == other.requireSafeOverQuality
        && Objects.equals(queryString, other.queryString);
  }

  @Override
  public int hashCode() {
    int result = Objects.hashCode(queryString);
    result = 31 * result + (requireSafeOverQuality ? 1231 : 1237);
    return result;
  }
}
