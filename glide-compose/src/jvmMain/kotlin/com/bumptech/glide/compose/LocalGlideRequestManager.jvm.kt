package com.bumptech.glide.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withJvmDefaults

private val defaultJvmGlideRequestManager: GlideRequestManager by lazy {
    GlideRequestManager(GlideCore.builder().withJvmDefaults().build())
}

@Composable
internal actual fun rememberDefaultGlideRequestManager(): GlideRequestManager = remember {
    defaultJvmGlideRequestManager
}
