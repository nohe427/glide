plugins {
    id("glide.android.application")
}

glideBase {
    enableKtfmt.set(false)
}

android {
    namespace = "com.bumptech.glide.samples.contacturi"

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
    implementation(libs.androidx.appcompat)
    annotationProcessor(project(":annotation:compiler"))

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.junit)
}