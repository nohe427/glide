package com.bumptech.glide.samples.kmpgallery

import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController

/** Exports the Compose Multiplatform [KmpGalleryApp] root UI for the thin iOS SwiftUI host. */
@Suppress("FunctionNaming")
fun MainViewController(): UIViewController = ComposeUIViewController { KmpGalleryApp() }
