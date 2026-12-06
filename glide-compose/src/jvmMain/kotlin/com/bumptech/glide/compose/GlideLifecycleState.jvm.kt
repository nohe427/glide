package com.bumptech.glide.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

@Composable
public actual fun rememberGlideLifecycleState(): GlideLifecycleState =
    remember { CompositionGlideLifecycleObserver() }.state
