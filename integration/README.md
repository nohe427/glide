# Glide Integrations

This directory contains Android-specific integration modules for Glide's `:library` artifact (`com.github.bumptech.glide:glide`).

For the full module-by-module disposition, Maven coordinates, target platforms, KMP replacements (`:glide-core`, `:glide-ktor`, `:glide-compose`), and migration guidance, see the **[Glide KMP Integration Disposition Matrix](../docs/integrations-kmp.md)**.

## Quick Overview

- **Active Android-only integrations:**
  - `:integration:okhttp3` (`okhttp3-integration`) — canonical OkHttp integration (OkHttp `4.12.0`)
  - `:integration:cronet` (`cronet-integration`) — Cronet networking integration (use `CronetLibraryGlideModule`; `CronetGlideModule` is deprecated)
  - `:integration:ktx` (`ktx`) — Kotlin Coroutines & Flows bridge for Android `:library`
  - `:integration:compose` (`compose`) — Jetpack Compose bridge for Android `:library`
  - `:integration:avif` (`avif-integration`) — Android native `libavif` image decoder
  - `:integration:concurrent` (`concurrent-integration`) — Guava `ListenableFuture` bridge
  - `:integration:recyclerview` (`recyclerview-integration`) — `RecyclerView` preloading helper
  - `:integration:sqljournaldiskcache` (`sqljournaldiskcache`) — SQLite-journaled LRU disk cache
- **Deprecated integrations (retained with binary compatibility during Glide 5.x):**
  - `:integration:okhttp4` (`okhttp4-integration`) — use `:integration:okhttp3` on Android or `:glide-ktor` for KMP
  - `:integration:okhttp` (`okhttp-integration`, OkHttp 2.7.5) — use `:integration:okhttp3` on Android or `:glide-ktor` for KMP
  - `:integration:volley` (`volley-integration`) — use `:glide-ktor` for KMP or `:integration:okhttp3` on Android
  - `:integration:gifencoder` (`gifencoder-integration`) — legacy Android-only GIF re-encoder scheduled for archival/removal post-5.x
- **KMP networking replacement:**
  - `:glide-ktor` (`com.github.bumptech.glide:glide-ktor`) — multiplatform Ktor networking integration for `:glide-core` (Android, JVM, iOS, macOS, WasmJs)
