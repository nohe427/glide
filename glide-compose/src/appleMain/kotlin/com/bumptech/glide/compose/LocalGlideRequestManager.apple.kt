package com.bumptech.glide.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withAppleDefaults

private val defaultAppleGlideRequestManager: GlideRequestManager by lazy {
    GlideRequestManager(GlideCore.builder().withAppleDefaults().build())
}

@Composable
internal actual fun rememberDefaultGlideRequestManager(): GlideRequestManager = remember {
    defaultAppleGlideRequestManager
}
