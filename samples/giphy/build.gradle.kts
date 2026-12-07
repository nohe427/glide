plugins {
    id("glide.android.application")
}

glideBase {
    enableKtfmt.set(false)
}

android {
    namespace = "com.bumptech.glide.samples.giphy"

    defaultConfig {
        versionCode = 1
        versionName = "1.0"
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
}