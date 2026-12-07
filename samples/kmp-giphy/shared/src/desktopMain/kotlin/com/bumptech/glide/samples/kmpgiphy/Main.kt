package com.bumptech.glide.samples.kmpgiphy

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState

private const val DEFAULT_WINDOW_WIDTH_DP = 960
private const val DEFAULT_WINDOW_HEIGHT_DP = 720

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "Glide KMP Giphy",
        state =
            rememberWindowState(
                width = DEFAULT_WINDOW_WIDTH_DP.dp,
                height = DEFAULT_WINDOW_HEIGHT_DP.dp,
            ),
    ) {
        KmpGiphyApp()
    }
}
