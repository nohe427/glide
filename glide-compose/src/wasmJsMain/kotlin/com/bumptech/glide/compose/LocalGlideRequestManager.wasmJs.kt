package com.bumptech.glide.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.withWasmDefaults

private val defaultWasmGlideRequestManager: GlideRequestManager by lazy {
    GlideRequestManager(GlideCore.builder().withWasmDefaults().build())
}

@Composable
internal actual fun rememberDefaultGlideRequestManager(): GlideRequestManager = remember {
    defaultWasmGlideRequestManager
}
