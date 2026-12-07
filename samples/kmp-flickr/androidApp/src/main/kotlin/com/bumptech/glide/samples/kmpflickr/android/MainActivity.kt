package com.bumptech.glide.samples.kmpflickr.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.bumptech.glide.samples.kmpflickr.KmpFlickrApp

/** Thin AGP 9 Android application host delegating all UI to `:samples:kmp-flickr:shared`. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { KmpFlickrApp() }
    }
}
