# Glide for Compose Multiplatform (`:glide-compose`)

`:glide-compose` brings Glide's memory caching, disk caching, downsampling, request deduplication, transitions, and list/grid preloading to Compose Multiplatform across **Android, Desktop JVM, iOS, macOS, and Web (`wasmJs`)** on top of `:glide-core`.

- **Artifact**: `com.github.bumptech.glide:glide-compose:5.0.10`
- **Package**: `com.bumptech.glide.compose`
- **Core / Extensions**: `com.github.bumptech.glide:glide-core:5.0.10` (`com.bumptech.glide.core`), `com.github.bumptech.glide:glide-ktor:5.0.10` (`com.bumptech.glide.ktor`), `com.github.bumptech.glide:glide-compose-resources:5.0.10` (`com.bumptech.glide.compose.resources`)
- **Migrating from Android `:integration:compose`?** See [Migrating to `:glide-compose`](migrating-to-glide-compose.md) and the [Glide KMP Integration Disposition Matrix](integrations-kmp.md).

---

## Supported Targets & Toolchain

`:glide-compose` targets all 6 Kotlin Multiplatform targets configured in this repository:

| Platform | Gradle KMP Target | Toolchain / Packaging Notes |
| --- | --- | --- |
| **Android** | `android` (`com.android.kotlin.multiplatform.library`, AGP 9) | Targets `minSdk = 23`; configured inside `kotlin { android { ... } }` rather than top-level `android {}`. |
| **Desktop (JVM)** | `jvm` | Bytecode target JVM 11 (compiled with JDK 21 toolchain); renders via Skiko (`skiko-awt-runtime-*`). |
| **iOS (Device)** | `iosArm64` | Publishes KLIB; static framework (`baseName = "GlideCompose"`, `isStatic = true`). |
| **iOS (Simulator)** | `iosSimulatorArm64` | Publishes KLIB; static framework (`baseName = "GlideCompose"`, `isStatic = true`). |
| **macOS** | `macosArm64` | Publishes KLIB; static framework (`baseName = "GlideCompose"`, `isStatic = true`). For `:glide-compose-resources` on macOS, `org.jetbrains.compose.experimental.macos.enabled=true` is enabled in `gradle.properties`. |
| **Web (WasmJs)** | `wasmJs` | `browser` and `nodejs` Kotlin/Wasm targets backed by CanvasKit/Skiko Wasm, Web `CacheStorage`, and Fetch/`HttpClient`. |

---

## Dependencies & Gradle Setup

### Version Catalog (`gradle/libs.versions.toml`)

```toml
[versions]
kotlin = "2.4.20"
android-gradle = "9.2.0"
compose-multiplatform = "1.12.2"
glide-kmp = "5.0.10"
ktor = "3.6.2"
skiko = "0.150.2"
coroutines = "1.10.2"

[libraries]
glide-compose = { module = "com.github.bumptech.glide:glide-compose", version.ref = "glide-kmp" }
glide-core = { module = "com.github.bumptech.glide:glide-core", version.ref = "glide-kmp" }
glide-ktor = { module = "com.github.bumptech.glide:glide-ktor", version.ref = "glide-kmp" }
glide-compose-resources = { module = "com.github.bumptech.glide:glide-compose-resources", version.ref = "glide-kmp" }

ktor-client-core = { module = "io.ktor:ktor-client-core", version.ref = "ktor" }
ktor-client-cio = { module = "io.ktor:ktor-client-cio", version.ref = "ktor" }
ktor-client-darwin = { module = "io.ktor:ktor-client-darwin", version.ref = "ktor" }
ktor-client-js = { module = "io.ktor:ktor-client-js", version.ref = "ktor" }

[plugins]
android-kmp-library = { id = "com.android.kotlin.multiplatform.library", version.ref = "android-gradle" }
android-application = { id = "com.android.application", version.ref = "android-gradle" }
kotlin-multiplatform = { id = "org.jetbrains.kotlin.multiplatform", version.ref = "kotlin" }
kotlin-compose = { id = "org.jetbrains.kotlin.plugin.compose", version.ref = "kotlin" }
compose-multiplatform = { id = "org.jetbrains.compose", version.ref = "compose-multiplatform" }
```

### Shared KMP Module (`build.gradle.kts`)

Under AGP 9 (`9.2.0`), KMP library modules apply `com.android.kotlin.multiplatform.library` and configure the Android target inside `kotlin { android { ... } }` (not a top-level `android {}` block):

```kotlin
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    android {
        namespace = "com.example.app.shared"
        compileSdk = 37
        minSdk = 23
        androidResources { enable = true }
    }

    jvm("desktop") {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
    }

    listOf(iosArm64(), iosSimulatorArm64(), macosArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "AppShared"
            isStatic = true
        }
    }

    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        browser()
        binaries.executable()
    }

    applyDefaultHierarchyTemplate()

    sourceSets {
        commonMain.dependencies {
            implementation(libs.glide.compose) // exposes :glide-core via api
            implementation(libs.glide.ktor)    // optional: Ktor network fetcher
            implementation(libs.glide.compose.resources) // optional: Res.drawable support
            implementation(libs.ktor.client.core)
        }
        androidMain.dependencies {
            implementation(libs.ktor.client.cio)
        }
        getByName("desktopMain").dependencies {
            implementation(libs.ktor.client.cio)
            // Add org.jetbrains.skiko:skiko-awt-runtime-<os>-<arch> if not pulled by Compose Desktop packaging
        }
        appleMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }
        wasmJsMain.dependencies {
            // HttpClient() in Ktor JS/Wasm defaults to the Js/Browser engine,
            // or add ktor-client-js explicitly if configuring engine options.
        }
    }
}
```

> [!NOTE]
> Make sure your repositories include `google()` and `mavenCentral()` in `settings.gradle.kts` (`dependencyResolutionManagement { repositories { google(); mavenCentral() } }`).
> Android application modules (`:app`) continue to apply `com.android.application` and depend on the shared KMP module. `:glide-compose` has zero runtime dependencies on legacy `:library` or `:integration:compose`.

---

## `LocalGlideRequestManager`: Defaults vs. Explicit Configuration

`LocalGlideRequestManager` (`ProvidableCompositionLocal<GlideRequestManager?>`) supplies the `GlideRequestManager` used by `GlideImage`, `GlideSubcomposition`, `rememberGlidePainter`, `rememberGlideLazyListPreloader`, and `rememberGlideLazyGridPreloader`.

### 1. Zero-Config Platform Fallback

When `LocalGlideRequestManager.current` is `null`, `:glide-compose` lazily initializes and caches a platform-default `GlideRequestManager` built from `GlideCore.builder()` plus that target's defaults:

- **Android**: `GlideCore.Builder.withAndroidDefaults(context)` (`AndroidPathBitmapDecoder`, `AndroidBufferedSourceBitmapDecoder`, and `AndroidByteArrayBitmapDecoder` / `Bitmap`, `HttpUrlConnectionDataFetcher`, `Okio` disk cache under `context.cacheDir`, and `AndroidMemoryPressureBridge` registration).
- **Desktop JVM**: `GlideCore.Builder.withJvmDefaults(...)` (`ImageIoResourceDecoder`, disk cache, `JvmMemorySizeCalculator`, `HttpUrlConnectionDataFetcher` / local streams).
- **Apple (`iosArm64`, `iosSimulatorArm64`, `macosArm64`)**: `GlideCore.Builder.withAppleDefaults(...)` (`AppleImageIoDecoder`, `AppleUrlSessionDataFetcher` (`NSURLSession`), `NSCachesDirectory`, `AppleMemoryWarningObserver`).
- **WasmJs**: `GlideCore.Builder.withWasmDefaults(...)` (`WasmImageDecoder` via browser `createImageBitmap` + canvas, `WasmFetchDataFetcher`, `CacheStorageDiskCache`).

### 2. Injecting `:glide-ktor` & Custom Options via `LocalGlideRequestManager`

When you want custom Ktor networking (`:glide-ktor`), request defaults (`RequestConfig`), Compose Multiplatform resources (`:glide-compose-resources`), or lifecycle-scoped shutdown (`core.shutdown()`), build a `GlideCore` per platform, install `:glide-ktor`, and provide a `GlideRequestManager` at the root of your UI:

```kotlin
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.LocalGlideRequestManager
import com.bumptech.glide.compose.glideRequestOptions
import com.bumptech.glide.compose.resources.installComposeResources
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.ktor.KtorFetcherConfig
import com.bumptech.glide.ktor.installKtor
import io.ktor.client.HttpClient

// commonMain factory using expect/actual to apply platform defaults + Ktor engine:
expect fun createPlatformGlideCore(httpClient: HttpClient): GlideCore

// e.g., on Desktop JVM (withJvmDefaults), Apple (withAppleDefaults), WasmJs (withWasmDefaults):
// actual fun createPlatformGlideCore(httpClient: HttpClient): GlideCore =
//     GlideCore.builder()
//         .withJvmDefaults() // or withAndroidDefaults(appContext), withAppleDefaults(), withWasmDefaults()
//         .installKtor(
//             httpClient = httpClient,
//             config = KtorFetcherConfig(
//                 maxRedirects = 5,
//                 stripSensitiveHeadersOnCrossOriginRedirects = true,
//                 coalesceRequests = true,
//                 closeClientOnShutdown = false,
//                 requestTimeoutMillis = 15_000L,
//             ),
//         )
//         .installComposeResources() // optional, if using :glide-compose-resources
//         .build()

@Composable
fun AppGlideRoot(
    httpClient: HttpClient,
    content: @Composable () -> Unit,
) {
    val glideCore = remember(httpClient) { createPlatformGlideCore(httpClient) }
    val defaultConfig = remember {
        glideRequestOptions {
            diskCacheStrategy(CoreDiskCacheStrategy.AUTOMATIC)
        }.toRequestConfig()
    }
    val requestManager = remember(glideCore, defaultConfig) {
        GlideRequestManager(glideCore = glideCore, defaultConfig = defaultConfig)
    }

    DisposableEffect(glideCore) {
        onDispose { glideCore.shutdown() }
    }

    CompositionLocalProvider(LocalGlideRequestManager provides requestManager) {
        content()
    }
}
```

### 3. Quick Compose Resources Setup (`:glide-compose-resources`)

If you only need `:glide-compose-resources` on top of a default or existing `GlideCore`, `ProvideGlideResourcesRequestManager` registers the resource model loaders and installs `LocalGlideRequestManager` for you (and automatically skips initialization in `@Preview` / `LocalInspectionMode`):

```kotlin
import com.bumptech.glide.compose.resources.ProvideGlideResourcesRequestManager

ProvideGlideResourcesRequestManager {
    GalleryScreen()
}
```

Or pass an existing `glideCore` or `glideCoreFactory = { createPlatformGlideCore(httpClient) }` directly to `ProvideGlideResourcesRequestManager`. Note that `:glide-compose-resources` supports **raster** `DrawableResource`s (`Res.drawable.*`), `rememberDrawableResourceModel(resource)` / `DrawableResourceModel`, `Res.getUri(...)` strings, and `Res.readBytes(...)` `ByteArray`s; passing an XML `<vector>` or `<animated-vector>` as a raster `model` throws `XmlVectorResourceException` (use Compose `painterResource(...)` or `placeholder(Res.drawable.*)` for vectors).

---

## Recipes

### 1. Basic `GlideImage`, `ContentScale`, and `Placeholder`

`Placeholder` is a sealed hierarchy constructed with `placeholder(...)` helpers for `Painter?`, `Color`, arbitrary `@Composable () -> Unit` content, Android `Drawable` / `@DrawableRes Int`, or Compose Multiplatform `DrawableResource` (`:glide-compose-resources`):

```kotlin
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.CrossFade
import com.bumptech.glide.compose.GlideImage
import com.bumptech.glide.compose.placeholder
import com.bumptech.glide.compose.resources.placeholder as resourcePlaceholder

@Composable
fun PhotoCard(url: String, title: String) {
    GlideImage(
        model = url,
        contentDescription = title,
        modifier = Modifier.size(160.dp).clip(RoundedCornerShape(12.dp)),
        contentScale = ContentScale.Crop,
        loading = placeholder {
            Box(
                modifier = Modifier.fillMaxSize().background(Color(0xFFE2E8F0)),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
        },
        failure = placeholder(Color(0xFFCBD5E1)), // or resourcePlaceholder(Res.drawable.ic_broken)
        transition = CrossFade(),
    )
}
```

#### `ContentScale` Downsample Mapping

`GlideImage` and `rememberGlidePainter` map Compose `ContentScale` automatically before applying custom options:

| Compose `ContentScale` | Applied `GlideRequestBuilder` Helper | Core `CoreDownsampleStrategy` |
| --- | --- | --- |
| `ContentScale.Crop` | `centerCrop()` | `CoreDownsampleStrategy.CENTER_OUTSIDE` |
| `ContentScale.Fit`, `ContentScale.Inside` | `centerInside()` | `CoreDownsampleStrategy.CENTER_INSIDE` |
| Other `ContentScale` values | Layout scaling only (explicit `downsample(...)` / `options` still honored) | Configured strategy or default |

### 2. `GlideRequestOptions` and `GlideRequestBuilder`

Unlike legacy mutable `RequestBuilder<Drawable>` mutations, `GlideRequestOptions` is `@Immutable` and `GlideRequestBuilder` returns new immutable copies on each chained call.

**Application precedence**: `applyContentScale(contentScale)` runs first, then `apply(options)`, then `requestBuilderTransform(this)`, all layered over `GlideRequestManager.defaultConfig`.

```kotlin
import com.bumptech.glide.compose.GlideImage
import com.bumptech.glide.compose.GlideRequestOptions
import com.bumptech.glide.compose.glideRequestOptions
import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.load.engine.CoreDiskCacheStrategy
import com.bumptech.glide.core.signature.CoreObjectKey

val avatarOptions: GlideRequestOptions = glideRequestOptions {
    override(320, 320)
    centerCrop()
    diskCacheStrategy(CoreDiskCacheStrategy.ALL)
    priority(CorePriority.HIGH)
    clearOnStop(true)
}

@Composable
fun AvatarImage(url: String, cacheVersion: Int) {
    val versionedOptions = avatarOptions.copy {
        signature(CoreObjectKey("avatar-v$cacheVersion"))
    }

    GlideImage(
        model = url,
        contentDescription = "User avatar",
        options = versionedOptions,
        requestBuilderTransform = { builder ->
            builder.timeout(5_000)
        },
    )
}
```

### 3. Thumbnails, Error Fallbacks, `null` Model Fallback, and State Callbacks

```kotlin
import com.bumptech.glide.compose.GlideImage
import com.bumptech.glide.compose.GlideThumbnail
import com.bumptech.glide.compose.LocalGlideRequestManager
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.compose.glideRequestOptions
import com.bumptech.glide.core.load.CoreDataSource

@Composable
fun ProgressiveHeroImage(
    heroUrl: String?,
    previewUrl: String,
    offlineFallbackUrl: String,
    onLoadedFrom: (CoreDataSource) -> Unit,
    onLoadFailed: (Throwable?) -> Unit,
) {
    GlideImage(
        model = heroUrl,
        contentDescription = "Hero banner",
        options = glideRequestOptions {
            thumbnail(
                GlideThumbnail.chain(
                    GlideThumbnail.request(previewUrl),
                    GlideThumbnail.sizeMultiplier(0.25f),
                )
            )
            error(offlineFallbackUrl) {
                override(320, 180)
            }
            fallback(offlineFallbackUrl) // used when model == null
        },
        onState = { state ->
            // Called for Loading, Success, and Failure
            if (state is RequestState.Loading) {
                // track shimmer/telemetry
            }
        },
        onSuccess = { success -> onLoadedFrom(success.dataSource) },
        onError = { failure -> onLoadFailed(failure.throwable) },
    )
}

@Composable
fun BuilderThumbnailExample(heroUrl: String, previewUrl: String) {
    val requestManager = LocalGlideRequestManager.current

    GlideImage(
        model = heroUrl,
        contentDescription = "Hero banner",
        requestManager = requestManager,
        requestBuilderTransform = { builder ->
            if (requestManager != null) {
                builder.thumbnail(requestManager.load(previewUrl).centerCrop())
            } else {
                builder.thumbnail(0.25f)
            }
        },
    )
}
```

> [!TIP]
> If you pass a non-null `failure = placeholder(...)` parameter on `GlideImage`, that composable/painter placeholder is shown on error instead of any painter-based error placeholder configured inside `requestBuilderTransform`. To load a **remote/local fallback image model** on failure, configure `error(fallbackModel)` in `GlideRequestOptions` or `GlideRequestBuilder`.

### 4. `GlideSubcomposition` and `rememberGlidePainter`

Use `GlideSubcomposition` when you need custom UI around `RequestState.Loading`, `RequestState.Success(painter, dataSource)`, and `RequestState.Failure(throwable)`:

```kotlin
import androidx.compose.foundation.Image
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import com.bumptech.glide.compose.CrossFade
import com.bumptech.glide.compose.GlideSubcomposition
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.compose.rememberGlidePainter

@Composable
fun SubcomposedPhoto(url: String, modifier: Modifier = Modifier) {
    GlideSubcomposition(
        model = url,
        modifier = modifier,
        transition = CrossFade(),
    ) {
        when (val current = state) {
            RequestState.Loading -> Text("Loading...")
            is RequestState.Success -> {
                Image(
                    painter = painter, // uses CrossFade when active, or current.painter directly
                    contentDescription = "Photo from ${current.dataSource}",
                    contentScale = ContentScale.Crop,
                )
            }
            is RequestState.Failure -> Text("Failed: ${current.throwable?.message ?: "unknown"}")
        }
    }
}

@Composable
fun CustomPainterCanvas(url: String, modifier: Modifier = Modifier) {
    // When no explicit override size is provided, rememberGlidePainter defaults to CoreTarget.SIZE_ORIGINAL.
    val painter = rememberGlidePainter(
        model = url,
        contentScale = ContentScale.Crop,
        transition = CrossFade(),
    )
    Image(painter = painter, contentDescription = null, modifier = modifier)
}
```

### 5. `Transition` & `CrossFade`

`:glide-compose` provides two `Transition.Factory` implementations:

- `DoNotTransition` (default): renders the loaded `Painter` immediately.
- `CrossFade(durationMillis = CrossFade.DEFAULT_DURATION_MILLIS /* 250 */, animationSpec = tween(durationMillis))`: smoothly cross-fades from the placeholder/current painter to the loaded target when `dataSource` is `REMOTE`, `LOCAL`, `DATA_DISK_CACHE`, or `RESOURCE_DISK_CACHE`.

**Memory-cache instant snap**: when `CoreDataSource.MEMORY_CACHE` is reported (for example on fast list scrolling or recomposition), `CrossFadePainter` snaps immediately to `progress = 1f` without launching a fade animation, avoiding recycled-cell flicker.

### 6. Animated GIF and Multi-Frame Playback

Standard `GlideImage(model)` uses `:glide-core`'s registered `PlatformImage` decoders (`AndroidPathBitmapDecoder` / `AndroidBufferedSourceBitmapDecoder` / `AndroidByteArrayBitmapDecoder`, `ImageIoResourceDecoder`, `AppleImageIoDecoder`, `WasmImageDecoder`), which return single raster images (`Bitmap` / `BufferedImage` / `UIImage` / canvas `ImageBitmap`) across KMP targets; on Android, an `AndroidPlatformImage.DrawableImage` wrapping an `Animatable` / `AnimatedImageDrawable` plays automatically via `AndroidDrawablePainter`.

For **cross-platform multi-frame GIF playback** directly in `commonMain`, `:glide-compose` provides `CoreGifFrameSource` (`AnimatedImageFrameSource`) and `AnimatedImagePainter`, integrated with `rememberGlideLifecycleState()` so frames pause automatically when the window, tab, or lifecycle stops (`CoreGifFrameSource.fromBytes` returns `null` when `gifBytes` is empty or not a valid GIF with at least one frame):

```kotlin
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import com.bumptech.glide.compose.AnimatedImagePainter
import com.bumptech.glide.compose.CoreGifFrameSource
import com.bumptech.glide.compose.rememberGlideLifecycleState

@Composable
fun AnimatedGifView(gifBytes: ByteArray, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val lifecycleState = rememberGlideLifecycleState()
    val painter = remember(gifBytes, scope, lifecycleState) {
        CoreGifFrameSource.fromBytes(gifBytes)?.let { frameSource ->
            AnimatedImagePainter(
                frameSource = frameSource,
                scope = scope,
                lifecycleState = lifecycleState,
            )
        }
    }

    if (painter != null) {
        Image(
            painter = painter,
            contentDescription = "Animated GIF",
            modifier = modifier,
        )
    }
}
```

`AnimatedImagePainter` drives frames with Compose `withFrameNanos`, enforces `MIN_FRAME_DELAY_MS` (`16L`), respects Netscape loop counts (`TOTAL_ITERATION_COUNT_FOREVER`), and disposes decoder state via `RememberObserver`. If you decode custom frames yourself (for example animated WebP frames or sprite sequences), wrap `List<AnimatedImageFrame>` in `AnimatedFramesPainter(frames, scope, loopCount = AnimatedFramesPainter.LOOP_FOREVER)`. Header inspection in `:glide-core` (`CoreDefaultImageHeaderParser`) recognizes `CoreImageType.GIF` and `CoreImageType.ANIMATED_WEBP` / `ANIMATED_AVIF` / `ANIMATED_HEIF`.

### 7. Preloading `LazyColumn` / `LazyRow` and `LazyVerticalGrid`

`rememberGlideLazyListPreloader` and `rememberGlideLazyGridPreloader` wrap `PreloadWindowTracker<DataT>` (default `maxPreload = DEFAULT_MAX_PRELOAD` = `10`). They track scroll direction (`PreloadScrollDirection.FORWARD` / `BACKWARD`), enqueue upcoming items, preserve overlapping preloads, and cancel items that leave the preload window.

Use `headerItemCount` when your lazy container has fixed leading headers, or `itemIndexMapper` when you have mixed section headers, banners, or variable-span grid items (returning `null` for non-image slots):

```kotlin
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.bumptech.glide.compose.GlideImage
import com.bumptech.glide.compose.GlideSize
import com.bumptech.glide.compose.rememberGlideLazyGridPreloader
import com.bumptech.glide.compose.rememberGlideLazyListPreloader

data class GalleryPhoto(val id: String, val url: String, val isFeatured: Boolean = false)

@Composable
fun PreloadingPhotoList(photos: List<GalleryPhoto>) {
    val listState = rememberLazyListState()

    rememberGlideLazyListPreloader(
        state = listState,
        data = photos,
        preloadSize = GlideSize(width = 240, height = 240),
        maxPreload = 10,
        headerItemCount = 1, // accounts for the banner item below
        keyProvider = { photo, _ -> photo.id },
    ) { photo, builder ->
        builder.load(photo.url).centerCrop()
    }

    LazyColumn(state = listState) {
        item { Text("Featured Feed") }
        items(photos, key = { it.id }) { photo ->
            GlideImage(
                model = photo.url,
                contentDescription = photo.id,
                modifier = Modifier.size(120.dp),
                contentScale = ContentScale.Crop,
            )
        }
    }
}

@Composable
fun PreloadingMixedGrid(photos: List<GalleryPhoto>) {
    val gridState = rememberLazyGridState()
    // Layout slots: [0] full-width header, [1..photos.size] photos
    rememberGlideLazyGridPreloader(
        state = gridState,
        data = photos,
        preloadSize = GlideSize(width = 300, height = 300),
        itemIndexMapper = { slotIndex ->
            val dataIndex = slotIndex - 1
            dataIndex.takeIf { it in photos.indices } // null skips the section header slot
        },
        keyProvider = { photo, _ -> photo.id },
    ) { photo, builder ->
        builder.load(photo.url).centerCrop()
    }

    LazyVerticalGrid(columns = GridCells.Fixed(2), state = gridState) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text("Gallery Section")
        }
        itemsIndexed(
            items = photos,
            key = { _, item -> item.id },
            span = { _, item -> GridItemSpan(if (item.isFeatured) maxLineSpan else 1) },
        ) { _, photo ->
            GlideImage(
                model = photo.url,
                contentDescription = photo.id,
                modifier = Modifier.size(150.dp),
                contentScale = ContentScale.Crop,
            )
        }
    }
}
```

### 8. UI Test Injection via `LocalGlideRequestManager`

Inject a deterministic `GlideRequestManager` backed by Ktor `MockEngine` (or custom `CoreModelLoader` / `CoreResourceDecoder` test doubles) so UI tests run offline and reproducibly across Android Robolectric, Desktop JVM, iOS, and WasmJs:

```kotlin
import androidx.compose.runtime.CompositionLocalProvider
import com.bumptech.glide.compose.GlideRequestManager
import com.bumptech.glide.compose.LocalGlideRequestManager
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.ktor.installKtor
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf

fun createTestRequestManager(pngBytes: ByteArray): GlideRequestManager {
    val client = HttpClient(MockEngine) {
        engine {
            addHandler {
                respond(
                    content = pngBytes,
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "image/png"),
                )
            }
        }
    }
    val core = GlideCore.builder()
        // Add platform defaults (withJvmDefaults / withAndroidDefaults / withAppleDefaults / withWasmDefaults)
        .installKtor(client, closeClientOnShutdown = true)
        .build()
    return GlideRequestManager(core)
}
```

Then wrap your Compose test tree with `CompositionLocalProvider(LocalGlideRequestManager provides testManager) { ... }` and call `testManager.glideCore.shutdown()` when the test finishes.

### 9. `@Preview` (`LocalInspectionMode`)

Both `GlideImage` and `ProvideGlideResourcesRequestManager` inspect `LocalInspectionMode.current`. During IDE preview rendering (`LocalInspectionMode.current == true`), `:glide-compose` short-circuits before touching `LocalGlideRequestManager`, `GlideCore`, caches, or the network, rendering `loading ?: failure` synchronously (Painter, Composable, Android `@DrawableRes`/`Drawable`, or `DrawableResource`):

```kotlin
@Preview
@Composable
private fun PhotoCardPreview() {
    GlideImage(
        model = "https://example.com/photo.jpg",
        contentDescription = "Preview photo",
        loading = placeholder(Color(0xFF94A3B8)),
    )
}
```

### 10. Semantics & RTL `LayoutDirection`

- **Semantics (`GlideSemanticsKt`)**: When `contentDescription` is non-null, `GlideImage` sets `Role.Image` and `contentDescription`. It also exposes `DisplayedImageKey` (`SemanticsPropertyReceiver.displayedImage`) and `GlideRequestStateKey` (`SemanticsPropertyReceiver.glideRequestState`), letting UI tests assert on the exact rendered `PlatformImage` or `RequestState` without flaky sleeps.
- **RTL Layout**: `GlideImage` and `GlideSubcomposition` delegate layout constraints and `Alignment` directly to Compose, so `Alignment.CenterStart`, `Alignment.TopEnd`, and surrounding RTL modifiers mirror automatically when `LocalLayoutDirection` is `LayoutDirection.Rtl`.

---

## Platform Behavior & Caveats

### iOS & macOS (`iosArm64`, `iosSimulatorArm64`, `macosArm64`)

- **Jetsam & Memory Warnings**: `withAppleDefaults(...)` registers `AppleMemoryWarningObserver` on `NSNotificationCenter.defaultCenter`:
  - `UIApplicationDidReceiveMemoryWarningNotification` calls `GlideCore.clearMemory()`.
  - `UIApplicationDidEnterBackgroundNotification` calls `GlideCore.trimMemory(MemoryPressure.UI_HIDDEN)` (evicting caches before clearing pools).
  - On iOS, `PlatformImagePainter` also listens to `UIApplicationDidReceiveMemoryWarningNotification` to purge idle scratch buffers while leaving active painters intact.
- **Retina Scale & EXIF Orientation**: `AppleImageIoDecoder` decodes images eagerly (`kCGImageSourceShouldCacheImmediately`) and honors EXIF orientation (`kCGImageSourceCreateThumbnailWithTransform`). `UIImage.toPainter()` respects `UIImage.scale` (`@2x`/`@3x`) and `NSImage.toPainter()` computes scale from backing pixels inside `autoreleasepool`, exposing logical point sizes as `RetinaScaledPainter.intrinsicSize`.
- **Static Framework & SwiftUI Hosting**: Module binaries configure `isStatic = true` (`GlideCompose`, `GlideCore`, `GlideKtor`, `GlideComposeResources`). For an iOS host app (as in `:samples:kmp-gallery:iosApp`), export a shared umbrella static framework embedded via Xcode's `embedAndSignAppleFrameworkForXcode` task and mount `ComposeUIViewController` inside a SwiftUI `UIViewControllerRepresentable`.

### Web (`wasmJs`)

- **Single-Threaded Event Loop & Canvas Memory**: `GlideDispatchers` dispatches work on `Dispatchers.Default`. Browser decoding uses `createImageBitmap` and `OffscreenCanvas` (falling back to a hidden `<canvas>` with `getContext("2d", { willReadFrequently: true })`), backing Compose `ImageBitmap`s with Skia/CanvasKit. `GlidePainter` and animated frame sources deterministically `close()` Skia `Bitmap` and `ImageBitmap` allocations in `onForgotten` / `onAbandoned` and on frame retirement to prevent Wasm heap growth.
- **Tab Visibility Lifecycle**: `rememberGlideLifecycleState()` listens to browser `document` `"visibilitychange"` (`document.visibilityState == "visible"`), pausing `GlideAnimatablePainter` animations when backgrounded and safely defaulting to `STARTED` in DOM-less Node.js environments.
- **`CacheStorage` Disk Cache**: `withWasmDefaults(cacheName = "glide-core-v1")` uses `CacheStorageDiskCache`, writing blobs under synthetic HTTPS cache keys (`https://glide-core.cache/<sha256>`) in `globalThis.caches` (`Snapshot.filePath` is `null`, so bytes are read via buffered streams). If `CacheStorage` is unavailable or fails (Node.js, non-HTTPS origins, restricted iframes throwing `SecurityError`, or `QuotaExceededError`), it degrades safely to `NoOpDiskCache`.
- **CORS & Forbidden Browser Headers**: `BrowserFetchHeaderFilter` (used by `WasmFetchDataFetcher`) case-insensitively strips WHATWG Fetch forbidden headers (`User-Agent`, `Cookie`, `Cookie2`, `Origin`, `Referer`, `Host`, `Proxy-*`, `Sec-*`, `Access-Control-Request-*`). When using `:glide-ktor` (`HttpClient`), `KtorFetcher` handles manual redirects and surfaces CORS-blocked opaque responses (`status == 0`) as `CoreHttpException`. Remote image servers must return appropriate `Access-Control-Allow-Origin` headers.

### Desktop JVM (`jvm`)

- **Window & Headless Lifecycle**: `rememberGlideLifecycleState()` observes `LocalWindowInfo.current` together with AWT `Window`/`Frame` visibility, focus, and iconification when running with a windowing toolkit, and stays `STARTED` cleanly when `GraphicsEnvironment.isHeadless()` is `true`.
- **Rendering & Headless Tests**: `JvmPlatformImage` wraps `BufferedImage` with fast-path pixel packing to `ImageBitmap` and direct `SkiaBackedCanvas` rendering (`JvmSkiaImagePainter`, with fallback for non-Skia canvases). `ImageIoResourceDecoder` decodes directly from memory or file streams without `/tmp` scratch files. For headless CI runs, pass `-Djava.awt.headless=true` (and optionally `-Dskiko.renderApi=SOFTWARE`).

### Android (`android`)

- **Split Lifecycle Control**: `rememberGlideLifecycleState()` separates `isClearScopeStarted` (observing the enclosing `ComponentActivity` / Activity `LifecycleOwner` for `clearOnStop`) from `isAnimationStarted` (observing the nearest `LocalLifecycleOwner` to pause/resume `GlideAnimatablePainter`).
- **Coexistence with `:library`**: `:glide-compose` uses isolated package `com.bumptech.glide.compose`, zero `:library` / `:integration:compose` classes, and a dedicated disk cache directory (`DEFAULT_GLIDE_COMPOSE_DISK_CACHE_DIR = "glide_compose_disk_cache"` via `AndroidGlideInterop`). See [Migrating to `:glide-compose`](migrating-to-glide-compose.md) for side-by-side coexistence details.
- **R8 Full Mode**: Both `:glide-core` ([`glide-core/consumer-proguard-rules.pro`](../glide-core/consumer-proguard-rules.pro)) and `:glide-compose` ([`glide-compose/consumer-rules.pro`](../glide-compose/consumer-rules.pro), packaged as `proguard.txt` inside the AAR) publish consumer R8 files with intentionally **zero** broad `-keep` or `-dontwarn` rules—because the KMP modules are reflection-free and invoke lifecycle/painter callbacks directly (while `SizeObservingModifierElement` inherits Compose's `ModifierNodeElement` rules)—so release builds with `isMinifyEnabled = true` and `isShrinkResources = true` under `android.enableR8.fullMode=true` shrink, obfuscate, and tree-shake cleanly with no manual app-level Glide rules required.

---

## Reference Sample (`:samples:kmp-gallery`)

See the working multiplatform gallery under [`samples/kmp-gallery`](../samples/kmp-gallery):

```shell
# Android (AGP 9 app host)
./gradlew :samples:kmp-gallery:androidApp:installDebug

# Desktop JVM (Compose Hot Run)
./gradlew :samples:kmp-gallery:shared:hotRunDesktop --mainClass=com.bumptech.glide.samples.kmpgallery.MainKt

# Web (WasmJs webpack dev server)
./gradlew :samples:kmp-gallery:wasmJsApp:wasmJsBrowserDevelopmentRun

# iOS Simulator static framework link (open samples/kmp-gallery/iosApp in Xcode to run)
./gradlew :samples:kmp-gallery:shared:linkDebugFrameworkIosSimulatorArm64
```
