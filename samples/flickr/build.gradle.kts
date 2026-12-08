import java.io.StringReader
import java.util.Properties

plugins {
    id("glide.android.application")
}

glideBase {
    enableKtfmt.set(false)
}

val localFlickrApiKey =
    providers
        .fileContents(isolated.rootProject.projectDirectory.file("local.properties"))
        .asText
        .map { content ->
            val props = Properties()
            props.load(StringReader(content))
            props.getProperty("flickr.api.key")?.trim().orEmpty()
        }
        .filter { it.isNotEmpty() }

val flickrApiKey =
    providers
        .gradleProperty("flickrApiKey")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .orElse(
            providers
                .gradleProperty("FLICKR_API_KEY")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        )
        .orElse(
            providers
                .environmentVariable("FLICKR_API_KEY")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        )
        .orElse(localFlickrApiKey)
        .orElse("")
        .get()

val escapedFlickrApiKey =
    flickrApiKey
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "")
        .replace("\r", "")

android {
    namespace = "com.bumptech.glide.samples.flickr"

    useLibrary("org.apache.http.legacy")

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        versionCode = 1
        versionName = "1.0"
        buildConfigField("String", "FLICKR_API_KEY", "\"$escapedFlickrApiKey\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    implementation(project(":library"))

    implementation(project(":integration:recyclerview")) {
        isTransitive = false
    }

    annotationProcessor(project(":annotation:compiler"))

    implementation(libs.androidx.appcompat)
    implementation(libs.volley)
    implementation(libs.androidx.recyclerview)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.junit)
}