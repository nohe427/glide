import com.ncorti.ktfmt.gradle.tasks.KtfmtBaseTask
import dev.detekt.gradle.Detekt
import org.gradle.api.JavaVersion
import org.gradle.api.tasks.Sync
import org.gradle.api.tasks.compile.JavaCompile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

plugins {
    id("glide.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
    id("glide.quality.kotlin")
}

val repoRootDir = isolated.rootProject.projectDirectory

// Legacy sample modules (:samples:gallery, :samples:flickr, :samples:giphy, :samples:svg) apply
// glide.android.application, so AGP forbids direct project() dependencies on them. Sync only
// their Activity/R-free model loaders, decoders, parsers, and data sources into build/generated/.
val syncLegacyJavaSamples =
    tasks.register<Sync>("syncLegacyJavaSamples") {
        from(repoRootDir.dir("samples/flickr/src/main/java")) {
            include(
                "com/bumptech/glide/samples/flickr/FlickrGlideExtension.java",
                "com/bumptech/glide/samples/flickr/FlickrGlideModule.java",
                "com/bumptech/glide/samples/flickr/FlickrModelLoader.java",
                "com/bumptech/glide/samples/flickr/api/Api.java",
                "com/bumptech/glide/samples/flickr/api/FlickrQueryResponseListener.java",
                "com/bumptech/glide/samples/flickr/api/Photo.java",
                "com/bumptech/glide/samples/flickr/api/PhotoJsonStringParser.java",
                "com/bumptech/glide/samples/flickr/api/Query.java",
                "com/bumptech/glide/samples/flickr/api/RecentQuery.java",
                "com/bumptech/glide/samples/flickr/api/SearchQuery.java",
            )
        }
        from(repoRootDir.dir("samples/giphy/src/main/java")) {
            include(
                "com/bumptech/glide/samples/giphy/Api.java",
                "com/bumptech/glide/samples/giphy/GiphyGlideModule.java",
                "com/bumptech/glide/samples/giphy/GiphyModelLoader.java",
            )
        }
        from(repoRootDir.dir("samples/svg/src/main/java")) {
            include(
                "com/bumptech/glide/samples/svg/SvgDecoder.java",
                "com/bumptech/glide/samples/svg/SvgDrawableTranscoder.java",
                "com/bumptech/glide/samples/svg/SvgModule.java",
                "com/bumptech/glide/samples/svg/SvgSoftwareLayerSetter.java",
            )
        }
        into(layout.buildDirectory.dir("generated/legacySamples/test/java"))
    }

val syncLegacyKotlinSamples =
    tasks.register<Sync>("syncLegacyKotlinSamples") {
        from(repoRootDir.dir("samples/gallery/src/main/java")) {
            include(
                "com/bumptech/glide/samples/gallery/GalleryModule.kt",
                "com/bumptech/glide/samples/gallery/GalleryViewModel.kt",
                "com/bumptech/glide/samples/gallery/HorizontalGalleryFragment.kt",
                "com/bumptech/glide/samples/gallery/MediaStoreDataSource.kt",
            )
        }
        into(layout.buildDirectory.dir("generated/legacySamples/test/kotlin"))
    }

android {
    namespace = "com.bumptech.glide.samples.equivalence"

    buildFeatures { compose = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { testTask ->
                testTask.maxParallelForks =
                    if (providers.environmentVariable("GITHUB_ACTIONS").orNull == "true") 1 else 2
            }
        }
    }

    sourceSets {
        getByName("test") {
            java.directories.add("build/generated/legacySamples/test/java")
            kotlin.directories.add("build/generated/legacySamples/test/kotlin")
            resources.directories.addAll(
                listOf(
                    "../svg/src/main/res/raw",
                    "../giphy/src/main/res/raw",
                    "../../third_party/gif_decoder/src/test/resources",
                    "../../exifsamples",
                )
            )
        }
    }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_11) } }

ktfmt { srcSetPathExclusionPattern.set(Regex(".*generated.*")) }

tasks.withType<KtfmtBaseTask>().configureEach {
    exclude { it.file.path.replace('\\', '/').contains("/generated/") }
    if (name.contains("Test")) {
        mustRunAfter(syncLegacyJavaSamples, syncLegacyKotlinSamples)
    }
}

tasks.withType<Detekt>().configureEach {
    exclude { it.file.path.replace('\\', '/').contains("/generated/") }
    if (name.contains("UnitTest")) {
        mustRunAfter(syncLegacyJavaSamples, syncLegacyKotlinSamples)
    }
}

tasks
    .matching { it.name.contains("Lint", ignoreCase = true) }
    .configureEach { dependsOn(syncLegacyJavaSamples, syncLegacyKotlinSamples) }

tasks.withType<JavaCompile>().configureEach {
    if (name.contains("UnitTest")) {
        dependsOn(syncLegacyJavaSamples)
    }
}

tasks.withType<KotlinCompilationTask<*>>().configureEach {
    if (name.contains("UnitTest")) {
        dependsOn(syncLegacyJavaSamples, syncLegacyKotlinSamples)
    }
}

dependencies {
    testImplementation(project(":library"))
    testImplementation(project(":integration:compose"))
    testImplementation(project(":integration:ktx"))
    testImplementation(project(":integration:recyclerview"))
    testImplementation(project(":third_party:gif_decoder"))

    testImplementation(project(":glide-core"))
    testImplementation(project(":glide-ktor"))
    testImplementation(project(":glide-compose"))
    testImplementation(project(":glide-compose-resources"))
    testImplementation(project(":samples:kmp-gallery:shared"))
    testImplementation(project(":samples:kmp-flickr:shared"))
    testImplementation(project(":samples:kmp-giphy:shared"))
    testImplementation(project(":samples:kmp-svg:shared"))

    testImplementation(libs.svg)
    testImplementation(libs.volley)
    testImplementation(libs.gson)
    testImplementation(libs.androidx.recyclerview)
    testImplementation(libs.androidx.fragment.ktx)
    testImplementation(libs.androidx.core.ktx)
    testImplementation(libs.compose.foundation)
    testImplementation(libs.compose.ui)
    testImplementation(libs.compose.mp.components.resources)

    testImplementation(libs.ktor.client.core)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.coroutines.core)
    testImplementation(libs.coroutines.android)
    testImplementation(libs.coroutines.test)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.junit)
    testImplementation(libs.truth)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.androidx.test.runner)
    testImplementation(libs.androidx.lifecycle.runtime.testing)
    testImplementation(libs.compose.ui.testmanifest)
    testImplementation(libs.compose.ui.testjunit4)
    testImplementation(libs.compose.mp.ui.test)
}
