package com.bumptech.glide.samples.kmpflickr.api

internal actual fun readFlickrSystemProperty(name: String): String? = System.getProperty(name)

internal actual fun readFlickrEnvironmentVariable(name: String): String? = System.getenv(name)
