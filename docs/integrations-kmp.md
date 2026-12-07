# Glide KMP Integration Disposition Matrix

This guide is the authoritative reference mapping Glide's Android integration modules under `integration/` to their Kotlin Multiplatform (KMP) replacements (`:glide-core`, `:glide-ktor`, `:glide-compose`), active Android-only integrations, and formally deprecated modules and classes.

> **Compose Multiplatform guides:** See [Glide for Compose Multiplatform](compose-multiplatform.md) for KMP setup, recipes, and platform notes, and [Migrating from `:integration:compose` to `:glide-compose`](migrating-to-glide-compose.md) for incremental Android migration.

## Summary Disposition Matrix

### 1. KMP Replacements

| Module | Maven Coordinate | Package | Target Platforms | Status | Replaces |
| --- | --- | --- | --- | --- | --- |
| `:glide-ktor` | `com.github.bumptech.glide:glide-ktor` | `com.bumptech.glide.ktor` | Android, JVM, iOS (`arm64`, `simulatorArm64`), macOS (`arm64`), WasmJs | **Active (KMP)** | `:integration:okhttp`, `:integration:okhttp3`, `:integration:okhttp4`, `:integration:volley` (for KMP apps) |
| `:glide-compose` | `com.github.bumptech.glide:glide-compose` | `com.bumptech.glide.compose` | Compose Multiplatform (Android, JVM/Desktop, iOS, macOS, WasmJs) | **Active (KMP)** — see [compose-multiplatform.md](compose-multiplatform.md) | `:integration:compose` (for Compose Multiplatform apps) |
| `:glide-core` (Flow / Coroutine APIs) | `com.github.bumptech.glide:glide-core` | `com.bumptech.glide.core` | Android, JVM, iOS (`arm64`, `simulatorArm64`), macOS (`arm64`), WasmJs | **Active (KMP)** — ships core Coroutine/Flow APIs (`GlideCore.execute`, `GlideCore.loadFlow`, `GlideCore.preload`, `GlideCore.enqueuePreload`); additional KMP Flow/Coroutine extensions planned | `:integration:ktx` and `:integration:concurrent` (for KMP apps) |

Key entry points in `:glide-ktor`:
- `GlideCore.Builder.installKtor(httpClient, ...)` — registers `KtorUrlLoader.Factory` for `CoreGlideUrl`
- `KtorUrlLoader` & `KtorUrlLoader.Factory` — multiplatform `CoreModelLoader<CoreGlideUrl, BufferedSource>`
- `KtorFetcher` & `KtorFetcherConfig` — streaming Ktor `HttpClient` fetcher with redirect control, cross-origin sensitive header stripping, and optional `RequestCoalescer`

---

### 2. Active Android-Only Integrations

These modules remain actively supported for Android `:library` (`com.github.bumptech.glide:glide`) consumers.

| Module | Maven Coordinate | Package / Namespace | Target Platforms | Status | Notes & Key Entry Points |
| --- | --- | --- | --- | --- | --- |
| `:integration:okhttp3` | `com.github.bumptech.glide:okhttp3-integration` | `com.bumptech.glide.integration.okhttp3` | Android | **Active (Android-only)** | Canonical OkHttp integration, upgraded to **OkHttp `4.12.0`**. Use `@GlideModule` `OkHttpLibraryGlideModule`, `OkHttpUrlLoader`, `OkHttpStreamFetcher`. Legacy manifest `OkHttpGlideModule` is `@Deprecated`. |
| `:integration:cronet` | `com.github.bumptech.glide:cronet-integration` | `com.bumptech.glide.integration.cronet` | Android | **Active (Android-only)** | HTTP/3 & QUIC via Google Play Services Cronet (`CronetLibraryGlideModule`, `ChromiumUrlLoader`, `CronetRequestFactory`). Legacy manifest `CronetGlideModule` is `@Deprecated`. |
| `:integration:ktx` | `com.github.bumptech.glide:ktx` | `com.bumptech.glide.integration.ktx` | Android | **Active (Android-only)** | Modernized Kotlin Flows and Coroutines bridge for Android `:library`. KMP apps will adopt `:glide-core` Flow/Coroutine APIs. |
| `:integration:compose` | `com.github.bumptech.glide:compose` | `com.bumptech.glide.integration.compose` | Android | **Active (Android-only)** | Modernized Jetpack Compose bridge (`GlideImage`, `placeholder`, `rememberGlidePreloadingData`) for Android `:library`. Compose Multiplatform apps should adopt `:glide-compose` ([migrating-to-glide-compose.md](migrating-to-glide-compose.md)). |
| `:integration:avif` | `com.github.bumptech.glide:avif-integration` | `com.bumptech.glide.integration.avif` | Android | **Active (Android-only)** | Android native `libavif` decoder (`AvifGlideModule`, `AvifByteBufferBitmapDecoder`, `AvifStreamBitmapDecoder`). |
| `:integration:concurrent` | `com.github.bumptech.glide:concurrent-integration` | `com.bumptech.glide.integration.concurrent` | Android | **Active (Android-only)** | Android Guava `ListenableFuture` bridge (`GlideFutures`). KMP apps will adopt `:glide-core` Coroutine/Flow APIs. |
| `:integration:recyclerview` | `com.github.bumptech.glide:recyclerview-integration` | `com.bumptech.glide.integration.recyclerview` | Android | **Active (Android-only)** | Android `RecyclerView` preloading helper (`RecyclerViewPreloader`, `RecyclerToListViewScrollListener`). Compose apps should use `rememberGlidePreloadingData` in `:integration:compose` instead. |
| `:integration:sqljournaldiskcache` | `com.github.bumptech.glide:sqljournaldiskcache` | `com.bumptech.glide.integration.sqljournaldiskcache` | Android | **Active (Android-only)** | Android SQLite-journaled LRU disk cache alternative (`GlideJournaledLruDiskCacheWrapper`). |

---

### 3. Deprecated Integrations & Legacy Manifest `GlideModule`s

These artifacts and classes remain published with binary compatibility (`japicmpCheck` clean) during Glide 5.x to allow smooth migration, and carry `@Deprecated` annotations with migration Javadocs.

| Module / Class | Maven Coordinate | Package | Status | Replacement / Migration Path |
| --- | --- | --- | --- | --- |
| `:integration:okhttp4` (`OkHttpLibraryGlideModule`, `OkHttpUrlLoader`, `OkHttpStreamFetcher`) | `com.github.bumptech.glide:okhttp4-integration` | Java package `com.bumptech.glide.integration.okhttp3` (AGP namespace `com.bumptech.glide.integration.okhttp4`) | **Deprecated** | Migrate to `:integration:okhttp3` (`com.github.bumptech.glide:okhttp3-integration`, now on OkHttp `4.12.0`) on Android to eliminate duplicate class overlap, or `:glide-ktor` (`com.github.bumptech.glide:glide-ktor`) for KMP. |
| `:integration:okhttp` (`OkHttpGlideModule`, `OkHttpLibraryGlideModule`, `OkHttpUrlLoader`, `OkHttpStreamFetcher`) | `com.github.bumptech.glide:okhttp-integration` | `com.bumptech.glide.integration.okhttp` | **Deprecated** | OkHttp `2.7.5` is end-of-life. Migrate to `:integration:okhttp3` (`com.github.bumptech.glide:okhttp3-integration`) on Android, or `:glide-ktor` (`com.github.bumptech.glide:glide-ktor`) for KMP. |
| `:integration:volley` (`VolleyGlideModule`, `VolleyLibraryGlideModule`, `VolleyUrlLoader`, `VolleyStreamFetcher`, `VolleyRequestFactory`) | `com.github.bumptech.glide:volley-integration` | `com.bumptech.glide.integration.volley` | **Deprecated** | Migrate to `:glide-ktor` (`com.github.bumptech.glide:glide-ktor`) for KMP, or `:integration:okhttp3` (`com.github.bumptech.glide:okhttp3-integration`) on Android. |
| `:integration:gifencoder` (`ReEncodingGifResourceEncoder`) | `com.github.bumptech.glide:gifencoder-integration` | `com.bumptech.glide.integration.gifencoder` | **Deprecated** | Legacy Android-only GIF re-encoder scheduled for archival/removal post-5.x. Prefer caching original source GIF bytes or using platform-native image pipelines. |
| `CronetGlideModule` | `com.github.bumptech.glide:cronet-integration` | `com.bumptech.glide.integration.cronet` | **Deprecated** (legacy manifest `GlideModule`) | Use `@GlideModule` `CronetLibraryGlideModule` with Glide's annotation processor (`:annotation:ksp` or `:annotation:compiler`). |
| `OkHttpGlideModule` | `com.github.bumptech.glide:okhttp3-integration` | `com.bumptech.glide.integration.okhttp3` | **Deprecated** (legacy manifest `GlideModule`) | Use `@GlideModule` `OkHttpLibraryGlideModule` with Glide's annotation processor (`:annotation:ksp` or `:annotation:compiler`). |
| `VolleyGlideModule` | `com.github.bumptech.glide:volley-integration` | `com.bumptech.glide.integration.volley` | **Deprecated** (legacy manifest `GlideModule` & deprecated module) | Migrate off Volley to `:glide-ktor` (KMP) or `:integration:okhttp3` (Android). |

---

## Migration Guidance

### Migrating from `:integration:okhttp4` or `:integration:okhttp` to `:integration:okhttp3` (Android)

`:integration:okhttp3` now ships against **OkHttp `4.12.0`** while keeping the existing `com.bumptech.glide.integration.okhttp3` package and `okhttp3-integration` coordinate.

```kotlin
dependencies {
  // Remove:
  // implementation("com.github.bumptech.glide:okhttp4-integration:<version>")
  // implementation("com.github.bumptech.glide:okhttp-integration:<version>")

  // Use the canonical OkHttp integration (OkHttp 4.12.x):
  implementation("com.github.bumptech.glide:okhttp3-integration:<version>")
}
```

Ensure your app uses an `@GlideModule` `AppGlideModule` with Glide's KSP or APT processor so `OkHttpLibraryGlideModule` is registered automatically instead of relying on legacy manifest metadata.

### Migrating from OkHttp or Volley to `:glide-ktor` (Kotlin Multiplatform)

For KMP targets (Android, JVM, iOS, macOS, WasmJs), replace Android-only networking integrations with `:glide-ktor` on top of `:glide-core`:

```kotlin
dependencies {
  implementation("com.github.bumptech.glide:glide-core:<version>")
  implementation("com.github.bumptech.glide:glide-ktor:<version>")
}
```

```kotlin
val glideCore =
  GlideCore.builder()
    .installKtor(
      httpClient = httpClient,
      coalesceRequests = true,
      stripSensitiveHeadersOnCrossOriginRedirects = true,
    )
    .build()
```

### Migrating Legacy Manifest `GlideModule`s (`CronetGlideModule`, `OkHttpGlideModule`, `VolleyGlideModule`)

Manifest-registered `com.bumptech.glide.module.GlideModule` implementations are deprecated across all integration modules:
- Replace `CronetGlideModule` with `CronetLibraryGlideModule` (auto-discovered via `@GlideModule`).
- Replace `OkHttpGlideModule` with `OkHttpLibraryGlideModule` (auto-discovered via `@GlideModule`).
- Replace `VolleyGlideModule` by migrating to `:glide-ktor` (KMP) or `:integration:okhttp3` (Android).
