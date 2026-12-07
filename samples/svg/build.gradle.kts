plugins {
    id("glide.android.application")
}

glideBase {
    enableKtfmt.set(false)
}

android {
    namespace = "com.bumptech.glide.samples.svg"

    defaultConfig {
        versionCode = 1
        versionName = "1.0"
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    implementation(project(":library"))
    annotationProcessor(project(":annotation:compiler"))
    implementation(libs.svg)
    implementation(libs.androidx.fragment)

    testImplementation(libs.androidx.appcompat)
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.junit)
}