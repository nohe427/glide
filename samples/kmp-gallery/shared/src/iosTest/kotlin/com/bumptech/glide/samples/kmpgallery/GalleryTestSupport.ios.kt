@file:OptIn(ExperimentalTestApi::class)

package com.bumptech.glide.samples.kmpgallery

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi

internal actual suspend fun ComposeUiTest.awaitGalleryUiCondition(
    timeoutMillis: Long,
    condition: () -> Boolean,
) {
    waitUntil(timeoutMillis = timeoutMillis, condition = condition)
}
