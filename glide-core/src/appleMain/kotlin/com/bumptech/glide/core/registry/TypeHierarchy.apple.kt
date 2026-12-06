package com.bumptech.glide.core.registry

import com.bumptech.glide.core.ApplePlatformImage
import com.bumptech.glide.core.PlatformImage

public actual fun createDefaultTypeHierarchy(): TypeHierarchy =
    DagTypeHierarchy().apply { registerSubtype(ApplePlatformImage::class, PlatformImage::class) }
