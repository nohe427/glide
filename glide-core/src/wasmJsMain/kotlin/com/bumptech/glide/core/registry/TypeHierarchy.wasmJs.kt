package com.bumptech.glide.core.registry

import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.WasmPlatformImage

public actual fun createDefaultTypeHierarchy(): TypeHierarchy =
    DagTypeHierarchy().apply { registerSubtype(WasmPlatformImage::class, PlatformImage::class) }
