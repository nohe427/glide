package com.bumptech.glide.compose

import androidx.compose.runtime.MutableState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.bumptech.glide.core.PlatformImage

/**
 * [SemanticsPropertyKey] exposing the [MutableState] holding the currently displayed
 * [PlatformImage] (or `null` when loading, failed, or cleared).
 */
public val DisplayedImageKey: SemanticsPropertyKey<MutableState<PlatformImage?>> =
    SemanticsPropertyKey("DisplayedImage")

/**
 * Semantics property exposing the [MutableState] holding the currently displayed [PlatformImage]
 * for cross-platform UI testing and accessibility inspection.
 */
public var SemanticsPropertyReceiver.displayedImage: MutableState<PlatformImage?> by
    DisplayedImageKey

/**
 * [SemanticsPropertyKey] exposing the [MutableState] holding the active [RequestState] of a
 * [GlideImage] request.
 */
public val GlideRequestStateKey: SemanticsPropertyKey<MutableState<RequestState>> =
    SemanticsPropertyKey("GlideRequestState")

/**
 * Semantics property exposing the [MutableState] holding the active [RequestState] (`Loading`,
 * `Success`, or `Failure`) of a [GlideImage] request.
 */
public var SemanticsPropertyReceiver.glideRequestState: MutableState<RequestState> by
    GlideRequestStateKey

internal fun Modifier.glideSemantics(
    contentDescription: String?,
    displayedImageState: MutableState<PlatformImage?>? = null,
    requestState: MutableState<RequestState>? = null,
): Modifier =
    this.semantics {
        role = Role.Image
        if (contentDescription != null) {
            this.contentDescription = contentDescription
        }
        if (displayedImageState != null) {
            displayedImage = displayedImageState
        }
        if (requestState != null) {
            glideRequestState = requestState
        }
    }
