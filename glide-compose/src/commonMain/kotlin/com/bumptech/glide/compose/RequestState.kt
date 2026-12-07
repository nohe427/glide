package com.bumptech.glide.compose

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.graphics.painter.Painter
import com.bumptech.glide.core.load.CoreDataSource

/**
 * Represents the current load state of a Glide image request in Compose.
 *
 * @sample com.bumptech.glide.compose.samples.requestStateHandlingSample
 */
@Stable
public sealed interface RequestState {
    /** The request is currently loading, awaiting layout dimensions, or cleared. */
    @Immutable public data object Loading : RequestState

    /** The request completed successfully with a decoded [painter] retrieved from [dataSource]. */
    @Stable
    public data class Success(
        /** The decoded [Painter] representing the loaded image. */
        public val painter: Painter,
        /** The [CoreDataSource] from which the image was loaded. */
        public val dataSource: CoreDataSource,
    ) : RequestState

    /** The request failed with an optional [throwable] describing the error. */
    @Stable
    public data class Failure(
        /** The failure cause reported by `:glide-core`, or `null` if unavailable. */
        public val throwable: Throwable?
    ) : RequestState
}
