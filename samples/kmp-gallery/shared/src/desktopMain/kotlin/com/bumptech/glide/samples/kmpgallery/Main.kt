package com.bumptech.glide.samples.kmpgallery

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState

private const val DEFAULT_WINDOW_WIDTH_DP = 900
private const val DEFAULT_WINDOW_HEIGHT_DP = 700

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "Glide KMP Gallery",
        state =
            rememberWindowState(
                width = DEFAULT_WINDOW_WIDTH_DP.dp,
                height = DEFAULT_WINDOW_HEIGHT_DP.dp,
            ),
    ) {
        KmpGalleryApp()
    }
}
