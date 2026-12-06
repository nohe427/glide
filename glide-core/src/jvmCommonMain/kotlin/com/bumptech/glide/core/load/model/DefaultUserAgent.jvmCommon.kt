package com.bumptech.glide.core.load.model

internal actual fun defaultUserAgent(): String? = System.getProperty("http.agent")
