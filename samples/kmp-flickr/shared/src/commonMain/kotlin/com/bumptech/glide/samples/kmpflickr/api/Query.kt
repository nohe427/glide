package com.bumptech.glide.samples.kmpflickr.api

/** Represents a Flickr photo feed query that returns a list of [FlickrPhoto] items. */
interface Query {
    /** User-facing description of the query shown in status labels. */
    val description: String

    /** Full Flickr REST API endpoint URL used to execute the query. */
    val url: String
}

/** Text search query against Flickr's `flickr.photos.search` endpoint. */
class SearchQuery(val queryString: String, val isSafeOverQualityRequired: Boolean = false) : Query {
    /**
     * Returns an immutable copy restricting results to Flickr Commons (`is_commons=1`) for safe
     * search parity with legacy `:samples:flickr`.
     */
    fun requireSafeOverQuality(): SearchQuery =
        if (isSafeOverQualityRequired) {
            this
        } else {
            SearchQuery(queryString = queryString, isSafeOverQualityRequired = true)
        }

    override val description: String
        get() = queryString

    override val url: String
        get() = FlickrApi.getSearchUrl(queryString, isSafeOverQualityRequired)

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is SearchQuery &&
                queryString == other.queryString &&
                isSafeOverQualityRequired == other.isSafeOverQualityRequired)

    override fun hashCode(): Int {
        var result = queryString.hashCode()
        result = HASH_MULTIPLIER * result + isSafeOverQualityRequired.hashCode()
        return result
    }

    override fun toString(): String =
        "SearchQuery(queryString=$queryString, " +
            "isSafeOverQualityRequired=$isSafeOverQualityRequired)"

    private companion object {
        private const val HASH_MULTIPLIER = 31
    }
}

/** Singleton query targeting Flickr's `flickr.photos.getRecent` endpoint. */
data object RecentQuery : Query {
    /** Returns the singleton [RecentQuery] instance (matching Java `RecentQuery.get()`). */
    fun get(): RecentQuery = this

    override val description: String
        get() = "Recent"

    override val url: String
        get() = FlickrApi.getRecentUrl()
}
