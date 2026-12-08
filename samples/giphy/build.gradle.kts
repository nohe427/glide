plugins {
    id("glide.android.application")
}

glideBase {
    enableKtfmt.set(false)
}

val giphyApiKey =
    providers
        .gradleProperty("GIPHY_API_KEY")
        .orElse(providers.gradleProperty("giphyApiKey"))
        .orElse(providers.environmentVariable("GIPHY_API_KEY"))
        .orElse("")

android {
    namespace = "com.bumptech.glide.samples.giphy"

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        versionCode = 1
        versionName = "1.0"
        val escapedApiKey = giphyApiKey.get().replace("\\", "\\\\").replace("\"", "\\\"")
        buildConfigField("String", "GIPHY_API_KEY", "\"$escapedApiKey\"")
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

    implementation(libs.gson)

    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.fragment)
    annotationProcessor(project(":annotation:compiler"))

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.mockwebserver)
}