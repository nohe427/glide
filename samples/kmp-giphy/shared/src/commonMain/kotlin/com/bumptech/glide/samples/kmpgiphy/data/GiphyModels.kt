package com.bumptech.glide.samples.kmpgiphy.data

/** Metadata for a single Giphy image rendition (dimensions and URL). */
data class GiphyImage(val url: String, val width: Int, val height: Int)

/** Rendition URL set returned for a single GIF item. */
data class GiphyUrlSet(
    val original: GiphyImage,
    val fixedWidth: GiphyImage,
    val fixedHeight: GiphyImage,
)

/**
 * Model representing an individual GIF entry returned by [GiphyApi].
 *
 * Implements [equals] and [hashCode] solely on [id] and [images] (mirroring legacy `Api.GifResult`)
 * so in-memory caching works reliably when [GiphyResult] is passed directly as a Glide model.
 */
class GiphyResult(
    val id: String,
    val title: String,
    val tags: List<String> = emptyList(),
    val images: GiphyUrlSet,
    val isBroken: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GiphyResult) return false
        return id == other.id && images == other.images
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = HASH_MULTIPLIER * result + images.hashCode()
        return result
    }

    override fun toString(): String =
        "GiphyResult(id='$id', title='$title', tags=$tags, images=$images, isBroken=$isBroken)"

    private companion object {
        private const val HASH_MULTIPLIER = 31
    }
}

/** Search and trending API response wrapper containing matching [GiphyResult] items. */
data class GiphySearchResult(val data: List<GiphyResult>)
