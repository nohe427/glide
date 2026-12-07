@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.kmpgallery

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi

internal expect suspend fun ComposeUiTest.awaitGalleryUiCondition(
    timeoutMillis: Long = 10_000L,
    condition: () -> Boolean,
)
