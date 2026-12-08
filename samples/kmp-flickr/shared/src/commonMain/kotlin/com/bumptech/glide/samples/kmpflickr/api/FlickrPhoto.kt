package com.bumptech.glide.samples.kmpflickr.api

/**
 * Pure multiplatform model representing a single photo returned by Flickr's REST API, matching the
 * fields and stable equality semantics of legacy `:samples:flickr`'s `Photo`.
 */
data class FlickrPhoto(
    val id: String,
    val owner: String,
    val title: String = "",
    val server: String,
    val farm: String,
    val secret: String,
) {
    /**
     * Size-independent partial Flickr static photo URL prefix (e.g.
     * `https://farm66.staticflickr.com/65535/12345_abcde_`), excluding the size key and extension.
     */
    val partialUrl: String by
        lazy(LazyThreadSafetyMode.PUBLICATION) { FlickrApi.getCacheableUrl(this) }

    /**
     * Small square thumbnail URL (`_s`, 75px) suitable for progressive thumbnails and preloading.
     */
    val thumbnailUrl: String
        get() = urlForSize(FlickrApi.SQUARE_THUMB_SIZE, FlickrApi.SQUARE_THUMB_SIZE)

    /** Medium preview URL (`_n`, 320px) suitable for list/grid previews. */
    val mediumUrl: String
        get() = urlForSize(FlickrApi.MEDIUM_PREVIEW_SIZE, FlickrApi.MEDIUM_PREVIEW_SIZE)

    /** Full-resolution URL (`_b`, 1024px) suitable for fullscreen detail inspection. */
    val fullUrl: String
        get() = urlForSize(FlickrApi.FULL_RES_SIZE, FlickrApi.FULL_RES_SIZE)

    /** Returns the Flickr photo URL matching target [width] x [height] dimensions. */
    fun urlForSize(width: Int, height: Int): String = FlickrApi.getPhotoUrl(this, width, height)

    /** Returns the Flickr photo URL for an explicit Flickr [sizeKey] (e.g. `"s"`, `"m"`, `"b"`). */
    fun urlForSizeKey(sizeKey: String): String = FlickrApi.getPhotoUrl(this, sizeKey)

    /** Returns larger alternate Flickr URLs after the best match for [width] x [height]. */
    fun alternateUrls(width: Int, height: Int): List<String> =
        FlickrApi.getAlternateUrls(this, width, height)
}

/**
 * Composite LRU cache key pairing a [FlickrPhoto] with a Flickr size suffix key (such as `"s"` or
 * `"b"`), matching `Api.UrlCacheKey` in legacy `:samples:flickr`.
 */
data class UrlCacheKey(val photo: FlickrPhoto, val sizeKey: String)

/**
 * Returns a list containing the first occurrence of each [FlickrPhoto] by [FlickrPhoto.id] in
 * original iteration order, returning [photos] directly without copying when all IDs are unique.
 */
internal fun deduplicatePhotosById(photos: List<FlickrPhoto>): List<FlickrPhoto> {
    var result: List<FlickrPhoto> = photos
    if (photos.size > 1) {
        val seenIds = HashSet<String>(expectedHashSetCapacity(photos.size))
        var firstDuplicateIndex = -1
        for (index in photos.indices) {
            if (!seenIds.add(photos[index].id)) {
                firstDuplicateIndex = index
                break
            }
        }
        if (firstDuplicateIndex >= 0) {
            val deduplicated = ArrayList<FlickrPhoto>(photos.size - 1)
            for (i in 0 until firstDuplicateIndex) {
                deduplicated.add(photos[i])
            }
            for (i in firstDuplicateIndex + 1 until photos.size) {
                val photo = photos[i]
                if (seenIds.add(photo.id)) {
                    deduplicated.add(photo)
                }
            }
            result = deduplicated
        }
    }
    return result
}

private const val HASH_SET_SMALL_THRESHOLD = 3
private const val HASH_SET_NUMERATOR = 4
private const val HASH_SET_DENOMINATOR = 3

internal fun expectedHashSetCapacity(expectedSize: Int): Int =
    if (expectedSize < HASH_SET_SMALL_THRESHOLD) {
        expectedSize + 1
    } else {
        (expectedSize * HASH_SET_NUMERATOR) / HASH_SET_DENOMINATOR + 1
    }
