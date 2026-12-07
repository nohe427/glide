# Migrating from `:integration:compose` to `:glide-compose`

This guide covers migrating Android Jetpack Compose screens from the legacy Android-only `:integration:compose` module (`com.github.bumptech.glide:compose`) to the Kotlin Multiplatform `:glide-compose` module (`com.github.bumptech.glide:glide-compose`).

- If you are starting a new Compose Multiplatform project, start with [Glide for Compose Multiplatform](compose-multiplatform.md).
- For the broader disposition of all Glide `integration/*` modules (`okhttp3`, `volley`, `ktx`, `recyclerview`, etc.), see the [Glide KMP Integration Disposition Matrix](integrations-kmp.md).

---

## Coordinate, Plugin, and Package Mapping

| Aspect | Legacy `:integration:compose` | New `:glide-compose` (KMP) |
| --- | --- | --- |
| **Maven Coordinate** | `com.github.bumptech.glide:compose:1.0.0-beta11` | `com.github.bumptech.glide:glide-compose:5.0.10` |
| **Underlying Engine** | `com.github.bumptech.glide:glide:5.0.10` (`:library`) | `com.github.bumptech.glide:glide-core:5.0.10` (`:glide-core`, exposed via `api`) |
| **Root Package** | `com.bumptech.glide.integration.compose` | `com.bumptech.glide.compose` |
| **Network Integration** | `:integration:okhttp3` / `AppGlideModule` | `com.github.bumptech.glide:glide-ktor:5.0.10` (`com.bumptech.glide.ktor`) |
| **Multiplatform Resources** | Android `@DrawableRes Int` / `Drawable` only | `com.github.bumptech.glide:glide-compose-resources:5.0.10` (`Res.drawable.*`) + Android `Drawable` / `@DrawableRes` helpers |
| **Target Platforms** | Android only | Android, Desktop (`jvm`), `iosArm64`, `iosSimulatorArm64`, `macosArm64`, `wasmJs` |
| **AGP 9 KMP Plugin** | `com.android.library` / `com.android.application` | `com.android.kotlin.multiplatform.library` (`kotlin { android { ... } }`) in shared modules; `com.android.application` in Android apps |

---

## API-by-API Migration Reference

| Legacy (`com.bumptech.glide.integration.compose`) | `:glide-compose` (`com.bumptech.glide.compose`) | Notes |
| --- | --- | --- |
| `Glide.with(LocalContext.current)` / `RequestManager` | `LocalGlideRequestManager.current` (`GlideRequestManager`) | When `LocalGlideRequestManager.current` is `null`, `:glide-compose` uses a lazily cached platform-default manager. Provide custom managers via `CompositionLocalProvider`. |
| `requestBuilderTransform: (RequestBuilder<Drawable>) -> RequestBuilder<Drawable>` | `options: GlideRequestOptions` + `requestBuilderTransform: (GlideRequestBuilder) -> GlideRequestBuilder` | Immutable options (`glideRequestOptions { ... }`) and immutable builder chains replace mutable `RequestBuilder<Drawable>` calls. |
| `loading = placeholder(Drawable?)` / `placeholder(@DrawableRes Int)` | `Placeholder` (`placeholder(Painter?)`, `placeholder(Color)`, `placeholder @Composable () -> Unit`) + `:glide-compose-resources` `placeholder(DrawableResource)` | Android targets also retain `placeholder(Drawable?)` and `placeholder(@DrawableRes Int)` overloads in `com.bumptech.glide.compose` (`Placeholder.android.kt`) for incremental migration. |
| `failure = placeholder(...)` / `error(...)` in `RequestBuilder` | `failure = placeholder(...)` on `GlideImage` or `error(model)` / `GlideErrorRequest.create(model) {}` in `GlideRequestOptions` / `GlideRequestBuilder` | Non-null `failure = placeholder(...)` on `GlideImage` takes precedence over error painters in `requestBuilderTransform`. |
| `rememberGlidePreloadingData(...)` | `rememberGlideLazyListPreloader(...)` / `rememberGlideLazyGridPreloader(...)` | Directly observes `LazyListState` or `LazyGridState` via `PreloadWindowTracker` with `headerItemCount` and `itemIndexMapper` for mixed headers/spans. (`rememberGlidePreloadingData` is also provided for drop-in migration.) |
| `RequestListener<Drawable>` + `DataSource` inside `RequestBuilder` | `GlideSubcomposition`, `RequestState`, `onState` / `onSuccess` / `onError`, `CoreDataSource` | `:glide-compose` replaces View-style `RequestListener<Drawable>` callbacks with `RequestState.Loading`, `RequestState.Success(painter, dataSource: CoreDataSource)`, and `RequestState.Failure(throwable)`. |
| `RequestBuilder.transition(...)` / `DrawableTransitionOptions.withCrossFade()` | `transition: Transition.Factory` (`DoNotTransition`, `CrossFade`) | First-class Compose `Transition.Factory`; `CrossFade` snaps immediately on `CoreDataSource.MEMORY_CACHE` and animates only non-memory loads. |
| Custom `Drawable` animation (`Animatable` / `AnimatedImageDrawable`) | `CoreGifFrameSource.fromBytes(...)` + `AnimatedImagePainter` / `AnimatedFramesPainter` | Multi-frame GIF playback runs cross-platform in `commonMain`; Android `AndroidDrawablePainter` still drives `Animatable` / `AnimatedImageDrawable` wrapped in `AndroidPlatformImage.DrawableImage`. |

---

## Before & After Code Examples

### 1. `GlideImage`, Placeholders, Options, and Callbacks

**Before (`com.bumptech.glide.integration.compose`):**

```kotlin
import android.graphics.drawable.Drawable
import com.bumptech.glide.Glide
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions.withCrossFade

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun ProfileAvatar(url: String, thumbnailUrl: String) {
    val context = LocalContext.current
    GlideImage(
        model = url,
        contentDescription = "Profile avatar",
        modifier = Modifier.size(64.dp),
        contentScale = ContentScale.Crop,
        loading = placeholder(R.drawable.avatar_loading),
        failure = placeholder(R.drawable.avatar_error),
    ) { requestBuilder ->
        requestBuilder
            .diskCacheStrategy(DiskCacheStrategy.ALL)
            .transition(withCrossFade())
            .thumbnail(
                Glide.with(context).load(thumbnailUrl).centerCrop()
            )
    }
}
```

**After (`com.bumptech.glide.compose`):**

```kotlin
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.CrossFade
import com.bumptech.glide.compose.GlideImage
import com.bumptech.glide.compose.GlideThumbnail
import com.bumptech.glide.compose.glideRequestOptions
import com.bumptech.glide.compose.placeholder
import com.bumptech.glide.compose.resources.placeholder as resourcePlaceholder
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy

@Composable
fun ProfileAvatar(
    url: String,
    thumbnailUrl: String,
    onLoaded: () -> Unit = {},
) {
    GlideImage(
        model = url,
        contentDescription = "Profile avatar",
        modifier = Modifier.size(64.dp),
        contentScale = ContentScale.Crop,
        // Cross-platform options: Res.drawable via :glide-compose-resources, Color, Painter, or @Composable
        // (On Android, placeholder(R.drawable.avatar_loading) still compiles during migration)
        loading = resourcePlaceholder(Res.drawable.avatar_loading),
        failure = placeholder(Color(0xFFCBD5E1)),
        transition = CrossFade(),
        options = glideRequestOptions {
            diskCacheStrategy(CoreDiskCacheStrategy.ALL)
            thumbnail(GlideThumbnail.request(thumbnailUrl))
        },
        onSuccess = { onLoaded() },
    )
}
```

> [!NOTE]
> `builder.centerCrop()`, `centerInside()`, `fitCenter()`, `override(width, height)`, `signature(...)`, `priority(...)`, `diskCacheStrategy(...)`, `skipMemoryCache(...)`, `onlyRetrieveFromCache(...)`, `thumbnail(...)`, `error(...)`, `fallback(...)`, and `clearOnStop(...)` are all available immutably on both `GlideRequestOptionsBuilder` (`glideRequestOptions { ... }`) and `GlideRequestBuilder` (`requestBuilderTransform = { builder -> ... }`).

### 2. Custom Loading/Failure UI & `DataSource` (`GlideSubcomposition`, `RequestState`, `CoreDataSource`)

In `:integration:compose`, tracking load state or inspecting `com.bumptech.glide.load.DataSource` required attaching a `RequestListener<Drawable>` inside `requestBuilderTransform`. In `:glide-compose`, `GlideSubcomposition` and `RequestState` expose state and `CoreDataSource` directly as Compose state:

**Before (`com.bumptech.glide.integration.compose` + `RequestListener<Drawable>`):**

```kotlin
var loadedFromMemory by remember(url) { mutableStateOf(false) }

GlideImage(model = url, contentDescription = null) { requestBuilder ->
    requestBuilder.listener(
        object : RequestListener<Drawable> {
            override fun onLoadFailed(
                e: GlideException?,
                model: Any?,
                target: Target<Drawable>,
                isFirstResource: Boolean,
            ): Boolean = false

            override fun onResourceReady(
                resource: Drawable,
                model: Any,
                target: Target<Drawable>?,
                dataSource: DataSource,
                isFirstResource: Boolean,
            ): Boolean {
                loadedFromMemory = dataSource == DataSource.MEMORY_CACHE
                return false
            }
        }
    )
}
```

**After (`com.bumptech.glide.compose`):**

```kotlin
import com.bumptech.glide.compose.CrossFade
import com.bumptech.glide.compose.GlideSubcomposition
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.core.load.CoreDataSource

GlideSubcomposition(model = url, transition = CrossFade()) {
    when (val current = state) {
        RequestState.Loading -> CircularProgressIndicator()
        is RequestState.Success -> {
            val fromMemory = current.dataSource == CoreDataSource.MEMORY_CACHE
            Image(painter = painter, contentDescription = null)
        }
        is RequestState.Failure -> Text("Failed: ${current.throwable?.message ?: "error"}")
    }
}
```

### 3. Lazy List / Grid Preloading

**Before (`com.bumptech.glide.integration.compose`):**

```kotlin
val preloadingData = rememberGlidePreloadingData(
    data = items,
    preloadImageSize = Size(200f, 200f),
) { item, requestBuilder ->
    requestBuilder.load(item.url)
}

LazyColumn {
    items(preloadingData.size) { index ->
        val (item, preloadBuilder) = preloadingData[index]
        GlideImage(model = item.url, contentDescription = item.title) {
            it.thumbnail(preloadBuilder)
        }
    }
}
```

**After (`com.bumptech.glide.compose`):**

Instead of wrapping item access in `preloadingData[index]`, attach `rememberGlideLazyListPreloader` (or `rememberGlideLazyGridPreloader`) directly to your `LazyListState` / `LazyGridState`:

```kotlin
val listState = rememberLazyListState()

rememberGlideLazyListPreloader(
    state = listState,
    data = items,
    preloadSize = GlideSize(200, 200),
    headerItemCount = 0, // or pass itemIndexMapper for mixed section headers/banners
    keyProvider = { item, _ -> item.id },
) { item, builder ->
    builder.load(item.url).centerCrop()
}

LazyColumn(state = listState) {
    items(items, key = { it.id }) { item ->
        GlideImage(
            model = item.url,
            contentDescription = item.title,
            modifier = Modifier.size(100.dp),
            contentScale = ContentScale.Crop,
        )
    }
}
```

---

## Incremental Coexistence on Android (`AndroidGlideInterop`)

Large Android apps rarely migrate all screens in a single PR. `:glide-compose` is designed to run **side by side in the same APK** as legacy `:library` Views and remaining `:integration:compose` screens:

1. **Zero Package or Class Collisions**: `:glide-compose` lives under `com.bumptech.glide.compose` and `:glide-core` under `com.bumptech.glide.core`, with zero dependencies on `com.bumptech.glide:glide` (`:library`) or `com.bumptech.glide:compose` (`:integration:compose`).
2. **Separate Disk Cache Directory**: Legacy `:library` writes to `"image_manager_disk_cache"`. `AndroidGlideInterop` defaults `:glide-compose` to `DEFAULT_GLIDE_COMPOSE_DISK_CACHE_DIR` (`"glide_compose_disk_cache"`) via `withAndroidCoexistenceDefaults(context)` / `createAndroidGlideCore(context)` so concurrent disk caches never contend on the same journal or lock files.
3. **Public Coexistence Setup (`AndroidGlideInterop.kt`)**:

```kotlin
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.bumptech.glide.compose.LocalGlideRequestManager
import com.bumptech.glide.compose.createAndroidGlideRequestManager

@Composable
fun CoexistenceComposeRoot(content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val requestManager = remember(context) {
        // Defaults registerMemoryPressureBridge = true (attaches AndroidMemoryPressureBridge
        // and unregisters automatically on glideCore.shutdown()) and uses
        // DEFAULT_GLIDE_COMPOSE_DISK_CACHE_DIR ("glide_compose_disk_cache").
        createAndroidGlideRequestManager(context)
    }

    DisposableEffect(requestManager) {
        onDispose { requestManager.glideCore.shutdown() }
    }

    CompositionLocalProvider(LocalGlideRequestManager provides requestManager) {
        content()
    }
}
```

`AndroidGlideInterop` also provides:
- `GlideCore.Builder.withAndroidCoexistenceDefaults(context)` and `createAndroidGlideCore(context)` for customizing `GlideCore` alongside legacy `:library` (for example, adding `.installKtor(...)`).
- `GlideCore.asRequestManager(...)` and `rememberGlideRequestManager(glideCore, ...)` to bridge an existing `GlideCore` singleton into Compose.
- `GlideCore.registerMemoryTrimCallbacks(context)` / `GlideRequestManager.registerMemoryTrimCallbacks(context)` returning `AndroidMemoryPressureBridge` (which registers a `glideCore.shutdown()` cleanup hook, or can be torn down earlier via `bridge.unregister(context)`), for custom `GlideCore` instances built with `registerMemoryPressureBridge = false` (do not call this alongside `createAndroidGlideRequestManager(context)` unless passing `registerMemoryPressureBridge = false`, as that helper already attaches the bridge by default).
- `GlideCore.onTrimMemory(level)` and `GlideCore.clearMemory()` to forward `Application.onTrimMemory` / `onLowMemory` signals explicitly.
- `Bitmap.toPlatformImage()`, `Drawable.toPlatformImage()`, `PlatformImage.asBitmapOrNull()`, and `PlatformImage.asDrawableOrNull(resources)` for converting decoded images across Android View and `:glide-compose` boundaries.

> [!NOTE]
> Internally, legacy `:library`'s `Glide` singleton also exposes a `@RestrictTo(Scope.LIBRARY_GROUP)` `Glide.get(context).glideCore` bridge (`GlideCoreBridge`) that shares `LruArrayPool` and `BitmapPool` (`CoreMemoryPoolCleaner`) with `:glide-core`. Application code should use the public `AndroidGlideInterop` APIs (`createAndroidGlideRequestManager`, `createAndroidGlideCore`, `withAndroidCoexistenceDefaults`, and `registerMemoryTrimCallbacks`) to avoid Android Lint `RestrictedApi` warnings.

---

## Recommended Phased Migration Plan

1. **Phase 1 — Add `:glide-compose` Coexistence**: Add `com.github.bumptech.glide:glide-compose:5.0.10` alongside `:integration:compose` / `:library` and provide `createAndroidGlideRequestManager(context)` at new Compose roots (which enables `registerMemoryPressureBridge = true` by default and unregisters cleanly on `glideCore.shutdown()`), or let `LocalGlideRequestManager` use its Android default.
2. **Phase 2 — Migrate Screens Incrementally**: Switch individual screens from `com.bumptech.glide.integration.compose` to `com.bumptech.glide.compose`, converting `RequestBuilder<Drawable>` transforms to `GlideRequestOptions` / `GlideRequestBuilder` and adopting `rememberGlideLazyListPreloader` / `rememberGlideLazyGridPreloader`.
3. **Phase 3 — Unify Multiplatform Networking & Resources**: Replace Android-only `AppGlideModule` / OkHttp setup with `:glide-ktor` (`installKtor`) and migrate `@DrawableRes Int` placeholders to `:glide-compose-resources` (`Res.drawable.*`) if moving screens into a shared KMP module.
4. **Phase 4 — Remove Legacy Dependencies**: Once no legacy `:library` Views or `:integration:compose` callers remain, drop `com.github.bumptech.glide:compose` and `com.github.bumptech.glide:glide`. Both `:glide-core` and `:glide-compose` are reflection-free and package clean consumer `proguard.txt` files directly in their AARs (defining zero `-keep` or `-dontwarn` rules), so R8 full mode shrinks and obfuscates cleanly with no manual Glide rules required.
