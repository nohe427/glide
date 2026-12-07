package com.bumptech.glide.samples.kmpflickr.ui

/** Switchable display modes matching legacy `:samples:flickr`'s `FlickrPagerAdapter` tabs. */
enum class FlickrDisplayTab(val label: String) {
    SMALL("Small"),
    MEDIUM("Medium"),
    LIST("List"),
}

/** Stable `Modifier.testTag` constants for Compose UI testing of `KmpFlickrApp`. */
object KmpFlickrTestTags {
    const val ROOT: String = "kmp_flickr_root"
    const val TITLE: String = "kmp_flickr_title"
    const val SEARCH_FIELD: String = "kmp_flickr_search_field"
    const val SEARCH_BUTTON: String = "kmp_flickr_search_button"
    const val RECENT_BUTTON: String = "kmp_flickr_recent_button"
    const val OFFLINE_TOGGLE: String = "kmp_flickr_offline_toggle"
    const val TAB_SMALL: String = "kmp_flickr_tab_small"
    const val TAB_MEDIUM: String = "kmp_flickr_tab_medium"
    const val TAB_LIST: String = "kmp_flickr_tab_list"
    const val GRID: String = "kmp_flickr_grid"
    const val LIST: String = "kmp_flickr_list"
    const val EMPTY_STATE: String = "kmp_flickr_empty_state"
    const val LOADING_BANNER: String = "kmp_flickr_loading_banner"
    const val ERROR_BANNER: String = "kmp_flickr_error_banner"
    const val RETRY_BUTTON: String = "kmp_flickr_retry_button"
    const val CACHE_STATS: String = "kmp_flickr_cache_stats"
    const val CLEAR_MEMORY_BUTTON: String = "kmp_flickr_clear_memory"
    const val FULLSCREEN_VIEW: String = "kmp_flickr_fullscreen_view"
    const val FULLSCREEN_IMAGE: String = "kmp_flickr_fullscreen_image"
    const val FULLSCREEN_STATE: String = "kmp_flickr_fullscreen_state"
    const val FULLSCREEN_DATA_SOURCE: String = "kmp_flickr_fullscreen_data_source"
    const val FULLSCREEN_BACK: String = "kmp_flickr_fullscreen_back"
    const val FULLSCREEN_RETRY_BUTTON: String = "kmp_flickr_fullscreen_retry"

    /** Returns the stable test tag for a photo item in any grid or list view. */
    fun photoItem(id: String): String = "kmp_flickr_photo_$id"

    /** Returns the stable test tag for the tab selector button matching [tab]. */
    fun tab(tab: FlickrDisplayTab): String =
        when (tab) {
            FlickrDisplayTab.SMALL -> TAB_SMALL
            FlickrDisplayTab.MEDIUM -> TAB_MEDIUM
            FlickrDisplayTab.LIST -> TAB_LIST
        }
}
