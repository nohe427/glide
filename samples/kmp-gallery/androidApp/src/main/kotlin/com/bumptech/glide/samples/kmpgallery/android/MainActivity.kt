package com.bumptech.glide.samples.kmpgallery.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.bumptech.glide.samples.kmpgallery.KmpGalleryApp

/** Thin AGP 9 Android application host delegating all UI to `:samples:kmp-gallery:shared`. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { KmpGalleryApp() }
    }
}
