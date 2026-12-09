Glide
=====

[![Maven Central](https://maven-badges.herokuapp.com/maven-central/com.github.bumptech.glide/glide/badge.svg)](https://maven-badges.herokuapp.com/maven-central/com.github.bumptech.glide/glide)
| [View Glide's documentation][20] | [简体中文文档][22] | [Report an issue with Glide][5]

Glide is a fast and efficient open source media management and image loading framework for Android and Kotlin Multiplatform / Compose Multiplatform (Android, Desktop JVM, iOS, macOS, and Web/WasmJs) that wraps media decoding, memory and disk caching, and resource pooling into a simple and easy to use interface.

![](static/glide_logo.png)

Glide supports fetching, decoding, and displaying video stills, images, and animated GIFs. On Android, Glide includes a flexible API that allows developers to plug in to almost any network stack—using a custom `HttpUrlConnection` stack by default alongside optional integration libraries for Square's OkHttp and Google's Cronet (plus legacy Volley). For Kotlin Multiplatform and Compose Multiplatform projects, `:glide-core`, `:glide-ktor`, `:glide-compose`, and `:glide-compose-resources` provide a reflection-free coroutines-first pipeline, Ktor networking, Compose UI components, and Compose Resources support.

Glide's primary focus is on making scrolling any kind of a list of images as smooth and fast as possible, but Glide is also effective for almost any case where you need to fetch, resize, and display a remote image.

Download
--------
For detailed instructions and requirements, see Glide's [download and setup docs page][28].

You can download a jar from GitHub's [releases page][1].

Or use Gradle:

```gradle
repositories {
  google()
  mavenCentral()
}

dependencies {
  implementation 'com.github.bumptech.glide:glide:5.0.10'
}
```

### Compose Multiplatform & Kotlin Multiplatform (KMP)

For Kotlin Multiplatform and Compose Multiplatform projects (Android, Desktop JVM, iOS, macOS, and Web/WasmJs), add `:glide-compose` (which exposes `:glide-core` via `api`, or depend on `glide-core` directly for non-Compose KMP).

> **Note:** First Maven Central publication of the KMP artifacts (`glide-core`, `glide-ktor`, `glide-compose`, `glide-compose-resources`) is pending release sign-off (tracked in `#91`). Until published, build and install them locally with `./gradlew publishToMavenLocal` and add `mavenLocal()` to `repositories`.

```kotlin
dependencies {
  implementation("com.github.bumptech.glide:glide-compose:5.0.10")
  // Standalone KMP core pipeline (included transitively by glide-compose):
  implementation("com.github.bumptech.glide:glide-core:5.0.10")
  // Optional: Ktor HTTP fetcher and Compose Multiplatform Res.drawable integration
  implementation("com.github.bumptech.glide:glide-ktor:5.0.10")
  implementation("com.github.bumptech.glide:glide-compose-resources:5.0.10")
}
```

Or Maven:

```xml
<dependency>
  <groupId>com.github.bumptech.glide</groupId>
  <artifactId>glide</artifactId>
  <version>5.0.10</version>
</dependency>
```

For info on using the bleeding edge, see the [Snapshots][17] docs page.

Compose Multiplatform
---------------------

`:glide-compose` (`com.bumptech.glide.compose`) is built on `:glide-core` with first-class `GlideImage`, `GlideSubcomposition`, `rememberGlidePainter`, `Placeholder`, `CrossFade` (memory-cache instant snap), `CoreGifFrameSource` / `AnimatedImagePainter`, `PreloadWindowTracker` / `rememberGlideLazyListPreloader` / `rememberGlideLazyGridPreloader`, `@Preview` (`LocalInspectionMode`), and accessibility semantics across all 6 repository KMP targets:

| Target | Gradle KMP Target | Notes |
| --- | --- | --- |
| **Android** | `android` (`com.android.kotlin.multiplatform.library`, AGP 9) | Coexists safely alongside legacy `:library` (`AndroidGlideInterop`, isolated disk cache). |
| **Desktop (JVM)** | `jvm` | Renders via Skiko AWT (`skiko-awt-runtime-*`). |
| **iOS (Device)** | `iosArm64` | Static framework (`GlideCompose`), UIKit/SwiftUI hosting, Jetsam memory-warning cleanup. |
| **iOS (Simulator)** | `iosSimulatorArm64` | Static framework (`GlideCompose`), Retina-scale `UIImage` rendering. |
| **macOS** | `macosArm64` | Static framework (`GlideCompose`), Retina-scale `NSImage` rendering. |
| **Web (WasmJs)** | `wasmJs` | CanvasKit/Skiko Wasm, `CacheStorage` disk cache, `visibilitychange` lifecycle, CORS header filtering. |

See [Compose Multiplatform guide](docs/compose-multiplatform.md) for version catalog setup, `LocalGlideRequestManager` configuration, copy-paste recipes, and platform caveats, [Migrating from `:integration:compose` to `:glide-compose`](docs/migrating-to-glide-compose.md) for incremental Android migration, and the [Glide KMP Integration Disposition Matrix](docs/integrations-kmp.md).

R8 / ProGuard
-------------
For Android `:library`, see the [ProGuard docs][25]; the specific rules are [already bundled](library/proguard-rules.txt) into the AAR and interpreted by R8 automatically. For Compose Multiplatform Android builds, [`:glide-core`](glide-core/consumer-proguard-rules.pro) and [`:glide-compose`](glide-compose/consumer-rules.pro) are reflection-free and publish consumer `proguard.txt` files in their AARs with intentionally zero `-keep` or `-dontwarn` directives, enabling R8 full-mode shrinking and obfuscation with no manual app-level Glide rules required.

How do I use Glide?
-------------------
Check out the [documentation][20] for pages on a variety of topics, and see the [javadocs][3].

For Glide v3, see the [wiki][2].

Simple Android view use cases will look something like this:

```java
// For a simple view:
@Override public void onCreate(Bundle savedInstanceState) {
  ...
  ImageView imageView = (ImageView) findViewById(R.id.my_image_view);

  Glide.with(this).load("https://goo.gl/gEgYUd").into(imageView);
}

// For a simple image list:
@Override public View getView(int position, View recycled, ViewGroup container) {
  final ImageView myImageView;
  if (recycled == null) {
    myImageView = (ImageView) inflater.inflate(R.layout.my_image_view, container, false);
  } else {
    myImageView = (ImageView) recycled;
  }

  String url = myUrls.get(position);

  Glide
    .with(myFragment)
    .load(url)
    .centerCrop()
    .placeholder(R.drawable.loading_spinner)
    .into(myImageView);

  return myImageView;
}
```

For Compose Multiplatform (`:glide-compose`), use `GlideImage` or `GlideSubcomposition`:

```kotlin
// Simple Compose Multiplatform image:
@Composable
fun PhotoCard(url: String) {
  GlideImage(
    model = url,
    contentDescription = "Sample photo",
    modifier = Modifier.size(160.dp),
    contentScale = ContentScale.Crop,
    loading = placeholder(Color(0xFFE2E8F0)),
    transition = CrossFade(),
  )
}

// Custom loading/success/failure UI with GlideSubcomposition:
@Composable
fun SubcomposedPhoto(url: String) {
  GlideSubcomposition(model = url, transition = CrossFade()) {
    when (val current = state) {
      RequestState.Loading -> Text("Loading...")
      is RequestState.Success -> Image(painter = painter, contentDescription = null)
      is RequestState.Failure -> Text("Failed: ${current.throwable?.message ?: "error"}")
    }
  }
}
```

For headless Kotlin Multiplatform usage with `:glide-core` (and optional `:glide-ktor`), build a `GlideCore` instance with platform defaults and load via coroutines (`use`, `await`, or `flow`):

```kotlin
val glideCore = GlideCore.builder()
  .withJvmDefaults() // or withAndroidDefaults(context), withAppleDefaults(), withWasmDefaults()
  .installKtor(httpClient)
  .build()

glideCore.use("https://example.com/photo.jpg", PlatformImage::class) { image ->
  println("Loaded ${image.width}x${image.height}")
}
```

Status
------
Version 5 (`5.0.10`) is released and stable for Android (`:library` and its active integration modules). Kotlin Multiplatform (`:glide-core`, `:glide-ktor`) and Compose Multiplatform (`:glide-compose`, `:glide-compose-resources`) libraries targeting Android, Desktop JVM, iOS, macOS, and Web (`wasmJs`) are implemented and CI-verified on `master`, with initial Maven Central publication tracked in `#91`. Updates are released periodically with new features and bug fixes.

Comments/bugs/questions/pull requests are always welcome! Please read [CONTRIBUTING.md][5] on how to report issues.

Compatibility
-------------

 * **Minimum Android SDK**: Glide 5 requires a minimum API level of 23.
 * **Compile Android SDK**: Glide 5 compiles against Android SDK 37 (AGP `9.2.0`).
 * **Toolchain & Bytecode**: Building Glide uses JDK 21; `:glide-core` / `:glide-compose` JVM and Android targets emit Java 11 bytecode (Kotlin `2.4.20`, Compose Multiplatform `1.12.2`), while Android `:library` maintains Java 8 source/target compatibility.
 * **Compose Multiplatform (`:glide-compose` / `:glide-core`)**: Targets Android (`minSdk` 23 via AGP 9 `com.android.kotlin.multiplatform.library`), Desktop JVM (`jvm`), `iosArm64`, `iosSimulatorArm64`, `macosArm64`, and `wasmJs`.

 If you need to support older versions of Android, consider staying on [Glide v3][14], which works on API 10, but is not actively maintained.

 * **OkHttp (`4.12.0`)**: On Android `:library`, use `okhttp3-integration` (upgraded to OkHttp `4.12.0`, see the [docs page][23]; `okhttp4-integration` and `okhttp-integration` are deprecated).
 * **Ktor (`3.6.2`)**: For Kotlin Multiplatform / Compose Multiplatform networking, use `glide-ktor` backed by Ktor `3.6.2` across all KMP targets.
 * **Cronet & Volley (Android)**: Optional `cronet-integration` supports HTTP/3 and QUIC via Play Services Cronet; `volley-integration` ([docs page][24]) is deprecated in favor of `okhttp3-integration` on Android or `glide-ktor` on KMP. See the [Glide KMP Integration Disposition Matrix](docs/integrations-kmp.md) for all integration modules.
 * **Round Pictures**: `CircleImageView`/`CircularImageView`/`RoundedImageView` are known to have [issues][18] with `TransitionDrawable` (`.crossFade()` with `.thumbnail()` or `.placeholder()`) and animated GIFs; use `.circleCrop()`, a [`BitmapTransformation`][19], or `.dontAnimate()` to fix the issue.
 * **Huge Images** (maps, comic strips): Glide can load huge images by downsampling them, but does not support zooming and panning `ImageView`s as they require special resource optimizations (such as tiling) to work without `OutOfMemoryError`s.

Build
-----
Building and testing Glide with Gradle requires JDK 21 and an Android SDK (compile SDK 37). Make sure your `ANDROID_HOME` environment variable points at the SDK or add a `local.properties` file in the root project with an `sdk.dir=...` line:

```shell
git clone https://github.com/bumptech/glide.git
cd glide
./gradlew :library:assembleRelease
./gradlew :glide-core:jvmTest :glide-core:testAndroidHostTest :glide-compose:jvmTest :glide-compose:testAndroidHostTest
```

Samples
-------
Follow the steps in the [Build](#build) section to set up the project.

Android samples (`:samples:flickr`, `:samples:giphy`, `:samples:svg`, `:samples:contacturi`, `:samples:gallery`, `:samples:imgur`):

```shell
./gradlew :samples:flickr:installDebug
./gradlew :samples:giphy:installDebug
./gradlew :samples:svg:installDebug
./gradlew :samples:contacturi:installDebug
./gradlew :samples:gallery:installDebug
./gradlew :samples:imgur:installDebug
```

Compose Multiplatform samples (`:samples:kmp-gallery`, `:samples:kmp-flickr`, `:samples:kmp-giphy`, `:samples:kmp-svg`):

```shell
# :samples:kmp-gallery (Android, Desktop JVM, Web WasmJs, iOS)
./gradlew :samples:kmp-gallery:androidApp:installDebug
./gradlew :samples:kmp-gallery:shared:runDesktop
./gradlew :samples:kmp-gallery:wasmJsApp:wasmJsBrowserDevelopmentRun
# Link iOS Simulator static framework (open samples/kmp-gallery/iosApp in Xcode):
./gradlew :samples:kmp-gallery:shared:linkDebugFrameworkIosSimulatorArm64

# :samples:kmp-flickr, :samples:kmp-giphy, :samples:kmp-svg (Android & Desktop JVM)
./gradlew :samples:kmp-flickr:androidApp:installDebug
./gradlew :samples:kmp-flickr:shared:runDesktop
./gradlew :samples:kmp-giphy:androidApp:installDebug
./gradlew :samples:kmp-giphy:shared:runDesktop
./gradlew :samples:kmp-svg:androidApp:installDebug
./gradlew :samples:kmp-svg:shared:runDesktop
```

To run headless Desktop JVM, Android host, and legacy-vs-KMP equivalence unit tests across the KMP samples:

```shell
./gradlew \
  :samples:kmp-gallery:shared:desktopTest :samples:kmp-gallery:shared:testAndroidHostTest \
  :samples:kmp-flickr:shared:desktopTest :samples:kmp-flickr:shared:testAndroidHostTest \
  :samples:kmp-giphy:shared:desktopTest :samples:kmp-giphy:shared:testAndroidHostTest \
  :samples:kmp-svg:shared:desktopTest :samples:kmp-svg:shared:testAndroidHostTest \
  :samples:kmp-equivalence-tests:testDebugUnitTest
```
You may also find precompiled APKs on the [releases page][1].

Development
-----------
Follow the steps in the [Build](#build) section to set up the project and then edit the files however you wish.
[Android Studio][26] cleanly imports Glide's Android and KMP sources and tests, and [IntelliJ IDEA][4] is also great for Kotlin Multiplatform and Compose Multiplatform development.

To open the project in Android Studio or IntelliJ IDEA:

1. Go to *File* menu or the *Welcome Screen*
2. Click on *Open...*
3. Navigate to Glide's root directory.
4. Select `settings.gradle.kts`

For more details, see the [Contributing docs page][27].

Getting Help
------------
To report a specific problem or feature request, [open a new issue on Github][5]. For questions, suggestions, or
anything else, email [Glide's discussion group][6], or join our IRC channel: [irc.freenode.net#glide-library][13].

Contributing
------------
Before submitting pull requests, contributors must sign Google's [individual contributor license agreement][7].

Thanks
------
* The **Android team** and **Jake Wharton** for the [disk cache implementation][8] Glide's disk cache is based on.
* **Dave Smith** for the [GIF decoder gist][9] Glide's GIF decoder is based on.
* **Chris Banes** for his [gradle-mvn-push][10] script.
* **Corey Hall** for Glide's [amazing logo][11].
* Everyone who has contributed code and reported issues!

Author
------
Sam Judd - @sjudd on GitHub, @samajudd on Twitter

License
-------
BSD, part MIT and Apache 2.0. See the [LICENSE][16] file for details.

Disclaimer
----------
This is not an official Google product.

[1]: https://github.com/bumptech/glide/releases
[2]: https://github.com/bumptech/glide/wiki
[3]: https://bumptech.github.io/glide/ref/javadocs.html
[4]: https://www.jetbrains.com/idea/download/
[5]: https://github.com/bumptech/glide/blob/master/CONTRIBUTING.md
[6]: https://groups.google.com/forum/#!forum/glidelibrary
[7]: https://developers.google.com/open-source/cla/individual
[8]: https://github.com/JakeWharton/DiskLruCache
[9]: https://gist.github.com/devunwired/4479231
[10]: https://github.com/chrisbanes/gradle-mvn-push
[11]: static/glide_logo.png
[13]: http://webchat.freenode.net/?channels=glide-library
[14]: https://github.com/bumptech/glide/tree/3.0
[16]: https://github.com/bumptech/glide/blob/master/LICENSE
[17]: http://bumptech.github.io/glide/dev/snapshots.html
[18]: https://github.com/bumptech/glide/issues?q=is%3Aissue+CircleImageView+OR+CircularImageView+OR+RoundedImageView
[19]: https://github.com/wasabeef/glide-transformations
[20]: https://bumptech.github.io/glide/
[22]: https://muyangmin.github.io/glide-docs-cn/
[23]: http://bumptech.github.io/glide/int/okhttp3.html
[24]: http://bumptech.github.io/glide/int/volley.html
[25]: http://bumptech.github.io/glide/doc/download-setup.html#proguard
[26]: https://developer.android.com/studio/index.html
[27]: http://bumptech.github.io/glide/dev/contributing.html
[28]: http://bumptech.github.io/glide/doc/download-setup.html
